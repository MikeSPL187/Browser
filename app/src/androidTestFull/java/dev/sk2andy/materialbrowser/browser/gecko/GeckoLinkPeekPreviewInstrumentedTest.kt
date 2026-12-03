package dev.sk2andy.materialbrowser.browser.gecko

import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.sk2andy.materialbrowser.browser.BrowserController
import dev.sk2andy.materialbrowser.browser.BrowserTab
import dev.sk2andy.materialbrowser.browser.LinkLongPressAction
import dev.sk2andy.materialbrowser.browser.actions.WebContentTarget
import dev.sk2andy.materialbrowser.data.BrowserSessionStore
import dev.sk2andy.materialbrowser.reader.ReaderExtractionFailure
import dev.sk2andy.materialbrowser.reader.ReaderExtractionResult
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GeckoLinkPeekPreviewInstrumentedTest {
    @get:Rule
    val activityRule = ActivityScenarioRule(ComponentActivity::class.java)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private var activeController: BrowserController? = null
    private var originalLinkLongPressAction: LinkLongPressAction? = null

    @Before
    fun setUp() {
        activityRule.scenario.onActivity { activity ->
            originalLinkLongPressAction =
                BrowserSessionStore.getInstance(activity).loadLinkLongPressAction()
        }
    }

    @After
    fun tearDown() {
        activityRule.scenario.onActivity { activity ->
            try {
                activeController?.destroy()
                activeController = null
            } finally {
                originalLinkLongPressAction?.let { action ->
                    BrowserSessionStore.getInstance(activity).saveLinkLongPressAction(action)
                }
            }
        }
    }

    private fun createController(activity: ComponentActivity): BrowserController =
        BrowserController(activity).also { activeController = it }

    @Test
    fun releaseIsIdempotentAndControllerDestroyDrainsActivePreviews() {
        activityRule.scenario.onActivity { activity ->
            val controller = createController(activity)
            assertTrue(controller.usesGeckoEngine)
            val first = controller.createLinkPeekPreviewView(
                url = "https://example.com/first",
                onProgressChanged = {},
                onCommittedUrlChanged = {},
            )
            assertEquals(1, controller.activeLinkPeekPreviewCountForTesting)

            controller.releaseLinkPeekPreviewView(first)
            controller.releaseLinkPeekPreviewView(first)
            assertEquals(0, controller.activeLinkPeekPreviewCountForTesting)

            controller.createLinkPeekPreviewView(
                url = "https://example.com/second",
                onProgressChanged = {},
                onCommittedUrlChanged = {},
            )
            assertEquals(1, controller.activeLinkPeekPreviewCountForTesting)
            controller.destroy()
            assertEquals(0, controller.activeLinkPeekPreviewCountForTesting)
        }
    }

    @Test
    fun previewDrawsThroughTextureViewSoItFliesWithItsCard() {
        activityRule.scenario.onActivity { activity ->
            val controller = createController(activity)
            val preview = controller.createLinkPeekPreviewView(
                url = "https://example.com/texture",
                onProgressChanged = {},
                onCommittedUrlChanged = {},
            )

            assertNotNull("The preview page must fade and clip with its card", preview.findChild<TextureView>())
            assertNull("Only tabs keep the SurfaceView", preview.findChild<SurfaceView>())
            controller.destroy()
        }
    }

    @Test
    fun backgroundHandOverMovesTheLivePreviewIntoANewTabNextToItsSource() {
        activityRule.scenario.onActivity { activity ->
            val controller = createController(activity)
            val sourceTabId = controller.selectedTabId
            val laterTabId = requireNotNull(controller.createBackgroundTab("https://example.com/later"))
            val url = "https://example.com/hand-over"
            controller.contentActions.show(target = WebContentTarget(linkUrl = url), sourceTabId = sourceTabId)
            val preview = controller.createLinkPeekPreviewView(
                url = url,
                onProgressChanged = {},
                onCommittedUrlChanged = {},
            )
            val tabsBefore = controller.tabs.map(BrowserTab::id).toSet()

            assertTrue(controller.openLinkPreviewInNewTab(preview, url, foreground = false))

            val created = controller.tabs.single { tab -> tab.id !in tabsBefore }
            assertEquals("The preview's session moved, none is left", 0, controller.activeLinkPeekPreviewCountForTesting)
            assertTrue("The tab took the live session", created.id in controller.residentTabIdsForTesting())
            assertEquals(url, created.url)
            assertEquals(sourceTabId, created.openerTabId)
            assertEquals(sourceTabId, controller.selectedTabId)
            assertEquals(
                listOf(sourceTabId, created.id, laterTabId),
                controller.activeTabs.map(BrowserTab::id).filter { id -> id in setOf(sourceTabId, created.id, laterTabId) },
            )
            controller.destroy()
        }
    }

    @Test
    fun newTabHandOverSelectsTheTabThatTookThePreview() {
        activityRule.scenario.onActivity { activity ->
            val controller = createController(activity)
            val sourceTabId = controller.selectedTabId
            val url = "https://example.com/hand-over-foreground"
            controller.contentActions.show(target = WebContentTarget(linkUrl = url), sourceTabId = sourceTabId)
            val preview = controller.createLinkPeekPreviewView(
                url = url,
                onProgressChanged = {},
                onCommittedUrlChanged = {},
            )

            assertTrue(controller.openLinkPreviewInNewTab(preview, url, foreground = true))

            val created = controller.selectedTab
            assertTrue(created.id != sourceTabId)
            assertEquals(url, created.url)
            assertEquals(sourceTabId, created.openerTabId)
            assertEquals(0, controller.activeLinkPeekPreviewCountForTesting)
            assertTrue(created.id in controller.residentTabIdsForTesting())
            controller.destroy()
        }
    }

    @Test
    fun loadingPreviewCannotBePersistedToReader() {
        activityRule.scenario.onActivity { activity ->
            val controller = createController(activity)
            val url = "https://example.com/article"
            controller.contentActions.show(
                target = WebContentTarget(linkUrl = url),
                sourceTabId = controller.selectedTabId,
            )
            val preview = controller.createLinkPeekPreviewView(
                url = url,
                onProgressChanged = {},
                onCommittedUrlChanged = {},
            )
            var result: ReaderExtractionResult? = null

            controller.saveLinkPeekToReader(preview, url) { result = it }

            assertEquals(
                ReaderExtractionResult.Failure(ReaderExtractionFailure.InvalidResponse),
                result,
            )
            assertEquals(1, controller.activeLinkPeekPreviewCountForTesting)
            controller.destroy()
        }
    }

    @Test
    fun privatePreviewCannotBePersistedToReader() {
        activityRule.scenario.onActivity { activity ->
            val controller = createController(activity)
            assumeTrue(controller.canOpenLinkInPrivate)
            val url = "https://example.com/private-article"
            val privateTabId = controller.createTab(isIncognito = true)
            controller.contentActions.show(
                target = WebContentTarget(linkUrl = url),
                sourceTabId = privateTabId,
            )
            val preview = controller.createLinkPeekPreviewView(
                url = url,
                onProgressChanged = {},
                onCommittedUrlChanged = {},
            )
            var result: ReaderExtractionResult? = null

            controller.saveLinkPeekToReader(preview, url) { result = it }

            assertEquals(
                ReaderExtractionResult.Failure(ReaderExtractionFailure.UnsupportedPage),
                result,
            )
            controller.destroy()
        }
    }

    @Test
    fun configuredLongPressActionRunsThroughGeckoContentTarget() {
        lateinit var controller: BrowserController
        lateinit var sourceTabId: String
        lateinit var sourceProfileId: String
        lateinit var originalTabIds: Set<String>
        var pulseNonceBefore = 0
        var hapticNonceBefore = 0
        val targetUrl = "https://example.com/from-gecko"
        activityRule.scenario.onActivity { activity ->
            controller = createController(activity)
            controller.onStart()
            controller.onResume()
            sourceTabId = controller.selectedTabId
            sourceProfileId = controller.selectedTab.profileId
            originalTabIds = controller.tabs.map(BrowserTab::id).toSet()
            pulseNonceBefore = controller.contentActions.addressBarPulseNonce
            hapticNonceBefore = controller.contentActions.longPressActionHapticNonce
            controller.updateLinkLongPressAction(LinkLongPressAction.OpenInNewTabInBackground)
            controller.dispatchSelectedGeckoContentTargetForTesting(
                WebContentTarget(linkUrl = targetUrl),
            )
        }
        instrumentation.waitForIdleSync()

        activityRule.scenario.onActivity {
            val created = controller.tabs.single { tab -> tab.id !in originalTabIds }
            assertEquals(sourceTabId, controller.selectedTabId)
            assertEquals(targetUrl, created.url)
            assertEquals(sourceTabId, created.openerTabId)
            assertEquals(sourceProfileId, created.profileId)
            assertFalse(created.isIncognito)
            assertEquals(pulseNonceBefore + 1, controller.contentActions.addressBarPulseNonce)
            assertEquals(
                hapticNonceBefore + 1,
                controller.contentActions.longPressActionHapticNonce,
            )
            assertFalse(controller.contentActions.isVisible)
            controller.destroy()
        }
    }

    @Test
    fun configuredDownloadActionUsesContextPathWithoutOpeningTab() {
        lateinit var controller: BrowserController
        lateinit var originalTabIds: Set<String>
        var pulseNonceBefore = 0
        var hapticNonceBefore = 0
        activityRule.scenario.onActivity { activity ->
            controller = createController(activity)
            controller.onStart()
            controller.onResume()
            originalTabIds = controller.tabs.map(BrowserTab::id).toSet()
            pulseNonceBefore = controller.contentActions.addressBarPulseNonce
            hapticNonceBefore = controller.contentActions.longPressActionHapticNonce
            controller.updateLinkLongPressAction(LinkLongPressAction.DownloadLink)
            controller.dispatchSelectedGeckoContentTargetForTesting(
                WebContentTarget(linkUrl = "https://example.invalid/direct-download.bin"),
            )
        }
        instrumentation.waitForIdleSync()

        activityRule.scenario.onActivity {
            assertEquals(originalTabIds, controller.tabs.map(BrowserTab::id).toSet())
            assertEquals(pulseNonceBefore, controller.contentActions.addressBarPulseNonce)
            assertEquals(
                hapticNonceBefore + 1,
                controller.contentActions.longPressActionHapticNonce,
            )
            assertFalse(controller.contentActions.isVisible)
            controller.destroy()
        }
    }

    @Test
    fun configuredForegroundActionSelectsRegularChildTab() {
        lateinit var controller: BrowserController
        lateinit var sourceTabId: String
        lateinit var sourceProfileId: String
        var pulseNonceBefore = 0
        var hapticNonceBefore = 0
        val targetUrl = "https://example.com/foreground-from-gecko"
        activityRule.scenario.onActivity { activity ->
            controller = createController(activity)
            controller.onStart()
            controller.onResume()
            sourceTabId = controller.selectedTabId
            sourceProfileId = controller.selectedTab.profileId
            pulseNonceBefore = controller.contentActions.addressBarPulseNonce
            hapticNonceBefore = controller.contentActions.longPressActionHapticNonce
            controller.updateLinkLongPressAction(LinkLongPressAction.OpenInNewTabInForeground)
            controller.dispatchSelectedGeckoContentTargetForTesting(
                WebContentTarget(linkUrl = targetUrl),
            )
        }
        instrumentation.waitForIdleSync()

        activityRule.scenario.onActivity {
            val created = controller.selectedTab
            assertTrue(created.id != sourceTabId)
            assertEquals(targetUrl, created.url)
            assertEquals(sourceTabId, created.openerTabId)
            assertEquals(sourceProfileId, created.profileId)
            assertFalse(created.isIncognito)
            assertEquals(pulseNonceBefore, controller.contentActions.addressBarPulseNonce)
            assertEquals(
                hapticNonceBefore + 1,
                controller.contentActions.longPressActionHapticNonce,
            )
            assertFalse(controller.contentActions.isVisible)
            controller.destroy()
        }
    }

    @Test
    fun configuredPrivateBackgroundActionKeepsRegularSourceSelected() {
        lateinit var controller: BrowserController
        lateinit var sourceTabId: String
        lateinit var sourceProfileId: String
        lateinit var originalTabIds: Set<String>
        var pulseNonceBefore = 0
        var hapticNonceBefore = 0
        val targetUrl = "https://example.com/private-background-from-gecko"
        activityRule.scenario.onActivity { activity ->
            controller = createController(activity)
            controller.onStart()
            controller.onResume()
            assumeTrue(controller.canOpenLinkInPrivate)
            sourceTabId = controller.selectedTabId
            sourceProfileId = controller.selectedTab.profileId
            originalTabIds = controller.tabs.map(BrowserTab::id).toSet()
            pulseNonceBefore = controller.contentActions.addressBarPulseNonce
            hapticNonceBefore = controller.contentActions.longPressActionHapticNonce
            controller.updateLinkLongPressAction(
                LinkLongPressAction.OpenInPrivateTabInBackground,
            )
            controller.dispatchSelectedGeckoContentTargetForTesting(
                WebContentTarget(linkUrl = targetUrl),
            )
        }
        instrumentation.waitForIdleSync()

        activityRule.scenario.onActivity {
            val created = controller.tabs.single { tab -> tab.id !in originalTabIds }
            assertEquals(sourceTabId, controller.selectedTabId)
            assertEquals(targetUrl, created.url)
            assertEquals(sourceTabId, created.openerTabId)
            assertEquals(sourceProfileId, created.profileId)
            assertTrue(created.isIncognito)
            assertEquals(pulseNonceBefore + 1, controller.contentActions.addressBarPulseNonce)
            assertEquals(
                hapticNonceBefore + 1,
                controller.contentActions.longPressActionHapticNonce,
            )
            assertFalse(controller.contentActions.isVisible)
            controller.destroy()
        }
    }

    @Test
    fun configuredPrivateForegroundActionSelectsPrivateChildTab() {
        lateinit var controller: BrowserController
        lateinit var sourceTabId: String
        lateinit var sourceProfileId: String
        var pulseNonceBefore = 0
        var hapticNonceBefore = 0
        val targetUrl = "https://example.com/private-foreground-from-gecko"
        activityRule.scenario.onActivity { activity ->
            controller = createController(activity)
            controller.onStart()
            controller.onResume()
            assumeTrue(controller.canOpenLinkInPrivate)
            sourceTabId = controller.selectedTabId
            sourceProfileId = controller.selectedTab.profileId
            pulseNonceBefore = controller.contentActions.addressBarPulseNonce
            hapticNonceBefore = controller.contentActions.longPressActionHapticNonce
            controller.updateLinkLongPressAction(
                LinkLongPressAction.OpenInPrivateTabInForeground,
            )
            controller.dispatchSelectedGeckoContentTargetForTesting(
                WebContentTarget(linkUrl = targetUrl),
            )
        }
        instrumentation.waitForIdleSync()

        activityRule.scenario.onActivity {
            val created = controller.selectedTab
            assertTrue(created.id != sourceTabId)
            assertEquals(targetUrl, created.url)
            assertEquals(sourceTabId, created.openerTabId)
            assertEquals(sourceProfileId, created.profileId)
            assertTrue(created.isIncognito)
            assertEquals(pulseNonceBefore, controller.contentActions.addressBarPulseNonce)
            assertEquals(
                hapticNonceBefore + 1,
                controller.contentActions.longPressActionHapticNonce,
            )
            assertFalse(controller.contentActions.isVisible)
            controller.destroy()
        }
    }

    @Test
    fun configuredLinkActionFallsBackToContextForImageOnlyGeckoTarget() {
        lateinit var controller: BrowserController
        var hapticNonceBefore = 0
        activityRule.scenario.onActivity { activity ->
            controller = createController(activity)
            controller.onStart()
            controller.onResume()
            hapticNonceBefore = controller.contentActions.longPressActionHapticNonce
            controller.updateLinkLongPressAction(LinkLongPressAction.OpenInNewTabInBackground)
            controller.dispatchSelectedGeckoContentTargetForTesting(
                WebContentTarget(imageUrl = "https://example.com/image.png"),
            )
        }
        instrumentation.waitForIdleSync()

        activityRule.scenario.onActivity {
            assertTrue(controller.contentActions.isVisible)
            assertEquals(
                "https://example.com/image.png",
                controller.contentActions.target?.imageUrl,
            )
            assertEquals(
                hapticNonceBefore + 1,
                controller.contentActions.longPressActionHapticNonce,
            )
            controller.destroy()
        }
    }

    private inline fun <reified T : View> View.findChild(): T? = findChild(T::class.java)

    private fun <T : View> View.findChild(type: Class<T>): T? = when {
        type.isInstance(this) -> type.cast(this)
        this is ViewGroup -> (0 until childCount).firstNotNullOfOrNull { index -> getChildAt(index).findChild(type) }
        else -> null
    }
}
