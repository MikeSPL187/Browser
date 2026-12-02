package dev.sk2andy.materialbrowser.data

import android.content.Context
import android.graphics.Bitmap
import dev.sk2andy.materialbrowser.browser.BrowserDispatchers
import java.util.concurrent.Executor

class TabPreviewRepository private constructor(
    context: Context,
    private val executor: Executor = BrowserDispatchers.asExecutor(BrowserDispatchers.singleLane()),
) {
    private val store = TabPreviewStore(context.applicationContext)

    fun restore(validTabIds: Set<String>, onLoaded: (String, Bitmap) -> Unit) {
        executor.execute {
            store.prune(validTabIds)
            validTabIds.forEach { tabId ->
                store.load(tabId)?.let { bitmap -> onLoaded(tabId, bitmap) }
            }
        }
    }

    fun prune(validTabIds: Set<String>) {
        executor.execute { store.prune(validTabIds) }
    }

    fun load(
        tabIds: Collection<String>,
        onLoaded: (String, Bitmap) -> Unit,
        onComplete: () -> Unit = {},
    ) {
        if (tabIds.isEmpty()) {
            onComplete()
            return
        }
        executor.execute {
            try {
                tabIds.forEach { tabId ->
                    store.load(tabId)?.let { bitmap -> onLoaded(tabId, bitmap) }
                }
            } finally {
                onComplete()
            }
        }
    }

    fun save(tabId: String, bitmap: Bitmap) {
        executor.execute { store.save(tabId, bitmap) }
    }

    fun delete(tabId: String) {
        executor.execute { store.delete(tabId) }
    }

    fun clear() {
        executor.execute(store::clear)
    }

    fun flush(): Boolean = executor.awaitIdle()

    companion object {
        @Volatile
        private var instance: TabPreviewRepository? = null

        fun get(context: Context): TabPreviewRepository = instance ?: synchronized(this) {
            instance ?: TabPreviewRepository(context).also { instance = it }
        }
    }
}
