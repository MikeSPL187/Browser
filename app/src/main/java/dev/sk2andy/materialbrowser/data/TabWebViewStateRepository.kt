package dev.sk2andy.materialbrowser.data

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import dev.sk2andy.materialbrowser.browser.BrowserDispatchers
import java.util.concurrent.Executor

class TabWebViewStateRepository private constructor(
    context: Context,
    private val executor: Executor = BrowserDispatchers.asExecutor(BrowserDispatchers.singleLane()),
) {
    private val store = TabWebViewStateStore(context.applicationContext)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val revisionLock = Any()
    private val tabRevisions = mutableMapOf<String, Long>()
    private var epoch = 0L

    fun load(tabId: String): Bundle? = runCatching {
        executor.executeBlocking { store.load(tabId) }
    }.getOrNull()

    fun loadAsync(tabId: String, onLoaded: (Bundle?) -> Unit) {
        val expected = currentRevision(tabId)
        executor.execute {
            val loaded = if (isCurrent(tabId, expected)) store.load(tabId) else null
            val stillCurrent = isCurrent(tabId, expected)
            mainHandler.post { onLoaded(if (stillCurrent) loaded else null) }
        }
    }

    fun save(tabId: String, state: Bundle) {
        val revision = nextRevision(tabId)
        executor.execute {
            if (isCurrent(tabId, revision)) store.save(tabId, state)
        }
    }

    fun delete(tabId: String) {
        val revision = nextRevision(tabId)
        executor.execute {
            if (isCurrent(tabId, revision)) store.delete(tabId)
        }
    }

    fun prune(validTabIds: Set<String>) {
        executor.execute { store.prune(validTabIds) }
    }

    fun clear() {
        synchronized(revisionLock) {
            epoch++
            tabRevisions.clear()
        }
        executor.execute(store::clear)
    }

    fun flush(): Boolean = executor.awaitIdle()

    private fun currentRevision(tabId: String): Pair<Long, Long> = synchronized(revisionLock) {
        epoch to tabRevisions.getOrDefault(tabId, 0L)
    }

    private fun nextRevision(tabId: String): Pair<Long, Long> = synchronized(revisionLock) {
        val revision = tabRevisions.getOrDefault(tabId, 0L) + 1L
        tabRevisions[tabId] = revision
        epoch to revision
    }

    private fun isCurrent(tabId: String, expected: Pair<Long, Long>): Boolean =
        synchronized(revisionLock) {
            epoch == expected.first && tabRevisions[tabId] == expected.second
        }

    companion object {
        @Volatile
        private var instance: TabWebViewStateRepository? = null

        fun get(context: Context): TabWebViewStateRepository = instance ?: synchronized(this) {
            instance ?: TabWebViewStateRepository(context).also { instance = it }
        }
    }
}

