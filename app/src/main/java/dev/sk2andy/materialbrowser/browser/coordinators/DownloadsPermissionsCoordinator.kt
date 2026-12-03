/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.sk2andy.materialbrowser.browser.coordinators

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.sk2andy.materialbrowser.browser.BrowserEngineAndroidPermissionRequest
import dev.sk2andy.materialbrowser.browser.BrowserEngineAuthPromptRequest
import dev.sk2andy.materialbrowser.browser.BrowserEngineContentPermissionRequest
import dev.sk2andy.materialbrowser.browser.BrowserEngineDownloadRules
import dev.sk2andy.materialbrowser.browser.BrowserEngineFileCapture
import dev.sk2andy.materialbrowser.browser.BrowserEngineFilePromptRequest
import dev.sk2andy.materialbrowser.browser.BrowserEngineMediaPermissionRequest
import dev.sk2andy.materialbrowser.browser.BrowserTab
import dev.sk2andy.materialbrowser.browser.BrowserWebPrompt
import dev.sk2andy.materialbrowser.browser.BrowserWebPromptKind
import dev.sk2andy.materialbrowser.browser.BrowserWebPromptRules
import dev.sk2andy.materialbrowser.browser.BrowserEngineWebPromptRequest
import dev.sk2andy.materialbrowser.browser.BrowserEngineWebPromptResponse
import dev.sk2andy.materialbrowser.browser.FileCaptureOutput
import dev.sk2andy.materialbrowser.browser.FileCaptureStore
import dev.sk2andy.materialbrowser.browser.FileChooserIdentity
import dev.sk2andy.materialbrowser.browser.FileChooserResultDelivery
import dev.sk2andy.materialbrowser.browser.FileChooserRules
import dev.sk2andy.materialbrowser.browser.FileChooserState
import dev.sk2andy.materialbrowser.browser.actions.BrowserDownloadManager
import dev.sk2andy.materialbrowser.browser.actions.DownloadActionResult
import dev.sk2andy.materialbrowser.browser.actions.ExternalDownloadManager
import dev.sk2andy.materialbrowser.browser.actions.ExternalDownloadManagerApp
import dev.sk2andy.materialbrowser.browser.actions.PendingDownloadChoice
import dev.sk2andy.materialbrowser.browser.credentials.HttpAuthPrompt
import dev.sk2andy.materialbrowser.browser.credentials.HttpAuthPromptRules
import dev.sk2andy.materialbrowser.browser.downloads.DownloadRouter
import dev.sk2andy.materialbrowser.browser.downloads.DownloadSafetyGate
import dev.sk2andy.materialbrowser.browser.engine.AndroidBrowserEngineSessionPort
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadFailure
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadTransferListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadTransferStart
import dev.sk2andy.materialbrowser.browser.engine.GeckoExternalDownloadResponse
import dev.sk2andy.materialbrowser.browser.engine.GeckoFileUploadStager
import dev.sk2andy.materialbrowser.browser.executeIfRunning
import dev.sk2andy.materialbrowser.browser.permissions.PermissionPrompt
import dev.sk2andy.materialbrowser.browser.permissions.PermissionPromptChoice
import dev.sk2andy.materialbrowser.browser.permissions.PermissionRadarRepository
import dev.sk2andy.materialbrowser.browser.permissions.PermissionRadarSnapshot
import dev.sk2andy.materialbrowser.browser.permissions.PermissionRequestRules
import dev.sk2andy.materialbrowser.browser.permissions.PermissionSiteKey
import dev.sk2andy.materialbrowser.browser.permissions.SitePermission
import dev.sk2andy.materialbrowser.browser.permissions.SitePermissionAccess
import dev.sk2andy.materialbrowser.browser.permissions.SitePermissionDecision
import dev.sk2andy.materialbrowser.data.BrowserDownloadRequest
import dev.sk2andy.materialbrowser.data.BrowserDownloadSettings
import dev.sk2andy.materialbrowser.data.PermissionRadarStore
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineCommands
import java.net.URI
import java.util.concurrent.Executor

/**
 * Coordinates built-in/external download routing, site permissions, runtime permission requests,
 * HTTP auth challenges, web prompts, and file chooser capture/staging lifecycle.
 */
internal class DownloadsPermissionsCoordinator(
    appContext: Context,
    private val fileChooserValidationExecutor: Executor,
    private val host: Host,
    private val downloadManager: BrowserDownloadManager = BrowserDownloadManager(appContext),
    private val externalDownloadManager: ExternalDownloadManager = ExternalDownloadManager(appContext),
    private val permissionStore: PermissionRadarStore = PermissionRadarStore(appContext),
    private val geckoFileUploadStager: GeckoFileUploadStager = GeckoFileUploadStager(appContext),
    private val fileCaptures: FileCaptureStore = FileCaptureStore(appContext),
) {
    interface Host {
        val tabs: List<BrowserTab>
        val selectedTabId: String
        val isActivityResumed: Boolean
        val isActivityStarted: Boolean
        val isDestroyed: Boolean
        val usesGeckoEngine: Boolean
        val downloadSettings: BrowserDownloadSettings
        val externalDownloadDiscoveryForTesting: ((BrowserDownloadRequest?) -> List<ExternalDownloadManagerApp>)?

        fun tab(tabId: String): BrowserTab?
        fun pageUrl(tabId: String): String?
        fun navigationGeneration(tabId: String): Int?
        fun engineSession(tabId: String): AndroidBrowserEngineSessionPort?
        fun referrerFor(tabId: String): String?
        fun isDangerousDownloadUrl(url: String): Boolean
        fun isEngineRendererCurrent(
            tabId: String,
            session: AndroidBrowserEngineSessionPort,
            navigationGeneration: Int?,
            requireSelected: Boolean,
        ): Boolean

        fun requestDownloadNotificationPermission()
        fun requestRuntimePermissions(permissions: Set<String>)
        fun launchFileChooser(intent: Intent)
        fun hasRuntimePermission(permission: String): Boolean
        fun isSafeFileChooserResult(uri: Uri, acceptTypes: Array<String>, allowedCaptureUri: Uri?): Boolean
        fun launchWebShare(shareUri: String?, title: String?, message: String?): Boolean
        fun clearExternalNavigationAuthorization(tabId: String)
        fun scheduleResidentSessionTrim()
        fun dismissPopupPromptsFor(tabId: String)
        fun onPopupPrompt(
            tabId: String,
            session: AndroidBrowserEngineSessionPort,
            generation: Int?,
            request: BrowserEngineWebPromptRequest,
        )
        fun showDownloadResult(result: DownloadActionResult)
        fun downloadStartFailedMessage(): String
        fun postToMainThread(task: () -> Unit)
    }

    val permissionRepository = PermissionRadarRepository(permissionStore)

    val permissionAccess = SitePermissionAccess(
        repository = permissionRepository,
        host = object : SitePermissionAccess.Host {
            override val tabs: List<BrowserTab> get() = host.tabs
            override val selectedTabId: String get() = host.selectedTabId
            override val isActivityResumed: Boolean get() = host.isActivityResumed
            override val isActivityStarted: Boolean get() = host.isActivityStarted
            override val isDestroyed: Boolean get() = host.isDestroyed
            override fun pageUrl(tabId: String): String? = host.pageUrl(tabId)
            override fun navigationGeneration(tabId: String): Int? = host.navigationGeneration(tabId)
            override fun hasEngineSession(tabId: String): Boolean = host.engineSession(tabId) != null
            override fun setNotificationPermission(
                tabId: String,
                origin: String,
                decision: SitePermissionDecision,
                onComplete: (() -> Unit)?,
            ): Boolean {
                val session = host.engineSession(tabId) ?: return false
                session.setNotificationPermission(origin, decision, onComplete)
                return true
            }
            override fun reload(tabId: String) {
                host.engineSession(tabId)?.execute(BrowserEngineCommands.reload())
            }
            override fun hasRuntimePermission(permission: String): Boolean =
                host.hasRuntimePermission(permission)
            override fun requestRuntimePermissions(permissions: Set<String>) =
                host.requestRuntimePermissions(permissions)
            override fun clearExternalNavigationAuthorization(tabId: String) =
                host.clearExternalNavigationAuthorization(tabId)
            override fun scheduleResidentSessionTrim() = host.scheduleResidentSessionTrim()
        },
    )

    val downloadRouter = DownloadRouter(
        host = object : DownloadRouter.Host {
            override val settings: BrowserDownloadSettings get() = host.downloadSettings
            override fun isIncognito(tabId: String): Boolean =
                host.tabs.any { it.id == tabId && it.isIncognito }
            override fun isDangerousDownloadUrl(url: String): Boolean =
                host.isDangerousDownloadUrl(url)
            override fun requestNotificationPermission() = host.requestDownloadNotificationPermission()
            override fun report(result: DownloadActionResult) = host.showDownloadResult(result)
        },
        enqueueBuiltIn = downloadManager::enqueue,
        launchExternal = externalDownloadManager::launch,
        discover = {
            host.externalDownloadDiscoveryForTesting?.invoke(it) ?: externalDownloadManager.discover(it)
        },
    )

    private var pendingGeckoAndroidPermissionRequest: PendingGeckoAndroidPermissionRequest? = null
    private var pendingFileChooser: PendingFileChooser? = null
    private var pendingHttpAuthChallenge: PendingHttpAuthChallenge? = null
    private var httpAuthPromptSequence = 0L
    private var pendingWebPrompt: PendingWebPrompt? = null
    private var webPromptSequence = 0L

    var httpAuthPrompt by mutableStateOf<HttpAuthPrompt?>(null)
        private set

    var webPrompt by mutableStateOf<BrowserWebPrompt?>(null)
        private set

    val permissionPrompt: PermissionPrompt?
        get() = permissionAccess.prompt

    val externalDownloadManagers: List<ExternalDownloadManagerApp>
        get() = downloadRouter.managers

    val pendingDownloadChoice: PendingDownloadChoice?
        get() = downloadRouter.choices.pending

    val downloadSafety: DownloadSafetyGate
        get() = downloadRouter.safety

    val pendingPermissionTabId: String?
        get() = permissionAccess.pendingTabId

    val pendingHttpAuthTabId: String?
        get() = pendingHttpAuthChallenge?.tabId

    val pendingFileChooserTabId: String?
        get() = pendingFileChooser?.identity?.tabId

    @VisibleForTesting
    fun hasPendingFileChooserForTesting(): Boolean = pendingFileChooser != null

    fun clearOrphansAsync() {
        fileChooserValidationExecutor.executeIfRunning {
            geckoFileUploadStager.clearOrphans()
            fileCaptures.clearOrphans()
        }
    }

    fun releaseStagedUploadsForTab(tabId: String) {
        geckoFileUploadStager.release(tabId)
    }

    fun releaseAllStagedUploads() {
        geckoFileUploadStager.releaseAll()
    }

    fun flushPermissionStore(): Boolean = permissionStore.flush()

    fun refreshManagers() = downloadRouter.refreshManagers()

    fun confirmDownloadChoice(managerId: String?) = downloadRouter.confirmChoice(managerId)

    fun dismissDownloadChoice() = downloadRouter.dismissChoice()

    fun permissionRadarSnapshot(
        tabId: String = host.selectedTabId,
        requestedOrigin: String? = null,
    ): PermissionRadarSnapshot = permissionAccess.radarSnapshot(tabId, requestedOrigin)

    fun hasPermissionActivity(tabId: String = host.selectedTabId): Boolean =
        permissionAccess.hasActivity(tabId)

    fun setSitePermissionDecision(
        tabId: String,
        origin: String,
        permission: SitePermission,
        decision: SitePermissionDecision,
    ): Boolean = permissionAccess.setDecision(tabId, origin, permission, decision)

    fun resetSitePermissions(tabId: String, origin: String): Boolean =
        permissionAccess.resetSite(tabId, origin)

    fun respondToPermissionPrompt(promptId: Long, choice: PermissionPromptChoice) =
        permissionAccess.respondToPrompt(promptId, choice)

    fun onPermissionPromptShown(promptId: Long) = permissionAccess.onPromptShown(promptId)

    fun notificationPermissionDecision(
        profileId: String,
        origin: String,
        isIncognito: Boolean,
    ): SitePermissionDecision = permissionRepository.decision(
        PermissionSiteKey(profileId, origin),
        SitePermission.Notifications,
        isIncognito,
    )

    fun respondToHttpAuthPrompt(promptId: Long, username: String, password: String) {
        val pending = pendingHttpAuthChallenge?.takeIf { it.promptId == promptId } ?: return
        if (!isHttpAuthChallengeCurrent(pending)) {
            cancelPendingHttpAuthChallenge()
            return
        }
        pendingHttpAuthChallenge = null
        httpAuthPrompt = null
        runCatching { pending.confirm(username, password) }
            .onFailure { runCatching(pending.dismiss) }
        host.scheduleResidentSessionTrim()
    }

    fun cancelHttpAuthPrompt(promptId: Long) {
        if (pendingHttpAuthChallenge?.promptId != promptId) return
        cancelPendingHttpAuthChallenge()
    }

    fun confirmWebPrompt(promptId: Long, value: String? = null) {
        val pending = pendingWebPrompt?.takeIf { it.promptId == promptId } ?: return
        if (!isWebPromptCurrent(pending)) {
            cancelPendingWebPrompt()
            return
        }
        val prompt = webPrompt
        pendingWebPrompt = null
        webPrompt = null
        val shareLaunched = if (prompt?.kind == BrowserWebPromptKind.Share) {
            host.launchWebShare(prompt.shareUri, prompt.title, prompt.message)
        } else {
            true
        }
        val responseValue = if (prompt?.kind == BrowserWebPromptKind.Share) {
            null
        } else {
            value?.take(BrowserWebPromptRules.MAX_INPUT_LENGTH)
        }
        runCatching { if (shareLaunched) pending.response.confirm(responseValue) else pending.response.dismiss() }
            .onFailure { runCatching(pending.response::dismiss) }
    }

    fun cancelWebPrompt(promptId: Long) {
        if (pendingWebPrompt?.promptId != promptId) return
        cancelPendingWebPrompt()
    }

    fun onRuntimePermissionResult(results: Map<String, Boolean>) {
        val pendingGecko = pendingGeckoAndroidPermissionRequest
        if (pendingGecko != null && (results.isEmpty() || pendingGecko.request.permissions.any(results::containsKey))) {
            pendingGeckoAndroidPermissionRequest = null
            val isCurrent = host.isEngineRendererCurrent(
                tabId = pendingGecko.tabId,
                session = pendingGecko.session,
                navigationGeneration = pendingGecko.navigationGeneration,
                requireSelected = true,
            )
            pendingGecko.request.response.complete(
                isCurrent && pendingGecko.request.permissions.all { permission ->
                    results[permission] == true || host.hasRuntimePermission(permission)
                },
            )
            return
        }
        permissionAccess.onRuntimePermissionResult(results)
    }

    fun onFileChooserResult(resultCode: Int, data: Intent?) {
        val pending = pendingFileChooser ?: return
        if (!isFileChooserCurrent(pending.identity)) {
            pendingFileChooser = null
            fileCaptures.settleAsync(fileChooserValidationExecutor, pending.captureOutput, keep = false)
            pending.delivery.complete(null)
            host.scheduleResidentSessionTrim()
            return
        }
        val parsed = if (resultCode == Activity.RESULT_OK) {
            buildList {
                pending.captureOutput?.let { output -> add(output.uri.toString()) }
                data?.data?.let { add(it.toString()) }
                data?.clipData?.let { clip ->
                    repeat(clip.itemCount) { index ->
                        clip.getItemAt(index)?.uri?.toString()?.let(::add)
                    }
                }
            }
        } else {
            emptyList()
        }
        val isPrivateCapture = pending.captureOutput != null &&
            host.tab(pending.identity.tabId)?.isIncognito != false
        val shouldStageUpload = host.usesGeckoEngine || isPrivateCapture
        runCatching {
            fileChooserValidationExecutor.executeIfRunning {
                val safeUris = FileChooserRules.sanitizedUris(parsed, pending.allowMultiple)
                    .map(Uri::parse)
                    .filter { uri ->
                        host.isSafeFileChooserResult(uri, pending.acceptTypes, pending.captureOutput?.uri)
                    }
                    .toTypedArray()
                    .takeIf(Array<Uri>::isNotEmpty)
                val stagedUpload = if (shouldStageUpload && safeUris != null) {
                    geckoFileUploadStager.stage(safeUris)
                } else {
                    null
                }
                val deliverUris = if (shouldStageUpload) stagedUpload?.uris else safeUris
                host.postToMainThread {
                    if (
                        pendingFileChooser !== pending ||
                        !isFileChooserCurrent(pending.identity)
                    ) {
                        if (pendingFileChooser === pending) pendingFileChooser = null
                        stagedUpload?.delete()
                        fileCaptures.settleAsync(fileChooserValidationExecutor, pending.captureOutput, keep = false)
                        pending.delivery.complete(null)
                        host.scheduleResidentSessionTrim()
                    } else {
                        pendingFileChooser = null
                        if (stagedUpload != null) {
                            geckoFileUploadStager.retain(pending.identity.tabId, stagedUpload)
                        }
                        val privateTab = host.tab(pending.identity.tabId)?.isIncognito != false
                        val keepCapture = FileChooserRules.keepsCapture(
                            deliverUris != null,
                            stagedUpload != null,
                            privateTab,
                        )
                        fileCaptures.settleAsync(fileChooserValidationExecutor, pending.captureOutput, keepCapture)
                        pending.delivery.complete(deliverUris)
                        host.scheduleResidentSessionTrim()
                    }
                }
            }
        }.onFailure {
            if (pendingFileChooser === pending) pendingFileChooser = null
            fileCaptures.settleAsync(fileChooserValidationExecutor, pending.captureOutput, keep = false)
            pending.delivery.complete(null)
            host.scheduleResidentSessionTrim()
        }
    }

    fun onGeckoDownloadResponse(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        response: GeckoExternalDownloadResponse,
    ) {
        val generation = host.navigationGeneration(tabId)
        if (!host.isEngineRendererCurrent(tabId, session, generation, false)) {
            response.close()
            return
        }
        val sourceUrl = host.tab(tabId)?.url
        val isSourceCurrent = {
            host.isEngineRendererCurrent(tabId, session, generation, false) &&
                host.tab(tabId)?.url == sourceUrl
        }
        val request = BrowserEngineDownloadRules.request(response.metadata, host.referrerFor(tabId))
        if (request == null) {
            val local = BrowserEngineDownloadRules.localDownload(response.metadata)
            val start = {
                runCatching(host::requestDownloadNotificationPermission)
                startBuiltInDownloadResponse(response)
            }
            val save = { if (isSourceCurrent()) start() else response.close() }
            val sourceHost = DownloadSafetyGate.hostOf(sourceUrl)
            if (!downloadSafety.hold(local.fileName, sourceHost, local.findings, save, response::close)) start()
            return
        }
        downloadRouter.route(
            request = request,
            tabId = tabId,
            builtInDownload = {
                if (isSourceCurrent()) {
                    startBuiltInDownloadResponse(response)
                } else {
                    response.close()
                }
                null
            },
            releaseResponse = response::close,
            isSourceCurrent = isSourceCurrent,
        )?.let(host::showDownloadResult)
    }

    fun onGeckoFilePrompt(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        request: BrowserEngineFilePromptRequest,
    ) {
        cancelPendingFileChooser()
        val generation = host.navigationGeneration(tabId)
        if (!host.isEngineRendererCurrent(tabId, session, generation, true)) {
            request.response.complete(null)
            return
        }
        val identity = FileChooserIdentity(tabId, requireNotNull(generation))
        val delivery = FileChooserResultDelivery<Array<Uri>?> { uris ->
            request.response.complete(uris?.map(Uri::toString))
        }
        val captureAction = FileChooserRules.captureAction(request.capture, request.mimeTypes)
        val captureOutput = captureAction?.let(fileCaptures::create)
        pendingFileChooser = PendingFileChooser(
            identity = identity,
            delivery = delivery,
            geckoSession = session,
            allowMultiple = request.allowMultiple,
            acceptTypes = request.mimeTypes.toTypedArray(),
            captureOutput = captureOutput,
        )
        if (captureAction != null && captureOutput != null) {
            val intent = Intent(captureAction)
                .putExtra(MediaStore.EXTRA_OUTPUT, captureOutput.uri)
                .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .apply {
                    when (request.capture) {
                        BrowserEngineFileCapture.User -> putExtra(CAMERA_FACING_EXTRA, CAMERA_FACING_FRONT)
                        BrowserEngineFileCapture.Environment ->
                            putExtra(CAMERA_FACING_EXTRA, CAMERA_FACING_BACK)
                        else -> Unit
                    }
                }
            runCatching { host.launchFileChooser(intent) }
                .onFailure { cancelPendingFileChooser(tabId) }
            return
        }
        val mimeTypes = request.mimeTypes.filter { value -> value.contains('/') }.distinct()
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mimeTypes.singleOrNull() ?: "*/*"
            if (mimeTypes.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes.toTypedArray())
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, request.allowMultiple)
        }
        runCatching { host.launchFileChooser(intent) }
            .onFailure { cancelPendingFileChooser(tabId) }
    }

    fun onGeckoAndroidPermissionRequest(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        request: BrowserEngineAndroidPermissionRequest,
    ) {
        val generation = host.navigationGeneration(tabId)
        if (permissionAccess.isBusy || !host.isEngineRendererCurrent(tabId, session, generation, true)) {
            request.response.complete(false)
            return
        }
        pendingGeckoAndroidPermissionRequest?.request?.response?.complete(false)
        val missing = request.permissions.filterNotTo(linkedSetOf(), host::hasRuntimePermission)
        if (missing.isEmpty()) {
            request.response.complete(true)
            return
        }
        pendingGeckoAndroidPermissionRequest = PendingGeckoAndroidPermissionRequest(
            tabId = tabId,
            session = session,
            navigationGeneration = requireNotNull(generation),
            request = request,
        )
        runCatching { host.requestRuntimePermissions(missing) }
            .onFailure {
                pendingGeckoAndroidPermissionRequest = null
                request.response.complete(false)
            }
    }

    fun onGeckoContentPermissionRequest(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        request: BrowserEngineContentPermissionRequest,
    ) {
        beginGeckoPermissionAccess(
            tabId = tabId,
            session = session,
            origin = request.origin,
            requested = setOf(request.permission),
            requestToken = request.response,
            onPromptShown = request.onPromptShown,
            grant = { allowed -> request.response.complete(request.permission in allowed) },
            deny = { request.response.complete(false) },
        )
        request.cancellation.onCanceled { permissionAccess.dropCanceled(request.response) }
    }

    fun onGeckoMediaPermissionRequest(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        request: BrowserEngineMediaPermissionRequest,
    ) {
        beginGeckoPermissionAccess(
            tabId = tabId,
            session = session,
            origin = request.origin,
            requested = request.permissions,
            requestToken = request.response,
            grant = request.response::complete,
            deny = { request.response.complete(emptySet()) },
        )
        request.cancellation.onCanceled { permissionAccess.dropCanceled(request.response) }
    }

    fun onGeckoAuthPrompt(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        request: BrowserEngineAuthPromptRequest,
    ) {
        val generation = host.navigationGeneration(tabId)
        val pageUrl = host.pageUrl(tabId) ?: host.tab(tabId)?.url
        val challengeHost = request.uri?.let { value ->
            runCatching { URI(value).host }.getOrNull()
        }
        val details = if (request.isProxy) {
            HttpAuthPromptRules.proxyChallengeDetails(
                host = challengeHost,
                realm = request.realm,
                proxyUrl = request.uri,
            )
        } else {
            HttpAuthPromptRules.challengeDetails(
                host = challengeHost,
                realm = request.realm,
                pageUrl = pageUrl,
            )
        }
        if (
            details == null || (!request.isProxy && request.isCrossOriginSubresource) ||
            !host.isEngineRendererCurrent(tabId, session, generation, true)
        ) {
            request.response.dismiss()
            return
        }
        cancelPendingHttpAuthChallenge()
        val promptId = ++httpAuthPromptSequence
        pendingHttpAuthChallenge = PendingHttpAuthChallenge(
            promptId = promptId,
            tabId = tabId,
            geckoSession = session,
            navigationGeneration = requireNotNull(generation),
            confirm = request.response::confirm,
            dismiss = request.response::dismiss,
        )
        httpAuthPrompt = HttpAuthPrompt(
            id = promptId,
            tabId = tabId,
            host = details.host,
            realm = details.realm,
            isPageSecure = details.isPageSecure,
            isProxy = request.isProxy,
        )
    }

    fun onGeckoWebPrompt(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        request: BrowserEngineWebPromptRequest,
    ) {
        val generation = host.navigationGeneration(tabId)
        if (request.kind == BrowserWebPromptKind.Popup) {
            host.onPopupPrompt(tabId, session, generation, request)
            return
        }
        if (!host.isEngineRendererCurrent(tabId, session, generation, true)) {
            request.response.dismiss()
            return
        }
        cancelPendingWebPrompt()
        val promptId = ++webPromptSequence
        val prompt = BrowserWebPromptRules.sanitized(promptId, tabId, request) ?: run {
            request.response.dismiss()
            return
        }
        pendingWebPrompt = PendingWebPrompt(promptId, tabId, session, requireNotNull(generation), request.response)
        webPrompt = prompt
    }

    fun cancelPendingForClearBrowsingData() {
        permissionAccess.cancelPending()
        pendingGeckoAndroidPermissionRequest?.request?.response?.complete(false)
        pendingGeckoAndroidPermissionRequest = null
        cancelPendingHttpAuthChallenge()
        cancelPendingFileChooser()
        cancelPendingWebPrompt()
    }

    fun onBrowsingDataCleared() {
        permissionAccess.clearActive()
        permissionRepository.clearAll()
        permissionAccess.touch()
    }

    fun onIncognitoCleared() {
        permissionRepository.clearPrivateSession()
        permissionAccess.touch()
    }

    fun onStop() {
        permissionAccess.cancelPendingUnlessAwaitingRuntime()
        cancelPendingHttpAuthChallenge()
        cancelPendingWebPrompt()
        permissionAccess.clearActive()
        permissionAccess.touch()
    }

    fun clearPermissionActivity(tabId: String) {
        permissionAccess.cancelPending(tabId)
        pendingGeckoAndroidPermissionRequest
            ?.takeIf { pending -> pending.tabId == tabId }
            ?.let { pending ->
                pendingGeckoAndroidPermissionRequest = null
                pending.request.response.complete(false)
            }
        cancelPendingFileChooser(tabId)
        cancelPendingHttpAuthChallenge(tabId)
        cancelPendingWebPrompt(tabId)
        host.dismissPopupPromptsFor(tabId)
        permissionAccess.removeActiveForTab(tabId)
    }

    fun cancelPendingHttpAuthChallenge(tabId: String? = null) {
        val pending = pendingHttpAuthChallenge ?: return
        if (tabId != null && pending.tabId != tabId) return
        pendingHttpAuthChallenge = null
        httpAuthPrompt = null
        runCatching(pending.dismiss)
        host.scheduleResidentSessionTrim()
    }

    fun cancelPendingWebPrompt(tabId: String? = null) {
        val pending = pendingWebPrompt ?: return
        if (tabId != null && pending.tabId != tabId) return
        pendingWebPrompt = null
        webPrompt = null
        runCatching(pending.response::dismiss)
    }

    fun cancelPendingFileChooser(tabId: String? = null) {
        val pending = pendingFileChooser ?: return
        if (tabId != null && pending.identity.tabId != tabId) return
        pendingFileChooser = null
        fileCaptures.settleAsync(fileChooserValidationExecutor, pending.captureOutput, keep = false)
        pending.delivery.complete(null)
        host.scheduleResidentSessionTrim()
    }

    fun onDestroy() {
        downloadRouter.close()
        permissionAccess.cancelPending()
        pendingGeckoAndroidPermissionRequest?.request?.response?.complete(false)
        pendingGeckoAndroidPermissionRequest = null
        cancelPendingHttpAuthChallenge()
        cancelPendingWebPrompt()
        cancelPendingFileChooser()
        geckoFileUploadStager.releaseAll()
        permissionAccess.clearActive()
        permissionRepository.clearPrivateSession()
    }

    private fun startBuiltInDownloadResponse(response: GeckoExternalDownloadResponse) {
        response.start(
            object : GeckoDownloadTransferListener {
                override fun onStarted(start: GeckoDownloadTransferStart) {
                    host.showDownloadResult(
                        DownloadActionResult.Enqueued(start.id.toLong(), start.fileName),
                    )
                }

                override fun onFailed(reason: GeckoDownloadFailure) {
                    host.showDownloadResult(
                        DownloadActionResult.Failed(host.downloadStartFailedMessage()),
                    )
                }
            },
        )
    }

    private fun beginGeckoPermissionAccess(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        origin: String,
        requested: Set<SitePermission>,
        requestToken: Any,
        onPromptShown: (() -> Unit)? = null,
        grant: (Set<SitePermission>) -> Unit,
        deny: () -> Unit,
    ) {
        if (permissionAccess.isBusy || pendingGeckoAndroidPermissionRequest != null) {
            deny()
            return
        }
        val normalizedOrigin = PermissionRequestRules.siteOrigin(
            origin,
            host.pageUrl(tabId) ?: host.tab(tabId)?.url,
        )
        val identity = permissionAccess.requestIdentity(tabId, normalizedOrigin)
        if (
            identity == null ||
            !host.isEngineRendererCurrent(tabId, session, identity.navigationGeneration, true) ||
            !permissionAccess.isRequestCurrent(identity)
        ) {
            deny()
            return
        }
        permissionAccess.begin(
            identity = identity,
            site = PermissionSiteKey(identity.profileId, identity.origin),
            requested = requested,
            requestToken = requestToken,
            onPromptShown = onPromptShown,
            grant = grant,
            deny = deny,
        )
    }

    private fun isHttpAuthChallengeCurrent(pending: PendingHttpAuthChallenge): Boolean =
        !host.isDestroyed &&
            host.isActivityResumed &&
            host.selectedTabId == pending.tabId &&
            (
                pending.geckoSession?.let { session ->
                    host.engineSession(pending.tabId) === session
                } ?: true
            ) &&
            host.tab(pending.tabId) != null &&
            host.navigationGeneration(pending.tabId) == pending.navigationGeneration

    private fun isWebPromptCurrent(pending: PendingWebPrompt): Boolean =
        !host.isDestroyed &&
            host.isActivityResumed &&
            host.selectedTabId == pending.tabId &&
            host.engineSession(pending.tabId) === pending.session &&
            host.navigationGeneration(pending.tabId) == pending.navigationGeneration

    private fun isFileChooserCurrent(identity: FileChooserIdentity): Boolean =
        FileChooserRules.isCurrent(
            identity,
            FileChooserState(
                selectedTabId = host.selectedTabId,
                navigationGeneration = host.navigationGeneration(identity.tabId),
                tabExists = host.tab(identity.tabId) != null &&
                    (
                        pendingFileChooser?.geckoSession?.let { session ->
                            host.engineSession(identity.tabId) === session
                        } ?: (host.engineSession(identity.tabId) != null)
                    ),
                isActivityResumed = host.isActivityStarted && !host.isDestroyed,
            ),
        )

    private data class PendingHttpAuthChallenge(
        val promptId: Long,
        val tabId: String,
        val geckoSession: AndroidBrowserEngineSessionPort?,
        val navigationGeneration: Int,
        val confirm: (String, String) -> Unit,
        val dismiss: () -> Unit,
    )

    private data class PendingGeckoAndroidPermissionRequest(
        val tabId: String,
        val session: AndroidBrowserEngineSessionPort,
        val navigationGeneration: Int,
        val request: BrowserEngineAndroidPermissionRequest,
    )

    private data class PendingWebPrompt(
        val promptId: Long,
        val tabId: String,
        val session: AndroidBrowserEngineSessionPort,
        val navigationGeneration: Int,
        val response: BrowserEngineWebPromptResponse,
    )

    private data class PendingFileChooser(
        val identity: FileChooserIdentity,
        val delivery: FileChooserResultDelivery<Array<Uri>?>,
        val geckoSession: AndroidBrowserEngineSessionPort?,
        val allowMultiple: Boolean,
        val acceptTypes: Array<String>,
        val captureOutput: FileCaptureOutput?,
    )

    private companion object {
        const val CAMERA_FACING_EXTRA = "android.intent.extras.CAMERA_FACING"
        const val CAMERA_FACING_BACK = 0
        const val CAMERA_FACING_FRONT = 1
    }
}
