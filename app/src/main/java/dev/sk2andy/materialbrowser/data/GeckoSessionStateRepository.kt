package dev.sk2andy.materialbrowser.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.sk2andy.materialbrowser.browser.BrowserDispatchers
import dev.sk2andy.materialbrowser.browser.engine.GeckoSessionStateSnapshot
import dev.sk2andy.materialbrowser.browser.engine.GeckoSessionStateSnapshotRules
import java.util.concurrent.Executor

internal data class TabStateRevisionToken(
    val epoch: Long,
    val revision: Long,
)

/**
 * Pure-Kotlin revision guard and bounded LRU cache for per-tab engine state snapshots.
 * Ensures out-of-order disk saves, deletes, clears, and async loads never resurrect stale state.
 */
internal class SessionStateRevisionCache<T : Any>(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    private val lock = Any()
    private val tabRevisions = mutableMapOf<String, Long>()
    private val cache = LinkedHashMap<String, T>(maxEntries + 1, 0.75f, true)
    private var epoch = 0L

    fun peek(tabId: String): T? = synchronized(lock) { cache[tabId] }

    fun currentToken(tabId: String): TabStateRevisionToken = synchronized(lock) {
        TabStateRevisionToken(epoch = epoch, revision = tabRevisions.getOrPut(tabId) { 0L })
    }

    fun recordSave(tabId: String, value: T): TabStateRevisionToken = synchronized(lock) {
        val next = tabRevisions.getOrDefault(tabId, 0L) + 1L
        tabRevisions[tabId] = next
        putBoundedLocked(tabId, value)
        TabStateRevisionToken(epoch = epoch, revision = next)
    }

    fun recordLoaded(tabId: String, expected: TabStateRevisionToken, value: T?): Boolean =
        synchronized(lock) {
            if (!isCurrentLocked(tabId, expected)) return false
            if (value != null) {
                putBoundedLocked(tabId, value)
            } else {
                cache.remove(tabId)
            }
            true
        }

    fun recordDelete(tabId: String): TabStateRevisionToken = synchronized(lock) {
        val next = tabRevisions.getOrDefault(tabId, 0L) + 1L
        tabRevisions[tabId] = next
        cache.remove(tabId)
        TabStateRevisionToken(epoch = epoch, revision = next)
    }

    fun recordPrune(validTabIds: Set<String>) {
        synchronized(lock) {
            for (entry in tabRevisions.entries) {
                if (entry.key !in validTabIds) {
                    entry.setValue(entry.value + 1L)
                }
            }
            val iterator = cache.keys.iterator()
            while (iterator.hasNext()) {
                if (iterator.next() !in validTabIds) iterator.remove()
            }
        }
    }

    fun recordClear() {
        synchronized(lock) {
            epoch += 1L
            tabRevisions.clear()
            cache.clear()
        }
    }

    fun isCurrent(tabId: String, expected: TabStateRevisionToken): Boolean = synchronized(lock) {
        isCurrentLocked(tabId, expected)
    }

    private fun isCurrentLocked(tabId: String, expected: TabStateRevisionToken): Boolean =
        epoch == expected.epoch && tabRevisions.getOrDefault(tabId, 0L) == expected.revision

    private fun putBoundedLocked(tabId: String, value: T) {
        cache[tabId] = value
        while (cache.size > maxEntries) {
            val eldest = cache.entries.firstOrNull()?.key ?: break
            cache.remove(eldest)
        }
    }

    private companion object {
        const val DEFAULT_MAX_ENTRIES = 16
    }
}

/**
 * Serialized off-main-thread repository for [GeckoSessionStateStore] with bounded in-memory caching.
 */
internal class GeckoSessionStateRepository private constructor(
    context: Context,
    private val executor: Executor = BrowserDispatchers.asExecutor(BrowserDispatchers.singleLane()),
) {
    private val store = GeckoSessionStateStore(context.applicationContext)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cache = SessionStateRevisionCache<GeckoSessionStateSnapshot>()

    fun peekCached(tabId: String): GeckoSessionStateSnapshot? = cache.peek(tabId)

    fun loadAsync(tabId: String, onLoaded: (GeckoSessionStateSnapshot?) -> Unit) {
        cache.peek(tabId)?.let { cached ->
            onLoaded(cached)
            return
        }
        val token = cache.currentToken(tabId)
        executor.execute {
            val loaded = if (cache.isCurrent(tabId, token)) store.load(tabId) else null
            val current = cache.recordLoaded(tabId, token, loaded)
            mainHandler.post {
                onLoaded(if (current) loaded else null)
            }
        }
    }

    fun save(snapshot: GeckoSessionStateSnapshot) {
        val safeSnapshot = GeckoSessionStateSnapshotRules.forPersistence(
            tabId = snapshot.tabId,
            profileId = snapshot.profileId,
            isPrivate = false,
            encodedState = snapshot.encodedState,
        ) ?: return
        if (safeSnapshot.formatVersion != snapshot.formatVersion) return
        val token = cache.recordSave(safeSnapshot.tabId, safeSnapshot)
        executor.execute {
            if (cache.isCurrent(safeSnapshot.tabId, token)) {
                store.save(safeSnapshot)
            }
        }
    }

    fun delete(tabId: String) {
        val token = cache.recordDelete(tabId)
        executor.execute {
            if (cache.isCurrent(tabId, token)) {
                store.delete(tabId)
            }
        }
    }

    fun prune(validTabIds: Set<String>) {
        val retainedIds = validTabIds.toSet()
        cache.recordPrune(retainedIds)
        executor.execute { store.prune(retainedIds) }
    }

    fun clear() {
        cache.recordClear()
        executor.execute(store::clear)
    }

    fun flush(): Boolean = executor.awaitIdle()

    companion object {
        @Volatile
        private var instance: GeckoSessionStateRepository? = null

        fun get(context: Context): GeckoSessionStateRepository = instance ?: synchronized(this) {
            instance ?: GeckoSessionStateRepository(context).also { instance = it }
        }
    }
}
