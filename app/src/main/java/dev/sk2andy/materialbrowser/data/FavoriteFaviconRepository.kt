package dev.sk2andy.materialbrowser.data

import android.content.Context
import android.graphics.Bitmap
import dev.sk2andy.materialbrowser.browser.BrowserDispatchers
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

/** Site icons saved by page url, for favorites and, in a directory of their own, Essentials. */
internal class FavoriteFaviconRepository private constructor(
    context: Context,
    directoryName: String = FavoriteFaviconStore.DIRECTORY_NAME,
    private val diskExecutor: Executor = BrowserDispatchers.asExecutor(BrowserDispatchers.singleLane()),
    private val networkExecutor: Executor = BrowserDispatchers.asExecutor(BrowserDispatchers.limited(NETWORK_PARALLELISM)),
) {
    private val store = FavoriteFaviconStore(context.applicationContext, directoryName)
    private val client = FaviconClient()
    private val inFlightFetches = ConcurrentHashMap.newKeySet<String>()
    private val networkFlushLock = Any()
    private val activeNetworkTasks = AtomicInteger(0)

    fun capture(url: String, bitmap: Bitmap?) {
        val snapshot = bitmap
            ?.takeUnless(Bitmap::isRecycled)
            ?.takeIf { icon ->
                icon.width in 1..MAX_FAVICON_BITMAP_DIMENSION &&
                    icon.height in 1..MAX_FAVICON_BITMAP_DIMENSION
            }
            ?.copy(Bitmap.Config.ARGB_8888, false)
        if (snapshot != null) {
            diskExecutor.execute {
                try {
                    store.save(url, snapshot)
                } finally {
                    snapshot.recycle()
                }
            }
            return
        }
        val cacheId = FaviconFetchRules.cacheId(url) ?: return
        if (!inFlightFetches.add(cacheId)) return
        activeNetworkTasks.incrementAndGet()
        try {
            networkExecutor.execute {
                try {
                    val fetched = try {
                        client.fetch(url)
                    } finally {
                        inFlightFetches.remove(cacheId)
                    }
                    if (fetched != null) {
                        diskExecutor.execute {
                            try {
                                store.save(url, fetched)
                            } finally {
                                fetched.recycle()
                            }
                        }
                    }
                } finally {
                    synchronized(networkFlushLock) {
                        if (activeNetworkTasks.decrementAndGet() == 0) {
                            (networkFlushLock as Object).notifyAll()
                        }
                    }
                }
            }
        } catch (error: Throwable) {
            inFlightFetches.remove(cacheId)
            synchronized(networkFlushLock) {
                if (activeNetworkTasks.decrementAndGet() == 0) {
                    (networkFlushLock as Object).notifyAll()
                }
            }
            throw error
        }
    }

    fun loadAll(urls: List<String>): Map<String, Bitmap> {
        val bitmapsByCacheId = mutableMapOf<String, Bitmap?>()
        val loadedByUrl = mutableMapOf<String, Bitmap>()
        urls.forEach { url ->
            val cacheId = FaviconFetchRules.cacheId(url) ?: return@forEach
            if (!bitmapsByCacheId.containsKey(cacheId)) {
                bitmapsByCacheId[cacheId] = store.load(url)
            }
            bitmapsByCacheId[cacheId]?.let { bitmap ->
                loadedByUrl[url] = bitmap
            }
        }
        return loadedByUrl
    }

    fun loadAll(
        urls: List<String>,
        onLoaded: (Map<String, Bitmap>) -> Unit,
    ) {
        val snapshot = urls.toList()
        diskExecutor.execute { onLoaded(loadAll(snapshot)) }
    }

    fun prune(validUrls: Set<String>) {
        val snapshot = validUrls.toSet()
        diskExecutor.execute { store.prune(snapshot) }
    }

    fun flush(): Boolean {
        val networkFlushed = runCatching {
            synchronized(networkFlushLock) {
                while (activeNetworkTasks.get() > 0) {
                    (networkFlushLock as Object).wait()
                }
            }
            true
        }.getOrDefault(false)
        return networkFlushed && diskExecutor.awaitIdle()
    }

    companion object {
        private const val NETWORK_PARALLELISM = 4
        private const val ESSENTIALS_DIRECTORY_NAME = "essential_favicons"

        @Volatile
        private var instance: FavoriteFaviconRepository? = null

        @Volatile
        private var essentialsInstance: FavoriteFaviconRepository? = null

        fun get(context: Context): FavoriteFaviconRepository = instance ?: synchronized(this) {
            instance ?: FavoriteFaviconRepository(context).also { instance = it }
        }

        fun essentials(context: Context): FavoriteFaviconRepository =
            essentialsInstance ?: synchronized(this) {
                essentialsInstance ?: FavoriteFaviconRepository(context, ESSENTIALS_DIRECTORY_NAME)
                    .also { essentialsInstance = it }
            }
    }
}
