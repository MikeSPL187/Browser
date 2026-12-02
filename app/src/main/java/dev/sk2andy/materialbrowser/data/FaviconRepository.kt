package dev.sk2andy.materialbrowser.data

import android.content.Context
import android.graphics.Bitmap
import dev.sk2andy.materialbrowser.browser.BrowserDispatchers
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

class FaviconRepository private constructor(
    context: Context,
    private val executor: Executor = BrowserDispatchers.asExecutor(BrowserDispatchers.singleLane()),
    private val fetchExecutor: Executor = BrowserDispatchers.asExecutor(BrowserDispatchers.limited(FETCH_PARALLELISM)),
) {
    private val store = FaviconStore(context.applicationContext)
    private val client = FaviconClient()
    private val pendingFetches = AtomicInteger(0)

    fun restore(validTabIds: Set<String>, onLoaded: (String, Bitmap) -> Unit) {
        executor.execute {
            store.prune(validTabIds)
            validTabIds.forEach { tabId ->
                store.load(tabId)?.let { bitmap -> onLoaded(tabId, bitmap) }
            }
        }
    }

    fun save(tabId: String, bitmap: Bitmap) {
        if (
            bitmap.isRecycled ||
            bitmap.width !in 1..MAX_FAVICON_BITMAP_DIMENSION ||
            bitmap.height !in 1..MAX_FAVICON_BITMAP_DIMENSION
        ) return
        val snapshot = bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return
        executor.execute {
            try {
                store.save(tabId, snapshot)
            } finally {
                snapshot.recycle()
            }
        }
    }

    fun fetch(
        pageUrl: String,
        shouldFetch: () -> Boolean,
        onLoaded: (Bitmap?) -> Unit,
    ): Boolean {
        while (true) {
            val current = pendingFetches.get()
            if (current >= MAX_PENDING_FETCHES) return false
            if (pendingFetches.compareAndSet(current, current + 1)) break
        }
        return try {
            fetchExecutor.execute {
                try {
                    onLoaded(if (shouldFetch()) client.fetch(pageUrl) else null)
                } finally {
                    pendingFetches.decrementAndGet()
                }
            }
            true
        } catch (error: Throwable) {
            pendingFetches.decrementAndGet()
            false
        }
    }

    fun delete(tabId: String) {
        executor.execute { store.delete(tabId) }
    }

    fun clear() {
        executor.execute(store::clear)
    }

    fun flush(): Boolean = executor.awaitIdle()

    companion object {
        private const val FETCH_PARALLELISM = 2
        private const val MAX_PENDING_FETCHES = 10

        @Volatile
        private var instance: FaviconRepository? = null

        fun get(context: Context): FaviconRepository = instance ?: synchronized(this) {
            instance ?: FaviconRepository(context).also { instance = it }
        }
    }
}
