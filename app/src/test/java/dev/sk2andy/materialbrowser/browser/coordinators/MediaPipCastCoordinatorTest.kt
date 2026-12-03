/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.sk2andy.materialbrowser.browser.coordinators

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.view.View
import android.widget.FrameLayout
import androidx.core.view.WindowInsetsCompat
import dev.sk2andy.materialbrowser.browser.BrowserEngineScrollListener
import dev.sk2andy.materialbrowser.browser.BrowserGestureHapticFeedback
import dev.sk2andy.materialbrowser.browser.BrowserTab
import dev.sk2andy.materialbrowser.browser.FullscreenVideoHost
import dev.sk2andy.materialbrowser.browser.FullscreenVideoPlacement
import dev.sk2andy.materialbrowser.browser.GeckoViewBinding
import dev.sk2andy.materialbrowser.browser.InlineMediaPlayerMode
import dev.sk2andy.materialbrowser.browser.MediaLayoutRestorer
import dev.sk2andy.materialbrowser.browser.actions.BrowserContentTargetListener
import dev.sk2andy.materialbrowser.browser.engine.AndroidBrowserEngineSessionPort
import dev.sk2andy.materialbrowser.browser.engine.BrowserEnginePreviewCapture
import dev.sk2andy.materialbrowser.browser.engine.GeckoFindResult
import dev.sk2andy.materialbrowser.browser.engine.GeckoInlineVideoGestureHaptic
import dev.sk2andy.materialbrowser.browser.engine.GeckoInlineVideoGestureHapticPhase
import dev.sk2andy.materialbrowser.browser.engine.GeckoInlineVideoIdentity
import dev.sk2andy.materialbrowser.browser.engine.GeckoInlineVideoOpenRequest
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaCommand
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaSessionState
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaSessionStateListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoNavigationRequestListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyPolicy
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaPipCastCoordinatorTest {
    @Test
    fun `media state tracking updates playback, inline readiness, PiP eligibility, and aspect ratio`() {
        val harness = Harness()
        val tab1 = BrowserTab(id = "t1", lastAccessedAt = 1L, url = "https://video.example/watch")
        val tab2 = BrowserTab(id = "t2", lastAccessedAt = 2L, url = "https://other.example/")
        val session1 = FakeSessionPort("t1")
        harness.tabs += listOf(tab1, tab2)
        harness.sessions["t1"] = session1
        // Select tab2 during onGeckoMediaState so Uri.parse cast-candidate lookup is not triggered on tab1.
        harness.selectedTabId = "t2"

        val inlineState = GeckoMediaSessionState(
            isActive = true,
            isPlaying = true,
            isFullscreen = false,
            videoWidth = 0,
            videoHeight = 0,
            videoTrackCount = 1,
            hasInlineVideo = true,
            isInlineVideoPlaying = true,
            isInlineVideoPresented = false,
            inlineVideoWidth = 1920,
            inlineVideoHeight = 1080,
            inlineVideoDocumentNonce = "doc-1",
            inlineVideoElementNonce = "el-1",
        )
        harness.coordinator.onGeckoMediaState("t1", session1, inlineState)
        assertTrue(harness.coordinator.hasActivePlayback("t1"))
        assertTrue(harness.coordinator.hasActiveMediaState("t1"))
        assertEquals(1, harness.mediaStateNotifications)

        // Switch selection to t1 on host and verify inline readiness, PiP eligibility, and aspect ratio.
        harness.selectedTabId = "t1"
        assertTrue(harness.coordinator.canOpenInlineMediaPlayer)
        assertFalse(harness.coordinator.isPictureInPictureEligible)

        // Once inline video is presented (or fullscreen video plays), PiP becomes eligible.
        harness.selectedTabId = "t2"
        harness.coordinator.onGeckoMediaState("t1", session1, inlineState.copy(isInlineVideoPresented = true))
        harness.selectedTabId = "t1"
        assertTrue(harness.coordinator.isPictureInPictureEligible)
        val ratio = harness.coordinator.pictureInPictureAspectRatio
        assertEquals(16, ratio.width)
        assertEquals(9, ratio.height)

        // Non-Gecko landscape fullscreen detection.
        harness.usesGeckoEngine = false
        harness.selectedTabId = "t2"
        val landscapeFs = GeckoMediaSessionState(
            isActive = true,
            isPlaying = true,
            isFullscreen = true,
            videoTrackCount = 1,
            videoWidth = 1280,
            videoHeight = 720,
        )
        harness.coordinator.onGeckoMediaState("t1", session1, landscapeFs)
        harness.coordinator.onGeckoFullscreenState("t1", session1, fullscreen = true)
        harness.selectedTabId = "t1"
        assertTrue(harness.coordinator.isSelectedWebContentFullscreen)
        assertTrue(harness.coordinator.isSelectedLandscapeWebContentVideo)

        harness.coordinator.clearTabMediaState("t1")
        assertFalse(harness.coordinator.hasActiveMediaState("t1"))
        assertFalse(harness.coordinator.isTabContentFullscreen("t1"))
    }

    @Test
    fun `inline video open, cancel, generation guard, and gesture haptics work cleanly`() {
        val harness = Harness()
        val tab = BrowserTab(id = "t1", lastAccessedAt = 1L, url = "https://video.example/")
        val session = FakeSessionPort("t1")
        harness.tabs += tab
        harness.sessions["t1"] = session
        harness.selectedTabId = "t2"
        val identity = GeckoInlineVideoIdentity("doc-1", "el-1")
        val state = GeckoMediaSessionState(
            isActive = true,
            isPlaying = true,
            videoTrackCount = 1,
            hasInlineVideo = true,
            isInlineVideoPlaying = true,
            isInlineVideoPresented = false,
            inlineVideoWidth = 1280,
            inlineVideoHeight = 720,
            inlineVideoDocumentNonce = identity.documentNonce,
            inlineVideoElementNonce = identity.elementNonce,
        )
        harness.coordinator.onGeckoMediaState("t1", session, state)
        harness.selectedTabId = "t1"

        // Opening inline media player sends expected=true and locks out duplicate open while pending.
        harness.coordinator.openInlineMediaPlayer()
        assertFalse(harness.coordinator.canOpenInlineMediaPlayer)
        assertEquals(1, session.inlinePresentationCalls.size)
        assertEquals(identity to true, session.inlinePresentationCalls.single().let { it.first to it.second })

        // Cancelling before engine replies bumps generation and sends expected=false.
        val firstCallback = session.inlinePresentationCalls.single().third
        harness.coordinator.cancelPendingInlineMediaPlayerOpen()
        assertTrue(harness.coordinator.canOpenInlineMediaPlayer)
        assertEquals(2, session.inlinePresentationCalls.size)
        assertEquals(null to false, session.inlinePresentationCalls[1].let { it.first to it.second })

        // Stale callback from first open attempt is ignored (does not clear/reset again).
        firstCallback(false)
        assertEquals(2, session.inlinePresentationCalls.size)

        // Open request from stale navigation generation is ignored.
        harness.coordinator.onGeckoInlineVideoOpenRequest(
            tabId = "t1",
            session = session,
            request = GeckoInlineVideoOpenRequest(identity, navigationGeneration = 999, expected = true),
        )
        assertEquals(2, session.inlinePresentationCalls.size)

        // Valid open request triggers inline open.
        harness.coordinator.onGeckoInlineVideoOpenRequest(
            tabId = "t1",
            session = session,
            request = GeckoInlineVideoOpenRequest(identity, navigationGeneration = 1, expected = true),
        )
        assertEquals(3, session.inlinePresentationCalls.size)

        // Gesture haptic forwarding when inline video is presented.
        harness.selectedTabId = "t2"
        harness.coordinator.onGeckoMediaState("t1", session, state.copy(isInlineVideoPresented = true))
        harness.selectedTabId = "t1"
        harness.coordinator.onGeckoInlineVideoGestureHaptic(
            tabId = "t1",
            session = session,
            haptic = GeckoInlineVideoGestureHaptic(identity, 1, GeckoInlineVideoGestureHapticPhase.RubberbandStart),
        )
        harness.coordinator.onGeckoInlineVideoGestureHaptic(
            tabId = "t1",
            session = session,
            haptic = GeckoInlineVideoGestureHaptic(identity, 1, GeckoInlineVideoGestureHapticPhase.Confirm),
        )
        assertEquals(
            listOf(BrowserGestureHapticFeedback.RubberbandStart, BrowserGestureHapticFeedback.Confirm),
            harness.hapticFeedbacks,
        )
    }

    @Test
    fun `picture in picture enter, retry generation invalidation, exit, and stop lifecycle`() {
        val harness = Harness()
        val tab = BrowserTab(id = "t1", lastAccessedAt = 1L, url = "https://video.example/")
        val session = FakeSessionPort("t1")
        val frameContainer = allocateStub(StubFrameLayout::class.java)
        val view = allocateStub(StubView::class.java)
        harness.tabs += tab
        harness.sessions["t1"] = session
        harness.geckoViewBindings[frameContainer] = GeckoViewBinding("t1", session, view)
        harness.selectedTabId = "t2"

        harness.coordinator.onGeckoMediaState(
            tabId = "t1",
            session = session,
            state = GeckoMediaSessionState(
                isActive = true,
                isPlaying = true,
                isFullscreen = true,
                videoTrackCount = 1,
                videoWidth = 1920,
                videoHeight = 1080,
            ),
        )
        harness.selectedTabId = "t1"

        // Prepare for PiP sets transition pending, playback expected, presentation, and protects tab.
        harness.coordinator.prepareForPictureInPicture()
        assertTrue(harness.coordinator.isPictureInPictureTransitionPending)
        assertTrue(harness.coordinator.hasActivePictureInPictureOrTransition)
        assertFalse(harness.coordinator.shouldPauseWebViewOnPause())
        assertEquals(setOf("t1"), harness.coordinator.activeProtectedTabIds())
        assertNotNull(harness.coordinator.fullscreenVideoState)
        assertEquals(listOf(true), session.pipPlaybackExpectedCalls)

        // Enter PiP mode: clears transition pending, sets isInPictureInPicture, activates session, plays + schedules 3 retries.
        harness.coordinator.onPictureInPictureModeChanged(true)
        assertTrue(harness.coordinator.isInPictureInPicture)
        assertFalse(harness.coordinator.isPictureInPictureTransitionPending)
        assertTrue(true in session.activeCalls)
        assertEquals(listOf(true), session.pipModeChangedCalls)
        assertEquals(listOf(GeckoMediaCommand.Play), session.mediaCommands)
        assertEquals(3, harness.delayedRunnables.size)

        // Pause active media bumps retry generation so pending PiP Play retries become no-ops.
        harness.coordinator.pauseActiveMedia()
        val retryRunnables = harness.delayedRunnables.map { it.first }.toList()
        retryRunnables.forEach(Runnable::run)
        // Still only the initial Play plus Pause (no extra Play retries fired after Pause!).
        assertEquals(listOf(GeckoMediaCommand.Play, GeckoMediaCommand.Pause), session.mediaCommands)

        // Leaving PiP sets transition pending again; stopPictureInPictureMedia resets all PiP flags & presentation.
        harness.coordinator.onPictureInPictureModeChanged(false)
        assertFalse(harness.coordinator.isInPictureInPicture)
        assertTrue(harness.coordinator.isPictureInPictureTransitionPending)

        harness.coordinator.stopPictureInPictureMedia()
        assertFalse(harness.coordinator.isInPictureInPicture)
        assertFalse(harness.coordinator.isPictureInPictureTransitionPending)
        assertFalse(harness.coordinator.hasActivePictureInPictureOrTransition)
        assertTrue(harness.coordinator.shouldPauseWebViewOnPause())
        assertNull(harness.coordinator.geckoMediaPresentation)
        assertNull(harness.coordinator.fullscreenVideoState)
    }

    @Test
    fun `picture in picture transition timeout stops PiP when activity stays backgrounded`() {
        val harness = Harness()
        val tab = BrowserTab(id = "t1", lastAccessedAt = 1L, url = "https://video.example/")
        val session = FakeSessionPort("t1")
        val container = allocateStub(StubFrameLayout::class.java)
        val view = allocateStub(StubView::class.java)
        harness.tabs += tab
        harness.sessions["t1"] = session
        harness.geckoViewBindings[container] = GeckoViewBinding("t1", session, view)
        harness.selectedTabId = "t2"
        harness.coordinator.onGeckoMediaState(
            "t1",
            session,
            GeckoMediaSessionState(
                isActive = true,
                isPlaying = true,
                isFullscreen = true,
                videoTrackCount = 1,
                videoWidth = 1920,
                videoHeight = 1080,
            ),
        )
        harness.selectedTabId = "t1"
        harness.coordinator.prepareForPictureInPicture()
        harness.isActivityStarted = false

        var timedOut = false
        harness.coordinator.schedulePictureInPictureTransitionTimeout { timedOut = true }
        assertEquals(1, harness.delayedRunnables.size)
        harness.delayedRunnables.single().first.run()

        assertTrue(timedOut)
        assertFalse(harness.coordinator.isPictureInPictureTransitionPending)
    }

    @Test
    fun `playback commands and fullscreen minimize or exit behave consistently`() {
        val harness = Harness()
        val regular = BrowserTab(id = "t1", lastAccessedAt = 1L, url = "https://video.example/")
        val session = FakeSessionPort("t1")
        val container = allocateStub(StubFrameLayout::class.java)
        val view = allocateStub(StubView::class.java)
        harness.tabs += regular
        harness.sessions["t1"] = session
        harness.geckoViewBindings[container] = GeckoViewBinding("t1", session, view)
        harness.selectedTabId = "t2"
        harness.coordinator.onGeckoMediaState(
            "t1",
            session,
            GeckoMediaSessionState(
                isActive = true,
                isPlaying = false,
                isFullscreen = true,
                videoTrackCount = 1,
                videoWidth = 1920,
                videoHeight = 1080,
            ),
        )
        harness.selectedTabId = "t1"

        harness.coordinator.playActiveMedia()
        harness.coordinator.pauseActiveMedia()
        harness.coordinator.stopActiveMedia()
        harness.coordinator.seekActiveMedia(-500L)
        harness.coordinator.seekActiveMedia(12_345L)

        assertEquals(
            listOf(GeckoMediaCommand.Play, GeckoMediaCommand.Pause, GeckoMediaCommand.Stop),
            session.mediaCommands,
        )
        assertEquals(listOf(0L, 12_345L), session.seekPositions)

        // Fullscreen state + minimize switches host to Overlay; exitFullscreenVideo exits & clears.
        harness.coordinator.onGeckoFullscreenState("t1", session, fullscreen = true)
        assertEquals(FullscreenVideoHost.BrowserViewport, harness.coordinator.fullscreenVideoState?.host)
        assertEquals(FullscreenVideoPlacement.Expanded, harness.coordinator.fullscreenVideoPlacement(false))

        harness.coordinator.minimizeFullscreenVideo()
        assertEquals(FullscreenVideoHost.Overlay, harness.coordinator.fullscreenVideoState?.host)
        assertEquals(FullscreenVideoPlacement.MiniPlayer, harness.coordinator.fullscreenVideoPlacement(false))

        harness.coordinator.exitFullscreenVideo()
        assertEquals(1, session.exitFullscreenCalls)
        assertNull(harness.coordinator.fullscreenVideoState)

        harness.coordinator.onDestroy()
        assertNull(harness.coordinator.castMediaCandidate)
    }

    @Test
    fun `clearTabMediaState resets PiP state and SystemWebView tab switches update Cast and Media3`() {
        val harness = Harness()
        harness.usesGeckoEngine = false
        val tab1 = BrowserTab(id = "t1", lastAccessedAt = 1L, url = "https://video.example/1")
        val tab2 = BrowserTab(id = "t2", lastAccessedAt = 2L, url = "https://video.example/2")
        val session1 = FakeSessionPort("t1")
        val container = allocateStub(StubFrameLayout::class.java)
        val view = allocateStub(StubView::class.java)
        harness.tabs += listOf(tab1, tab2)
        harness.sessions["t1"] = session1
        harness.geckoViewBindings[container] = GeckoViewBinding("t1", session1, view)
        harness.selectedTabId = "t1"
        harness.coordinator.onGeckoMediaState(
            "t1",
            session1,
            GeckoMediaSessionState(
                isActive = true,
                isPlaying = true,
                isFullscreen = true,
                videoTrackCount = 1,
                videoWidth = 1920,
                videoHeight = 1080,
                sourceUrl = "https://cdn.example/clip.mp4",
            ),
        )
        assertNotNull(harness.coordinator.castMediaCandidate)

        val notificationsBefore = harness.mediaStateNotifications
        harness.selectedTabId = "t2"
        harness.coordinator.onSelectedTabChanged("t2")
        assertNull(harness.coordinator.castMediaCandidate)
        assertTrue(harness.mediaStateNotifications > notificationsBefore)

        // Closing the PiP owner tab resets all PiP transition/mode flags.
        harness.usesGeckoEngine = true
        harness.selectedTabId = "t1"
        harness.coordinator.prepareForPictureInPicture()
        harness.coordinator.onPictureInPictureModeChanged(true)
        assertTrue(harness.coordinator.isInPictureInPicture)

        harness.coordinator.clearTabMediaState("t1")
        assertFalse(harness.coordinator.isInPictureInPicture)
        assertFalse(harness.coordinator.isPictureInPictureTransitionPending)
        assertFalse(harness.coordinator.hasActivePictureInPictureOrTransition)
    }

    @Test
    fun `completePictureInPictureReturn finishes synchronously under synchronous frames`() {
        val harness = Harness()
        val tab = BrowserTab(id = "t1", lastAccessedAt = 1L, url = "https://video.example/")
        val session = FakeSessionPort("t1")
        val container = allocateStub(StubFrameLayout::class.java)
        val view = allocateStub(StubView::class.java)
        harness.tabs += tab
        harness.sessions["t1"] = session
        harness.geckoViewBindings[container] = GeckoViewBinding("t1", session, view)
        harness.selectedTabId = "t1"
        harness.coordinator.onGeckoMediaState(
            "t1",
            session,
            GeckoMediaSessionState(
                isActive = true,
                isPlaying = true,
                isFullscreen = true,
                videoTrackCount = 1,
                videoWidth = 1920,
                videoHeight = 1080,
            ),
        )
        harness.coordinator.prepareForPictureInPicture()
        harness.coordinator.onPictureInPictureModeChanged(true)
        harness.coordinator.onPictureInPictureModeChanged(false)
        assertTrue(harness.coordinator.isPictureInPictureTransitionPending)

        var restoredCallback = 0
        harness.coordinator.completePictureInPictureReturn { restoredCallback++ }
        assertEquals(1, restoredCallback)
        assertEquals(1, session.restorePictureInPicturePresentationCalls)
        assertFalse(harness.coordinator.isPictureInPictureTransitionPending)
    }

    private class Harness {
        val tabs = mutableListOf<BrowserTab>()
        val sessions = mutableMapOf<String, FakeSessionPort>()
        val geckoViewBindings = mutableMapOf<FrameLayout, GeckoViewBinding>()
        val delayedRunnables = mutableListOf<Pair<Runnable, Long>>()
        val hapticFeedbacks = mutableListOf<BrowserGestureHapticFeedback>()
        var mediaStateNotifications = 0
        var selectedTabId = ""
        var usesGeckoEngine = true
        var isActivityStarted = true
        var isActivityResumed = true

        val host = object : MediaPipCastCoordinator.Host {
            override val selectedTabId: String get() = this@Harness.selectedTabId
            override val selectedTab: BrowserTab get() = tab(selectedTabId) ?: tabs.first()
            override val lockedProfileIds: Set<String> = emptySet()
            override val isActivityResumed: Boolean get() = this@Harness.isActivityResumed
            override val isActivityStarted: Boolean get() = this@Harness.isActivityStarted
            override val isDestroyed: Boolean = false
            override val isAppDataTransferActive: Boolean = false
            override val hasExternalLinkPreview: Boolean = false
            override val isActiveProfileLocked: Boolean = false
            override val usesGeckoEngine: Boolean get() = this@Harness.usesGeckoEngine
            override val isInlineMediaPlayerSupported: Boolean = true
            override val inlineMediaPlayerMode: InlineMediaPlayerMode = InlineMediaPlayerMode.Default
            override val isWindowInPictureInPictureMode: Boolean = false
            override val lastWindowInsets: WindowInsetsCompat? = null
            override val geckoViewBindings: MutableMap<FrameLayout, GeckoViewBinding>
                get() = this@Harness.geckoViewBindings

            override fun tab(tabId: String): BrowserTab? = tabs.firstOrNull { it.id == tabId }
            override fun engineSession(tabId: String): AndroidBrowserEngineSessionPort? = sessions[tabId]
            override fun navigationGeneration(tabId: String): Int = 1
            override fun selectTab(tabId: String) {
                this@Harness.selectedTabId = tabId
            }
            override fun requestProfileSelection(profileId: String, onComplete: (Boolean) -> Unit) = onComplete(true)
            override fun releaseGeckoView(session: AndroidBrowserEngineSessionPort, view: View) = Unit
            override fun dispatchCurrentWindowInsets(view: View, tabId: String, isInsideSafeDrawingHost: Boolean) = Unit
            override fun applyWindowInsetsForTab(tabId: String, safeDrawingPresentationView: View?) = Unit
            override fun updatePrivacyPolicy(
                tabId: String,
                session: AndroidBrowserEngineSessionPort,
                onReady: () -> Unit,
            ) = onReady()
            override fun onWebContentFullscreenChanged(fullscreen: Boolean) = Unit
            override fun onMediaStateChanged() {
                mediaStateNotifications++
            }
            override fun onInlineVideoGestureHaptic(feedback: BrowserGestureHapticFeedback) {
                hapticFeedbacks += feedback
            }
            override fun scheduleResidentSessionTrim() = Unit
            override fun postOnWindowAnimation(block: () -> Unit) = block()
            override fun postDelayed(runnable: Runnable, delayMillis: Long) {
                delayedRunnables += runnable to delayMillis
            }
            override fun removeCallbacks(runnable: Runnable) {
                delayedRunnables.removeAll { it.first === runnable }
            }
            override fun bumpEngineViewRevision() = Unit
        }

        private val fakeFrames = object : MediaLayoutRestorer.Frames<View> {
            override fun requestApplyInsets(view: View) = Unit
            override fun requestLayout(view: View) = Unit
            override fun postOnAnimation(view: View, block: () -> Unit) = block()
            override fun postOnWindowAnimation(block: () -> Unit) = block()
            override fun isInsetReady(view: View): Boolean = true
            override fun postDelayed(task: Runnable, delayMillis: Long) = Unit
            override fun removeCallbacks(task: Runnable) = Unit
        }

        val coordinator = MediaPipCastCoordinator(host = host, mediaLayoutFrames = fakeFrames)
    }

    private class FakeSessionPort(override val tabId: String) : AndroidBrowserEngineSessionPort {
        val activeCalls = mutableListOf<Boolean>()
        val mediaCommands = mutableListOf<GeckoMediaCommand>()
        val seekPositions = mutableListOf<Long>()
        val pipPlaybackExpectedCalls = mutableListOf<Boolean>()
        val pipModeChangedCalls = mutableListOf<Boolean>()
        val inlinePresentationCalls = mutableListOf<Triple<GeckoInlineVideoIdentity?, Boolean, (Boolean) -> Unit>>()
        var exitFullscreenCalls = 0
        var restorePictureInPicturePresentationResult = true
        var restorePictureInPicturePresentationCalls = 0

        override fun execute(command: BrowserEngineCommand) = Unit
        override fun setActive(active: Boolean) {
            activeCalls += active
        }
        override fun setMediaStateListener(listener: GeckoMediaSessionStateListener?) = Unit
        override fun setScrollListener(listener: BrowserEngineScrollListener?) = Unit
        override fun setContentTargetListener(listener: BrowserContentTargetListener?) = Unit
        override fun setNavigationRequestListener(listener: GeckoNavigationRequestListener?) = Unit
        override fun setVideoAutoplayBlocked(blocked: Boolean) = Unit
        override fun setAudioMuted(muted: Boolean) = Unit
        override fun executeMediaCommand(command: GeckoMediaCommand) {
            mediaCommands += command
        }
        override fun seekMedia(positionMillis: Long) {
            seekPositions += positionMillis
        }
        override fun notifyPictureInPictureModeChanged(inPictureInPicture: Boolean) {
            pipModeChangedCalls += inPictureInPicture
        }
        override fun setPictureInPicturePlaybackExpected(expected: Boolean) {
            pipPlaybackExpectedCalls += expected
        }
        override fun restorePictureInPicturePresentation(onResult: (Boolean) -> Unit) {
            restorePictureInPicturePresentationCalls++
            onResult(restorePictureInPicturePresentationResult)
        }
        override fun setInlineVideoPresentation(
            identity: GeckoInlineVideoIdentity?,
            expected: Boolean,
            onResult: (Boolean) -> Unit,
        ) {
            inlinePresentationCalls += Triple(identity, expected, onResult)
        }
        override fun exitFullscreen() {
            exitFullscreenCalls++
        }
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

    private open class StubContext : ContextWrapper(null)

    private open class StubView : View(allocateStub(StubContext::class.java))

    private open class StubFrameLayout : FrameLayout(allocateStub(StubContext::class.java))

    private companion object {
        fun <T> allocateStub(clazz: Class<T>): T {
            val unsafeClass = Class.forName("sun.misc.Unsafe")
            val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
            val unsafe = field.get(null)
            val allocate = unsafeClass.getMethod("allocateInstance", Class::class.java)
            @Suppress("UNCHECKED_CAST")
            return allocate.invoke(unsafe, clazz) as T
        }
    }
}
