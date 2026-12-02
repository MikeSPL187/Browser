package dev.sk2andy.materialbrowser.data

import android.content.Context
import dev.sk2andy.materialbrowser.browser.BrowserDispatchers
import dev.sk2andy.materialbrowser.browser.BrowserProfile
import dev.sk2andy.materialbrowser.browser.BrowserTab
import java.util.UUID
import java.util.concurrent.Executor

internal enum class HistoryRecordingMode(val storedId: String) {
    Enabled("enabled"),
    ClearOnExit("clear_on_exit"),
    Disabled("disabled"),
    ;

    internal companion object {
        fun fromStoredValue(value: String?): HistoryRecordingMode = when (value) {
            null, Enabled.storedId, Enabled.name -> Enabled
            ClearOnExit.storedId, ClearOnExit.name -> ClearOnExit
            Disabled.storedId, Disabled.name -> Disabled
            else -> Disabled
        }
    }
}

internal data class HistoryMutationResult(
    val history: List<HistoryEntry>,
    val committed: Boolean,
)

internal data class HistoryRecordResult(
    val history: List<HistoryEntry>,
    val recorded: Boolean,
)

internal class BrowsingHistoryRepository private constructor(
    context: Context,
    /** Saves a visit after it is shown: every visit wrote the whole history on the main thread (V-07). */
    private val background: Executor = BrowserDispatchers.asExecutor(BrowserDispatchers.singleLane()),
) {
    private val appContext = context.applicationContext
    private val store = BrowserSessionStore(appContext)
    private val recallRepository = RecallRepository.get(appContext)

    /** Fast lock for in-memory cache and scheduling flags only; never held across disk or SQLite I/O. */
    private val stateLock = Any()

    /** Serializes disk and Recall writes; always acquired outer to [stateLock] when both are needed. */
    private val ioLock = Any()

    /**
     * The history, read once and kept while the file stays as this process left it; a file
     * replaced from outside (a data transfer) is read again.
     */
    private var cache: List<HistoryEntry>? = null
    private var cacheStamp: String? = null
    private var cacheVersion = 0L

    /** A visit waits to be saved: the next background write saves the history as it is then. */
    private var saveScheduled = false

    /**
     * A write is replacing the file now, outside [stateLock]: a page that records a visit or a
     * title meanwhile must not wait for the disk. The file's stamp changes under it, so the cache
     * is trusted until the write ends.
     */
    private var backgroundWriting = false

    private fun currentLocked(): List<HistoryEntry> {
        cache?.takeIf { backgroundWriting || store.historyStamp() == cacheStamp }?.let { return it }
        // Changed from outside: what is saved wins over a visit still waiting to be saved.
        saveScheduled = false
        return store.loadHistory().also { loaded ->
            cache = loaded
            cacheStamp = store.historyStamp()
        }
    }

    fun snapshot(): List<HistoryEntry> = synchronized(stateLock) { currentLocked() }

    /**
     * Records a visit. It shows at once and is saved in the background: a visit lost to a crash in
     * that moment costs less than a stalled frame on every page. Evicted Recall rows are queued on
     * Recall's serialized executor immediately without blocking the caller.
     */
    fun record(entry: HistoryEntry): HistoryRecordResult {
        val evicted: List<HistoryEntry>
        val result = synchronized(stateLock) {
            val current = currentLocked()
            if (recordingMode() == HistoryRecordingMode.Disabled) {
                return HistoryRecordResult(history = current, recorded = false)
            }
            val updated = BrowsingLibraryRules.addHistory(current, entry)
            if (updated == current) return HistoryRecordResult(history = current, recorded = false)
            val retainedKeys = updated.mapNotNullTo(hashSetOf(), ::documentKey)
            evicted = current.filter { existing -> documentKey(existing) !in retainedKeys }
            cache = updated
            cacheVersion += 1L
            scheduleSaveLocked()
            HistoryRecordResult(history = updated, recorded = true)
        }
        if (evicted.isNotEmpty()) {
            recallRepository.deleteEntriesAsync(evicted)
        }
        return result
    }

    /** Renames one saved visit to a page title that arrived after it was recorded. */
    fun updateTitle(visitId: String, title: String): HistoryRecordResult = synchronized(stateLock) {
        val current = currentLocked()
        val updated = BrowsingLibraryRules.renameHistoryVisit(current, visitId, title)
        if (updated == current) return@synchronized HistoryRecordResult(history = current, recorded = false)
        cache = updated
        cacheVersion += 1L
        scheduleSaveLocked()
        HistoryRecordResult(history = updated, recorded = true)
    }

    private fun scheduleSaveLocked() {
        if (saveScheduled) return
        saveScheduled = true
        background.execute(::saveNow)
    }

    /**
     * Writes the history as it is at this moment. Serialized by [ioLock] without holding
     * [stateLock] during disk I/O so main-thread visits and snapshots never stall.
     */
    private fun saveNow() {
        synchronized(ioLock) {
            val history = synchronized(stateLock) {
                if (!saveScheduled) return
                saveScheduled = false
                val snapshot = cache ?: return
                backgroundWriting = true
                snapshot
            }
            var saved = false
            try {
                saved = store.commitHistory(history)
            } finally {
                synchronized(stateLock) {
                    backgroundWriting = false
                    if (saved) cacheStamp = store.historyStamp()
                }
            }
        }
    }

    /**
     * Writes a visit still waiting for the background write, now: a data transfer stops this
     * process right after, and the archive must hold the last visits too (M-05). True when nothing
     * waits or the write succeeded.
     */
    fun flush(): Boolean = synchronized(ioLock) {
        val history = synchronized(stateLock) {
            if (!saveScheduled) return@synchronized null
            saveScheduled = false
            backgroundWriting = true
            cache
        } ?: return@synchronized true
        var saved = false
        try {
            saved = store.commitHistory(history)
            saved
        } finally {
            synchronized(stateLock) {
                backgroundWriting = false
                if (saved) cacheStamp = store.historyStamp()
            }
        }
    }

    fun remove(entries: Collection<HistoryEntry>): HistoryMutationResult = synchronized(ioLock) {
        if (!recallRepository.deleteEntries(entries)) {
            return@synchronized HistoryMutationResult(history = snapshot(), committed = false)
        }
        mutateResultLocked { history ->
            BrowsingHistoryRules.removeEntries(history, entries)
        }
    }

    fun clearProfiles(
        profileIds: Set<String>,
        trailTabIds: Set<String> = emptySet(),
        recallAlreadyDeleted: Boolean = false,
    ): HistoryMutationResult = synchronized(ioLock) {
        if (!recallAlreadyDeleted && !recallRepository.deleteProfiles(profileIds)) {
            return@synchronized HistoryMutationResult(history = snapshot(), committed = false)
        }
        mutateWithTrailRedactionLocked(trailTabIds) { current ->
            BrowsingHistoryRules.removeProfiles(current, profileIds)
        }
    }

    fun clearRange(
        request: HistoryClearRequest,
        trailTabIds: Set<String> = emptySet(),
    ): HistoryMutationResult = synchronized(ioLock) {
        if (!recallRepository.deleteRange(request)) {
            return@synchronized HistoryMutationResult(history = snapshot(), committed = false)
        }
        mutateWithTrailRedactionLocked(
            trailTabIds = trailTabIds,
            sinceInclusiveMillis = request.sinceInclusiveMillis,
            untilExclusiveMillis = request.untilExclusiveMillis,
        ) { current ->
            BrowsingHistoryRules.removeRange(current, request)
        }
    }

    fun clear(): HistoryMutationResult = synchronized(ioLock) {
        if (!recallRepository.clear()) {
            return@synchronized HistoryMutationResult(history = snapshot(), committed = false)
        }
        mutateResultLocked { emptyList() }
    }

    fun recordingMode(): HistoryRecordingMode = store.loadHistoryRecordingMode()

    fun setRecordingMode(mode: HistoryRecordingMode): Boolean = synchronized(ioLock) {
        store.saveHistoryRecordingMode(
            mode = mode,
            sessionActive = mode == HistoryRecordingMode.ClearOnExit,
        )
    }

    fun beginSession() {
        synchronized(ioLock) {
            val clearsOnExit = recordingMode() == HistoryRecordingMode.ClearOnExit
            if (clearsOnExit && store.loadHistorySessionActive()) {
                val versionBefore = synchronized(stateLock) { cacheVersion }
                saveClearedHistoryWithTrailRedactionLocked(
                    sessionActive = true,
                    versionBefore = versionBefore,
                )
            } else {
                store.saveHistorySessionActive(clearsOnExit)
            }
        }
    }

    fun markForegroundSessionActive() {
        synchronized(ioLock) {
            store.saveHistorySessionActive(recordingMode() == HistoryRecordingMode.ClearOnExit)
        }
    }

    fun clearOnExit(): Boolean = clearOnExit(
        isSessionCurrent = { true },
        untilExclusiveMillis = Long.MAX_VALUE,
    )

    fun clearOnExit(
        isSessionCurrent: () -> Boolean,
        untilExclusiveMillis: Long,
    ): Boolean {
        if (recordingMode() != HistoryRecordingMode.ClearOnExit || !isSessionCurrent()) return false
        return synchronized(ioLock) {
            if (recordingMode() != HistoryRecordingMode.ClearOnExit) return@synchronized false
            val recallCleared = if (untilExclusiveMillis == Long.MAX_VALUE) {
                recallRepository.clear()
            } else {
                recallRepository.deleteRange(
                    HistoryClearRequest(
                        profileIds = regularProfileIds(),
                        sinceInclusiveMillis = Long.MIN_VALUE,
                        untilExclusiveMillis = untilExclusiveMillis,
                    ),
                )
            }
            if (!recallCleared) return@synchronized false
            val sessionStillCurrent = isSessionCurrent()
            val (current, versionBefore) = synchronized(stateLock) {
                currentLocked() to cacheVersion
            }
            val retainedHistory = if (sessionStillCurrent) {
                emptyList()
            } else {
                current.filter { entry ->
                    entry.lastVisitedAt >= untilExclusiveMillis
                }
            }
            saveClearedHistoryWithTrailRedactionLocked(
                sessionActive = !sessionStillCurrent &&
                    recordingMode() == HistoryRecordingMode.ClearOnExit,
                clearRecall = false,
                retainedHistory = retainedHistory,
                untilExclusiveMillis = untilExclusiveMillis,
                versionBefore = versionBefore,
            )
        }
    }

    private fun mutateResultLocked(
        transform: (List<HistoryEntry>) -> List<HistoryEntry>,
    ): HistoryMutationResult {
        val (current, versionBefore) = synchronized(stateLock) {
            backgroundWriting = true
            currentLocked() to cacheVersion
        }
        val updated = transform(current)
        var committed = false
        try {
            committed = updated == current || store.commitHistory(updated)
        } finally {
            synchronized(stateLock) {
                backgroundWriting = false
                if (committed) {
                    applyCommittedMutationLocked(
                        updated = updated,
                        versionBefore = versionBefore,
                        transform = transform,
                    )
                }
            }
        }
        return HistoryMutationResult(
            history = if (committed) updated else current,
            committed = committed,
        )
    }

    private fun mutateWithTrailRedactionLocked(
        trailTabIds: Set<String>,
        sinceInclusiveMillis: Long = Long.MIN_VALUE,
        untilExclusiveMillis: Long = Long.MAX_VALUE,
        transform: (List<HistoryEntry>) -> List<HistoryEntry>,
    ): HistoryMutationResult {
        val (current, versionBefore) = synchronized(stateLock) {
            backgroundWriting = true
            currentLocked() to cacheVersion
        }
        val updated = transform(current)
        val redaction = trailRedaction(
            tabIds = trailTabIds,
            sinceInclusiveMillis = sinceInclusiveMillis,
            untilExclusiveMillis = untilExclusiveMillis,
        )
        if (updated == current && redaction == null) {
            synchronized(stateLock) { backgroundWriting = false }
            return HistoryMutationResult(history = updated, committed = true)
        }
        var saved = false
        try {
            saved = if (redaction == null) {
                store.commitHistory(updated)
            } else {
                store.saveHistoryAndTrailRedaction(updated, redaction)
            }
        } finally {
            synchronized(stateLock) {
                backgroundWriting = false
                if (saved) {
                    applyCommittedMutationLocked(
                        updated = updated,
                        versionBefore = versionBefore,
                        transform = transform,
                    )
                }
            }
        }
        return HistoryMutationResult(
            history = if (saved) updated else current,
            committed = saved,
        )
    }

    private fun saveClearedHistoryWithTrailRedactionLocked(
        sessionActive: Boolean,
        clearRecall: Boolean = true,
        retainedHistory: List<HistoryEntry> = emptyList(),
        untilExclusiveMillis: Long = Long.MAX_VALUE,
        versionBefore: Long,
    ): Boolean {
        if (clearRecall && !recallRepository.clear()) return false
        val redaction = trailRedaction(
            tabIds = persistentRegularTabIds(),
            sinceInclusiveMillis = Long.MIN_VALUE,
            untilExclusiveMillis = untilExclusiveMillis,
        )
        synchronized(stateLock) { backgroundWriting = true }
        var saved = false
        try {
            saved = if (redaction == null) {
                store.saveHistoryAndSessionState(retainedHistory, sessionActive)
            } else {
                store.saveHistoryAndTrailRedaction(
                    history = retainedHistory,
                    redaction = redaction,
                    sessionActive = sessionActive,
                )
            }
        } finally {
            synchronized(stateLock) {
                backgroundWriting = false
                if (saved) {
                    applyCommittedMutationLocked(
                        updated = retainedHistory,
                        versionBefore = versionBefore,
                        transform = { latest ->
                            if (untilExclusiveMillis == Long.MAX_VALUE) {
                                emptyList()
                            } else {
                                latest.filter { entry -> entry.lastVisitedAt >= untilExclusiveMillis }
                            }
                        },
                    )
                }
            }
        }
        return saved
    }

    private fun applyCommittedMutationLocked(
        updated: List<HistoryEntry>,
        versionBefore: Long,
        transform: (List<HistoryEntry>) -> List<HistoryEntry>,
    ) {
        cacheStamp = store.historyStamp()
        if (cacheVersion == versionBefore) {
            cache = updated
        } else {
            // A main-thread record/retitle arrived while disk I/O was in flight; re-apply the
            // mutation over the newer in-memory list and persist asynchronously.
            cache = transform(cache ?: updated)
            cacheVersion += 1L
            scheduleSaveLocked()
        }
    }

    private fun persistentRegularTabIds(): Set<String> = buildSet {
        store.loadTabs().first.asSequence()
            .filterNot { tab -> tab.isIncognito }
            .mapTo(this, BrowserTab::id)
        SnoozedTabStore(appContext).load().asSequence()
            .map { snoozed -> snoozed.tab.id }
            .forEach(::add)
    }

    private fun regularProfileIds(): Set<String> = buildSet {
        store.loadProfiles().first.mapTo(this, BrowserProfile::id)
        snapshot().mapTo(this, HistoryEntry::profileId)
    }

    private fun documentKey(entry: HistoryEntry): String? =
        CanonicalWebUrl.key(entry.url)?.let { canonical -> "${entry.profileId}\u0000$canonical" }

    private fun trailRedaction(
        tabIds: Set<String>,
        sinceInclusiveMillis: Long,
        untilExclusiveMillis: Long,
    ): PendingCandyTrailRedaction? {
        if (tabIds.isEmpty() || sinceInclusiveMillis >= untilExclusiveMillis) return null
        return PendingCandyTrailRedaction(
            id = UUID.randomUUID().toString(),
            tabIds = tabIds,
            sinceInclusiveMillis = sinceInclusiveMillis,
            untilExclusiveMillis = untilExclusiveMillis,
        )
    }

    companion object {
        @Volatile
        private var instance: BrowsingHistoryRepository? = null

        fun get(context: Context): BrowsingHistoryRepository = instance ?: synchronized(this) {
            instance ?: BrowsingHistoryRepository(context.applicationContext).also { instance = it }
        }
    }
}
