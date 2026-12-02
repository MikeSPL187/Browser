package dev.sk2andy.materialbrowser.browser

import android.graphics.Bitmap
import android.graphics.Color
import android.util.LruCache
import dev.sk2andy.materialbrowser.data.TabPreviewCaptureRules
import dev.sk2andy.materialbrowser.data.TabPreviewQuality
import dev.sk2andy.materialbrowser.data.TabPreviewRepository
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

internal object TabPreviewCacheRules {
    const val MAX_CACHE_BYTES = 16 * 1024 * 1024
    const val INITIAL_ADJACENT_RADIUS = 2
    private const val NEAR_BLACK_CHANNEL_MAX = 16
    private const val SAMPLE_COLUMNS = 12
    private const val SAMPLE_ROWS = 18

    fun initialRestoreTabIds(
        orderedTabIds: List<String>,
        selectedTabId: String,
        radius: Int = INITIAL_ADJACENT_RADIUS,
    ): List<String> {
        if (orderedTabIds.isEmpty()) return emptyList()
        val safeRadius = radius.coerceAtLeast(0)
        val selectedIndex = orderedTabIds.indexOf(selectedTabId)
        if (selectedIndex < 0) return orderedTabIds.take(safeRadius * 2 + 1)
        val start = (selectedIndex - safeRadius).coerceAtLeast(0)
        val end = (selectedIndex + safeRadius).coerceAtMost(orderedTabIds.lastIndex)
        return orderedTabIds.subList(start, end + 1)
    }

    fun restoreOrderAroundSelection(
        orderedTabIds: List<String>,
        selectedTabId: String,
    ): List<String> {
        if (orderedTabIds.isEmpty()) return emptyList()
        val selectedIndex = orderedTabIds.indexOf(selectedTabId)
        if (selectedIndex < 0) return orderedTabIds
        return orderedTabIds.indices
            .sortedBy { index -> abs(index - selectedIndex) }
            .map(orderedTabIds::get)
    }

    fun computeBitmapQuality(bitmap: Bitmap): TabPreviewQuality? {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
        val width = bitmap.width
        val height = bitmap.height
        var minimumRed = 255
        var minimumGreen = 255
        var minimumBlue = 255
        var maximumRed = 0
        var maximumGreen = 0
        var maximumBlue = 0
        var nearBlackSamples = 0
        repeat(SAMPLE_COLUMNS) { column ->
            val x = ((column + 0.5f) * width / SAMPLE_COLUMNS).toInt().coerceIn(0, width - 1)
            repeat(SAMPLE_ROWS) { row ->
                val sampledHeight = height * 0.72f
                val y = (height * 0.1f + (row + 0.5f) * sampledHeight / SAMPLE_ROWS)
                    .toInt()
                    .coerceIn(0, height - 1)
                val color = bitmap.getPixel(x, y)
                val red = Color.red(color)
                val green = Color.green(color)
                val blue = Color.blue(color)
                if (
                    red <= NEAR_BLACK_CHANNEL_MAX &&
                    green <= NEAR_BLACK_CHANNEL_MAX &&
                    blue <= NEAR_BLACK_CHANNEL_MAX
                ) {
                    nearBlackSamples++
                }
                minimumRed = minOf(minimumRed, red)
                minimumGreen = minOf(minimumGreen, green)
                minimumBlue = minOf(minimumBlue, blue)
                maximumRed = maxOf(maximumRed, red)
                maximumGreen = maxOf(maximumGreen, green)
                maximumBlue = maxOf(maximumBlue, blue)
            }
        }
        return TabPreviewQuality(
            visualRange = maxOf(
                maximumRed - minimumRed,
                maximumGreen - minimumGreen,
                maximumBlue - minimumBlue,
            ),
            nearBlackFraction = nearBlackSamples.toFloat() / (SAMPLE_COLUMNS * SAMPLE_ROWS),
        )
    }
}

/**
 * Coordinates the bounded in-memory preview [LruCache] paired with Compose's [images] map,
 * lazy on-demand disk restores, and off-main-thread preview quality scoring.
 */
internal class TabPreviewCacheCoordinator<B : Any>(
    private val images: MutableMap<String, B>,
    private val lruCache: LruBacking<B>,
    private val store: Store<B>,
    private val isRecycled: (B) -> Boolean,
    private val recycle: (B) -> Unit,
    private val evaluateQuality: (B) -> TabPreviewQuality?,
    private val canAcceptRestored: (String) -> Boolean,
    private val isDestroyed: () -> Boolean,
    private val postToMainThread: (() -> Unit) -> Unit,
    private val qualityExecutor: Executor,
    private val shutdownExecutor: () -> Unit = {},
) {
    interface Store<B> {
        fun prune(validTabIds: Set<String>)
        fun load(tabIds: Collection<String>, onLoaded: (String, B) -> Unit, onComplete: () -> Unit)
        fun save(tabId: String, bitmap: B)
        fun delete(tabId: String)
        fun clear()
    }

    interface LruBacking<B> {
        fun get(key: String): B?
        fun put(key: String, value: B)
        fun remove(key: String)
        fun trimToSize(maxSize: Int)
        fun evictAll()
    }

    var epoch: Int = 0
        private set

    private var restoreBatchSequence = 0L
    private val pendingDiskLoads = mutableMapOf<String, Long>()

    fun put(tabId: String, bitmap: B) {
        if (isRecycled(bitmap)) return
        lruCache.put(tabId, bitmap)
        images[tabId] = bitmap
    }

    fun touch(tabId: String) {
        lruCache.get(tabId)
    }

    fun remove(tabId: String) {
        lruCache.remove(tabId)
        images.remove(tabId)
    }

    fun clear() {
        epoch++
        pendingDiskLoads.clear()
        lruCache.evictAll()
        images.clear()
        store.clear()
    }

    fun release() {
        epoch++
        pendingDiskLoads.clear()
        lruCache.evictAll()
        images.clear()
        shutdownExecutor()
    }

    fun trimOnMemoryPressure(keptTabIds: Set<String>) {
        val preserved = keptTabIds.mapNotNull { tabId ->
            val bitmap = lruCache.get(tabId) ?: images[tabId]
            bitmap?.takeUnless(isRecycled)?.let { tabId to it }
        }
        lruCache.trimToSize(0)
        images.keys.toList().filterNot(keptTabIds::contains).forEach(images::remove)
        preserved.forEach { (tabId, bitmap) ->
            put(tabId, bitmap)
        }
    }

    fun restoreInitial(
        orderedTabIds: List<String>,
        selectedTabId: String,
        validPersistedTabIds: Set<String>,
    ) {
        store.prune(validPersistedTabIds)
        ensureRestored(TabPreviewCacheRules.initialRestoreTabIds(orderedTabIds, selectedTabId))
    }

    fun ensureRestored(tabIds: List<String>) {
        if (isDestroyed() || tabIds.isEmpty()) return
        val missing = tabIds.filter { tabId ->
            images[tabId] == null &&
                tabId !in pendingDiskLoads &&
                canAcceptRestored(tabId)
        }
        if (missing.isEmpty()) return
        val batchId = ++restoreBatchSequence
        val restoreEpoch = epoch
        missing.forEach { tabId -> pendingDiskLoads[tabId] = batchId }
        store.load(
            tabIds = missing,
            onLoaded = { tabId, bitmap ->
                val quality = if (isRecycled(bitmap)) null else evaluateQuality(bitmap)
                if (quality == null || TabPreviewCaptureRules.isLikelyFailedCapture(quality)) {
                    if (!isRecycled(bitmap)) recycle(bitmap)
                    store.delete(tabId)
                    postToMainThread {
                        if (pendingDiskLoads[tabId] == batchId) pendingDiskLoads.remove(tabId)
                    }
                } else {
                    postToMainThread {
                        if (pendingDiskLoads[tabId] == batchId) pendingDiskLoads.remove(tabId)
                        if (
                            !isDestroyed() &&
                            epoch == restoreEpoch &&
                            !isRecycled(bitmap) &&
                            canAcceptRestored(tabId) &&
                            images[tabId] == null
                        ) {
                            put(tabId, bitmap)
                        } else if (!isRecycled(bitmap)) {
                            recycle(bitmap)
                        }
                    }
                }
            },
            onComplete = {
                postToMainThread {
                    pendingDiskLoads.entries.removeAll { (_, id) -> id == batchId }
                }
            },
        )
    }

    fun evaluateAndStoreCapture(
        tabId: String,
        bitmap: B,
        isStillValid: () -> Boolean,
        onFinished: () -> Unit,
    ) {
        val captureEpoch = epoch
        try {
            qualityExecutor.execute {
                val quality = if (isRecycled(bitmap)) null else evaluateQuality(bitmap)
                postToMainThread {
                    try {
                        if (
                            !isDestroyed() &&
                            epoch == captureEpoch &&
                            !isRecycled(bitmap) &&
                            isStillValid() &&
                            quality != null &&
                            TabPreviewCaptureRules.shouldStorePixelCopy(quality)
                        ) {
                            put(tabId, bitmap)
                            store.save(tabId, bitmap)
                        } else if (!isRecycled(bitmap)) {
                            recycle(bitmap)
                        }
                    } finally {
                        onFinished()
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            if (!isRecycled(bitmap)) recycle(bitmap)
            onFinished()
        }
    }

    companion object {
        fun forBitmaps(
            images: MutableMap<String, Bitmap>,
            repository: TabPreviewRepository,
            canAcceptRestored: (String) -> Boolean,
            isDestroyed: () -> Boolean,
            postToMainThread: (() -> Unit) -> Unit,
            maxBytes: Int = TabPreviewCacheRules.MAX_CACHE_BYTES,
        ): TabPreviewCacheCoordinator<Bitmap> {
            val androidLru = object : LruCache<String, Bitmap>(maxBytes) {
                override fun sizeOf(key: String, value: Bitmap): Int =
                    if (value.isRecycled) 1 else value.allocationByteCount.coerceAtLeast(1)

                override fun entryRemoved(
                    evicted: Boolean,
                    key: String,
                    oldValue: Bitmap,
                    newValue: Bitmap?,
                ) {
                    // Never recycle oldValue synchronously: Compose ImageBitmap transitions may still draw it.
                    if (newValue == null && images[key] === oldValue) {
                        images.remove(key)
                    }
                }
            }
            val backing = object : LruBacking<Bitmap> {
                override fun get(key: String): Bitmap? = androidLru.get(key)
                override fun put(key: String, value: Bitmap) {
                    androidLru.put(key, value)
                }
                override fun remove(key: String) {
                    androidLru.remove(key)
                }
                override fun trimToSize(maxSize: Int) = androidLru.trimToSize(maxSize)
                override fun evictAll() = androidLru.evictAll()
            }
            val store = object : Store<Bitmap> {
                override fun prune(validTabIds: Set<String>) = repository.prune(validTabIds)
                override fun load(
                    tabIds: Collection<String>,
                    onLoaded: (String, Bitmap) -> Unit,
                    onComplete: () -> Unit,
                ) = repository.load(tabIds, onLoaded, onComplete)
                override fun save(tabId: String, bitmap: Bitmap) = repository.save(tabId, bitmap)
                override fun delete(tabId: String) = repository.delete(tabId)
                override fun clear() = repository.clear()
            }
            val released = AtomicBoolean(false)
            val lane = BrowserDispatchers.asExecutor(BrowserDispatchers.singleLane())
            val executor = Executor { task ->
                if (released.get()) {
                    throw RejectedExecutionException("TabPreviewCacheCoordinator released")
                }
                lane.execute(task)
            }
            return TabPreviewCacheCoordinator(
                images = images,
                lruCache = backing,
                store = store,
                isRecycled = Bitmap::isRecycled,
                recycle = Bitmap::recycle,
                evaluateQuality = TabPreviewCacheRules::computeBitmapQuality,
                canAcceptRestored = canAcceptRestored,
                isDestroyed = isDestroyed,
                postToMainThread = postToMainThread,
                qualityExecutor = executor,
                shutdownExecutor = { released.set(true) },
            )
        }
    }
}
