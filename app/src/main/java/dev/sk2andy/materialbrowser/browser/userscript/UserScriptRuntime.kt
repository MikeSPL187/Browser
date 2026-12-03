package dev.sk2andy.materialbrowser.browser.userscript

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import androidx.webkit.JavaScriptExecutionWorld
import androidx.webkit.JavaScriptExecutionException
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebViewOutcomeReceiver
import dev.sk2andy.materialbrowser.browser.DEFAULT_PROFILE_ID
import dev.sk2andy.materialbrowser.browser.integration.BrowserUriPolicy
import dev.sk2andy.materialbrowser.data.UserScriptValueStore
import dev.sk2andy.materialbrowser.shared.topping.ToppingFrameScope
import java.util.IdentityHashMap
import java.util.UUID
import java.util.WeakHashMap
import org.json.JSONTokener
import org.json.JSONObject
import java.util.Locale

internal class UserScriptRuntime(
    private val valueStore: UserScriptValueStore,
    private val onMenuCommandsChanged: (String, List<UserScriptMenuCommand>) -> Unit = { _, _ -> },
    private val onOpenTab: (UserScriptOpenTabRequest) -> Unit = {},
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val installed = mutableMapOf<WebView, List<InstalledRegistration>>()

    fun install(
        tabId: String,
        webView: WebView,
        scripts: List<UserScript>,
        isPrivate: Boolean,
        profileId: String = DEFAULT_PROFILE_ID,
        isolationEnabled: Boolean = false,
    ) {
        remove(webView)
        if (
            !WebViewFeature.isFeatureSupported(WebViewFeature.JS_INJECTION_IN_FRAME_AND_WORLD)
        ) return
        val storageScope = UserScriptValueStore.storageScope(profileId, isolationEnabled)
        val registrations = UserScriptRules.selectForRegistration(scripts, isPrivate)
            .mapNotNull { script -> registration(tabId, webView, script, storageScope, isPrivate) }
        val injectedBytes = registrations.sumOf { registration ->
            registration.sources.guardSource.toByteArray(Charsets.UTF_8).size.toLong() +
                registration.sources.userSource.toByteArray(Charsets.UTF_8).size.toLong()
        }
        if (injectedBytes > MAX_RUNTIME_WRAPPER_BYTES) return

        val active = mutableListOf<InstalledRegistration>()
        fun rollback() {
            active.forEach { registration -> remove(webView, registration) }
            active.clear()
        }
        registrations.forEach { registration ->
            if (registration.needsBridge) {
                val added = runCatching {
                    WebViewCompat.addWebMessageListener(
                        webView,
                        UserScriptBridgeContract.BRIDGE_NAME,
                        registration.allowedOrigins,
                        registration.executionWorld,
                    ) { sourceView, message, sourceOrigin, isMainFrame, replyProxy ->
                        handleMessage(
                            expectedView = webView,
                            registration = registration,
                            sourceView = sourceView,
                            sourceOrigin = sourceOrigin,
                            isMainFrame = isMainFrame,
                            rawMessage = message.data,
                            replyProxy = replyProxy,
                        )
                    }
                }.isSuccess
                if (!added) {
                    rollback()
                    return
                }
                registration.bridgeInstalled = true
            }
            active += registration
        }
        registrations.forEach { registration ->
            val handler = runCatching {
                WebViewCompat.addJavaScriptOnEvent(
                    webView,
                    registration.sources.guardSource,
                    WebViewCompat.INJECTION_EVENT_DOCUMENT_START,
                    registration.allowedOrigins,
                    registration.executionWorld,
                )
            }.getOrNull()
            if (handler == null) {
                rollback()
                return
            }
            registration.guardHandler = handler
        }
        registrations.forEach { registration ->
            val handler = registerUserHandler(webView, registration, registration.sources.userSource)
            if (handler == null) {
                rollback()
                return
            }
            registration.userHandler = handler
        }
        if (active.isNotEmpty()) installed[webView] = active
    }

    fun remove(webView: WebView) {
        val removed = installed.remove(webView).orEmpty()
        removed.forEach { registration ->
            remove(webView, registration)
        }
        removed.filter(InstalledRegistration::isPrivate)
            .map(InstalledRegistration::storageScope)
            .distinct()
            .forEach { scope ->
                val stillOpen = installed.values.flatten().any { remaining ->
                    remaining.isPrivate && remaining.storageScope == scope
                }
                if (!stillOpen) valueStore.clearPrivateScope(scope)
            }
        removed.map(InstalledRegistration::tabId).distinct().forEach(::publishCommands)
    }

    fun clearValues(scriptId: String) {
        valueStore.clear(scriptId)
        val broadcast = {
            refreshUserHandlers(
                scriptId = scriptId,
                storageScope = null,
                isPrivate = null,
            )
            broadcastValuesUpdated(
                scriptId = scriptId,
                storageScope = null,
                isPrivate = null,
                encodedSnapshot = "{}",
            )
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            broadcast()
        } else {
            mainHandler.post(broadcast)
        }
    }

    fun clearMenuCommands(webView: WebView, startingUrl: String? = null) {
        val registrations = installed[webView].orEmpty()
        registrations.forEach { registration ->
            // Always evict prior document proxies so same-URL reload / BFCache never retains dead
            // proxies or duplicates commands; in-flight DOCUMENT_START messages for startingUrl are
            // reconciled via generation + lastPageStartedUrl when frame validation completes.
            registration.generation++
            registration.lastPageStartedUrl = startingUrl
            registration.documents.clear()
            registration.proxyGenerations.clear()
        }
        registrations.map(InstalledRegistration::tabId).distinct().forEach(::publishCommands)
    }

    fun invokeMenuCommand(command: UserScriptMenuCommand) {
        val target = installed.values.asSequence()
            .flatten()
            .filter { registration ->
                registration.tabId == command.tabId &&
                    registration.script.id == command.scriptId
            }
            .firstNotNullOfOrNull { registration ->
                registration.documents.values.firstOrNull { document ->
                    document.documentId == command.documentId &&
                        document.menuCommands[command.commandId] == command.caption &&
                        UserScriptRules.matches(registration.script, document.url)
                }?.let { document -> registration to document }
            } ?: return
        val (registration, document) = target
        val delivered = runCatching {
            document.replyProxy.postMessage(
                JSONObject()
                    .put("type", "menu-invoke")
                    .put("commandId", command.commandId)
                    .toString(),
            )
        }.isSuccess
        if (!delivered) {
            registration.documents.remove(document.replyProxy)
            publishCommands(registration.tabId)
        }
    }

    private fun registration(
        tabId: String,
        webView: WebView,
        script: UserScript,
        storageScope: String,
        isPrivate: Boolean,
    ): InstalledRegistration? {
        val allowedOrigins = UserScriptRules.allowedOriginRules(script)
        if (allowedOrigins.isEmpty()) return null
        val sources = UserScriptInjection.sources(
            script = script,
            encodedValues = valueStore.snapshot(script.id, scope = storageScope, isPrivate = isPrivate),
        ) ?: return null
        val executionWorld = runCatching {
            WebViewCompat.getExecutionWorld(
                webView,
                UserScriptInjection.executionWorldName(script.id),
            )
        }.getOrNull() ?: return null
        return InstalledRegistration(
            tabId = tabId,
            script = script,
            storageScope = storageScope,
            isPrivate = isPrivate,
            allowedOrigins = allowedOrigins,
            sources = sources,
            executionWorld = executionWorld,
            needsBridge = script.grants.any(BRIDGE_GRANTS::contains),
        )
    }

    private fun handleMessage(
        expectedView: WebView,
        registration: InstalledRegistration,
        sourceView: WebView,
        sourceOrigin: Uri,
        isMainFrame: Boolean,
        rawMessage: String?,
        replyProxy: JavaScriptReplyProxy,
    ) {
        if (
            sourceView !== expectedView ||
            rawMessage == null ||
            installed[sourceView]?.any { candidate -> candidate === registration } != true ||
            (registration.script.effectiveFrameScope == ToppingFrameScope.Top && !isMainFrame)
        ) return
        if (sourceOrigin.scheme?.lowercase(Locale.ROOT) !in WEB_SCHEMES) return
        val request = UserScriptBridgeContract.parse(rawMessage) ?: return
        if (
            request !is UserScriptBridgeRequest.DisposeDocument &&
            !registration.rateWindow.accept(System.currentTimeMillis())
        ) {
            request.requestId()?.let { requestId ->
                reply(replyProxy, requestId, succeeded = false)
            }
            return
        }
        val registrationGeneration = registration.generation
        val proxyGeneration = registration.proxyGenerations[replyProxy] ?: 0L
        val expectedPageUrl = expectedView.url
        if (
            (isMainFrame || registration.script.effectiveFrameScope == ToppingFrameScope.SameOrigin) &&
            !expectedPageUrl.isNullOrBlank() &&
            !sameOrigin(expectedPageUrl, sourceOrigin)
        ) {
            request.requestId()?.let { requestId ->
                reply(replyProxy, requestId, succeeded = false)
            }
            return
        }
        runCatching {
            replyProxy.executeJavaScript(
                UserScriptInjection.frameValidationSource(registration.script.id),
                object : WebViewOutcomeReceiver<String, JavaScriptExecutionException> {
                    override fun onResult(result: String) {
                        val frame = parseFrameValidation(result)
                        val currentPageUrl = expectedView.url
                        val valid = frame != null &&
                            installed[sourceView]?.any { candidate ->
                                candidate === registration
                            } == true &&
                            UserScriptRuntimeRules.isGenerationValidForFrame(
                                capturedGeneration = registrationGeneration,
                                currentGeneration = registration.generation,
                                frameUrl = frame.url,
                                lastPageStartedUrl = registration.lastPageStartedUrl,
                            ) &&
                            (registration.proxyGenerations[replyProxy] ?: 0L) == proxyGeneration &&
                            frame.allowed &&
                            sameOrigin(frame.url, sourceOrigin) &&
                            !((isMainFrame || registration.script.effectiveFrameScope == ToppingFrameScope.SameOrigin) &&
                                !currentPageUrl.isNullOrBlank() &&
                                !sameOrigin(currentPageUrl, sourceOrigin)) &&
                            UserScriptRules.matches(registration.script, frame.url)
                        if (!valid) {
                            request.requestId()?.let { requestId ->
                                reply(replyProxy, requestId, succeeded = false)
                            }
                            return
                        }
                        val validFrame = requireNotNull(frame)
                        val document = bindDocument(registration, replyProxy, validFrame.url)
                        val succeeded = applyMessage(registration, document, request)
                        val retainsForValueBroadcasts =
                            registration.script.grants.any(MUTATING_VALUE_GRANTS::contains)
                        if (
                            request !is UserScriptBridgeRequest.DisposeDocument &&
                            document.menuCommands.isEmpty() &&
                            !retainsForValueBroadcasts
                        ) {
                            registration.documents.remove(replyProxy)
                        }
                        request.requestId()?.let { requestId ->
                            val encodedSnapshot = if (succeeded) {
                                valueStore.encodedSnapshot(
                                    scriptId = registration.script.id,
                                    scope = registration.storageScope,
                                    isPrivate = registration.isPrivate,
                                )
                            } else {
                                null
                            }
                            reply(
                                replyProxy = replyProxy,
                                requestId = requestId,
                                succeeded = succeeded,
                                encodedSnapshot = encodedSnapshot,
                            )
                            if (encodedSnapshot != null) {
                                refreshUserHandlers(
                                    scriptId = registration.script.id,
                                    storageScope = registration.storageScope,
                                    isPrivate = registration.isPrivate,
                                )
                                broadcastValuesUpdated(
                                    scriptId = registration.script.id,
                                    storageScope = registration.storageScope,
                                    isPrivate = registration.isPrivate,
                                    encodedSnapshot = encodedSnapshot,
                                    excludeProxy = replyProxy,
                                )
                            }
                        }
                    }

                    override fun onError(error: JavaScriptExecutionException) {
                        request.requestId()?.let { requestId ->
                            reply(replyProxy, requestId, succeeded = false)
                        }
                    }
                },
            )
        }.onFailure {
            request.requestId()?.let { requestId ->
                reply(replyProxy, requestId, succeeded = false)
            }
        }
    }

    private fun applyMessage(
        registration: InstalledRegistration,
        document: InstalledDocument,
        request: UserScriptBridgeRequest,
    ): Boolean = when (request) {
        is UserScriptBridgeRequest.SetValue -> {
            UserScriptGrant.SetValue in registration.script.grants &&
                valueStore.set(
                    scriptId = registration.script.id,
                    key = request.key,
                    encodedValue = request.encodedValue,
                    scope = registration.storageScope,
                    isPrivate = registration.isPrivate,
                )
        }
        is UserScriptBridgeRequest.DeleteValue -> {
            UserScriptGrant.DeleteValue in registration.script.grants &&
                valueStore.delete(
                    scriptId = registration.script.id,
                    key = request.key,
                    scope = registration.storageScope,
                    isPrivate = registration.isPrivate,
                )
        }
        is UserScriptBridgeRequest.RegisterMenu -> {
            val scriptLimitReached =
                request.commandId !in document.menuCommands &&
                registration.documents.values.sumOf { candidate ->
                    candidate.menuCommands.size
                } >= MAX_MENU_COMMANDS_PER_SCRIPT
            val tabCommandCount = installed.values.flatten()
                .filter { candidate -> candidate.tabId == registration.tabId }
                .sumOf { candidate ->
                    candidate.documents.values.sumOf { document ->
                        document.menuCommands.size
                    }
                }
            val tabLimitReached = request.commandId !in document.menuCommands &&
                tabCommandCount >= MAX_MENU_COMMANDS_PER_TAB
            if (
                UserScriptGrant.RegisterMenuCommand !in registration.script.grants ||
                scriptLimitReached ||
                tabLimitReached
            ) {
                false
            } else {
                document.menuCommands[request.commandId] = request.caption
                publishCommands(registration.tabId)
                true
            }
        }
        UserScriptBridgeRequest.DisposeDocument -> {
            registration.documents.remove(document.replyProxy)
            registration.proxyGenerations[document.replyProxy] =
                (registration.proxyGenerations[document.replyProxy] ?: 0L) + 1L
            publishCommands(registration.tabId)
            true
        }
        is UserScriptBridgeRequest.UnregisterMenu -> {
            UserScriptGrant.UnregisterMenuCommand in registration.script.grants &&
                (document.menuCommands.remove(request.commandId) != null).also {
                    publishCommands(registration.tabId)
                }
        }
        is UserScriptBridgeRequest.OpenTab -> {
            if (
                UserScriptGrant.OpenInTab !in registration.script.grants ||
                !registration.openTabRateWindow.accept(System.currentTimeMillis())
            ) {
                false
            } else {
                onOpenTab(
                    UserScriptOpenTabRequest(
                        tabId = registration.tabId,
                        scriptId = registration.script.id,
                        url = request.url,
                        active = request.active,
                    ),
                )
                true
            }
        }
    }

    private fun bindDocument(
        registration: InstalledRegistration,
        replyProxy: JavaScriptReplyProxy,
        sourceUrl: String,
    ): InstalledDocument {
        val existing = registration.documents[replyProxy]
        if (existing == null) {
            return InstalledDocument(
                documentId = UUID.randomUUID().toString(),
                replyProxy = replyProxy,
                url = sourceUrl,
            ).also { document -> registration.documents[replyProxy] = document }
        }
        if (existing.url != sourceUrl) {
            existing.url = sourceUrl
            existing.menuCommands.clear()
            publishCommands(registration.tabId)
        }
        return existing
    }

    private fun publishCommands(tabId: String) {
        val commands = installed.values.flatten()
            .filter { registration -> registration.tabId == tabId }
            .flatMap { registration ->
                registration.documents.values.flatMap { document ->
                    document.menuCommands.map { (commandId, caption) ->
                        UserScriptMenuCommand(
                            tabId = tabId,
                            scriptId = registration.script.id,
                            scriptName = registration.script.name,
                            commandId = commandId,
                            caption = caption,
                            documentId = document.documentId,
                        )
                    }
                }
            }
        onMenuCommandsChanged(tabId, commands)
    }

    private fun broadcastValuesUpdated(
        scriptId: String,
        storageScope: String?,
        isPrivate: Boolean?,
        encodedSnapshot: String,
        excludeProxy: JavaScriptReplyProxy? = null,
    ) {
        val payload = JSONObject()
            .put("type", "values-updated")
            .put("snapshot", encodedSnapshot)
            .toString()
        installed.values.flatten().forEach { registration ->
            if (registration.script.id != scriptId) return@forEach
            if (storageScope != null && registration.storageScope != storageScope) return@forEach
            if (isPrivate != null && registration.isPrivate != isPrivate) return@forEach
            registration.documents.values.toList().forEach { document ->
                if (document.replyProxy === excludeProxy) return@forEach
                val delivered = runCatching { document.replyProxy.postMessage(payload) }.isSuccess
                if (!delivered) {
                    registration.documents.remove(document.replyProxy)
                }
            }
        }
    }

    private fun reply(
        replyProxy: JavaScriptReplyProxy,
        requestId: Long,
        succeeded: Boolean,
        encodedSnapshot: String? = null,
    ) {
        runCatching {
            replyProxy.postMessage(
                JSONObject()
                    .put("id", requestId)
                    .put("ok", succeeded)
                    .apply {
                        if (encodedSnapshot != null) put("snapshot", encodedSnapshot)
                    }
                    .toString(),
            )
        }
    }

    private fun UserScriptBridgeRequest.requestId(): Long? = when (this) {
        is UserScriptBridgeRequest.SetValue -> requestId
        is UserScriptBridgeRequest.DeleteValue -> requestId
        is UserScriptBridgeRequest.RegisterMenu,
        is UserScriptBridgeRequest.UnregisterMenu,
        is UserScriptBridgeRequest.OpenTab,
        UserScriptBridgeRequest.DisposeDocument,
        -> null
    }

    private fun registerUserHandler(
        webView: WebView,
        registration: InstalledRegistration,
        userSource: String,
    ): ScriptHandler? {
        val injectionEvent = when (registration.script.runAt) {
            UserScriptRunAt.DocumentStart -> WebViewCompat.INJECTION_EVENT_DOCUMENT_START
            UserScriptRunAt.DocumentEnd -> WebViewCompat.INJECTION_EVENT_DOCUMENT_END
        }
        return runCatching {
            WebViewCompat.addJavaScriptOnEvent(
                webView,
                userSource,
                injectionEvent,
                registration.allowedOrigins,
                registration.executionWorld,
            )
        }.getOrNull()
    }

    private fun refreshUserHandlers(
        scriptId: String,
        storageScope: String?,
        isPrivate: Boolean?,
    ) {
        installed.forEach { (webView, registrations) ->
            registrations.forEach { registration ->
                if (registration.script.id != scriptId) return@forEach
                if (storageScope != null && registration.storageScope != storageScope) return@forEach
                if (isPrivate != null && registration.isPrivate != isPrivate) return@forEach
                val updatedSources = UserScriptInjection.sources(
                    script = registration.script,
                    encodedValues = valueStore.snapshot(
                        scriptId = registration.script.id,
                        scope = registration.storageScope,
                        isPrivate = registration.isPrivate,
                    ),
                ) ?: return@forEach
                registration.userHandler?.let { existing -> runCatching(existing::remove) }
                registration.userHandler = null
                val replacement = registerUserHandler(webView, registration, updatedSources.userSource)
                if (replacement != null) {
                    registration.sources = updatedSources
                    registration.userHandler = replacement
                }
            }
        }
    }

    private fun remove(webView: WebView, registration: InstalledRegistration) {
        registration.documents.clear()
        registration.proxyGenerations.clear()
        registration.generation++
        registration.lastPageStartedUrl = null
        registration.guardHandler?.let { handler -> runCatching(handler::remove) }
        registration.guardHandler = null
        registration.userHandler?.let { handler -> runCatching(handler::remove) }
        registration.userHandler = null
        if (registration.bridgeInstalled) {
            runCatching {
                WebViewCompat.removeWebMessageListener(
                    webView,
                    registration.executionWorld,
                    UserScriptBridgeContract.BRIDGE_NAME,
                )
            }
            registration.bridgeInstalled = false
        }
    }

    private fun sameOrigin(url: String, origin: Uri): Boolean {
        val current = BrowserUriPolicy.parseHttpParts(url) ?: return false
        val originScheme = origin.scheme?.lowercase(Locale.ROOT) ?: return false
        val originHost = origin.host?.let { host -> BrowserUriPolicy.parseHttpParts("$originScheme://$host")?.asciiHost }
            ?: return false
        val originPort = origin.port.takeIf { value -> value >= 0 } ?: defaultPort(originScheme)
        return current.scheme == originScheme &&
            current.asciiHost == originHost &&
            current.effectivePort == originPort
    }

    private fun parseFrameValidation(result: String): FrameValidation? {
        val decoded = runCatching {
            JSONTokener(result).nextValue() as? String
        }.getOrNull() ?: result
        val value = runCatching { JSONObject(decoded) }.getOrNull() ?: return null
        if (value.length() != 2) return null
        val url = value.opt("url") as? String ?: return null
        val allowed = value.opt("allowed") as? Boolean ?: return null
        return FrameValidation(url = url, allowed = allowed)
    }

    private fun defaultPort(scheme: String?): Int = when (scheme) {
        "http" -> 80
        "https" -> 443
        else -> -1
    }

    private class InstalledRegistration(
        val tabId: String,
        val script: UserScript,
        val storageScope: String,
        val isPrivate: Boolean,
        val allowedOrigins: Set<String>,
        var sources: UserScriptInjectionSources,
        val executionWorld: JavaScriptExecutionWorld,
        val needsBridge: Boolean,
        var guardHandler: ScriptHandler? = null,
        var userHandler: ScriptHandler? = null,
        val rateWindow: MessageRateWindow = MessageRateWindow(),
        val openTabRateWindow: MessageRateWindow = MessageRateWindow(
            maxMessages = MAX_OPEN_TABS_PER_WINDOW,
            windowMillis = OPEN_TAB_RATE_WINDOW_MILLIS,
        ),
        val documents: MutableMap<JavaScriptReplyProxy, InstalledDocument> = IdentityHashMap(),
        val proxyGenerations: MutableMap<JavaScriptReplyProxy, Long> = WeakHashMap(),
        var generation: Long = 0L,
        var lastPageStartedUrl: String? = null,
        var bridgeInstalled: Boolean = false,
    )

    private class InstalledDocument(
        val documentId: String,
        val replyProxy: JavaScriptReplyProxy,
        var url: String,
        val menuCommands: LinkedHashMap<String, String> = linkedMapOf(),
    )

    private data class FrameValidation(
        val url: String,
        val allowed: Boolean,
    )

    private class MessageRateWindow(
        private val maxMessages: Int = MAX_MESSAGES_PER_WINDOW,
        private val windowMillis: Long = RATE_WINDOW_MILLIS,
    ) {
        private var startedAtMillis = 0L
        private var count = 0

        fun accept(nowMillis: Long): Boolean {
            if (nowMillis - startedAtMillis >= windowMillis) {
                startedAtMillis = nowMillis
                count = 0
            }
            if (count >= maxMessages) return false
            count++
            return true
        }
    }

    private companion object {
        const val RATE_WINDOW_MILLIS = 1_000L
        const val MAX_MESSAGES_PER_WINDOW = 128
        const val MAX_MENU_COMMANDS_PER_SCRIPT = 32
        const val MAX_MENU_COMMANDS_PER_TAB = 128
        const val MAX_OPEN_TABS_PER_WINDOW = 4
        const val OPEN_TAB_RATE_WINDOW_MILLIS = 10_000L
        const val MAX_RUNTIME_WRAPPER_BYTES =
            UserScriptRules.MAX_REGISTERED_WRAPPER_BYTES +
                UserScriptParser.MAX_SCRIPTS * UserScriptValueStore.MAX_SCRIPT_BYTES * 2L
        val WEB_SCHEMES = setOf("http", "https")
        val MUTATING_VALUE_GRANTS = setOf(
            UserScriptGrant.DeleteValue,
            UserScriptGrant.SetValue,
        )
        val BRIDGE_GRANTS = MUTATING_VALUE_GRANTS + setOf(
            UserScriptGrant.OpenInTab,
            UserScriptGrant.RegisterMenuCommand,
            UserScriptGrant.UnregisterMenuCommand,
        )
    }
}

internal object UserScriptRuntimeRules {
    /**
     * Validates a bridge message's captured generation against the registration's current
     * generation. Allows an in-flight `DOCUMENT_START` message to commit across a single
     * intervening `WebViewClient.onPageStarted` IPC when the validated [frameUrl] matches
     * [lastPageStartedUrl] (ignoring `#fragment`), while rejecting messages from older pages
     * or after further navigations.
     */
    fun isGenerationValidForFrame(
        capturedGeneration: Long,
        currentGeneration: Long,
        frameUrl: String,
        lastPageStartedUrl: String?,
    ): Boolean {
        if (currentGeneration == capturedGeneration) return true
        if (currentGeneration != capturedGeneration + 1L) return false
        val normalizedStart = lastPageStartedUrl?.let(BrowserUriPolicy::normalizeHttpUrl)?.substringBefore('#')
            ?: return false
        val normalizedFrame = BrowserUriPolicy.normalizeHttpUrl(frameUrl)?.substringBefore('#')
            ?: return false
        return normalizedFrame == normalizedStart
    }
}
