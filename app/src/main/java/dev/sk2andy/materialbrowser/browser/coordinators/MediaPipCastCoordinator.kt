/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.sk2andy.materialbrowser.browser.coordinators

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import dev.sk2andy.materialbrowser.browser.BrowserGestureHapticFeedback
import dev.sk2andy.materialbrowser.browser.BrowserMediaKind
import dev.sk2andy.materialbrowser.browser.BrowserMediaState
import dev.sk2andy.materialbrowser.browser.BrowserTab
import dev.sk2andy.materialbrowser.browser.BrowserViewportRect
import dev.sk2andy.materialbrowser.browser.FullscreenVideoAspectRatio
import dev.sk2andy.materialbrowser.browser.FullscreenVideoBounds
import dev.sk2andy.materialbrowser.browser.FullscreenVideoHost
import dev.sk2andy.materialbrowser.browser.FullscreenVideoPlacement
import dev.sk2andy.materialbrowser.browser.FullscreenVideoRules
import dev.sk2andy.materialbrowser.browser.FullscreenVideoSource
import dev.sk2andy.materialbrowser.browser.FullscreenVideoState
import dev.sk2andy.materialbrowser.browser.GeckoMediaPlaybackCommand
import dev.sk2andy.materialbrowser.browser.GeckoMediaPlaybackOwner
import dev.sk2andy.materialbrowser.browser.GeckoMediaPlaybackPublication
import dev.sk2andy.materialbrowser.browser.GeckoMediaPresentation
import dev.sk2andy.materialbrowser.browser.GeckoMediaSessionIdentityRegistry
import dev.sk2andy.materialbrowser.browser.GeckoViewBinding
import dev.sk2andy.materialbrowser.browser.InlineMediaPlayerMode
import dev.sk2andy.materialbrowser.browser.InlineMediaPlayerModeRules
import dev.sk2andy.materialbrowser.browser.InlineVideoGestureHapticOwner
import dev.sk2andy.materialbrowser.browser.Media3Ownership
import dev.sk2andy.materialbrowser.browser.MediaLayoutRestorer
import dev.sk2andy.materialbrowser.browser.PendingMediaLayoutRestoration
import dev.sk2andy.materialbrowser.browser.cast.CastMediaCandidate
import dev.sk2andy.materialbrowser.browser.cast.CastMediaIdentity
import dev.sk2andy.materialbrowser.browser.cast.CastMediaRules
import dev.sk2andy.materialbrowser.browser.integration.BrowserUriPolicy
import java.net.URI
import dev.sk2andy.materialbrowser.browser.engine.AndroidBrowserEngineSessionPort
import dev.sk2andy.materialbrowser.browser.engine.GeckoInlineVideoGestureHaptic
import dev.sk2andy.materialbrowser.browser.engine.GeckoInlineVideoGestureHapticPhase
import dev.sk2andy.materialbrowser.browser.engine.GeckoInlineVideoGestureHapticRules
import dev.sk2andy.materialbrowser.browser.engine.GeckoInlineVideoIdentity
import dev.sk2andy.materialbrowser.browser.engine.GeckoInlineVideoOpenRequest
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaCommand
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaSessionState
import dev.sk2andy.materialbrowser.browser.engine.GeckoPictureInPictureRules
import dev.sk2andy.materialbrowser.browser.removeFromParentWithoutFocusHandoff

/**
 * Coordinates fullscreen video, inline media player presentation, Picture-in-Picture transitions,
 * Media3 system playback ownership, Cast media candidates, and inline video gesture haptics.
 */
internal class MediaPipCastCoordinator(
    private val host: Host,
    mediaLayoutFrames: MediaLayoutRestorer.Frames<View>? = null,
) {
    interface Host {
        val selectedTabId: String
        val selectedTab: BrowserTab
        val lockedProfileIds: Set<String>
        val isActivityResumed: Boolean
        val isActivityStarted: Boolean
        val isDestroyed: Boolean
        val isAppDataTransferActive: Boolean
        val hasExternalLinkPreview: Boolean
        val isActiveProfileLocked: Boolean
        val usesGeckoEngine: Boolean
        val isInlineMediaPlayerSupported: Boolean
        val inlineMediaPlayerMode: InlineMediaPlayerMode
        val isWindowInPictureInPictureMode: Boolean
        val lastWindowInsets: WindowInsetsCompat?
        val geckoViewBindings: MutableMap<FrameLayout, GeckoViewBinding>

        fun tab(tabId: String): BrowserTab?
        fun engineSession(tabId: String): AndroidBrowserEngineSessionPort?
        fun navigationGeneration(tabId: String): Int?
        fun selectTab(tabId: String)
        fun requestProfileSelection(profileId: String, onComplete: (Boolean) -> Unit)
        fun releaseGeckoView(session: AndroidBrowserEngineSessionPort, view: View)
        fun dispatchCurrentWindowInsets(view: View, tabId: String, isInsideSafeDrawingHost: Boolean = false)
        fun applyWindowInsetsForTab(tabId: String, safeDrawingPresentationView: View?)
        fun updatePrivacyPolicy(tabId: String, session: AndroidBrowserEngineSessionPort, onReady: () -> Unit)
        fun onWebContentFullscreenChanged(fullscreen: Boolean)
        fun onMediaStateChanged()
        fun onInlineVideoGestureHaptic(feedback: BrowserGestureHapticFeedback)
        fun scheduleResidentSessionTrim()
        fun postOnWindowAnimation(block: () -> Unit)
        fun postDelayed(runnable: Runnable, delayMillis: Long)
        fun removeCallbacks(runnable: Runnable)
        fun bumpEngineViewRevision()
    }

    var fullscreenVideoState by mutableStateOf<FullscreenVideoState?>(null)
        private set

    var castMediaCandidate by mutableStateOf<CastMediaCandidate?>(null)
        private set

    private var inlineMediaPlayerOpenPending by mutableStateOf(false)
    private var inlineMediaPlayerOpenGeneration = 0L
    private var inlineMediaPlayerOpenSession: AndroidBrowserEngineSessionPort? = null

    private val geckoMediaStates = mutableStateMapOf<String, GeckoMediaSessionState>()
    private val inlineMediaPlayerReadyTabIds = mutableStateMapOf<String, Unit>()
    private val browserEngineContentFullscreenTabIds = mutableStateMapOf<String, Unit>()
    private val browserEngineMediaSessionIds = GeckoMediaSessionIdentityRegistry()

    private var fullscreenVideoSourceRevision = 0
    var geckoMediaPresentation: GeckoMediaPresentation? = null
        private set
    private var fullscreenVideoInsideSafeDrawingHost = false

    private var pictureInPictureTransitionPending = false
    private var pictureInPictureTransitionGeneration = 0
    private var pictureInPicturePlaybackRetryGeneration = 0
    private var pictureInPictureOwnerTabId: String? = null
    private var pictureInPictureCompositorSession: AndroidBrowserEngineSessionPort? = null
    private var pictureInPicturePlaybackExpected = false
    var isInPictureInPicture = false
        private set

    private var inlineVideoGestureHapticOwner: InlineVideoGestureHapticOwner? = null

    private val layoutFrames: MediaLayoutRestorer.Frames<View> =
        mediaLayoutFrames ?: object : MediaLayoutRestorer.Frames<View> {
            override fun requestApplyInsets(view: View) = ViewCompat.requestApplyInsets(view)
            override fun requestLayout(view: View) {
                ViewCompat.requestApplyInsets(view)
                view.requestLayout()
                view.invalidate()
                (view.parent as? View)?.let { parent ->
                    parent.requestLayout()
                    parent.invalidate()
                }
            }
            override fun postOnAnimation(view: View, block: () -> Unit) = view.postOnAnimation(block)
            override fun postOnWindowAnimation(block: () -> Unit) = host.postOnWindowAnimation(block)
            override fun isInsetReady(view: View): Boolean {
                val insets = ViewCompat.getRootWindowInsets(view) ?: host.lastWindowInsets ?: return false
                return FullscreenVideoRules.isMediaLayoutRestorationInsetReady(
                    isImeVisible = insets.isVisible(WindowInsetsCompat.Type.ime()),
                    isStatusBarVisible = insets.isVisible(WindowInsetsCompat.Type.statusBars()),
                    statusBarTopInset = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top,
                )
            }
            override fun postDelayed(task: Runnable, delayMillis: Long) =
                host.postDelayed(task, delayMillis)
            override fun removeCallbacks(task: Runnable) = host.removeCallbacks(task)
        }

    private val mediaLayout = MediaLayoutRestorer(layoutFrames)

    val pendingMediaLayoutRestoration: PendingMediaLayoutRestoration<View>?
        get() = mediaLayout.pending

    val isMediaLayoutRestorationPending: Boolean
        get() = mediaLayout.isPending

    private val media3Ownership = Media3Ownership(
        object : Media3Ownership.Host {
            override val pictureInPictureTabId: String?
                get() = pictureInPictureOwnerTabId
                    ?.takeIf { isInPictureInPicture || pictureInPictureTransitionPending }
            override val selectedTabId: String get() = host.selectedTabId
            override val lockedProfileIds: Set<String> get() = host.lockedProfileIds
            override val isAppDataTransferActive: Boolean get() = host.isAppDataTransferActive
            override fun tab(tabId: String): BrowserTab? = host.tab(tabId)
            override fun ownerFor(tabId: String): GeckoMediaPlaybackOwner? = media3OwnerFor(tabId)
            override fun activeMediaState(tabId: String): GeckoMediaSessionState? =
                geckoMediaStates[tabId]?.takeIf(GeckoMediaSessionState::isActive)
            override fun systemMediaState(
                tabId: String,
                state: GeckoMediaSessionState,
            ): BrowserMediaState? = geckoMediaStateForSystem(tabId, state)
            override fun notifyMediaStateChanged() = this@MediaPipCastCoordinator.notifyMediaStateChanged()
        },
    )

    val canMinimizeFullscreenVideo: Boolean
        get() = presentationIsPrivate() == false

    val isInlineMediaPlayerPresented: Boolean
        get() = geckoMediaStates[host.selectedTabId]?.isInlineVideoPresented == true

    val isSelectedWebContentFullscreen: Boolean
        get() = host.selectedTabId in browserEngineContentFullscreenTabIds

    val isSelectedLandscapeWebContentVideo: Boolean
        get() {
            if (host.usesGeckoEngine || !isSelectedWebContentFullscreen) return false
            val media = geckoMediaStates[host.selectedTabId] ?: return false
            return media.isActive &&
                media.isFullscreen &&
                media.videoTrackCount > 0 &&
                media.videoWidth > media.videoHeight
        }

    val isPictureInPictureEligible: Boolean
        get() = host.usesGeckoEngine && GeckoPictureInPictureRules.isEligible(
            state = geckoMediaStates[host.selectedTabId],
            isPrivate = host.selectedTab.isIncognito,
            isSelectedTab = true,
        )

    private val canStartInlineMediaPlayer: Boolean
        get() {
            val presentation = geckoMediaPresentation
            val compatibleFullscreenPresentation = presentation != null &&
                presentation.tabId == host.selectedTabId &&
                presentation.inlineVideoIdentity == null &&
                host.selectedTabId in browserEngineContentFullscreenTabIds
            return host.isInlineMediaPlayerSupported &&
                !inlineMediaPlayerOpenPending &&
                (presentation == null || compatibleFullscreenPresentation) &&
                host.isActivityResumed &&
                !host.hasExternalLinkPreview &&
                !host.isActiveProfileLocked &&
                !host.selectedTab.isIncognito &&
                geckoMediaStates[host.selectedTabId]?.isInlineVideoPresented != true
        }

    val canOpenInlineMediaPlayer: Boolean
        get() = canStartInlineMediaPlayer &&
            host.selectedTabId in inlineMediaPlayerReadyTabIds

    val pictureInPictureAspectRatio: FullscreenVideoAspectRatio
        get() {
            val mediaTabId = pictureInPictureOwnerTabId ?: host.selectedTabId
            val state = geckoMediaStates[mediaTabId]
            val usesFullscreenMetadata = GeckoPictureInPictureRules.isFullscreenVideo(state)
            return FullscreenVideoRules.pictureInPictureAspectRatio(
                videoWidth = if (usesFullscreenMetadata) {
                    state?.videoWidth ?: 0
                } else {
                    state?.inlineVideoWidth ?: 0
                },
                videoHeight = if (usesFullscreenMetadata) {
                    state?.videoHeight ?: 0
                } else {
                    state?.inlineVideoHeight ?: 0
                },
            )
        }

    val systemMediaState: BrowserMediaState?
        get() = geckoSystemMediaState()?.takeUnless { media ->
            host.tab(media.tabId)
                ?.profileId
                ?.let(host.lockedProfileIds::contains) == true
        }

    val hasActivePictureInPictureOrTransition: Boolean
        get() = isInPictureInPicture || pictureInPictureTransitionPending

    val isPictureInPictureTransitionPending: Boolean
        get() = pictureInPictureTransitionPending

    fun isTabContentFullscreen(tabId: String): Boolean = tabId in browserEngineContentFullscreenTabIds

    fun isFullscreenVideoInsideSafeDrawingHost(view: View): Boolean =
        fullscreenVideoInsideSafeDrawingHost && geckoMediaPresentation?.view === view

    fun hasActivePlayback(tabId: String): Boolean = geckoMediaStates[tabId]?.isPlaying == true

    fun hasActiveMediaState(tabId: String): Boolean = geckoMediaStates[tabId]?.isActive == true

    fun activeProtectedTabIds(): Set<String> = buildSet {
        geckoMediaPresentation?.tabId?.let(::add)
        pictureInPictureOwnerTabId?.let(::add)
    }

    fun shouldPauseWebViewOnPause(): Boolean =
        geckoMediaPresentation == null && !pictureInPictureTransitionPending && !isInPictureInPicture

    fun media3Publication(traceSource: String): GeckoMediaPlaybackPublication? =
        media3Ownership.publication(traceSource)

    fun consumeMedia3PictureInPictureRestore(): Boolean =
        media3Ownership.consumePictureInPictureRestore()

    fun consumeMedia3NavigationReplace(): Boolean =
        media3Ownership.consumeNavigationReplace()

    fun executeMedia3Command(
        owner: GeckoMediaPlaybackOwner,
        command: GeckoMediaPlaybackCommand,
    ) {
        if (!media3Ownership.acceptsCommand(owner)) return
        val state = geckoMediaStates[owner.tabId]?.takeIf(GeckoMediaSessionState::isActive) ?: return
        val session = host.engineSession(owner.tabId) ?: return
        when (command) {
            GeckoMediaPlaybackCommand.Play -> {
                if (pictureInPictureOwnerTabId == owner.tabId && isInPictureInPicture) {
                    pictureInPicturePlaybackExpected = true
                    resumePictureInPicturePlayback()
                } else {
                    session.executeMediaCommand(GeckoMediaCommand.Play)
                }
            }

            GeckoMediaPlaybackCommand.Pause -> {
                pictureInPicturePlaybackExpected = false
                pictureInPicturePlaybackRetryGeneration++
                session.setPictureInPicturePlaybackExpected(false)
                session.executeMediaCommand(GeckoMediaCommand.Pause)
            }

            GeckoMediaPlaybackCommand.Stop -> {
                pictureInPicturePlaybackExpected = false
                pictureInPicturePlaybackRetryGeneration++
                session.setPictureInPicturePlaybackExpected(false)
                session.executeMediaCommand(GeckoMediaCommand.Stop)
            }

            is GeckoMediaPlaybackCommand.Seek -> state.durationMillis?.let { duration ->
                session.seekMedia(command.positionMillis.coerceIn(0L, duration))
            }
        }
    }

    fun invalidateMedia3OwnerFor(
        tabId: String,
        replaceForNavigation: Boolean = false,
    ) = media3Ownership.invalidate(tabId, replaceForNavigation)

    fun removeSessionIdentity(session: AndroidBrowserEngineSessionPort) {
        browserEngineMediaSessionIds.remove(session)
    }

    fun startMediaLayoutRestoration() {
        mediaLayout.start()
    }

    fun cancelMediaLayoutRestoration() {
        mediaLayout.cancel()
    }

    fun fullscreenVideoPlacement(videoOnlyPresentation: Boolean): FullscreenVideoPlacement? =
        FullscreenVideoRules.placement(
            sessionTabId = fullscreenVideoState?.tabId,
            selectedTabId = host.selectedTabId,
            minimizedByUser = fullscreenVideoState?.minimizedByUser == true,
            videoOnlyPresentation = videoOnlyPresentation,
        )

    fun attachFullscreenVideoView(
        container: FrameLayout,
        isInsideSafeDrawingHost: Boolean = false,
    ) {
        val presentation = geckoMediaPresentation ?: return
        val bindingEntry = host.geckoViewBindings.entries.firstOrNull { (_, binding) ->
            binding.tabId == presentation.tabId &&
                binding.session === presentation.session &&
                binding.view === presentation.view
        }
        if (
            host.engineSession(presentation.tabId) !== presentation.session ||
            bindingEntry == null
        ) {
            clearGeckoMediaPresentation()
            return
        }
        fullscreenVideoInsideSafeDrawingHost = isInsideSafeDrawingHost
        val videoView = presentation.view
        if (videoView.parent === container && container.childCount == 1) {
            host.dispatchCurrentWindowInsets(
                view = videoView,
                tabId = presentation.tabId,
                isInsideSafeDrawingHost = isInsideSafeDrawingHost,
            )
            return
        }
        videoView.removeFromParentWithoutFocusHandoff()
        host.geckoViewBindings.remove(bindingEntry.key)
        container.removeAllViews()
        container.addView(
            videoView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        host.geckoViewBindings[container] = bindingEntry.value
        host.bumpEngineViewRevision()
        host.dispatchCurrentWindowInsets(
            view = videoView,
            tabId = presentation.tabId,
            isInsideSafeDrawingHost = isInsideSafeDrawingHost,
        )
    }

    fun detachFullscreenVideoView(container: FrameLayout) {
        container.removeAllViews()
        if (host.geckoViewBindings[container]?.view === geckoMediaPresentation?.view) {
            host.bumpEngineViewRevision()
        }
    }

    fun minimizeFullscreenVideo() {
        if (presentationIsPrivate() != false) return
        geckoMediaPresentation?.let { presentation ->
            presentation.minimizedByUser = true
            fullscreenVideoInsideSafeDrawingHost = true
        }
        publishFullscreenVideoState()
    }

    fun expandFullscreenVideo() {
        val tabId = presentationTabId() ?: return
        val tab = host.tab(tabId) ?: return clearGeckoMediaPresentation()
        if (tab.profileId != host.selectedTab.profileId || tab.profileId in host.lockedProfileIds) {
            host.requestProfileSelection(tab.profileId) { selected ->
                if (selected) expandFullscreenVideo()
            }
            return
        }
        geckoMediaPresentation?.minimizedByUser = false
        fullscreenVideoInsideSafeDrawingHost = false
        host.selectTab(tab.id)
        publishFullscreenVideoState()
    }

    fun exitFullscreenVideo() {
        val presentation = geckoMediaPresentation
        notifyGeckoPictureInPictureModeChanged(false)
        pictureInPictureTransitionGeneration++
        pictureInPicturePlaybackRetryGeneration++
        pictureInPictureTransitionPending = false
        pictureInPictureOwnerTabId = null
        pictureInPicturePlaybackExpected = false
        if (
            presentation?.inlineVideoIdentity != null &&
            presentation.tabId in browserEngineContentFullscreenTabIds
        ) {
            presentation.session.exitFullscreen()
            return
        }
        if (presentation?.inlineVideoIdentity == null) {
            presentationTabId()?.let(host::engineSession)?.exitFullscreen()
        }
        clearGeckoMediaPresentation()
    }

    fun exitSelectedWebContentFullscreen(): Boolean {
        val tabId = host.selectedTabId
        if (tabId !in browserEngineContentFullscreenTabIds) return false
        val session = host.engineSession(tabId) ?: return false
        if (!isInPictureInPicture && pictureInPictureOwnerTabId == tabId) {
            session.setPictureInPicturePlaybackExpected(false)
            pictureInPictureTransitionGeneration++
            pictureInPicturePlaybackRetryGeneration++
            pictureInPictureTransitionPending = false
            pictureInPictureOwnerTabId = null
            pictureInPicturePlaybackExpected = false
        }
        session.exitFullscreen()
        return true
    }

    fun openInlineMediaPlayer(requestedIdentity: GeckoInlineVideoIdentity? = null) {
        if (
            !canStartInlineMediaPlayer ||
            (requestedIdentity == null && !canOpenInlineMediaPlayer)
        ) {
            return
        }
        val tab = host.selectedTab
        val session = host.engineSession(tab.id) ?: return
        val identity = requestedIdentity ?: geckoMediaStates[tab.id]?.inlineVideoIdentity() ?: return
        val navigationGeneration = host.navigationGeneration(tab.id) ?: return
        inlineMediaPlayerOpenGeneration += 1
        val openGeneration = inlineMediaPlayerOpenGeneration
        inlineMediaPlayerOpenPending = true
        inlineMediaPlayerOpenSession = session
        session.setInlineVideoPresentation(
            identity = identity,
            expected = true,
        ) { accepted ->
            if (inlineMediaPlayerOpenGeneration != openGeneration) {
                return@setInlineVideoPresentation
            }
            inlineMediaPlayerOpenPending = false
            inlineMediaPlayerOpenSession = null
            val presentation = geckoMediaPresentation
            val compatibleFullscreenPresentation = presentation != null &&
                presentation.tabId == tab.id &&
                presentation.inlineVideoIdentity == null &&
                tab.id in browserEngineContentFullscreenTabIds
            val compatibleInlinePresentation = presentation != null &&
                presentation.tabId == tab.id &&
                presentation.session === session &&
                presentation.inlineVideoIdentity == identity
            val stillCurrent = accepted &&
                host.selectedTabId == tab.id &&
                host.engineSession(tab.id) === session &&
                host.navigationGeneration(tab.id) == navigationGeneration &&
                host.isInlineMediaPlayerSupported &&
                (
                    presentation == null ||
                        compatibleFullscreenPresentation ||
                        compatibleInlinePresentation
                    ) &&
                host.isActivityResumed &&
                !host.hasExternalLinkPreview &&
                !host.isActiveProfileLocked &&
                !tab.isIncognito
            if (!stillCurrent) {
                session.setInlineVideoPresentation(
                    identity = null,
                    expected = false,
                    onResult = {},
                )
            }
        }
    }

    fun cancelPendingInlineMediaPlayerOpen(session: AndroidBrowserEngineSessionPort? = null) {
        if (!inlineMediaPlayerOpenPending) return
        val pendingSession = inlineMediaPlayerOpenSession ?: return
        if (session != null && pendingSession !== session) return
        inlineMediaPlayerOpenGeneration += 1
        inlineMediaPlayerOpenPending = false
        inlineMediaPlayerOpenSession = null
        pendingSession.setInlineVideoPresentation(
            identity = null,
            expected = false,
            onResult = {},
        )
    }

    fun prepareForPictureInPicture(onPrepared: ((FullscreenVideoBounds?) -> Unit)? = null) {
        fun rejectPreparation() {
            onPrepared?.invoke(null)
        }
        if (!host.usesGeckoEngine) return rejectPreparation()
        val tab = host.tab(host.selectedTabId) ?: return rejectPreparation()
        val mediaState = geckoMediaStates[tab.id]
        if (
            !GeckoPictureInPictureRules.isEligible(
                state = mediaState,
                isPrivate = tab.isIncognito,
                isSelectedTab = true,
            )
        ) return rejectPreparation()
        val session = host.engineSession(tab.id) ?: return rejectPreparation()
        val binding = host.geckoViewBindings.values.firstOrNull { candidate ->
            candidate.tabId == tab.id && candidate.session === session
        } ?: return rejectPreparation()
        val current = geckoMediaPresentation
        if (current == null) {
            val inlineVideoIdentity = mediaState
                ?.takeIf { state ->
                    state.isInlineVideoPresented &&
                        !GeckoPictureInPictureRules.isFullscreenVideo(state)
                }
                ?.inlineVideoIdentity()
            fullscreenVideoInsideSafeDrawingHost = false
            geckoMediaPresentation = GeckoMediaPresentation(
                tabId = tab.id,
                session = session,
                view = binding.view,
                inlineVideoIdentity = inlineVideoIdentity,
                minimizedByUser = false,
            )
            publishFullscreenVideoState()
        } else if (
            current.tabId != tab.id ||
            current.session !== session ||
            current.view !== binding.view
        ) {
            return rejectPreparation()
        }
        val presentation = geckoMediaPresentation ?: return rejectPreparation()
        mediaLayout.cancel()
        if (!pictureInPictureTransitionPending && !isInPictureInPicture) {
            pictureInPictureTransitionGeneration++
        }
        pictureInPicturePlaybackExpected =
            GeckoPictureInPictureRules.playbackExpectedDuringTransition(
                currentExpected = pictureInPicturePlaybackExpected,
                transitionPending = pictureInPictureTransitionPending,
                inPictureInPicture = isInPictureInPicture,
                mediaIsPlaying = if (presentation.inlineVideoIdentity != null) {
                    mediaState?.isInlineVideoPlaying == true
                } else {
                    mediaState?.isPlaying == true
                },
            )
        pictureInPictureTransitionPending = true
        pictureInPictureOwnerTabId = tab.id
        session.setPictureInPicturePlaybackExpected(pictureInPicturePlaybackExpected)
        val callback = onPrepared ?: return
        val inlineIdentity = presentation.inlineVideoIdentity
        val navigationGeneration = host.navigationGeneration(tab.id)
        fun preparationIsCurrent(): Boolean =
            host.selectedTabId == tab.id &&
                !tab.isIncognito &&
                host.navigationGeneration(tab.id) == navigationGeneration &&
                host.engineSession(tab.id) === session &&
                currentPictureInPicturePresentation() === presentation
        if (inlineIdentity == null) {
            callback(
                if (preparationIsCurrent()) {
                    pictureInPictureSourceBounds(
                        view = binding.view,
                        viewportRect = BrowserViewportRect(0f, 0f, 1f, 1f),
                    )
                } else {
                    null
                },
            )
            return
        }
        session.preparePictureInPicturePlayback(inlineIdentity) { preparation ->
            val stillCurrent = preparation?.identity == inlineIdentity &&
                preparationIsCurrent() &&
                geckoMediaStates[tab.id]?.inlineVideoIdentity() == inlineIdentity
            callback(
                preparation
                    ?.takeIf { stillCurrent }
                    ?.let { ready ->
                        pictureInPictureSourceBounds(
                            view = binding.view,
                            viewportRect = ready.videoRect,
                        )
                    },
            )
        }
    }

    fun clearGeckoMediaPresentation(preserveInlinePresentation: Boolean = false) {
        stopInlineVideoGestureHaptic()
        val presentation = geckoMediaPresentation ?: return
        presentation.session.setPictureInPicturePlaybackExpected(false)
        if (presentation.inlineVideoIdentity != null && !preserveInlinePresentation) {
            presentation.session.setInlineVideoPresentation(
                identity = null,
                expected = false,
                onResult = {},
            )
        }
        if (pictureInPictureCompositorSession === presentation.session) {
            notifyGeckoPictureInPictureModeChanged(false)
        }
        fullscreenVideoInsideSafeDrawingHost = false
        geckoMediaPresentation = null
        if (presentation.tabId != host.selectedTabId) {
            presentation.session.setActive(false)
            host.geckoViewBindings.entries.firstOrNull { (_, binding) ->
                binding.session === presentation.session && binding.view === presentation.view
            }?.let { entry ->
                host.geckoViewBindings.remove(entry.key)
                host.releaseGeckoView(presentation.session, presentation.view)
                (presentation.view.parent as? ViewGroup)?.removeView(presentation.view)
            }
        }
        publishFullscreenVideoState()
    }

    fun cancelPictureInPictureTransition(onPresentationRestored: () -> Unit = {}) {
        if (isInPictureInPicture) {
            onPresentationRestored()
            return
        }
        val presentation = currentPictureInPicturePresentation()
        val ownerSession = activeMediaCommandSession()
        if (presentation == null) {
            ownerSession?.setPictureInPicturePlaybackExpected(false)
        }
        notifyGeckoPictureInPictureModeChanged(
            inPictureInPicture = false,
            clearPlaybackExpectation = presentation == null,
        )
        pictureInPictureTransitionGeneration++
        pictureInPicturePlaybackRetryGeneration++
        pictureInPicturePlaybackExpected = false
        fun finishCancellation() {
            if (isInPictureInPicture) {
                onPresentationRestored()
                return
            }
            pictureInPictureTransitionPending = false
            pictureInPictureOwnerTabId = null
            notifyMediaStateChanged()
            if (!host.isActivityResumed) ownerSession?.setActive(false)
            if (geckoMediaPresentation?.inlineVideoIdentity != null) {
                clearGeckoMediaPresentation(preserveInlinePresentation = true)
            }
            host.scheduleResidentSessionTrim()
            onPresentationRestored()
        }
        if (presentation == null) {
            finishCancellation()
            return
        }
        mediaLayout.schedule(
            view = presentation.view,
            onCancelled = onPresentationRestored,
        ) { acceptCompletion ->
            presentation.session.restorePictureInPicturePresentation restorationResult@{ restored ->
                if (!acceptCompletion()) return@restorationResult
                if (!restored) {
                    presentation.session.setPictureInPicturePlaybackExpected(false)
                }
                if (
                    currentPictureInPicturePresentation() === presentation &&
                    !isInPictureInPicture
                ) {
                    requestMediaHostLayout(presentation)
                }
                finishCancellation()
            }
        }
    }

    fun onPictureInPictureModeChanged(inPictureInPicture: Boolean) {
        isInPictureInPicture = inPictureInPicture
        if (inPictureInPicture) {
            mediaLayout.cancel()
            prepareForPictureInPicture()
            pictureInPictureTransitionPending = false
            currentPictureInPicturePresentation()?.session?.setActive(true)
            notifyGeckoPictureInPictureModeChanged(true)
            resumePictureInPicturePlayback()
        } else {
            notifyGeckoPictureInPictureModeChanged(
                inPictureInPicture = false,
                clearPlaybackExpectation = false,
            )
            pictureInPictureTransitionGeneration++
            pictureInPicturePlaybackRetryGeneration++
            pictureInPictureTransitionPending = true
        }
        notifyMediaStateChanged()
        host.scheduleResidentSessionTrim()
    }

    fun completePictureInPictureReturn(onPresentationRestored: () -> Unit = {}) {
        if (isInPictureInPicture || !pictureInPictureTransitionPending) {
            onPresentationRestored()
            return
        }
        val presentation = currentPictureInPicturePresentation()
        if (pictureInPicturePlaybackExpected) {
            presentation?.session?.executeMediaCommand(GeckoMediaCommand.Play)
        }
        pictureInPicturePlaybackRetryGeneration++
        pictureInPicturePlaybackExpected = false
        var completionDelivered = false
        var returnTimeout: Runnable? = null
        fun completeReturn() {
            if (completionDelivered) return
            completionDelivered = true
            returnTimeout?.let(host::removeCallbacks)
            onPresentationRestored()
        }
        fun finishReturn() {
            if (!pictureInPictureTransitionPending || isInPictureInPicture) {
                completeReturn()
                return
            }
            pictureInPictureTransitionPending = false
            pictureInPictureOwnerTabId = null
            notifyMediaStateChanged()
            if (presentation?.inlineVideoIdentity != null) {
                clearGeckoMediaPresentation(preserveInlinePresentation = true)
            } else if (
                presentation != null &&
                (
                    presentation.tabId !in browserEngineContentFullscreenTabIds ||
                        !GeckoPictureInPictureRules.isFullscreenVideo(
                            geckoMediaStates[presentation.tabId],
                        )
                    )
            ) {
                clearGeckoMediaPresentation()
            }
            host.scheduleResidentSessionTrim()
            completeReturn()
        }
        if (presentation == null) {
            finishReturn()
            return
        }
        val navigationGeneration = host.navigationGeneration(presentation.tabId)
        fun isCurrentReturn(): Boolean = !host.isDestroyed &&
            !isInPictureInPicture && pictureInPictureTransitionPending &&
            currentPictureInPicturePresentation() === presentation &&
            host.navigationGeneration(presentation.tabId) == navigationGeneration
        var restoration: PendingMediaLayoutRestoration<View>? = null
        mediaLayout.schedule(
            view = presentation.view,
            onCancelled = ::completeReturn,
        ) { acceptCompletion ->
            val active = restoration ?: mediaLayout.pending?.also { restoration = it } ?: return@schedule
            if (mediaLayout.pending !== active) {
                return@schedule
            }
            fun abortStaleReturn() {
                if (!isInPictureInPicture && pictureInPictureTransitionPending) {
                    pictureInPictureTransitionPending = false
                    pictureInPictureOwnerTabId = null
                    pictureInPicturePlaybackExpected = false
                    if (geckoMediaPresentation === presentation) {
                        clearGeckoMediaPresentation()
                    }
                    notifyMediaStateChanged()
                }
                if (mediaLayout.pending === active) mediaLayout.cancel() else completeReturn()
            }
            val timeout = Runnable {
                if (mediaLayout.pending !== active) return@Runnable
                if (isCurrentReturn()) {
                    presentation.session.setPictureInPicturePlaybackExpected(false)
                    finishReturn()
                    if (mediaLayout.pending === active) mediaLayout.cancel()
                } else {
                    abortStaleReturn()
                }
            }
            returnTimeout = timeout
            host.postDelayed(timeout, MEDIA_LAYOUT_RESTORATION_POLICY_TIMEOUT_MILLIS)
            lateinit var requestRestoration: () -> Unit
            val restoreAfterPolicy: () -> Unit = restore@{
                if (mediaLayout.pending !== active) return@restore
                if (!isCurrentReturn()) {
                    abortStaleReturn()
                    return@restore
                }
                presentation.session.restorePictureInPicturePresentation restorationResult@{ restored ->
                    if (mediaLayout.pending !== active) return@restorationResult
                    if (!isCurrentReturn()) {
                        abortStaleReturn()
                        return@restorationResult
                    }
                    if (!restored) {
                        mediaLayout.requestLayoutBeforeRestore(presentation.view, requestRestoration)
                        return@restorationResult
                    }
                    host.removeCallbacks(timeout)
                    if (!acceptCompletion()) return@restorationResult
                    requestMediaHostLayout(presentation)
                    finishReturn()
                }
            }
            requestRestoration = request@{
                if (mediaLayout.pending !== active) return@request
                if (!isCurrentReturn()) {
                    restoreAfterPolicy()
                } else {
                    host.updatePrivacyPolicy(presentation.tabId, presentation.session, restoreAfterPolicy)
                }
            }
            requestRestoration()
        }
        restoration = mediaLayout.pending
    }

    fun schedulePictureInPictureTransitionTimeout(onTimedOut: () -> Unit) {
        val transitionGeneration = pictureInPictureTransitionGeneration
        host.postDelayed(
            {
                if (
                    pictureInPictureTransitionGeneration == transitionGeneration &&
                    !host.isActivityStarted &&
                    !isInPictureInPicture &&
                    !host.isWindowInPictureInPictureMode &&
                    !host.isDestroyed
                ) {
                    stopPictureInPictureMedia()
                    onTimedOut()
                }
            },
            PICTURE_IN_PICTURE_TRANSITION_TIMEOUT_MILLIS,
        )
    }

    fun stopPictureInPictureMedia() {
        mediaLayout.cancel()
        val ownerSession = activeMediaCommandSession()
        ownerSession?.setPictureInPicturePlaybackExpected(false)
        notifyGeckoPictureInPictureModeChanged(false)
        pictureInPictureTransitionGeneration++
        pictureInPicturePlaybackRetryGeneration++
        pictureInPictureTransitionPending = false
        pictureInPictureOwnerTabId = null
        pictureInPicturePlaybackExpected = false
        isInPictureInPicture = false
        ownerSession?.executeMediaCommand(GeckoMediaCommand.Pause)
        if (!host.isActivityResumed) ownerSession?.setActive(false)
        clearGeckoMediaPresentation()
    }

    fun playActiveMedia() {
        if (isInPictureInPicture) {
            pictureInPicturePlaybackExpected = true
            resumePictureInPicturePlayback()
        } else {
            activeMediaCommandSession()?.executeMediaCommand(GeckoMediaCommand.Play)
        }
    }

    fun pauseActiveMedia() {
        pictureInPicturePlaybackExpected = false
        pictureInPicturePlaybackRetryGeneration++
        activeMediaCommandSession()?.let { session ->
            session.setPictureInPicturePlaybackExpected(false)
            session.executeMediaCommand(GeckoMediaCommand.Pause)
        }
    }

    fun stopActiveMedia() {
        pictureInPicturePlaybackExpected = false
        pictureInPicturePlaybackRetryGeneration++
        activeMediaCommandSession()?.let { session ->
            session.setPictureInPicturePlaybackExpected(false)
            session.executeMediaCommand(GeckoMediaCommand.Stop)
        }
    }

    fun seekActiveMedia(positionMillis: Long) {
        activeMediaCommandSession()?.seekMedia(positionMillis.coerceAtLeast(0L))
    }

    fun pauseCastMedia(candidate: CastMediaCandidate): Boolean {
        val session = host.engineSession(candidate.identity.tabId) ?: return false
        val current = geckoMediaStates[candidate.identity.tabId] ?: return false
        if (geckoCastMediaCandidate(candidate.identity.tabId, current)?.source?.url != candidate.source.url) {
            return false
        }
        session.executeMediaCommand(GeckoMediaCommand.Pause)
        return true
    }

    fun onGeckoMediaState(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        state: GeckoMediaSessionState,
    ) {
        if (host.isDestroyed || host.engineSession(tabId) !== session) return
        if (state.isActive) geckoMediaStates[tabId] = state else geckoMediaStates.remove(tabId)
        if (
            GeckoPictureInPictureRules.isInlineVideo(state) &&
            !GeckoPictureInPictureRules.isFullscreenVideo(state)
        ) {
            inlineMediaPlayerReadyTabIds[tabId] = Unit
        } else {
            inlineMediaPlayerReadyTabIds.remove(tabId)
        }
        if (
            tabId in browserEngineContentFullscreenTabIds &&
            (
                GeckoPictureInPictureRules.isFullscreenVideo(state) ||
                    state.isInlineVideoPresented
                )
        ) {
            startGeckoMediaPresentation(
                tabId = tabId,
                session = session,
                inlineVideoIdentity = state
                    .takeIf { media -> media.isInlineVideoPresented }
                    ?.inlineVideoIdentity(),
            )
        }
        val presentation = geckoMediaPresentation
        if (
            presentation?.tabId == tabId &&
            (
                !state.isActive ||
                    (
                        presentation.inlineVideoIdentity != null &&
                            state.inlineVideoIdentity() != presentation.inlineVideoIdentity
                        ) ||
                    (
                        presentation.inlineVideoIdentity == null &&
                            !state.isFullscreen &&
                            !pictureInPictureTransitionPending &&
                            !isInPictureInPicture
                        )
                )
        ) {
            clearGeckoMediaPresentation()
        }
        if (tabId == host.selectedTabId) castMediaCandidate = geckoCastMediaCandidate(tabId, state)
        notifyMediaStateChanged()
    }

    fun onGeckoInlineVideoOpenRequest(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        request: GeckoInlineVideoOpenRequest,
    ) {
        if (
            host.isDestroyed ||
            host.selectedTabId != tabId ||
            host.engineSession(tabId) !== session ||
            host.navigationGeneration(tabId) != request.navigationGeneration
        ) {
            return
        }
        if (!request.expected) {
            cancelPendingInlineMediaPlayerOpen(session)
            val presentation = geckoMediaPresentation
            if (
                presentation?.tabId == tabId &&
                presentation.inlineVideoIdentity == request.identity
            ) {
                clearGeckoMediaPresentation()
            } else {
                session.setInlineVideoPresentation(
                    identity = null,
                    expected = false,
                    onResult = {},
                )
            }
            return
        }
        openInlineMediaPlayer(requestedIdentity = request.identity)
    }

    fun onGeckoInlineVideoGestureHaptic(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        haptic: GeckoInlineVideoGestureHaptic,
    ) {
        val tab = host.tab(tabId) ?: return
        val state = geckoMediaStates[tabId] ?: return
        if (host.isDestroyed) return
        if (!GeckoInlineVideoGestureHapticRules.shouldForward(
                isActivityResumed = host.isActivityResumed,
                isPrivate = tab.isIncognito,
                isSelectedTab = host.selectedTabId == tabId,
                isCurrentSession = host.engineSession(tabId) === session,
                currentNavigationGeneration = host.navigationGeneration(tabId),
                request = haptic,
                isInlineVideoPresented = state.isInlineVideoPresented,
                currentIdentity = state.inlineVideoIdentity(),
            )
        ) return
        val owner = InlineVideoGestureHapticOwner(
            tabId = tabId,
            session = session,
            navigationGeneration = haptic.navigationGeneration,
            identity = haptic.identity,
        )
        when (haptic.phase) {
            GeckoInlineVideoGestureHapticPhase.RubberbandStart -> {
                if (inlineVideoGestureHapticOwner != owner) stopInlineVideoGestureHaptic()
                inlineVideoGestureHapticOwner = owner
                host.onInlineVideoGestureHaptic(BrowserGestureHapticFeedback.RubberbandStart)
            }
            GeckoInlineVideoGestureHapticPhase.RubberbandStop -> {
                if (inlineVideoGestureHapticOwner == owner) stopInlineVideoGestureHaptic()
            }
            GeckoInlineVideoGestureHapticPhase.Confirm -> {
                if (
                    inlineVideoGestureHapticOwner != null &&
                    inlineVideoGestureHapticOwner != owner
                ) {
                    stopInlineVideoGestureHaptic()
                }
                inlineVideoGestureHapticOwner = null
                host.onInlineVideoGestureHaptic(BrowserGestureHapticFeedback.Confirm)
            }
        }
    }

    fun stopInlineVideoGestureHaptic() {
        if (inlineVideoGestureHapticOwner == null) return
        inlineVideoGestureHapticOwner = null
        host.onInlineVideoGestureHaptic(BrowserGestureHapticFeedback.RubberbandStop)
    }

    fun reconcileInlineVideoGestureHapticOwner() {
        val owner = inlineVideoGestureHapticOwner ?: return
        val tab = host.tab(owner.tabId)
        val state = geckoMediaStates[owner.tabId]
        if (
            !GeckoInlineVideoGestureHapticRules.ownerRemainsValid(
                isActivityResumed = host.isActivityResumed,
                isPrivate = tab?.isIncognito == true,
                isSelectedTab = host.selectedTabId == owner.tabId,
                isCurrentSession = host.engineSession(owner.tabId) === owner.session,
                currentNavigationGeneration = host.navigationGeneration(owner.tabId),
                ownerNavigationGeneration = owner.navigationGeneration,
                isInlineVideoPresented = state?.isInlineVideoPresented == true,
                currentIdentity = state?.inlineVideoIdentity(),
                ownerIdentity = owner.identity,
            )
        ) {
            stopInlineVideoGestureHaptic()
        }
    }

    fun onGeckoFullscreenState(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        fullscreen: Boolean,
    ) {
        if (host.isDestroyed || host.engineSession(tabId) !== session) return
        val wasFullscreen = tabId in browserEngineContentFullscreenTabIds
        val safeDrawingPresentationView = geckoMediaPresentation?.view
            ?.takeIf { fullscreenVideoInsideSafeDrawingHost }
        val supersedesPendingLayoutRestoration = fullscreen &&
            geckoMediaPresentation?.let { presentation ->
                presentation.tabId == tabId &&
                    presentation.session === session &&
                    mediaLayout.pending?.view === presentation.view
            } == true
        if (fullscreen) {
            mediaLayout.cancel()
            browserEngineContentFullscreenTabIds[tabId] = Unit
            val state = geckoMediaStates[tabId]
            if (
                GeckoPictureInPictureRules.isFullscreenVideo(state) ||
                state?.isInlineVideoPresented == true
            ) {
                startGeckoMediaPresentation(
                    tabId = tabId,
                    session = session,
                    inlineVideoIdentity = state
                        ?.takeIf { media -> media.isInlineVideoPresented }
                        ?.inlineVideoIdentity(),
                )
            }
        } else {
            browserEngineContentFullscreenTabIds.remove(tabId)
            if (
                geckoMediaPresentation?.tabId == tabId &&
                geckoMediaPresentation?.inlineVideoIdentity == null &&
                !pictureInPictureTransitionPending &&
                !isInPictureInPicture
            ) {
                clearGeckoMediaPresentation()
            }
        }
        if (wasFullscreen != fullscreen) {
            host.applyWindowInsetsForTab(tabId, safeDrawingPresentationView)
            host.onWebContentFullscreenChanged(fullscreen)
        }
        if (
            !fullscreen &&
            wasFullscreen &&
            !pictureInPictureTransitionPending &&
            !isInPictureInPicture
        ) {
            restoreInlineMediaLayoutAfterFullscreenExit(tabId, session)
        } else if (
            fullscreen &&
            !wasFullscreen &&
            !supersedesPendingLayoutRestoration
        ) {
            host.updatePrivacyPolicy(tabId, session) {}
        }
    }

    fun minimizeGeckoMediaForTabDeparture(tabId: String) {
        val presentation = geckoMediaPresentation ?: return
        if (presentation.tabId != tabId) return
        val isPrivate = host.tab(tabId)?.isIncognito == true
        if (isPrivate) clearGeckoMediaPresentation()
        else {
            presentation.minimizedByUser = true
            fullscreenVideoInsideSafeDrawingHost = true
            publishFullscreenVideoState()
        }
    }

    fun clearPresentationIfPrivateOnPause() {
        geckoMediaPresentation
            ?.takeIf { presentation -> host.tab(presentation.tabId)?.isIncognito == true }
            ?.let { clearGeckoMediaPresentation() }
    }

    fun clearPresentationIfPrivateTabDeselected(newSelectedTabId: String) {
        geckoMediaPresentation
            ?.takeIf { presentation ->
                presentation.tabId != newSelectedTabId &&
                    host.tab(presentation.tabId)?.isIncognito == true
            }
            ?.let { clearGeckoMediaPresentation() }
    }

    fun onSelectedTabChanged(newTabId: String) {
        publishFullscreenVideoState()
        castMediaCandidate = geckoMediaStates[newTabId]?.let { state ->
            geckoCastMediaCandidate(newTabId, state)
        }
        notifyMediaStateChanged()
    }

    fun clearTabMediaState(tabId: String) {
        host.engineSession(tabId)?.let(::cancelPendingInlineMediaPlayerOpen)
        if (pictureInPictureOwnerTabId == tabId) {
            pictureInPictureTransitionGeneration++
            pictureInPicturePlaybackRetryGeneration++
            pictureInPictureTransitionPending = false
            pictureInPictureOwnerTabId = null
            pictureInPicturePlaybackExpected = false
            isInPictureInPicture = false
            notifyGeckoPictureInPictureModeChanged(false)
            notifyMediaStateChanged()
        }
        if (geckoMediaPresentation?.tabId == tabId) clearGeckoMediaPresentation()
        geckoMediaStates.remove(tabId)
        inlineMediaPlayerReadyTabIds.remove(tabId)
        browserEngineContentFullscreenTabIds.remove(tabId)
    }

    fun onInlineModeChanged(shouldEndInlinePresentation: Boolean) {
        if (shouldEndInlinePresentation && geckoMediaPresentation?.inlineVideoIdentity != null) {
            clearGeckoMediaPresentation()
        }
    }

    fun onDestroy() {
        stopInlineVideoGestureHaptic()
        mediaLayout.cancel()
        clearGeckoMediaPresentation()
        notifyGeckoPictureInPictureModeChanged(false)
        pictureInPicturePlaybackRetryGeneration++
        pictureInPictureTransitionPending = false
        pictureInPictureOwnerTabId = null
        pictureInPicturePlaybackExpected = false
        isInPictureInPicture = false
        castMediaCandidate = null
    }

    @VisibleForTesting
    fun fullscreenDebugStateForTesting(tabId: String): String {
        val media = geckoMediaStates[tabId]
        return "mediaActive=${media?.isActive}, mediaPlaying=${media?.isPlaying}, " +
            "mediaFullscreen=${media?.isFullscreen}, videoTracks=${media?.videoTrackCount}, " +
            "videoSize=${media?.videoWidth}x${media?.videoHeight}, " +
            "contentFullscreen=${tabId in browserEngineContentFullscreenTabIds}, " +
            "presentation=${geckoMediaPresentation?.tabId}, selected=${host.selectedTabId}"
    }

    fun publishFullscreenVideoState() {
        val presentation = geckoMediaPresentation
        fullscreenVideoSourceRevision++
        fullscreenVideoState = presentation?.let {
            FullscreenVideoState(
                tabId = it.tabId,
                minimizedByUser = it.minimizedByUser,
                sourceRevision = fullscreenVideoSourceRevision,
                source = FullscreenVideoSource.GeckoView,
                host = if (it.minimizedByUser || it.tabId != host.selectedTabId) {
                    FullscreenVideoHost.Overlay
                } else {
                    FullscreenVideoHost.BrowserViewport
                },
            )
        }
        host.scheduleResidentSessionTrim()
    }

    private fun restoreInlineMediaLayoutAfterFullscreenExit(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
    ) {
        val presentation = geckoMediaPresentation?.takeIf { current ->
            current.tabId == tabId &&
                current.session === session &&
                current.inlineVideoIdentity != null
        }
        if (presentation == null) {
            host.updatePrivacyPolicy(tabId, session) {}
            return
        }
        val navigationGeneration = host.navigationGeneration(tabId)
        fun isCurrentPresentation(): Boolean = !host.isDestroyed &&
            host.engineSession(tabId) === session &&
            host.navigationGeneration(tabId) == navigationGeneration &&
            geckoMediaPresentation === presentation &&
            tabId !in browserEngineContentFullscreenTabIds &&
            !pictureInPictureTransitionPending &&
            !isInPictureInPicture
        var restoration: PendingMediaLayoutRestoration<View>? = null
        mediaLayout.schedule(view = presentation.view) { acceptCompletion ->
            val active = restoration ?: mediaLayout.pending?.also { restoration = it } ?: return@schedule
            if (mediaLayout.pending !== active) {
                return@schedule
            }
            val policyTimeout = Runnable {
                if (mediaLayout.pending === active) {
                    session.setPictureInPicturePlaybackExpected(false)
                    mediaLayout.cancel()
                }
            }
            host.postDelayed(policyTimeout, MEDIA_LAYOUT_RESTORATION_POLICY_TIMEOUT_MILLIS)
            lateinit var requestRestoration: () -> Unit
            val restoreAfterPolicy: () -> Unit = restore@{
                if (mediaLayout.pending !== active) return@restore
                if (!isCurrentPresentation()) {
                    mediaLayout.cancel()
                } else {
                    session.restorePictureInPicturePresentation restorationResult@{ restored ->
                        if (mediaLayout.pending !== active) return@restorationResult
                        if (!isCurrentPresentation()) {
                            mediaLayout.cancel()
                            return@restorationResult
                        }
                        if (!restored) {
                            mediaLayout.requestLayoutBeforeRestore(presentation.view, requestRestoration)
                            return@restorationResult
                        }
                        host.removeCallbacks(policyTimeout)
                        if (!acceptCompletion()) return@restorationResult
                        if (
                            host.engineSession(tabId) === session &&
                            geckoMediaPresentation === presentation &&
                            tabId !in browserEngineContentFullscreenTabIds
                        ) {
                            requestMediaHostLayout(presentation)
                        }
                    }
                }
            }
            requestRestoration = request@{
                if (mediaLayout.pending !== active) return@request
                if (!isCurrentPresentation()) {
                    mediaLayout.cancel()
                    return@request
                }
                host.updatePrivacyPolicy(tabId, presentation.session, restoreAfterPolicy)
            }
            requestRestoration()
        }
        restoration = mediaLayout.pending
    }

    private fun startGeckoMediaPresentation(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        inlineVideoIdentity: GeckoInlineVideoIdentity? = null,
    ): Boolean {
        if (!host.usesGeckoEngine) return false
        val tab = host.tab(tabId) ?: return false
        if (tab.isIncognito || tab.id != host.selectedTabId) return false
        val binding = host.geckoViewBindings.values.firstOrNull { candidate ->
            candidate.tabId == tabId && candidate.session === session
        } ?: return false
        val current = geckoMediaPresentation
        if (
            current?.tabId == tabId &&
            current.session === session &&
            current.view === binding.view &&
            current.inlineVideoIdentity == inlineVideoIdentity
        ) {
            return true
        }
        if (current != null) clearGeckoMediaPresentation()
        geckoMediaPresentation = GeckoMediaPresentation(
            tabId = tabId,
            session = session,
            view = binding.view,
            inlineVideoIdentity = inlineVideoIdentity,
            minimizedByUser = false,
        )
        publishFullscreenVideoState()
        return true
    }

    private fun notifyGeckoPictureInPictureModeChanged(
        inPictureInPicture: Boolean,
        clearPlaybackExpectation: Boolean = true,
    ) {
        if (!inPictureInPicture) {
            pictureInPictureCompositorSession?.let { session ->
                if (clearPlaybackExpectation) {
                    session.setPictureInPicturePlaybackExpected(false)
                }
                session.notifyPictureInPictureModeChanged(false)
            }
            pictureInPictureCompositorSession = null
            return
        }
        val presentation = currentPictureInPicturePresentation() ?: return
        if (pictureInPictureCompositorSession === presentation.session) {
            return
        }
        pictureInPictureCompositorSession?.notifyPictureInPictureModeChanged(false)
        presentation.session.notifyPictureInPictureModeChanged(true)
        pictureInPictureCompositorSession = presentation.session
    }

    private fun resumePictureInPicturePlayback() {
        if (!pictureInPicturePlaybackExpected) return
        val presentation = currentPictureInPicturePresentation() ?: return
        presentation.session.setPictureInPicturePlaybackExpected(true)
        presentation.session.executeMediaCommand(GeckoMediaCommand.Play)
        val retryGeneration = ++pictureInPicturePlaybackRetryGeneration
        PICTURE_IN_PICTURE_PLAY_RETRY_DELAYS_MILLIS.forEach { delayMillis ->
            host.postDelayed(
                {
                    if (
                        retryGeneration != pictureInPicturePlaybackRetryGeneration ||
                        !isInPictureInPicture ||
                        !pictureInPicturePlaybackExpected ||
                        currentPictureInPicturePresentation() !== presentation
                    ) {
                        return@postDelayed
                    }
                    presentation.session.executeMediaCommand(GeckoMediaCommand.Play)
                },
                delayMillis,
            )
        }
    }

    private fun currentPictureInPicturePresentation(): GeckoMediaPresentation? {
        val presentation = geckoMediaPresentation ?: return null
        if (
            presentation.tabId != pictureInPictureOwnerTabId ||
            host.engineSession(presentation.tabId) !== presentation.session ||
            host.geckoViewBindings.values.none { binding ->
                binding.tabId == presentation.tabId &&
                    binding.session === presentation.session &&
                    binding.view === presentation.view
            }
        ) {
            return null
        }
        return presentation
    }

    private fun pictureInPictureSourceBounds(
        view: View,
        viewportRect: BrowserViewportRect,
    ): FullscreenVideoBounds? {
        val globalBounds = Rect()
        if (!view.getGlobalVisibleRect(globalBounds) || globalBounds.isEmpty) return null
        val videoBounds = FullscreenVideoRules.viewportRectBounds(
            viewportBounds = FullscreenVideoBounds(
                left = globalBounds.left,
                top = globalBounds.top,
                right = globalBounds.right,
                bottom = globalBounds.bottom,
            ),
            rect = viewportRect,
        ) ?: return null
        val aspectRatio = pictureInPictureAspectRatio
        return FullscreenVideoRules.pictureInPictureSourceBounds(
            windowBounds = videoBounds,
            aspectWidth = aspectRatio.width,
            aspectHeight = aspectRatio.height,
        )
    }

    private fun requestMediaHostLayout(presentation: GeckoMediaPresentation) {
        val view = presentation.view
        host.dispatchCurrentWindowInsets(view, presentation.tabId, false)
        layoutFrames.requestLayout(view)
        layoutFrames.postOnAnimation(view) {
            if (
                host.engineSession(presentation.tabId) === presentation.session &&
                geckoMediaPresentation === presentation
            ) {
                host.dispatchCurrentWindowInsets(view, presentation.tabId, false)
                layoutFrames.requestLayout(view)
            }
        }
    }

    private fun geckoSystemMediaState(): BrowserMediaState? {
        val mediaTabId = pictureInPictureOwnerTabId
            ?.takeIf { isInPictureInPicture || pictureInPictureTransitionPending }
            ?: host.selectedTabId
        val tab = host.tab(mediaTabId) ?: return null
        if (tab.isIncognito) return null
        val state = geckoMediaStates[tab.id]?.takeIf { media -> media.isActive } ?: return null
        return geckoMediaStateForSystem(tab.id, state)
    }

    private fun GeckoMediaSessionState.inlineVideoIdentity(): GeckoInlineVideoIdentity? {
        if (!GeckoPictureInPictureRules.isInlineVideo(this)) return null
        return GeckoInlineVideoIdentity(
            documentNonce = inlineVideoDocumentNonce ?: return null,
            elementNonce = inlineVideoElementNonce ?: return null,
        )
    }

    private fun geckoMediaStateForSystem(
        tabId: String,
        state: GeckoMediaSessionState,
    ): BrowserMediaState? {
        if (!state.isActive) return null
        val tab = host.tab(tabId) ?: return null
        val video = state.videoTrackCount > 0 ||
            tabId in browserEngineContentFullscreenTabIds ||
            geckoMediaPresentation?.tabId == tabId
        return BrowserMediaState(
            tabId = tab.id,
            title = state.title?.take(MAX_WEB_MEDIA_TITLE_LENGTH) ?: tab.title,
            origin = urlHost(tab.url).removePrefix("www."),
            kind = if (video) BrowserMediaKind.Video else BrowserMediaKind.Audio,
            isPlaying = GeckoPictureInPictureRules.publishedPlaybackIsPlaying(
                reportedIsPlaying = state.isPlaying,
                playbackExpected = pictureInPicturePlaybackExpected,
                transitionPending = pictureInPictureTransitionPending,
                inPictureInPicture = isInPictureInPicture,
                isPictureInPictureOwner = pictureInPictureOwnerTabId == tabId,
            ),
            currentPositionMillis = state.currentPositionMillis,
            durationMillis = state.durationMillis,
            playbackRate = state.playbackRate,
            sourceUrl = state.sourceUrl,
            contentType = null,
            posterUrl = null,
        )
    }

    private fun geckoCastMediaCandidate(
        tabId: String,
        state: GeckoMediaSessionState,
    ): CastMediaCandidate? {
        val tab = host.tab(tabId) ?: return null
        val source = CastMediaRules.source(
            state = geckoMediaStateForSystem(tabId, state),
            isPrivate = tab.isIncognito,
            isSelectedTab = tabId == host.selectedTabId,
        ) ?: return null
        return CastMediaCandidate(
            identity = CastMediaIdentity(
                tabId = tabId,
                navigationGeneration = host.navigationGeneration(tabId) ?: 0,
                documentId = state.sourceUrl.orEmpty(),
                mediaId = state.sourceUrl.orEmpty(),
                origin = urlHost(tab.url),
            ),
            source = source,
        )
    }

    private fun urlHost(url: String): String =
        BrowserUriPolicy.parseHttpParts(url)?.host
            ?: runCatching { URI(url).host }.getOrNull().orEmpty()

    fun notifyMediaStateChanged() {
        reconcileInlineVideoGestureHapticOwner()
        host.onMediaStateChanged()
        host.scheduleResidentSessionTrim()
    }

    private fun activeMediaCommandSession(): AndroidBrowserEngineSessionPort? {
        val pictureInPictureTabId = pictureInPictureOwnerTabId
            ?.takeIf { isInPictureInPicture || pictureInPictureTransitionPending }
        return host.engineSession(pictureInPictureTabId ?: host.selectedTabId)
    }

    private fun media3OwnerFor(tabId: String): GeckoMediaPlaybackOwner? {
        val session = host.engineSession(tabId) ?: return null
        val navigationGeneration = host.navigationGeneration(tabId) ?: return null
        val engineSessionId = browserEngineMediaSessionIds.identityFor(session)
        return GeckoMediaPlaybackOwner(tabId, engineSessionId, navigationGeneration)
    }

    private fun presentationTabId(): String? = geckoMediaPresentation?.tabId

    private fun presentationIsPrivate(): Boolean? = presentationTabId()?.let { tabId ->
        host.tab(tabId)?.isIncognito
    }

    private companion object {
        const val MAX_WEB_MEDIA_TITLE_LENGTH = 160
        const val MEDIA_LAYOUT_RESTORATION_POLICY_TIMEOUT_MILLIS = 2_000L
        const val PICTURE_IN_PICTURE_TRANSITION_TIMEOUT_MILLIS = 5_000L
        val PICTURE_IN_PICTURE_PLAY_RETRY_DELAYS_MILLIS = longArrayOf(250L, 1_000L, 2_000L)
    }
}
