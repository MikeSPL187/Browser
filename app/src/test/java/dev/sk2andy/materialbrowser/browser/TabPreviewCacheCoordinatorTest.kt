package dev.sk2andy.materialbrowser.browser

import dev.sk2andy.materialbrowser.data.TabPreviewQuality
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TabPreviewCacheCoordinatorTest {
    private class FakeBitmap(
        val id: String,
        val byteCount: Int,
        val quality: TabPreviewQuality? = TabPreviewQuality(visualRange = 120, nearBlackFraction = 0.1f),
    ) {
        var recycled = false
    }

    private class FakeByteBoundedLru(
        private val maxBytes: Int,
        private val onRemovedWithoutReplacement: (String, FakeBitmap) -> Unit,
    ) : TabPreviewCacheCoordinator.LruBacking<FakeBitmap> {
        private val entries = LinkedHashMap<String, FakeBitmap>(16, 0.75f, true)
        var currentBytes = 0
            private set

        override fun get(key: String): FakeBitmap? = entries[key]

        override fun put(key: String, value: FakeBitmap) {
            val previous = entries.put(key, value)
            if (previous != null) {
                currentBytes -= sizeOf(previous)
            }
            currentBytes += sizeOf(value)
            trimToSize(maxBytes)
        }

        override fun remove(key: String) {
            val removed = entries.remove(key) ?: return
            currentBytes -= sizeOf(removed)
            onRemovedWithoutReplacement(key, removed)
        }

        override fun trimToSize(maxSize: Int) {
            val iterator = entries.entries.iterator()
            while (currentBytes > maxSize && iterator.hasNext()) {
                val (key, value) = iterator.next()
                iterator.remove()
                currentBytes -= sizeOf(value)
                onRemovedWithoutReplacement(key, value)
            }
        }

        override fun evictAll() = trimToSize(0)

        private fun sizeOf(bitmap: FakeBitmap): Int =
            if (bitmap.recycled) 1 else bitmap.byteCount.coerceAtLeast(1)
    }

    @Test
    fun `initial restore selects only adjacent radius around selected tab`() {
        val ordered = listOf("t0", "t1", "t2", "t3", "t4", "t5", "t6")

        assertEquals(
            listOf("t1", "t2", "t3", "t4", "t5"),
            TabPreviewCacheRules.initialRestoreTabIds(ordered, selectedTabId = "t3"),
        )
        assertEquals(
            listOf("t0", "t1", "t2"),
            TabPreviewCacheRules.initialRestoreTabIds(ordered, selectedTabId = "t0"),
        )
        assertEquals(
            listOf("t4", "t5", "t6"),
            TabPreviewCacheRules.initialRestoreTabIds(ordered, selectedTabId = "t6"),
        )
        assertEquals(
            listOf("t0", "t1", "t2", "t3", "t4"),
            TabPreviewCacheRules.initialRestoreTabIds(ordered, selectedTabId = "missing"),
        )
    }

    @Test
    fun `overview restore order radiates outward from selected tab`() {
        val ordered = listOf("t0", "t1", "t2", "t3", "t4")

        val prioritized = TabPreviewCacheRules.restoreOrderAroundSelection(ordered, selectedTabId = "t2")
        assertEquals("t2", prioritized.first())
        assertEquals(setOf("t1", "t3"), prioritized.subList(1, 3).toSet())
        assertEquals(setOf("t0", "t4"), prioritized.subList(3, 5).toSet())
    }

    @Test
    fun `lru cache bounds memory and never recycles evicted bitmaps`() {
        val images = mutableMapOf<String, FakeBitmap>()
        val lru = FakeByteBoundedLru(maxBytes = 10) { key, old ->
            if (images[key] === old) images.remove(key)
        }
        val coordinator = createCoordinator(images = images, lru = lru)

        val a = FakeBitmap("a", byteCount = 4)
        val b = FakeBitmap("b", byteCount = 4)
        val c = FakeBitmap("c", byteCount = 4)
        coordinator.put("a", a)
        coordinator.touch("a") // keep "a" warmer than "b" if reordered, though "b" was just put
        coordinator.put("b", b)
        coordinator.touch("a") // "a" is now MRU, "b" is LRU
        coordinator.put("c", c) // total would be 12 > 10 -> evicts "b"

        assertEquals(setOf("a", "c"), images.keys)
        assertEquals(8, lru.currentBytes)
        assertFalse("evicted bitmap must not be recycled synchronously", b.recycled)
    }

    @Test
    fun `restoreInitial loads only selected plus adjacent tabs and ensureRestored loads missing on demand`() {
        val disk = mutableMapOf(
            "t0" to FakeBitmap("t0", 2),
            "t1" to FakeBitmap("t1", 2),
            "t2" to FakeBitmap("t2", 2),
            "t3" to FakeBitmap("t3", 2),
            "t4" to FakeBitmap("t4", 2),
            "t5" to FakeBitmap("t5", 2),
            "t6" to FakeBitmap("t6", 2),
        )
        val images = mutableMapOf<String, FakeBitmap>()
        val mainThread = ArrayDeque<() -> Unit>()
        val prunedWith = mutableListOf<Set<String>>()
        val loadedBatches = mutableListOf<List<String>>()

        val coordinator = createCoordinator(
            images = images,
            disk = disk,
            mainThread = mainThread,
            prunedWith = prunedWith,
            loadedBatches = loadedBatches,
        )

        coordinator.restoreInitial(
            orderedTabIds = listOf("t0", "t1", "t2", "t3", "t4", "t5", "t6"),
            selectedTabId = "t3",
            validPersistedTabIds = setOf("t0", "t1", "t2", "t3", "t4", "t5", "t6"),
        )
        drain(mainThread)

        assertEquals(listOf(setOf("t0", "t1", "t2", "t3", "t4", "t5", "t6")), prunedWith)
        assertEquals(listOf(listOf("t1", "t2", "t3", "t4", "t5")), loadedBatches)
        assertEquals(setOf("t1", "t2", "t3", "t4", "t5"), images.keys)

        // Opening Tab Overview loads remaining missing tabs without re-loading already cached ones.
        coordinator.ensureRestored(listOf("t3", "t2", "t4", "t1", "t5", "t0", "t6"))
        drain(mainThread)
        assertEquals(listOf("t0", "t6"), loadedBatches.last())
        assertEquals(setOf("t0", "t1", "t2", "t3", "t4", "t5", "t6"), images.keys)
    }

    @Test
    fun `failed restored preview is deleted from disk off main thread`() {
        val badBitmap = FakeBitmap(
            "bad",
            byteCount = 2,
            quality = TabPreviewQuality(visualRange = 0, nearBlackFraction = 1.0f),
        )
        val disk = mutableMapOf("bad" to badBitmap)
        val images = mutableMapOf<String, FakeBitmap>()
        val deleted = mutableListOf<String>()
        val mainThread = ArrayDeque<() -> Unit>()

        val coordinator = createCoordinator(
            images = images,
            disk = disk,
            deleted = deleted,
            mainThread = mainThread,
        )
        coordinator.ensureRestored(listOf("bad"))
        drain(mainThread)

        assertTrue(badBitmap.recycled)
        assertEquals(listOf("bad"), deleted)
        assertNull(images["bad"])
    }

    @Test
    fun `capture quality runs on worker thread before updating previews and respects clear epoch`() {
        val images = mutableMapOf<String, FakeBitmap>()
        val mainThread = ArrayDeque<() -> Unit>()
        val workerTasks = ArrayDeque<Runnable>()
        val saved = mutableMapOf<String, FakeBitmap>()
        val coordinator = createCoordinator(
            images = images,
            saved = saved,
            mainThread = mainThread,
            qualityExecutor = Executor { workerTasks.addLast(it) },
        )

        val good = FakeBitmap("tab-1", byteCount = 4)
        var finished = 0
        coordinator.evaluateAndStoreCapture("tab-1", good, isStillValid = { true }) { finished++ }

        // Not scored yet: neither main-thread previews nor completion callback has fired.
        assertTrue(images.isEmpty())
        assertEquals(0, finished)
        assertEquals(1, workerTasks.size)

        workerTasks.removeFirst().run()
        assertTrue(images.isEmpty()) // Still waiting for main thread post.
        drain(mainThread)
        assertEquals(good, images["tab-1"])
        assertEquals(good, saved["tab-1"])
        assertEquals(1, finished)

        // If browsing data is cleared while worker is evaluating, stale capture is discarded & recycled.
        val stale = FakeBitmap("tab-1", byteCount = 4)
        coordinator.evaluateAndStoreCapture("tab-1", stale, isStillValid = { true }) { finished++ }
        coordinator.clear()
        workerTasks.removeFirst().run()
        drain(mainThread)
        assertTrue(stale.recycled)
        assertNull(images["tab-1"])
        assertEquals(2, finished)
    }

    @Test
    fun `trimOnMemoryPressure evicts background previews while keeping active tabs`() {
        val images = mutableMapOf<String, FakeBitmap>()
        val coordinator = createCoordinator(images = images)
        val active = FakeBitmap("selected", 4)
        val companion = FakeBitmap("split", 4)
        val bg1 = FakeBitmap("bg1", 4)
        val bg2 = FakeBitmap("bg2", 4)

        coordinator.put("selected", active)
        coordinator.put("split", companion)
        coordinator.put("bg1", bg1)
        coordinator.put("bg2", bg2)

        coordinator.trimOnMemoryPressure(keptTabIds = setOf("selected", "split"))

        assertEquals(setOf("selected", "split"), images.keys)
        assertFalse(bg1.recycled)
        assertFalse(bg2.recycled)
    }

    @Test
    fun `rejected worker execution recycles bitmap and invokes completion`() {
        val images = mutableMapOf<String, FakeBitmap>()
        val coordinator = createCoordinator(
            images = images,
            qualityExecutor = Executor { throw RejectedExecutionException("shut down") },
        )
        val bitmap = FakeBitmap("t1", 4)
        var finished = 0

        coordinator.evaluateAndStoreCapture("t1", bitmap, isStillValid = { true }) { finished++ }

        assertTrue(bitmap.recycled)
        assertEquals(1, finished)
        assertTrue(images.isEmpty())
    }

    private fun createCoordinator(
        images: MutableMap<String, FakeBitmap>,
        lru: FakeByteBoundedLru = FakeByteBoundedLru(maxBytes = 64) { key, old ->
            if (images[key] === old) images.remove(key)
        },
        disk: MutableMap<String, FakeBitmap> = mutableMapOf(),
        saved: MutableMap<String, FakeBitmap> = mutableMapOf(),
        deleted: MutableList<String> = mutableListOf(),
        prunedWith: MutableList<Set<String>> = mutableListOf(),
        loadedBatches: MutableList<List<String>> = mutableListOf(),
        mainThread: ArrayDeque<() -> Unit> = ArrayDeque(),
        qualityExecutor: Executor = Executor { it.run() },
    ): TabPreviewCacheCoordinator<FakeBitmap> {
        val store = object : TabPreviewCacheCoordinator.Store<FakeBitmap> {
            override fun prune(validTabIds: Set<String>) {
                prunedWith += validTabIds
            }

            override fun load(
                tabIds: Collection<String>,
                onLoaded: (String, FakeBitmap) -> Unit,
                onComplete: () -> Unit,
            ) {
                loadedBatches += tabIds.toList()
                tabIds.forEach { id -> disk[id]?.let { onLoaded(id, it) } }
                onComplete()
            }

            override fun save(tabId: String, bitmap: FakeBitmap) {
                saved[tabId] = bitmap
            }

            override fun delete(tabId: String) {
                deleted += tabId
                disk.remove(tabId)
            }

            override fun clear() {
                disk.clear()
                saved.clear()
            }
        }
        return TabPreviewCacheCoordinator(
            images = images,
            lruCache = lru,
            store = store,
            isRecycled = FakeBitmap::recycled,
            recycle = { it.recycled = true },
            evaluateQuality = FakeBitmap::quality,
            canAcceptRestored = { true },
            isDestroyed = { false },
            postToMainThread = { task -> mainThread.addLast(task) },
            qualityExecutor = qualityExecutor,
        )
    }

    private fun drain(queue: ArrayDeque<() -> Unit>) {
        while (queue.isNotEmpty()) queue.removeFirst()()
    }
}
