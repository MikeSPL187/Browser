package dev.sk2andy.materialbrowser.browser

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.sk2andy.materialbrowser.BuildConfig
import dev.sk2andy.materialbrowser.browser.actions.BrowserContentTargetListener
import dev.sk2andy.materialbrowser.browser.engine.AndroidBrowserEngineSessionPort
import dev.sk2andy.materialbrowser.browser.engine.BrowserEnginePreviewCapture
import dev.sk2andy.materialbrowser.browser.engine.GeckoFindResult
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaCommand
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaSessionState
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaSessionStateListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoNavigationRequestListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyPolicy
import dev.sk2andy.materialbrowser.data.BrowserSessionStore
import dev.sk2andy.materialbrowser.data.InactiveTabLifetime
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineCommand
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BrowserControllerImmediateTabRetentionInstrumentedTest {
    @get:Rule
    val activityRule = ActivityScenarioRule(ComponentActivity::class.java)

    private var controller: BrowserController? = null

    @After
    fun tearDown() {
        activityRule.scenario.onActivity { activity ->
            controller?.destroy()
            controller = null
            activity.getSharedPreferences(
                BrowserSessionStore.PREFERENCES_NAME,
                Context.MODE_PRIVATE,
            ).edit().clear().commit()
        }
    }

    @Test
    fun immediateLifetimeClearsTabSessionWhenBrowserStops() {
        activityRule.scenario.onActivity { activity ->
            val store = BrowserSessionStore.getInstance(activity)
            val profiles = listOf(
                BrowserProfile(id = "home", emoji = "🏠", selectedTabId = "second-tab"),
                BrowserProfile(id = "work", emoji = "💼", selectedTabId = "work-tab"),
            )
            val originalTabs = listOf(
                BrowserTab(
                    id = "first-tab",
                    lastAccessedAt = 10L,
                    profileId = profiles.first().id,
                    isPinned = true,
                    url = "https://example.com/first",
                ),
                BrowserTab(
                    id = "second-tab",
                    lastAccessedAt = 20L,
                    profileId = profiles.first().id,
                    url = "https://example.com/second",
                ),
                BrowserTab(
                    id = "work-tab",
                    lastAccessedAt = 30L,
                    profileId = profiles.last().id,
                    url = "https://example.com/work",
                ),
            )
            store.saveProfiles(profiles, profiles.first().id)
            store.saveTabsImmediately(originalTabs, "second-tab")
            val browserController = BrowserController(activity).also { controller = it }
            browserController.updateInactiveTabLifetime(InactiveTabLifetime.Immediately)
            browserController.onStart()

            browserController.onStop(isInPictureInPictureMode = false)

            assertEquals(1, browserController.tabs.size)
            assertTrue(browserController.tabs.single().isFreshBlankTab)
            assertFalse(browserController.tabs.any { tab ->
                originalTabs.any { original -> original.id == tab.id }
            })
            val (persistedTabs, persistedSelection) = store.loadTabs(System.currentTimeMillis())
            assertEquals(browserController.tabs.toList(), persistedTabs)
            assertEquals(browserController.selectedTabId, persistedSelection)
            assertNull(browserController.profiles.single { it.id == profiles.last().id }.selectedTabId)
        }
    }

    @Test
    fun whenAppClosesLifetimeKeepsTabsOnStopAndClearsThemOnTaskRemoval() {
        activityRule.scenario.onActivity { activity ->
            val store = BrowserSessionStore.getInstance(activity)
            val browserController = BrowserController(activity).also { controller = it }
            val originalTabId = browserController.selectedTabId
            browserController.updateInactiveTabLifetime(InactiveTabLifetime.WhenAppCloses)
            browserController.onStart()

            browserController.onStop(isInPictureInPictureMode = false)

            assertTrue(browserController.tabs.any { it.id == originalTabId })
            assertTrue(store.loadPendingTabClearOnTaskRemoval())

            browserController.onTaskRemoved()

            assertFalse(browserController.tabs.any { it.id == originalTabId })
            assertTrue(browserController.tabs.single().isFreshBlankTab)
            assertFalse(store.loadPendingTabClearOnTaskRemoval())
        }
    }

    @Test
    fun pendingWhenAppClosesClearRunsOnlyForFreshTask() {
        activityRule.scenario.onActivity { activity ->
            val store = BrowserSessionStore.getInstance(activity)
            val browserController = BrowserController(activity).also { controller = it }
            val originalTabId = browserController.selectedTabId
            browserController.updateInactiveTabLifetime(InactiveTabLifetime.WhenAppCloses)
            browserController.onStart()
            browserController.onStop(isInPictureInPictureMode = false)

            browserController.reconcilePendingTaskRemoval(isRestoredTask = true)

            assertTrue(browserController.tabs.any { it.id == originalTabId })
            assertFalse(store.loadPendingTabClearOnTaskRemoval())

            browserController.onStart()
            browserController.onStop(isInPictureInPictureMode = false)
            browserController.reconcilePendingTaskRemoval(isRestoredTask = false)

            assertFalse(browserController.tabs.any { it.id == originalTabId })
            assertTrue(browserController.tabs.single().isFreshBlankTab)
            assertFalse(store.loadPendingTabClearOnTaskRemoval())
        }
    }

    @Test
    fun immediateLifetimeKeepsTabsDuringPictureInPictureStop() {
        activityRule.scenario.onActivity { activity ->
            val browserController = BrowserController(activity).also { controller = it }
            val originalTabId = browserController.selectedTabId
            browserController.updateInactiveTabLifetime(InactiveTabLifetime.Immediately)
            browserController.onStart()

            browserController.onStop(isInPictureInPictureMode = true)

            assertTrue(browserController.tabs.any { it.id == originalTabId })
        }
    }

    @Test
    fun immediateLifetimeClearsTabsAfterPictureInPictureTransitionTimesOut() {
        assumeTrue(!BuildConfig.SYSTEM_WEBVIEW_ONLY)
        lateinit var browserController: BrowserController
        lateinit var originalTabId: String
        activityRule.scenario.onActivity { activity ->
            val store = BrowserSessionStore.getInstance(activity)
            assertTrue(store.saveAndroidBrowserEngineKind(AndroidBrowserEngineKind.GeckoView))
            browserController = BrowserController(activity).also { controller = it }
            originalTabId = browserController.selectedTabId
            browserController.installGeckoEngineSessionForTesting(PipStubSession(originalTabId))
            browserController.attachSelectedBrowserEngineView(
                FrameLayout(activity).also { host ->
                    activity.addContentView(
                        host,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT,
                        ),
                    )
                },
            )
            browserController.reportSelectedGeckoMediaStateForTesting(
                GeckoMediaSessionState(
                    isActive = true,
                    isPlaying = true,
                    isFullscreen = true,
                    videoTrackCount = 1,
                    videoWidth = 1_280,
                    videoHeight = 720,
                ),
            )
            browserController.updateInactiveTabLifetime(InactiveTabLifetime.Immediately)
            browserController.onStart()
            browserController.prepareForPictureInPicture()
            browserController.onStop(isInPictureInPictureMode = false)
            assertTrue(
                "Tab must survive onStop while PiP transition is pending",
                browserController.tabs.any { it.id == originalTabId },
            )
        }

        val deadline = SystemClock.elapsedRealtime() + 8_000L
        var originalCleared = false
        while (SystemClock.elapsedRealtime() < deadline) {
            activityRule.scenario.onActivity {
                originalCleared = browserController.tabs.none { it.id == originalTabId }
            }
            if (originalCleared) break
            SystemClock.sleep(100L)
        }

        activityRule.scenario.onActivity {
            assertFalse(browserController.tabs.any { it.id == originalTabId })
            assertTrue(browserController.tabs.single().isFreshBlankTab)
        }
    }

    private class PipStubSession(
        override val tabId: String,
    ) : AndroidBrowserEngineSessionPort {
        override fun createView(context: Context): View = View(context)

        override fun releaseView(view: View) = Unit

        override fun execute(command: BrowserEngineCommand) = Unit

        override fun awaitContentPresented(listener: () -> Unit) = Unit

        override fun capturePreview(
            targetWidthPx: Int,
            visibleViewHeightPx: Int,
            maximumTargetHeightPx: Int,
            onComplete: (Bitmap?) -> Unit,
        ): BrowserEnginePreviewCapture? = null

        override fun findInPage(
            query: String,
            forward: Boolean,
            onComplete: (GeckoFindResult?) -> Unit,
        ) = onComplete(null)

        override fun clearFindInPage() = Unit

        override fun printPage(): Boolean = false

        override fun setDesktopMode(enabled: Boolean) = Unit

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
    }
}
