/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.sk2andy.materialbrowser.browser.coordinators

import android.content.Context
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.sk2andy.materialbrowser.BuildConfig
import dev.sk2andy.materialbrowser.browser.BLANK_URL
import dev.sk2andy.materialbrowser.browser.BrowserTab
import dev.sk2andy.materialbrowser.browser.FirefoxExtensionOptionsTabChrome
import dev.sk2andy.materialbrowser.browser.TabOrderController
import dev.sk2andy.materialbrowser.browser.UserScriptSaveOutcome
import dev.sk2andy.materialbrowser.browser.engine.AndroidBrowserEngineFactory
import dev.sk2andy.materialbrowser.browser.engine.AndroidBrowserEngineSessionPort
import dev.sk2andy.materialbrowser.browser.engine.BrowserEnginePreparedSession
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionActionKey
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionActionState
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionChromeHost
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionCreateTabRequest
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionOptionsTarget
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionPopupIdentity
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionSessionIdentity
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionUpdateTabRequest
import dev.sk2andy.materialbrowser.browser.engine.GeckoToppingHostState
import dev.sk2andy.materialbrowser.browser.engine.GeckoToppingInteractionDelegate
import dev.sk2andy.materialbrowser.browser.integration.BrowserUriPolicy
import dev.sk2andy.materialbrowser.browser.userscript.ToppingCatalogInstaller
import dev.sk2andy.materialbrowser.browser.userscript.UserScript
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptDependencyResolution
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptGrant
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptMenuCommand
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptOpenTabRequest
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptParseResult
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptParser
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptRules
import dev.sk2andy.materialbrowser.data.ToppingCatalogRefreshResult
import dev.sk2andy.materialbrowser.data.ToppingCatalogRepository
import dev.sk2andy.materialbrowser.data.UserScriptRepository
import dev.sk2andy.materialbrowser.data.UserScriptValueStore
import dev.sk2andy.materialbrowser.shared.topping.ToppingFrameScope
import java.util.UUID

/**
 * Coordinates WebExtension actions/popups/options tabs, UserScripts (Toppings),
 * and the Topping catalog installer behind an engine-neutral [Host] boundary.
 */
internal class ExtensionHostCoordinator(
    private val appContext: Context,
    private val userScriptRepository: UserScriptRepository,
    private val toppingCatalogRepository: ToppingCatalogRepository,
    private val host: Host,
) {
    interface Host {
        val isDestroyed: Boolean
        val usesGeckoEngine: Boolean
        val selectedTabId: String
        val selectedTab: BrowserTab
        val activeProfileId: String
        val automaticTabSortingEnabled: Boolean
        val tabs: List<BrowserTab>
        val userScripts: MutableList<UserScript>
        val tabOrder: TabOrderController
        val isEngineFactoryInitialized: Boolean
        val engineFactory: AndroidBrowserEngineFactory

        fun popupHostContext(): Context
        fun hasEngineSession(tabId: String): Boolean
        fun ensureEngineSession(tabId: String): AndroidBrowserEngineSessionPort
        fun tab(tabId: String): BrowserTab?
        fun createTab(isIncognito: Boolean, openerTabId: String?): String
        fun createUrlTab(url: String, isIncognito: Boolean, openerTabId: String?): String
        fun createBackgroundTab(
            initialUrl: String,
            openerTabId: String?,
            isIncognito: Boolean,
            transientPopup: Boolean = false,
        ): String?
        fun removeTransientPopupMark(tabId: String)
        fun selectTab(tabId: String)
        fun closeTab(tabId: String)
        fun setExtensionTabMuted(tabId: String, muted: Boolean): Boolean
        fun updateEngineUserScripts(scripts: List<UserScript>)
        fun onUserScriptSupportChanged(supported: Boolean)
        fun postToMainThread(task: () -> Unit)
    }

    val firefoxExtensionActions = mutableStateListOf<GeckoExtensionActionState>()
    var firefoxExtensionPopupView by mutableStateOf<View?>(null)
        private set
    var firefoxExtensionPopupIdentity: GeckoExtensionPopupIdentity? = null
    val firefoxExtensionOptionsTabs = mutableStateMapOf<String, FirefoxExtensionOptionsTabChrome>()
    val userScriptCommandsByTab = mutableStateMapOf<String, List<UserScriptMenuCommand>>()
    private var userScriptMutationPending = false

    val toppingCatalog = ToppingCatalogInstaller(
        fetchCatalog = toppingCatalogRepository::refresh,
        downloadTopping = toppingCatalogRepository::download,
        host = object : ToppingCatalogInstaller.Host {
            override val isDestroyed: Boolean get() = host.isDestroyed
            override val userScripts: List<UserScript> get() = host.userScripts
            override fun setUserScriptEnabled(id: String, enabled: Boolean, onComplete: (Boolean) -> Unit) =
                this@ExtensionHostCoordinator.setUserScriptEnabled(id, enabled, onComplete)
            override fun resolveDependencies(
                script: UserScript,
                onComplete: (UserScriptDependencyResolution) -> Unit,
            ) = userScriptRepository.resolveDependencies(script) { resolution ->
                host.postToMainThread { onComplete(resolution) }
            }
            override fun commitUserScripts(scripts: List<UserScript>, onComplete: (Boolean) -> Unit) =
                this@ExtensionHostCoordinator.commitUserScripts(scripts, onComplete = onComplete)
        },
    )

    val toppingCatalogResult: ToppingCatalogRefreshResult?
        get() = toppingCatalog.result

    val isToppingCatalogLoading: Boolean
        get() = toppingCatalog.isLoading

    val busyToppingIds: List<String>
        get() = toppingCatalog.busyIds

    val selectedFirefoxExtensionOptionsTitle: String?
        get() = firefoxExtensionOptionsTabs[host.selectedTabId]
            ?.takeIf { chrome -> chrome.owns(host.selectedTab.url) }
            ?.title

    val selectedUserScriptMenuCommands: List<UserScriptMenuCommand>
        get() = userScriptCommandsByTab[host.selectedTabId].orEmpty()

    fun isActiveFirefoxExtensionOptionsPage(tabId: String): Boolean {
        val chrome = firefoxExtensionOptionsTabs[tabId] ?: return false
        return chrome.owns(host.tab(tabId)?.url.orEmpty())
    }

    fun isOptionsTab(tabId: String): Boolean {
        val chrome = firefoxExtensionOptionsTabs[tabId] ?: return false
        val tabUrl = host.tab(tabId)?.url.orEmpty()
        return tabUrl.isEmpty() || tabUrl == BLANK_URL || chrome.owns(tabUrl)
    }

    fun removeTab(tabId: String) {
        firefoxExtensionOptionsTabs.remove(tabId)
        userScriptCommandsByTab.remove(tabId)
    }

    fun loadInitialUserScripts() {
        userScriptRepository.loadAsync { loaded ->
            host.postToMainThread {
                if (
                    host.isDestroyed ||
                    userScriptMutationPending ||
                    host.userScripts.isNotEmpty() ||
                    loaded.isEmpty()
                ) {
                    return@postToMainThread
                }
                host.userScripts += loaded
                host.updateEngineUserScripts(loaded)
            }
        }
    }

    fun attachExtensionHost(factory: AndroidBrowserEngineFactory) {
        if (!BuildConfig.SYSTEM_WEBVIEW_ONLY && host.usesGeckoEngine) {
            factory.setExtensionChromeHost(
                object : GeckoExtensionChromeHost {
                    override fun currentSessionIdentity(): GeckoExtensionSessionIdentity? =
                        factory.extensionSessionIdentity(host.selectedTabId)
                            ?.takeIf { host.hasEngineSession(it.tabId) }

                    override fun isCurrentSession(identity: GeckoExtensionSessionIdentity): Boolean =
                        host.hasEngineSession(identity.tabId) &&
                            factory.extensionSessionIdentity(identity.tabId) == identity

                    override fun createTab(
                        request: GeckoExtensionCreateTabRequest,
                        session: BrowserEnginePreparedSession,
                    ): String? {
                        val existingTabIds = host.tabs.mapTo(hashSetOf(), BrowserTab::id)
                        val source = request.source
                        val tabId = if (request.active) {
                            host.createTab(
                                isIncognito = source?.isPrivate == true,
                                openerTabId = source?.tabId,
                            )
                        } else {
                            host.createBackgroundTab(
                                initialUrl = BLANK_URL,
                                openerTabId = source?.tabId,
                                isIncognito = source?.isPrivate == true,
                            ) ?: return null
                        }
                        if (tabId in existingTabIds) return null
                        if (request.pinned) host.tabOrder.setPinned(tabId, true)
                        if (!host.automaticTabSortingEnabled &&
                            request.index?.let { index -> !host.tabOrder.positionCreatedTab(tabId, index) } == true
                        ) {
                            if (request.pinned) host.tabOrder.setPinned(tabId, false)
                            host.closeTab(tabId)
                            return null
                        }
                        if (!factory.prepareSession(tabId, session)) {
                            if (request.pinned) host.tabOrder.setPinned(tabId, false)
                            host.closeTab(tabId)
                            return null
                        }
                        host.ensureEngineSession(tabId)
                        return tabId
                    }

                    override fun updateTab(request: GeckoExtensionUpdateTabRequest): Boolean {
                        if (!isCurrentSession(request.target)) return false
                        request.pinned?.let { pinned -> host.tabOrder.setPinned(request.target.tabId, pinned) }
                        request.muted?.let { muted ->
                            if (!host.setExtensionTabMuted(request.target.tabId, muted)) return false
                        }
                        if (request.active == true) host.selectTab(request.target.tabId)
                        return true
                    }

                    override fun closeTab(target: GeckoExtensionSessionIdentity): Boolean {
                        if (!isCurrentSession(target)) return false
                        val before = host.tabs.size
                        host.closeTab(target.tabId)
                        return host.tabs.size < before
                    }

                    override fun openPopup(
                        popup: GeckoExtensionPopupIdentity,
                        session: BrowserEnginePreparedSession,
                        toggle: Boolean,
                    ): Boolean {
                        if (!isCurrentSession(popup.owner)) return false
                        releaseFirefoxExtensionPopupView()
                        val view = factory.createExtensionPopupView(host.popupHostContext(), session) ?: return false
                        firefoxExtensionPopupIdentity = popup
                        firefoxExtensionPopupView = view
                        return true
                    }

                    override fun closePopup(popup: GeckoExtensionPopupIdentity) {
                        if (firefoxExtensionPopupIdentity == popup) releaseFirefoxExtensionPopupView()
                    }

                    override fun openOptionsPage(
                        extensionId: String,
                        title: String,
                        owner: GeckoExtensionSessionIdentity,
                        url: String,
                        openInTab: Boolean,
                    ): String? = openFirefoxExtensionOptionsPage(owner, title, url)

                    override fun onActionsChanged(actions: List<GeckoExtensionActionState>) {
                        firefoxExtensionActions.clear()
                        firefoxExtensionActions.addAll(actions)
                    }
                },
            )
        }
        factory.setToppingInteractionDelegate(
            object : GeckoToppingInteractionDelegate {
                override fun onMenuCommandsChanged(tabId: String, commands: List<UserScriptMenuCommand>) {
                    if (commands.isEmpty()) userScriptCommandsByTab.remove(tabId)
                    else userScriptCommandsByTab[tabId] = commands
                }

                override fun onOpenTab(request: UserScriptOpenTabRequest) = openUserScriptTab(request)
            },
        )
        factory.setToppingHostStateListener { state ->
            host.onUserScriptSupportChanged(state == GeckoToppingHostState.Ready)
        }
    }

    fun detachExtensionHost() {
        if (host.isEngineFactoryInitialized) {
            if (!BuildConfig.SYSTEM_WEBVIEW_ONLY && host.usesGeckoEngine) {
                host.engineFactory.setExtensionChromeHost(null)
                releaseFirefoxExtensionPopupView()
            }
            host.engineFactory.setToppingHostStateListener {}
            host.engineFactory.setToppingInteractionDelegate(GeckoToppingInteractionDelegate.None)
        }
    }

    fun destroy() {
        detachExtensionHost()
        firefoxExtensionOptionsTabs.clear()
        userScriptCommandsByTab.clear()
    }

    fun clickFirefoxExtensionAction(key: GeckoExtensionActionKey): Boolean =
        !BuildConfig.SYSTEM_WEBVIEW_ONLY &&
            host.usesGeckoEngine &&
            host.engineFactory.clickExtensionAction(key)

    fun openSelectedFirefoxExtensionOptionsPage(target: GeckoExtensionOptionsTarget): Boolean {
        if (!host.usesGeckoEngine) return false
        val ownerTab = host.selectedTab.takeUnless(BrowserTab::isIncognito) ?: return false
        return createFirefoxExtensionOptionsTab(
            openerTabId = ownerTab.id,
            isPrivate = false,
            title = target.title,
            url = target.url,
        ) != null
    }

    fun dismissFirefoxExtensionPopup() {
        if (!BuildConfig.SYSTEM_WEBVIEW_ONLY && host.usesGeckoEngine) {
            host.engineFactory.dismissExtensionPopup()
        }
        releaseFirefoxExtensionPopupView()
    }

    fun releaseFirefoxExtensionPopupView() {
        firefoxExtensionPopupView?.let(host.engineFactory::releaseExtensionPopupView)
        firefoxExtensionPopupView = null
        firefoxExtensionPopupIdentity = null
    }

    fun invokeUserScriptMenuCommand(command: UserScriptMenuCommand) {
        if (command.tabId != host.selectedTabId) return
        host.engineFactory.invokeToppingMenuCommand(command)
    }

    fun refreshToppingCatalog() = toppingCatalog.refresh()

    fun setToppingEnabled(
        toppingId: String,
        enabled: Boolean,
        onComplete: (Boolean) -> Unit = {},
    ) = toppingCatalog.setEnabled(toppingId, enabled, onComplete)

    fun updateTopping(
        toppingId: String,
        onComplete: (Boolean) -> Unit = {},
    ) = toppingCatalog.update(toppingId, onComplete)

    fun saveUserScript(
        id: String?,
        source: String,
        onComplete: (UserScriptSaveOutcome) -> Unit,
    ) {
        val existing = id?.let { candidate -> host.userScripts.firstOrNull { it.id == candidate } }
        if (id != null && existing == null) {
            onComplete(UserScriptSaveOutcome.Missing)
            return
        }
        if (existing == null && host.userScripts.size >= UserScriptParser.MAX_SCRIPTS) {
            onComplete(UserScriptSaveOutcome.LimitReached)
            return
        }
        val result = UserScriptParser.parse(
            id = existing?.id ?: UUID.randomUUID().toString(),
            source = source,
            enabled = existing?.enabled ?: true,
            updatedAtMillis = System.currentTimeMillis(),
        )
        val script = when (result) {
            is UserScriptParseResult.Accepted -> result.script.copy(
                allowedFrameScope = existing?.allowedFrameScope
                    ?.restrictedTo(result.script.declaredFrameScope)
                    ?: result.script.declaredFrameScope,
            )
            is UserScriptParseResult.Rejected -> {
                onComplete(UserScriptSaveOutcome.Rejected(result.reason))
                return
            }
        }
        userScriptRepository.resolveDependencies(script) { resolution ->
            host.postToMainThread {
                if (host.isDestroyed) return@postToMainThread
                val resolved = when (resolution) {
                    is UserScriptDependencyResolution.Resolved -> resolution.script
                    is UserScriptDependencyResolution.Failed -> {
                        onComplete(UserScriptSaveOutcome.DependencyFailed(resolution.reason))
                        return@postToMainThread
                    }
                }
                if (id != null && host.userScripts.none { it.id == id }) {
                    onComplete(UserScriptSaveOutcome.Missing)
                    return@postToMainThread
                }
                val proposed = host.userScripts.toMutableList()
                val index = proposed.indexOfFirst { it.id == resolved.id }
                if (index >= 0) proposed[index] = resolved else proposed += resolved
                if (!UserScriptRules.isWithinCollectionBounds(proposed)) {
                    onComplete(UserScriptSaveOutcome.LimitReached)
                    return@postToMainThread
                }
                commitUserScripts(proposed) { persisted ->
                    onComplete(
                        if (persisted) {
                            UserScriptSaveOutcome.Saved
                        } else {
                            UserScriptSaveOutcome.PersistenceFailed
                        },
                    )
                }
            }
        }
    }

    fun setUserScriptEnabled(
        id: String,
        enabled: Boolean,
        onComplete: (Boolean) -> Unit = {},
    ) {
        val index = host.userScripts.indexOfFirst { it.id == id }
        if (index < 0 || host.userScripts[index].enabled == enabled) {
            onComplete(index >= 0)
            return
        }
        val proposed = host.userScripts.toMutableList()
        proposed[index] = proposed[index].copy(
            enabled = enabled,
            updatedAtMillis = System.currentTimeMillis(),
        )
        if (!UserScriptRules.isWithinCollectionBounds(proposed)) {
            onComplete(false)
            return
        }
        commitUserScripts(proposed = proposed, onComplete = onComplete)
    }

    fun setUserScriptFrameScope(
        id: String,
        allowedFrameScope: ToppingFrameScope,
        onComplete: (Boolean) -> Unit = {},
    ) {
        val index = host.userScripts.indexOfFirst { it.id == id }
        val script = host.userScripts.getOrNull(index)
        if (script == null || !allowedFrameScope.isWithin(script.declaredFrameScope)) {
            onComplete(false)
            return
        }
        if (script.allowedFrameScope == allowedFrameScope) {
            onComplete(true)
            return
        }
        val proposed = host.userScripts.toMutableList()
        proposed[index] = script.copy(
            allowedFrameScope = allowedFrameScope,
            updatedAtMillis = System.currentTimeMillis(),
        )
        commitUserScripts(proposed = proposed, onComplete = onComplete)
    }

    fun deleteUserScript(id: String, onComplete: (Boolean) -> Unit = {}) {
        if (host.userScripts.none { it.id == id }) {
            onComplete(false)
            return
        }
        commitUserScripts(
            proposed = host.userScripts.filterNot { it.id == id },
            onComplete = onComplete,
            onPersisted = {
                if (host.isEngineFactoryInitialized) {
                    host.engineFactory.clearToppingValues(id)
                } else {
                    UserScriptValueStore(appContext).clear(id)
                }
            },
        )
    }

    private fun commitUserScripts(
        proposed: List<UserScript>,
        onPersisted: () -> Unit = {},
        onComplete: (Boolean) -> Unit,
    ) {
        if (userScriptMutationPending) {
            onComplete(false)
            return
        }
        userScriptMutationPending = true
        val snapshot = proposed.toList()
        userScriptRepository.save(snapshot) { persisted ->
            host.postToMainThread {
                if (host.isDestroyed) return@postToMainThread
                userScriptMutationPending = false
                if (persisted) {
                    onPersisted()
                    host.userScripts.clear()
                    host.userScripts += snapshot
                    host.updateEngineUserScripts(snapshot)
                }
                onComplete(persisted)
            }
        }
    }

    private fun openFirefoxExtensionOptionsPage(
        owner: GeckoExtensionSessionIdentity,
        title: String,
        url: String,
    ): String? {
        if (
            !host.hasEngineSession(owner.tabId) ||
            host.engineFactory.extensionSessionIdentity(owner.tabId) != owner
        ) {
            return null
        }
        return createFirefoxExtensionOptionsTab(
            openerTabId = owner.tabId,
            isPrivate = owner.isPrivate,
            title = title,
            url = url,
        )
    }

    private fun createFirefoxExtensionOptionsTab(
        openerTabId: String,
        isPrivate: Boolean,
        title: String,
        url: String,
    ): String? {
        val chrome = FirefoxExtensionOptionsTabChrome.create(title, url) ?: return null
        val tabId = host.createBackgroundTab(
            initialUrl = BLANK_URL,
            openerTabId = openerTabId,
            isIncognito = isPrivate,
            transientPopup = true,
        ) ?: return null
        host.removeTransientPopupMark(tabId)
        firefoxExtensionOptionsTabs[tabId] = chrome
        if (!host.ensureEngineSession(tabId).loadExtensionUrl(url)) {
            host.closeTab(tabId)
            return null
        }
        host.selectTab(tabId)
        return tabId
    }

    private fun openUserScriptTab(request: UserScriptOpenTabRequest) {
        val sourceTab = host.tab(request.tabId) ?: return
        if (
            sourceTab.isIncognito ||
            sourceTab.profileId != host.activeProfileId ||
            !host.hasEngineSession(sourceTab.id) ||
            host.userScripts.none { script ->
                script.id == request.scriptId &&
                    script.enabled &&
                    UserScriptGrant.OpenInTab in script.grants
            }
        ) return
        val safeUrl = BrowserUriPolicy.normalizeHttpUrl(request.url) ?: return
        if (request.active) {
            host.createUrlTab(
                url = safeUrl,
                isIncognito = false,
                openerTabId = sourceTab.id,
            )
        } else {
            host.createBackgroundTab(
                initialUrl = safeUrl,
                openerTabId = sourceTab.id,
                isIncognito = false,
            )
        }
    }
}
