/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.sk2andy.materialbrowser.browser.coordinators

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import androidx.compose.runtime.mutableStateOf
import dev.sk2andy.materialbrowser.browser.BrowserEngineAndroidPermissionRequest
import dev.sk2andy.materialbrowser.browser.BrowserEngineAuthPromptRequest
import dev.sk2andy.materialbrowser.browser.BrowserEngineAuthPromptResponse
import dev.sk2andy.materialbrowser.browser.BrowserEngineBooleanResponse
import dev.sk2andy.materialbrowser.browser.BrowserEngineContentPermissionRequest
import dev.sk2andy.materialbrowser.browser.BrowserEngineDownloadResponse
import dev.sk2andy.materialbrowser.browser.BrowserEngineMediaPermissionRequest
import dev.sk2andy.materialbrowser.browser.BrowserEnginePermissionCancellation
import dev.sk2andy.materialbrowser.browser.BrowserEnginePermissionSetResponse
import dev.sk2andy.materialbrowser.browser.BrowserEngineScrollListener
import dev.sk2andy.materialbrowser.browser.BrowserEngineWebPromptRequest
import dev.sk2andy.materialbrowser.browser.BrowserEngineWebPromptResponse
import dev.sk2andy.materialbrowser.browser.BrowserTab
import dev.sk2andy.materialbrowser.browser.BrowserWebPrompt
import dev.sk2andy.materialbrowser.browser.BrowserWebPromptKind
import dev.sk2andy.materialbrowser.browser.BrowserWebPromptRules
import dev.sk2andy.materialbrowser.browser.FileCaptureStore
import dev.sk2andy.materialbrowser.browser.actions.BrowserContentTargetListener
import dev.sk2andy.materialbrowser.browser.actions.DownloadActionResult
import dev.sk2andy.materialbrowser.browser.actions.ExternalDownloadLaunchResult
import dev.sk2andy.materialbrowser.browser.actions.ExternalDownloadManagerApp
import dev.sk2andy.materialbrowser.browser.actions.ExternalDownloadProtocol
import dev.sk2andy.materialbrowser.browser.credentials.HttpAuthPrompt
import dev.sk2andy.materialbrowser.browser.downloads.DownloadRouter
import dev.sk2andy.materialbrowser.browser.engine.AndroidBrowserEngineSessionPort
import dev.sk2andy.materialbrowser.browser.engine.BrowserEnginePreviewCapture
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadTransferListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadTransferStart
import dev.sk2andy.materialbrowser.browser.engine.GeckoExternalDownloadResponse
import dev.sk2andy.materialbrowser.browser.engine.GeckoFileUploadStager
import dev.sk2andy.materialbrowser.browser.engine.GeckoFindResult
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaCommand
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaSessionStateListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoNavigationRequestListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyPolicy
import dev.sk2andy.materialbrowser.browser.permissions.PermissionPromptChoice
import dev.sk2andy.materialbrowser.browser.permissions.PermissionRadarRepository
import dev.sk2andy.materialbrowser.browser.permissions.SitePermission
import dev.sk2andy.materialbrowser.browser.permissions.SitePermissionAccess
import dev.sk2andy.materialbrowser.browser.permissions.SitePermissionDecision
import dev.sk2andy.materialbrowser.browser.permissions.runtimePermissions
import dev.sk2andy.materialbrowser.data.BrowserDownloadSettings
import dev.sk2andy.materialbrowser.data.DownloadManagerMode
import dev.sk2andy.materialbrowser.data.PermissionRadarStore
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineCommand
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineCommands
import java.io.File
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadsPermissionsCoordinatorTest {
    @Test
    fun `download routing handles built-in, ask choice, stale renderer, and close on destroy`() {
        val harness = Harness()
        val tab = BrowserTab(id = "t1", lastAccessedAt = 1L, url = "https://files.example/page")
        val session = FakeSessionPort("t1")
        harness.tabs += tab
        harness.sessions["t1"] = session
        harness.selectedTabId = "t1"

        // Stale renderer immediately closes the download response.
        var staleClosed = false
        val staleResponse = GeckoExternalDownloadResponse(
            metadata = BrowserEngineDownloadResponse("https://files.example/a.zip", null, "application/zip"),
            startTransfer = { null },
            discard = { staleClosed = true },
        )
        harness.coordinator.onGeckoDownloadResponse("t1", FakeSessionPort("other"), staleResponse)
        assertTrue(staleClosed)

        // BuiltIn mode starts transfer and emits Enqueued download result.
        var started = false
        val builtInResponse = GeckoExternalDownloadResponse(
            metadata = BrowserEngineDownloadResponse(
                url = "https://files.example/report.pdf",
                contentDisposition = "attachment; filename=\"report.pdf\"",
                mimeType = "application/pdf",
            ),
            startTransfer = { listener ->
                started = true
                listener.onStarted(
                    GeckoDownloadTransferStart(
                        id = 42,
                        fileName = "report.pdf",
                        mimeType = "application/pdf",
                        sourceUrl = "https://files.example/report.pdf",
                        referrer = null,
                        startedAtMillis = 1_000L,
                        totalBytes = 1024L,
                    ),
                )
                null
            },
            discard = {},
        )
        harness.coordinator.onGeckoDownloadResponse("t1", session, builtInResponse)
        assertTrue(started)
        assertEquals(listOf(DownloadActionResult.Enqueued(42L, "report.pdf")), harness.downloadResults)

        // Ask mode with discovered external manager holds pendingDownloadChoice until dismissed/destroyed.
        val externalApp = ExternalDownloadManagerApp(
            id = "view|com.example.dm",
            packageName = "com.example.dm",
            activityName = "com.example.dm.Main",
            label = "DM",
            protocol = ExternalDownloadProtocol.View,
            isOneDm = false,
        )
        harness.downloadSettings = BrowserDownloadSettings(managerMode = DownloadManagerMode.AskEveryTime)
        harness.externalDiscovery = { listOf(externalApp) }
        var choiceClosed = false
        val askResponse = GeckoExternalDownloadResponse(
            metadata = BrowserEngineDownloadResponse("https://files.example/video.mp4", null, "video/mp4"),
            startTransfer = { null },
            discard = { choiceClosed = true },
        )
        harness.coordinator.onGeckoDownloadResponse("t1", session, askResponse)
        assertNotNull(harness.coordinator.pendingDownloadChoice)

        harness.coordinator.onDestroy()
        assertNull(harness.coordinator.pendingDownloadChoice)
        assertTrue(choiceClosed)
    }

    @Test
    fun `content, media, and android runtime permissions track prompts and cancel on clear or destroy`() {
        val harness = Harness()
        val tab = BrowserTab(id = "t1", lastAccessedAt = 1L, profileId = "default", url = "https://meet.example/room")
        val session = FakeSessionPort("t1")
        harness.tabs += tab
        harness.sessions["t1"] = session
        harness.selectedTabId = "t1"
        harness.grantedRuntime += SitePermission.Camera.runtimePermissions

        // Content permission prompt -> AllowAlways remembers decision and grants.
        var contentResult: Boolean? = null
        var promptShown = false
        harness.coordinator.onGeckoContentPermissionRequest(
            tabId = "t1",
            session = session,
            request = BrowserEngineContentPermissionRequest(
                origin = "https://meet.example",
                permission = SitePermission.Camera,
                response = BrowserEngineBooleanResponse { contentResult = it },
                onPromptShown = { promptShown = true },
            ),
        )
        val prompt = requireNotNull(harness.coordinator.permissionPrompt)
        assertEquals("t1", harness.coordinator.pendingPermissionTabId)
        harness.coordinator.onPermissionPromptShown(prompt.id)
        assertTrue(promptShown)
        harness.coordinator.respondToPermissionPrompt(prompt.id, PermissionPromptChoice.AllowAlways)
        assertEquals(true, contentResult)
        assertNull(harness.coordinator.permissionPrompt)
        assertTrue(harness.coordinator.hasPermissionActivity("t1"))

        // Media permission cancellation token withdraws without answering.
        val mediaCancellation = BrowserEnginePermissionCancellation()
        var mediaAnswers = 0
        harness.coordinator.onGeckoMediaPermissionRequest(
            tabId = "t1",
            session = session,
            request = BrowserEngineMediaPermissionRequest(
                origin = "https://meet.example",
                permissions = setOf(SitePermission.Microphone),
                response = BrowserEnginePermissionSetResponse { mediaAnswers++ },
                cancellation = mediaCancellation,
            ),
        )
        assertNotNull(harness.coordinator.permissionPrompt)
        mediaCancellation.cancel()
        assertNull(harness.coordinator.permissionPrompt)
        assertEquals(0, mediaAnswers)

        // Android runtime permission request completes when runtime result arrives.
        var androidResult: Boolean? = null
        harness.coordinator.onGeckoAndroidPermissionRequest(
            tabId = "t1",
            session = session,
            request = BrowserEngineAndroidPermissionRequest(
                permissions = setOf("android.permission.CAMERA_NEW"),
                response = BrowserEngineBooleanResponse { androidResult = it },
            ),
        )
        assertEquals(listOf(setOf("android.permission.CAMERA_NEW")), harness.requestedRuntimePermissions)
        harness.coordinator.onRuntimePermissionResult(mapOf("android.permission.CAMERA_NEW" to true))
        assertEquals(true, androidResult)

        // Pending android permission request completes false on onDestroy().
        var secondAndroidResult: Boolean? = null
        harness.coordinator.onGeckoAndroidPermissionRequest(
            tabId = "t1",
            session = session,
            request = BrowserEngineAndroidPermissionRequest(
                permissions = setOf("android.permission.RECORD_AUDIO"),
                response = BrowserEngineBooleanResponse { secondAndroidResult = it },
            ),
        )
        harness.coordinator.onDestroy()
        assertEquals(false, secondAndroidResult)
        assertNull(harness.coordinator.pendingPermissionTabId)
    }

    @Test
    fun `http auth challenge and web prompt confirm, cancel, and clean up on destroy`() {
        val harness = Harness()
        val tab = BrowserTab(id = "t1", lastAccessedAt = 1L, url = "https://intranet.example/secure")
        val session = FakeSessionPort("t1")
        harness.tabs += tab
        harness.sessions["t1"] = session
        harness.selectedTabId = "t1"

        // Cross-origin subresource auth challenge is dismissed immediately.
        var crossOriginDismissed = false
        harness.coordinator.onGeckoAuthPrompt(
            tabId = "t1",
            session = session,
            request = BrowserEngineAuthPromptRequest(
                uri = "https://other.example/",
                realm = "Realm",
                onlyPassword = false,
                isProxy = false,
                isCrossOriginSubresource = true,
                response = object : BrowserEngineAuthPromptResponse {
                    override fun confirm(username: String, password: String) = Unit
                    override fun dismiss() {
                        crossOriginDismissed = true
                    }
                },
            ),
        )
        assertTrue(crossOriginDismissed)
        assertNull(harness.coordinator.httpAuthPrompt)

        // Valid auth prompt confirms credentials and clears prompt.
        var confirmedCreds: Pair<String, String>? = null
        harness.coordinator.onGeckoAuthPrompt(
            tabId = "t1",
            session = session,
            request = BrowserEngineAuthPromptRequest(
                uri = "https://intranet.example/api",
                realm = "Corp",
                onlyPassword = false,
                isProxy = false,
                isCrossOriginSubresource = false,
                response = object : BrowserEngineAuthPromptResponse {
                    override fun confirm(username: String, password: String) {
                        confirmedCreds = username to password
                    }
                    override fun dismiss() = Unit
                },
            ),
        )
        val authPrompt = requireNotNull(harness.coordinator.httpAuthPrompt)
        assertEquals("t1", harness.coordinator.pendingHttpAuthTabId)
        harness.coordinator.respondToHttpAuthPrompt(authPrompt.id, "alice", "s3cr3t")
        assertEquals("alice" to "s3cr3t", confirmedCreds)
        assertNull(harness.coordinator.httpAuthPrompt)
        assertNull(harness.coordinator.pendingHttpAuthTabId)

        // Web prompt truncates long input on confirm and Popup kind delegates to host.onPopupPrompt.
        val popupRequest = BrowserEngineWebPromptRequest(
            kind = BrowserWebPromptKind.Popup,
            title = null,
            message = null,
            defaultValue = null,
            shareUri = "https://popup.example/",
            response = object : BrowserEngineWebPromptResponse {
                override fun confirm(value: String?) = Unit
                override fun dismiss() = Unit
            },
        )
        harness.coordinator.onGeckoWebPrompt("t1", session, popupRequest)
        assertEquals(1, harness.forwardedPopupPrompts)

        var webPromptValue: String? = null
        harness.coordinator.onGeckoWebPrompt(
            tabId = "t1",
            session = session,
            request = BrowserEngineWebPromptRequest(
                kind = BrowserWebPromptKind.Text,
                title = "Enter",
                message = "Name?",
                defaultValue = "",
                response = object : BrowserEngineWebPromptResponse {
                    override fun confirm(value: String?) {
                        webPromptValue = value
                    }
                    override fun dismiss() = Unit
                },
            ),
        )
        val webPrompt = requireNotNull(harness.coordinator.webPrompt)
        val oversized = "a".repeat(BrowserWebPromptRules.MAX_INPUT_LENGTH + 50)
        harness.coordinator.confirmWebPrompt(webPrompt.id, oversized)
        assertEquals(BrowserWebPromptRules.MAX_INPUT_LENGTH, webPromptValue?.length)
        assertNull(harness.coordinator.webPrompt)

        // Pending auth + pending web prompt are both dismissed on onDestroy().
        var authDismissedOnDestroy = false
        var webDismissedOnDestroy = false
        harness.coordinator.onGeckoAuthPrompt(
            tabId = "t1",
            session = session,
            request = BrowserEngineAuthPromptRequest(
                uri = "https://intranet.example/api",
                realm = "Corp",
                onlyPassword = false,
                isProxy = false,
                isCrossOriginSubresource = false,
                response = object : BrowserEngineAuthPromptResponse {
                    override fun confirm(username: String, password: String) = Unit
                    override fun dismiss() {
                        authDismissedOnDestroy = true
                    }
                },
            ),
        )
        harness.coordinator.onGeckoWebPrompt(
            tabId = "t1",
            session = session,
            request = BrowserEngineWebPromptRequest(
                kind = BrowserWebPromptKind.Alert,
                title = "Alert",
                message = "Hi",
                defaultValue = null,
                response = object : BrowserEngineWebPromptResponse {
                    override fun confirm(value: String?) = Unit
                    override fun dismiss() {
                        webDismissedOnDestroy = true
                    }
                },
            ),
        )

        harness.coordinator.onDestroy()

        assertTrue(authDismissedOnDestroy)
        assertTrue(webDismissedOnDestroy)
        assertNull(harness.coordinator.httpAuthPrompt)
        assertNull(harness.coordinator.webPrompt)
        assertFalse(harness.coordinator.hasPendingFileChooserForTesting())
    }

    @Test
    fun `clearPermissionActivity and onFileChooserResult handle missing chooser safely`() {
        val harness = Harness()
        val tab = BrowserTab(id = "t1", lastAccessedAt = 1L, url = "https://example.org/")
        val session = FakeSessionPort("t1")
        harness.tabs += tab
        harness.sessions["t1"] = session
        harness.selectedTabId = "t1"

        // No-op when no file chooser is pending.
        harness.coordinator.onFileChooserResult(Activity.RESULT_CANCELED, null)
        assertFalse(harness.coordinator.hasPendingFileChooserForTesting())

        // clearPermissionActivity dismisses tab's prompts & notifies popup dismissal.
        harness.coordinator.onGeckoContentPermissionRequest(
            tabId = "t1",
            session = session,
            request = BrowserEngineContentPermissionRequest(
                origin = "https://example.org",
                permission = SitePermission.Location,
                response = BrowserEngineBooleanResponse { },
            ),
        )
        assertNotNull(harness.coordinator.permissionPrompt)
        harness.coordinator.clearPermissionActivity("t1")
        assertNull(harness.coordinator.permissionPrompt)
        assertEquals(listOf("t1"), harness.dismissedPopupTabs)
    }

    @Test
    fun `onStop preserves pending Gecko Android runtime permission and prevents SitePermissionAccess collision`() {
        val harness = Harness()
        val tab = BrowserTab(id = "t1", lastAccessedAt = 1L, profileId = "default", url = "https://meet.example/")
        val session = FakeSessionPort("t1")
        harness.tabs += tab
        harness.sessions["t1"] = session
        harness.selectedTabId = "t1"

        // Start a Gecko Android runtime permission request.
        var geckoRuntimeResult: Boolean? = null
        harness.coordinator.onGeckoAndroidPermissionRequest(
            tabId = "t1",
            session = session,
            request = BrowserEngineAndroidPermissionRequest(
                permissions = setOf("android.permission.CAMERA"),
                response = BrowserEngineBooleanResponse { geckoRuntimeResult = it },
            ),
        )
        assertNull(geckoRuntimeResult)

        // While Gecko Android runtime permission is pending, a SitePermissionAccess prompt is denied rather than colliding.
        var concurrentSiteResult: Boolean? = null
        harness.coordinator.onGeckoContentPermissionRequest(
            tabId = "t1",
            session = session,
            request = BrowserEngineContentPermissionRequest(
                origin = "https://meet.example",
                permission = SitePermission.Location,
                response = BrowserEngineBooleanResponse { concurrentSiteResult = it },
            ),
        )
        assertEquals(false, concurrentSiteResult)

        // onStop (e.g. system GrantPermissionsActivity covering MainActivity) must NOT deny the pending Gecko request.
        harness.coordinator.onStop()
        assertNull(geckoRuntimeResult)

        // Runtime result arrives after onStop and grants the pending Gecko request.
        harness.coordinator.onRuntimePermissionResult(mapOf("android.permission.CAMERA" to true))
        assertEquals(true, geckoRuntimeResult)

        // Conversely, while SitePermissionAccess is awaiting runtime permission, Gecko Android permission is rejected.
        var siteCameraResult: Boolean? = null
        harness.coordinator.onGeckoContentPermissionRequest(
            tabId = "t1",
            session = session,
            request = BrowserEngineContentPermissionRequest(
                origin = "https://meet.example",
                permission = SitePermission.Camera,
                response = BrowserEngineBooleanResponse { siteCameraResult = it },
            ),
        )
        val prompt = requireNotNull(harness.coordinator.permissionPrompt)
        harness.coordinator.respondToPermissionPrompt(prompt.id, PermissionPromptChoice.AllowOnce)
        assertNull(siteCameraResult)

        var competingGeckoResult: Boolean? = null
        harness.coordinator.onGeckoAndroidPermissionRequest(
            tabId = "t1",
            session = session,
            request = BrowserEngineAndroidPermissionRequest(
                permissions = setOf("android.permission.RECORD_AUDIO"),
                response = BrowserEngineBooleanResponse { competingGeckoResult = it },
            ),
        )
        assertEquals(false, competingGeckoResult)

        // Runtime result reaches SitePermissionAccess cleanly and completes it.
        harness.coordinator.onRuntimePermissionResult(
            SitePermission.Camera.runtimePermissions.associateWith { true },
        )
        assertEquals(true, siteCameraResult)
    }

    private class Harness {
        val tabs = mutableListOf<BrowserTab>()
        val sessions = mutableMapOf<String, FakeSessionPort>()
        val grantedRuntime = mutableSetOf<String>()
        val requestedRuntimePermissions = mutableListOf<Set<String>>()
        val downloadResults = mutableListOf<DownloadActionResult>()
        val dismissedPopupTabs = mutableListOf<String>()
        var forwardedPopupPrompts = 0
        var selectedTabId = ""
        var downloadSettings = BrowserDownloadSettings()
        var externalDiscovery: ((dev.sk2andy.materialbrowser.data.BrowserDownloadRequest?) -> List<ExternalDownloadManagerApp>)? =
            { emptyList() }

        val host = object : DownloadsPermissionsCoordinator.Host {
            override val tabs: List<BrowserTab> get() = this@Harness.tabs
            override val selectedTabId: String get() = this@Harness.selectedTabId
            override val isActivityResumed: Boolean = true
            override val isActivityStarted: Boolean = true
            override val isDestroyed: Boolean = false
            override val usesGeckoEngine: Boolean = true
            override val downloadSettings: BrowserDownloadSettings get() = this@Harness.downloadSettings
            override val externalDownloadDiscoveryForTesting
                get() = this@Harness.externalDiscovery

            override fun tab(tabId: String): BrowserTab? = tabs.firstOrNull { it.id == tabId }
            override fun pageUrl(tabId: String): String? = tab(tabId)?.url
            override fun navigationGeneration(tabId: String): Int = 1
            override fun engineSession(tabId: String): AndroidBrowserEngineSessionPort? = sessions[tabId]
            override fun referrerFor(tabId: String): String? = null
            override fun isDangerousDownloadUrl(url: String): Boolean = false
            override fun isEngineRendererCurrent(
                tabId: String,
                session: AndroidBrowserEngineSessionPort,
                navigationGeneration: Int?,
                requireSelected: Boolean,
            ): Boolean = sessions[tabId] === session && (!requireSelected || selectedTabId == tabId)

            override fun requestDownloadNotificationPermission() = Unit
            override fun requestRuntimePermissions(permissions: Set<String>) {
                requestedRuntimePermissions += permissions
            }
            override fun launchFileChooser(intent: Intent) = Unit
            override fun hasRuntimePermission(permission: String): Boolean = permission in grantedRuntime
            override fun isSafeFileChooserResult(uri: Uri, acceptTypes: Array<String>, allowedCaptureUri: Uri?): Boolean = false
            override fun launchWebShare(shareUri: String?, title: String?, message: String?): Boolean = true
            override fun clearExternalNavigationAuthorization(tabId: String) = Unit
            override fun scheduleResidentSessionTrim() = Unit
            override fun dismissPopupPromptsFor(tabId: String) {
                dismissedPopupTabs += tabId
            }
            override fun onPopupPrompt(
                tabId: String,
                session: AndroidBrowserEngineSessionPort,
                generation: Int?,
                request: BrowserEngineWebPromptRequest,
            ) {
                forwardedPopupPrompts++
            }
            override fun showDownloadResult(result: DownloadActionResult) {
                downloadResults += result
            }
            override fun downloadStartFailedMessage(): String = "Failed"
            override fun postToMainThread(task: () -> Unit) = task()
        }

        private val stubContext = allocateStub(StubContext::class.java)
        private val permissionStore = PermissionRadarStore(stubContext)
        private val permissionRepository = PermissionRadarRepository(permissionStore)
        private val permissionAccess = SitePermissionAccess(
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
        private val downloadRouter = DownloadRouter(
            host = object : DownloadRouter.Host {
                override val settings: BrowserDownloadSettings get() = host.downloadSettings
                override fun isIncognito(tabId: String): Boolean =
                    host.tabs.any { it.id == tabId && it.isIncognito }
                override fun isDangerousDownloadUrl(url: String): Boolean =
                    host.isDangerousDownloadUrl(url)
                override fun requestNotificationPermission() = host.requestDownloadNotificationPermission()
                override fun report(result: DownloadActionResult) = host.showDownloadResult(result)
            },
            enqueueBuiltIn = { DownloadActionResult.Failed("unused") },
            launchExternal = { _, _, _, _ -> ExternalDownloadLaunchResult.Unavailable },
            discover = { host.externalDownloadDiscoveryForTesting?.invoke(it).orEmpty() },
        )
        private val stager = allocateStub(GeckoFileUploadStager::class.java).also {
            setField(it, "retained", mutableMapOf<String, MutableList<File>>())
        }

        // Allocate coordinator directly without triggering ExternalDownloadManager.<clinit> (PROBE_URI = Uri.parse(...)).
        val coordinator = allocateStub(DownloadsPermissionsCoordinator::class.java).also { target ->
            setField(target, "fileChooserValidationExecutor", Executor { it.run() })
            setField(target, "host", host)
            setField(target, "permissionStore", permissionStore)
            setField(target, "geckoFileUploadStager", stager)
            setField(target, "fileCaptures", allocateStub(FileCaptureStore::class.java))
            setField(target, "permissionRepository", permissionRepository)
            setField(target, "permissionAccess", permissionAccess)
            setField(target, "downloadRouter", downloadRouter)
            setField(target, "httpAuthPrompt\$delegate", mutableStateOf<HttpAuthPrompt?>(null))
            setField(target, "webPrompt\$delegate", mutableStateOf<BrowserWebPrompt?>(null))
            setField(target, "httpAuthPromptSequence", 0L)
            setField(target, "webPromptSequence", 0L)
        }
    }

    private class FakeSessionPort(override val tabId: String) : AndroidBrowserEngineSessionPort {
        override fun execute(command: BrowserEngineCommand) = Unit
        override fun setActive(active: Boolean) = Unit
        override fun setMediaStateListener(listener: GeckoMediaSessionStateListener?) = Unit
        override fun setScrollListener(listener: BrowserEngineScrollListener?) = Unit
        override fun setContentTargetListener(listener: BrowserContentTargetListener?) = Unit
        override fun setNavigationRequestListener(listener: GeckoNavigationRequestListener?) = Unit
        override fun setVideoAutoplayBlocked(blocked: Boolean) = Unit
        override fun setAudioMuted(muted: Boolean) = Unit
        override fun executeMediaCommand(command: GeckoMediaCommand) = Unit
        override fun seekMedia(positionMillis: Long) = Unit
        override fun goToHistoryIndex(index: Int) = Unit
        override fun historyUrlAtOffset(offset: Int): String? = null
        override fun extractPageForReader(onComplete: (String?) -> Unit) = onComplete(null)
        override fun updatePrivacyPolicy(
            policy: GeckoPrivacyPolicy,
            reloadOnCookiePermissionChange: Boolean,
            onReady: () -> Unit,
        ) = onReady()
        override fun createView(context: Context): View = throw UnsupportedOperationException()
        override fun awaitContentPresented(listener: () -> Unit) = Unit
        override fun releaseView(view: View) = Unit
        override fun capturePreview(
            targetWidthPx: Int,
            visibleViewHeightPx: Int,
            maximumTargetHeightPx: Int,
            onComplete: (Bitmap?) -> Unit,
        ): BrowserEnginePreviewCapture? = null
        override fun printPage(): Boolean = false
        override fun setDesktopMode(enabled: Boolean) = Unit
        override fun findInPage(query: String, forward: Boolean, onComplete: (GeckoFindResult?) -> Unit) =
            onComplete(null)
        override fun clearFindInPage() = Unit
    }

    private open class StubContext : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
            prefsByContext.getOrPut(this) { InMemorySharedPreferences() }

        companion object {
            val prefsByContext = java.util.IdentityHashMap<Any, InMemorySharedPreferences>()
        }
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = mutableMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = key in data
        override fun edit(): SharedPreferences.Editor = Editor()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        private inner class Editor : SharedPreferences.Editor {
            private val updates = mutableMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) {
                    updates[key] = value
                    removals.remove(key)
                }
            }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (key != null) {
                    updates[key] = values?.toSet()
                    removals.remove(key)
                }
            }
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = value
            }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = value
            }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = value
            }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = value
            }
            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) {
                    removals += key
                    updates.remove(key)
                }
            }
            override fun clear(): SharedPreferences.Editor = apply {
                clearAll = true
                updates.clear()
                removals.clear()
            }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) data.clear()
                removals.forEach(data::remove)
                data.putAll(updates)
            }
        }
    }

    private companion object {
        fun <T> allocateStub(clazz: Class<T>): T {
            val unsafeClass = Class.forName("sun.misc.Unsafe")
            val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
            val unsafe = field.get(null)
            val allocate = unsafeClass.getMethod("allocateInstance", Class::class.java)
            @Suppress("UNCHECKED_CAST")
            return allocate.invoke(unsafe, clazz) as T
        }

        fun setField(target: Any, name: String, value: Any?) {
            val field = target.javaClass.getDeclaredField(name)
            field.isAccessible = true
            field.set(target, value)
        }
    }
}
