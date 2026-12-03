package dev.sk2andy.materialbrowser.browser

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileChooserRulesTest {
    @After
    fun tearDown() {
        BrowserDispatchers.resetForTesting()
    }
    private val identity = FileChooserIdentity("tab-a", 4)

    @Test
    fun onlyContentUrisAreReturnedAndSingleModeKeepsOne() {
        assertEquals(
            listOf("content://media/image/1"),
            FileChooserRules.sanitizedUris(
                listOf(
                    "file:///data/user/0/secret",
                    "content:///missing-authority",
                    "content://user@media/image/spoofed",
                    "content://media/image/1",
                    "content://media/image/2",
                    "https://example.com/file.jpg",
                ),
                allowMultiple = false,
            ),
        )
    }

    @Test
    fun multipleModeDeduplicatesAndRejectsControlCharacters() {
        assertEquals(
            listOf("content://media/image/1", "content://media/image/2"),
            FileChooserRules.sanitizedUris(
                listOf(
                    "content://media/image/1",
                    "content://media/image/1",
                    "content://media/image/2",
                    "content://media/image/3\nspoofed",
                ),
                allowMultiple = true,
            ),
        )
    }

    @Test
    fun navigationTabSwitchAndLifecycleInvalidateResult() {
        val current = FileChooserState("tab-a", 4, tabExists = true, isActivityResumed = true)
        assertTrue(FileChooserRules.isCurrent(identity, current))
        assertFalse(FileChooserRules.isCurrent(identity, current.copy(navigationGeneration = 5)))
        assertFalse(FileChooserRules.isCurrent(identity, current.copy(selectedTabId = "tab-b")))
        assertFalse(FileChooserRules.isCurrent(identity, current.copy(isActivityResumed = false)))
        assertFalse(FileChooserRules.isCurrent(identity, current.copy(tabExists = false)))
    }

    @Test
    fun mimeTypeMustMatchValidAcceptPatterns() {
        assertTrue(FileChooserRules.acceptsMimeType("image/jpeg", arrayOf("image/*")))
        assertTrue(FileChooserRules.acceptsMimeType("image/jpeg", arrayOf("image/jpeg")))
        assertTrue(FileChooserRules.acceptsMimeType("application/pdf", emptyArray()))
        assertFalse(FileChooserRules.acceptsMimeType("text/plain", arrayOf("image/*")))
        assertFalse(FileChooserRules.acceptsMimeType(null, arrayOf("*/*")))
    }

    @Test
    fun resultDeliveryCompletesExactlyOnce() {
        val delivered = mutableListOf<String?>()
        val delivery = FileChooserResultDelivery<String?> { value -> delivered += value }

        assertTrue(delivery.complete(null))
        assertFalse(delivery.complete("late-result"))
        assertEquals(listOf<String?>(null), delivered)
    }

    @Test
    fun captureUsesOnlyExplicitMediaAcceptTypes() {
        assertEquals(
            "android.media.action.IMAGE_CAPTURE",
            FileChooserRules.captureAction(BrowserEngineFileCapture.User, listOf("image/*")),
        )
        assertEquals(
            "android.media.action.VIDEO_CAPTURE",
            FileChooserRules.captureAction(
                BrowserEngineFileCapture.Environment,
                listOf("video/mp4"),
            ),
        )
        assertEquals(
            null,
            FileChooserRules.captureAction(BrowserEngineFileCapture.Any, listOf("*/*")),
        )
        assertEquals(
            null,
            FileChooserRules.captureAction(BrowserEngineFileCapture.None, listOf("image/*")),
        )
    }

    @Test
    fun aPrivateTabsCaptureLeavesTheGalleryOnceItsCopyIsStaged() {
        assertTrue(FileChooserRules.keepsCapture(delivered = true, stagedCopy = true, privateTab = false))
        assertFalse(FileChooserRules.keepsCapture(delivered = true, stagedCopy = true, privateTab = true))
        // Without a staged copy the upload still reads the capture itself, so it has to stay.
        assertTrue(FileChooserRules.keepsCapture(delivered = true, stagedCopy = false, privateTab = true))
        assertFalse(FileChooserRules.keepsCapture(delivered = false, stagedCopy = false, privateTab = false))
    }

    @Test
    fun ownedCaptureNamesMatchOnlyCandyCaptureMediaFiles() {
        assertTrue(FileCaptureStore.isOwnedCaptureName("candy-capture-1700000000000.jpg"))
        assertTrue(FileCaptureStore.isOwnedCaptureName("candy-capture-1700000000000.mp4"))
        assertFalse(FileCaptureStore.isOwnedCaptureName("IMG_20261201.jpg"))
        assertFalse(FileCaptureStore.isOwnedCaptureName("candy-capture-1700000000000.txt"))
        assertFalse(FileCaptureStore.isOwnedCaptureName(null))
    }

    @Test
    fun settleAsyncFallsBackToIoExecutorWhenScopedExecutorCancelsInQueueOrBeforeStart() {
        val lane = Executors.newSingleThreadExecutor { Thread(it, "capture-lane") }
        val fallbackPool = Executors.newSingleThreadExecutor { Thread(it, "capture-fallback") }
        val gate = CountDownLatch(1)
        try {
            BrowserDispatchers.setOverridesForTesting(
                io = lane.asCoroutineDispatcher(),
                mainImmediate = Dispatchers.Unconfined,
            )
            val scope = BrowserDispatchers.newControllerScope()
            val scoped = BrowserDispatchers.scopedExecutor(scope, BrowserDispatchers.singleLane())
            val fallbackThreads = mutableListOf<String>()
            val calls = AtomicInteger(0)
            val fallbackDone = CountDownLatch(2)
            val fallbackExecutor = java.util.concurrent.Executor { task ->
                fallbackPool.execute {
                    fallbackThreads += Thread.currentThread().name
                    task.run()
                    fallbackDone.countDown()
                }
            }

            // Hold singleLane with a blocker while enqueuing settle, then cancel scope before it runs.
            val blockerEntered = CountDownLatch(1)
            scoped.execute {
                blockerEntered.countDown()
                gate.await(5, TimeUnit.SECONDS)
            }
            assertTrue(blockerEntered.await(5, TimeUnit.SECONDS))

            FileCaptureSettleRules.dispatch(scoped, fallbackExecutor) {
                calls.incrementAndGet()
            }
            scope.cancel()
            gate.countDown()

            // A second settle after scope cancellation must also dispatch onto fallbackExecutor once.
            FileCaptureSettleRules.dispatch(scoped, fallbackExecutor) {
                calls.incrementAndGet()
            }

            assertTrue(fallbackDone.await(5, TimeUnit.SECONDS))
            assertEquals(2, calls.get())
            assertEquals(listOf("capture-fallback", "capture-fallback"), fallbackThreads)
        } finally {
            gate.countDown()
            lane.shutdownNow()
            fallbackPool.shutdownNow()
        }
    }
}
