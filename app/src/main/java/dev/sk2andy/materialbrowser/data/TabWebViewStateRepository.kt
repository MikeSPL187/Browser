package dev.sk2andy.materialbrowser.data

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import dev.sk2andy.materialbrowser.browser.BrowserDispatchers
import java.util.concurrent.Executor

internal class TabWebViewStateAsyncCoordinator<T : Any>(
    private val loadState: (String) -> T?,
    private val saveState: (String, T) -> Unit,
    private val deleteState: (String) -> Unit,
    private val pruneStates: (Set<String>) -> Unit,
    private val clearStates: () -> Unit,
    private val executor: Executor,
    private val postToMain: (() -> Unit) -> Unit,
) {
    private val revisionLock = Any()
    private val tabRevisions = mutableMapOf<String, Long>()
    private var epoch = 0L

    fun load(tabId: String): T? = runCatching {
        executor.executeBlocking { loadState(tabId) }
    }.getOrNull()

    fun loadAsync(tabId: String, onLoaded: (T?) -> Unit) {
        val expected = currentRevision(tabId)
        executor.execute {
            val loaded = if (isCurrent(tabId, expected)) loadState(tabId) else null
            val stillCurrent = isCurrent(tabId, expected)
            postToMain { onLoaded(if (stillCurrent) loaded else null) }
        }
    }

    fun save(tabId: String, state: T) {
        val revision = nextRevision(tabId)
        executor.execute {
            if (isCurrent(tabId, revision)) saveState(tabId, state)
        }
    }

    fun delete(tabId: String) {
        val revision = nextRevision(tabId)
        executor.execute {
            if (isCurrent(tabId, revision)) deleteState(tabId)
        }
    }

    fun prune(validTabIds: Set<String>) {
        val retainedIds = validTabIds.toSet()
        synchronized(revisionLock) {
            for (entry in tabRevisions.entries) {
                if (entry.key !in retainedIds) {
                    entry.setValue(entry.value + 1L)
                }
            }
        }
        executor.execute { pruneStates(retainedIds) }
    }

    fun clear() {
        synchronized(revisionLock) {
            epoch++
            tabRevisions.clear()
        }
        executor.execute { clearStates() }
    }

    fun flush(): Boolean = executor.awaitIdle()

    private fun currentRevision(tabId: String): Pair<Long, Long> = synchronized(revisionLock) {
        epoch to tabRevisions.getOrPut(tabId) { 0L }
    }

    private fun nextRevision(tabId: String): Pair<Long, Long> = synchronized(revisionLock) {
        val revision = tabRevisions.getOrDefault(tabId, 0L) + 1L
        tabRevisions[tabId] = revision
        epoch to revision
    }

    private fun isCurrent(tabId: String, expected: Pair<Long, Long>): Boolean =
        synchronized(revisionLock) {
            epoch == expected.first && tabRevisions.getOrDefault(tabId, 0L) == expected.second
        }
}

class TabWebViewStateRepository private constructor(
    context: Context,
    executor: Executor = BrowserDispatchers.asExecutor(BrowserDispatchers.singleLane()),
) {
    private val store = TabWebViewStateStore(context.applicationContext)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val coordinator = TabWebViewStateAsyncCoordinator(
        loadState = store::load,
        saveState = { tabId, state -> store.save(tabId, state) },
        deleteState = store::delete,
        pruneStates = store::prune,
        clearStates = store::clear,
        executor = executor,
        postToMain = { action -> mainHandler.post(action) },
    )

    fun load(tabId: String): Bundle? = coordinator.load(tabId)

    fun loadAsync(tabId: String, onLoaded: (Bundle?) -> Unit) = coordinator.loadAsync(tabId, onLoaded)

    fun save(tabId: String, state: Bundle) = coordinator.save(tabId, state)

    fun delete(tabId: String) = coordinator.delete(tabId)

    fun prune(validTabIds: Set<String>) = coordinator.prune(validTabIds)

    fun clear() = coordinator.clear()

    fun flush(): Boolean = coordinator.flush()

    companion object {
        @Volatile
        private var instance: TabWebViewStateRepository? = null

        fun get(context: Context): TabWebViewStateRepository = instance ?: synchronized(this) {
            instance ?: TabWebViewStateRepository(context).also { instance = it }
        }
    }
}

