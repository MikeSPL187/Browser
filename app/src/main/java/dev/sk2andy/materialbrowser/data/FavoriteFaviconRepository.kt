package dev.sk2andy.materialbrowser.data

import android.content.Context
import android.graphics.Bitmap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Site icons saved by page url, for favorites and, in a directory of their own, Essentials. */
internal class FavoriteFaviconRepository private constructor(
    context: Context,
    directoryName: String = FavoriteFaviconStore.DIRECTORY_NAME,
) {
    private val store = FavoriteFaviconStore(context.applicationContext, directoryName)
    private val client = FaviconClient()
    private val diskExecutor: ExecutorService = Executors.newSingleThreadExecutor { task ->
        Thread(task, "favorite-favicon-disk")
    }
    private val networkThreadIndex = AtomicInteger(0)
    private val networkExecutor: ExecutorService = Executors.newFixedThreadPool(NETWORK_THREADS) { task ->
        Thread(task, "favorite-favicon-net-${networkThreadIndex.incrementAndGet()}")
    }
    private val inFlightFetches = ConcurrentHashMap.newKeySet<String>()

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
        networkExecutor.execute {
            val fetched = try {
                client.fetch(url)
            } finally {
                inFlightFetches.remove(cacheId)
            } ?: return@execute
            diskExecutor.execute {
                try {
                    store.save(url, fetched)
                } finally {
                    fetched.recycle()
                }
            }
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

    fun flush(): Boolean = networkExecutor.awaitIdle() && diskExecutor.awaitIdle()

    companion object {
        private const val NETWORK_THREADS = 2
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
