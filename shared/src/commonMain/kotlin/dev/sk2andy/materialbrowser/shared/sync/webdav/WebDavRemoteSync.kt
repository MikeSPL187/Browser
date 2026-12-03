package dev.sk2andy.materialbrowser.shared.sync.webdav

import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferBookmark

/** Outcome of reading encrypted local WebDAV sync state, distinguishing KeyStore errors from corruption. */
sealed interface WebDavStoreReadResult<out T> {
    data class Found<T>(val value: T) : WebDavStoreReadResult<T>

    data object Missing : WebDavStoreReadResult<Nothing>

    data object KeyStoreError : WebDavStoreReadResult<Nothing>

    data object Corrupted : WebDavStoreReadResult<Nothing>
}

/** Where the adapter keeps the account and the memory between syncs; called off the main thread. */
interface WebDavSyncStore {
    fun loadAccount(): WebDavStoredAccount?

    fun loadAccountResult(): WebDavStoreReadResult<WebDavStoredAccount> =
        loadAccount()?.let { WebDavStoreReadResult.Found(it) } ?: WebDavStoreReadResult.Missing

    fun saveAccount(stored: WebDavStoredAccount): Boolean

    fun loadMemory(): WebDavSyncMemory?

    fun loadMemoryResult(): WebDavStoreReadResult<WebDavSyncMemory> =
        loadMemory()?.let { WebDavStoreReadResult.Found(it) } ?: WebDavStoreReadResult.Missing

    fun saveMemory(memory: WebDavSyncMemory): Boolean

    /** Forgets the account and the memory. */
    fun clear()
}

/**
 * This phone's tabs and bookmarks for one library [scope] (a profile). [currentScope] and [local]
 * are called on the main thread; [apply] runs on the sync background worker and posts UI updates
 * back to the main thread.
 */
interface WebDavSyncLibrary {
    /** The scope a new connection syncs: the active profile. */
    fun currentScope(): String

    /** What [scope] holds now; null when it is gone (the profile was deleted). */
    fun local(scope: String): WebDavLocalState?

    /** Applies [changes] to [scope]'s bookmarks and returns the bookmarks it holds afterwards. */
    fun apply(scope: String, changes: WebDavBookmarkChanges): List<LocalTransferBookmark>
}

/** Runs the sync's work: [background] one block at a time in order, [main] on the main thread. */
interface WebDavSyncRunner {
    fun background(block: () -> Unit)

    fun main(block: () -> Unit)
}

/**
 * [RemoteSyncPort] over [WebDavSyncEngine]: the network, keystore, and bookmark persistence off
 * the main thread, state updates on it. One sync at a time; a request during a sync runs one more
 * sync after it.
 */
class WebDavRemoteSync(
    private val engine: WebDavSyncEngine,
    private val store: WebDavSyncStore,
    private val runner: WebDavSyncRunner,
    private val newDeviceId: () -> String,
    private val nowMillis: () -> Long,
    private val onSyncSettled: (RemoteSyncFailure?) -> Unit = {},
) : RemoteSyncPort {
    private val listeners = LinkedHashSet<(RemoteSyncState) -> Unit>()
    private val syncWaiters = ArrayList<(RemoteSyncFailure?) -> Unit>()
    private var library: WebDavSyncLibrary? = null
    @Volatile
    private var stored: WebDavStoredAccount? = null
    private var memory = WebDavSyncMemory()
    private var syncAgain = false
    private var busy = false
    private var initialized = false
    private var pendingSyncAfterInit = false
    private var disconnectInFlight = false
    private var operationEpoch = 0L
    private var retries = 0

    /** The typed values of a connect that answered [RemoteSyncFailure.PhraseMismatch], for [startOver]. */
    private var mismatched: PendingConnect? = null

    override var state = RemoteSyncState()
        private set

    init {
        runner.background {
            val accountResult = store.loadAccountResult()
            val memoryResult = store.loadMemoryResult()
            runner.main {
                initialized = true
                if (stored == null && !busy && !disconnectInFlight) {
                    when (accountResult) {
                        is WebDavStoreReadResult.Found -> {
                            val account = accountResult.value
                            when (memoryResult) {
                                is WebDavStoreReadResult.Found -> {
                                    stored = account
                                    memory = memoryResult.value
                                    update(state.copy(server = account.account.host, devices = summaries(memoryResult.value)))
                                }
                                WebDavStoreReadResult.Missing -> {
                                    stored = account
                                    memory = WebDavSyncMemory()
                                    update(state.copy(server = account.account.host))
                                }
                                WebDavStoreReadResult.KeyStoreError -> {
                                    account.account.clear()
                                    update(state.copy(lastError = RemoteSyncFailure.LocalStorageError))
                                }
                                WebDavStoreReadResult.Corrupted -> {
                                    account.account.clear()
                                    update(state.copy(lastError = RemoteSyncFailure.LocalStorageCorrupted))
                                }
                            }
                        }
                        WebDavStoreReadResult.Missing -> when (memoryResult) {
                            WebDavStoreReadResult.KeyStoreError ->
                                update(state.copy(lastError = RemoteSyncFailure.LocalStorageError))
                            WebDavStoreReadResult.Corrupted ->
                                update(state.copy(lastError = RemoteSyncFailure.LocalStorageCorrupted))
                            else -> Unit
                        }
                        WebDavStoreReadResult.KeyStoreError ->
                            update(state.copy(lastError = RemoteSyncFailure.LocalStorageError))
                        WebDavStoreReadResult.Corrupted ->
                            update(state.copy(lastError = RemoteSyncFailure.LocalStorageCorrupted))
                    }
                }
                if (pendingSyncAfterInit) {
                    pendingSyncAfterInit = false
                    if (stored != null && !disconnectInFlight) {
                        syncNow()
                        if (!busy) resolveWaiters(state.lastError)
                    } else {
                        resolveWaiters(state.lastError)
                    }
                } else {
                    resolveWaiters(state.lastError)
                }
            }
        }
    }

    /** Gives the sync this phone's library; until then nothing syncs. */
    fun attach(library: WebDavSyncLibrary) {
        this.library = library
    }

    /** Clears this phone's library when [library] is still the attached one. */
    fun detach(library: WebDavSyncLibrary) {
        if (this.library === library) {
            this.library = null
        }
    }

    fun hasLibrary(): Boolean = library != null

    fun isInitialized(): Boolean = initialized

    fun onAppOpened() = syncNow()

    fun onAppLeft() = syncNow()

    /**
     * Awaits the currently running sync or starts one now, calling [onComplete] on the main thread
     * with the resulting failure (or null on success).
     */
    fun awaitCurrentOrTriggerSync(onComplete: (RemoteSyncFailure?) -> Unit) {
        if (disconnectInFlight) {
            onComplete(null)
            return
        }
        if (!initialized) {
            syncWaiters += onComplete
            pendingSyncAfterInit = true
            return
        }
        if (stored == null) {
            onComplete(state.lastError)
            return
        }
        if (library == null) {
            onComplete(RemoteSyncFailure.Unreachable)
            return
        }
        syncWaiters += onComplete
        if (!busy) {
            syncNow()
            if (!busy) resolveWaiters(state.lastError)
        }
    }

    override fun addListener(listener: (RemoteSyncState) -> Unit): RemoteSyncHandle {
        listeners += listener
        return RemoteSyncHandle { listeners -= listener }
    }

    override fun connect(
        address: String,
        login: String,
        appPassword: String,
        phrase: String,
        onResult: (RemoteSyncConnectResult) -> Unit,
    ) {
        val scope = library?.currentScope() ?: return onResult(RemoteSyncConnectResult.Failed(RemoteSyncFailure.Unreachable))
        val pending = PendingConnect(address, login, appPassword, phrase)
        exclusive(onResult, beforeStart = { mismatched = null }) { epoch ->
            val bytes = phrase.encodeToByteArray()
            val outcome = try {
                engine.connect(address, login, appPassword, bytes, newDeviceId())
            } finally {
                bytes.fill(0)
            }
            finishConnect(outcome, scope, previousAccount = null, epoch = epoch, onResult = onResult) { reason ->
                if (reason == RemoteSyncFailure.PhraseMismatch) mismatched = pending
            }
        }
    }

    override fun syncNow() {
        if (disconnectInFlight) return
        if (!initialized) {
            pendingSyncAfterInit = true
            return
        }
        val account = stored ?: return
        val library = library ?: return
        if (busy) {
            syncAgain = true
            return
        }
        val local = library.local(account.scope) ?: return
        busy = true
        syncAgain = false
        update(state.copy(syncing = true))
        val before = memory
        runner.background {
            val pulled = engine.pull(account.account, local, before, nowMillis())
            if (stored !== account) {
                runner.main { done() }
                return@background
            }
            when (pulled) {
                is WebDavPullOutcome.Failed -> runner.main {
                    if (stored !== account) return@main done()
                    finishSync(pulled.reason, devices = state.devices, markSynced = false)
                }
                is WebDavPullOutcome.Pulled -> {
                    val applied = library.apply(account.scope, pulled.plan.changes)
                    if (stored !== account) {
                        runner.main { done() }
                        return@background
                    }
                    val pushed = engine.push(account.account, pulled.plan, applied, nowMillis())
                    val saved = if (stored === account) {
                        store.saveMemory(pushed.memory)
                    } else {
                        false
                    }
                    runner.main {
                        if (stored !== account) {
                            if (!disconnectInFlight && stored == null) {
                                runner.background { store.clear() }
                            }
                            return@main done()
                        }
                        if (!saved) {
                            retries = 0
                            finishSync(
                                failure = RemoteSyncFailure.LocalStorageError,
                                devices = state.devices,
                                markSynced = false,
                            )
                            return@main
                        }
                        memory = pushed.memory
                        retries = if (pushed.again) retries + 1 else 0
                        val willRetry = pushed.again && retries <= MAX_RETRIES
                        if (willRetry) syncAgain = true
                        val failure = when {
                            pushed.failure != null -> pushed.failure
                            pushed.again && !willRetry -> RemoteSyncFailure.ServerBusy
                            else -> null
                        }
                        finishSync(
                            failure = failure,
                            devices = summaries(pushed.memory),
                            markSynced = failure == null && !pushed.again,
                        )
                    }
                }
            }
        }
    }

    override fun deviceTabs(deviceId: String) = memory.devices[deviceId]?.record?.tabs
        ?.map { RemoteSyncTab(it.url, it.title) }
        .orEmpty()

    override fun disconnect(deleteServerData: Boolean, onDone: (Boolean) -> Unit) {
        if (disconnectInFlight) {
            onDone(false)
            return
        }
        operationEpoch++
        disconnectInFlight = true
        busy = true
        pendingSyncAfterInit = false
        mismatched = null
        val account = stored
        val keptMemory = memory
        val keptState = state
        // Cleared at once either way, so a sync in flight stops at its next step.
        stored = null
        memory = WebDavSyncMemory()
        syncAgain = false
        retries = 0
        val keepUntilDeleted = deleteServerData && account != null
        update(if (keepUntilDeleted) keptState.copy(syncing = true) else RemoteSyncState())
        runner.background {
            val removed = account == null || engine.remove(account.account, deleteServerData)
            val forget = removed || !deleteServerData
            if (forget) {
                store.clear()
                account?.account?.clear()
            }
            runner.main {
                disconnectInFlight = false
                busy = false
                if (keepUntilDeleted) {
                    if (forget) {
                        update(RemoteSyncState())
                    } else if (stored == null) {
                        stored = account
                        memory = keptMemory
                        update(keptState.copy(syncing = false))
                    }
                }
                resolveWaiters(null)
                onDone(removed)
            }
        }
    }

    override fun startOver(phrase: String?, onResult: (RemoteSyncConnectResult) -> Unit) {
        val pending = mismatched
        val account = stored
        val scope = account?.scope ?: library?.currentScope()
        if ((pending == null && account == null) || scope == null) {
            return onResult(RemoteSyncConnectResult.Failed(RemoteSyncFailure.Unreachable))
        }
        val activePhrase = when {
            pending != null -> phrase?.takeIf { it.isNotEmpty() } ?: pending.phrase
            else -> phrase?.takeIf { it.isNotEmpty() }
                ?: return onResult(RemoteSyncConnectResult.Failed(RemoteSyncFailure.PhraseMismatch))
        }
        exclusive(onResult, beforeStart = { mismatched = null }) { epoch ->
            val bytes = activePhrase.encodeToByteArray()
            val outcome = try {
                if (pending != null) {
                    engine.startOver(pending.address, pending.login, pending.appPassword, bytes, newDeviceId())
                } else {
                    engine.startOver(requireNotNull(account).account, bytes)
                }
            } finally {
                bytes.fill(0)
            }
            finishConnect(outcome, scope, previousAccount = account, epoch = epoch, onResult = onResult) {}
        }
    }

    /** Runs [work] off the main thread with no sync in flight; a busy port answers at once. */
    private fun exclusive(
        onResult: (RemoteSyncConnectResult) -> Unit,
        beforeStart: () -> Unit = {},
        work: (Long) -> Unit,
    ) {
        if (busy || disconnectInFlight) return onResult(RemoteSyncConnectResult.Failed(RemoteSyncFailure.Unreachable))
        beforeStart()
        val epoch = ++operationEpoch
        busy = true
        update(state.copy(syncing = true))
        runner.background { work(epoch) }
    }

    /** Called off the main thread with a connect's [outcome]: stores the account, then syncs. */
    private fun finishConnect(
        outcome: WebDavConnectOutcome,
        scope: String,
        previousAccount: WebDavStoredAccount?,
        epoch: Long,
        onResult: (RemoteSyncConnectResult) -> Unit,
        onFailure: (RemoteSyncFailure) -> Unit,
    ) {
        when (outcome) {
            is WebDavConnectOutcome.Connected -> {
                val account = WebDavStoredAccount(outcome.account, scope)
                val savedAccount = store.saveAccount(account)
                val saved = if (savedAccount) {
                    val savedMemory = store.saveMemory(WebDavSyncMemory())
                    if (!savedMemory) store.clear()
                    savedMemory
                } else {
                    false
                }
                if (saved && previousAccount != null && previousAccount !== account) {
                    previousAccount.account.clear()
                }
                runner.main {
                    if (disconnectInFlight || epoch != operationEpoch) {
                        outcome.account.clear()
                        if (!disconnectInFlight && stored == null) {
                            runner.background { store.clear() }
                        }
                        return@main onResult(RemoteSyncConnectResult.Failed(RemoteSyncFailure.Unreachable))
                    }
                    busy = false
                    if (!saved) {
                        outcome.account.clear()
                        update(state.copy(syncing = false))
                        resolveWaiters(RemoteSyncFailure.LocalStorageError)
                        return@main onResult(RemoteSyncConnectResult.Failed(RemoteSyncFailure.LocalStorageError))
                    }
                    stored = account
                    memory = WebDavSyncMemory()
                    update(RemoteSyncState(server = outcome.account.host))
                    onResult(RemoteSyncConnectResult.Connected)
                    syncNow()
                    if (!busy) resolveWaiters(state.lastError)
                }
            }
            is WebDavConnectOutcome.Failed -> runner.main {
                if (disconnectInFlight || epoch != operationEpoch) {
                    return@main onResult(RemoteSyncConnectResult.Failed(outcome.reason))
                }
                busy = false
                onFailure(outcome.reason)
                update(state.copy(syncing = false))
                resolveWaiters(outcome.reason)
                onResult(RemoteSyncConnectResult.Failed(outcome.reason))
            }
        }
    }

    private fun finishSync(
        failure: RemoteSyncFailure?,
        devices: List<RemoteSyncDevice>,
        markSynced: Boolean = failure == null,
    ) {
        busy = false
        update(
            state.copy(
                syncing = false,
                lastError = failure,
                lastSyncedAtMillis = if (markSynced) nowMillis() else state.lastSyncedAtMillis,
                devices = devices,
            ),
        )
        if (syncAgain && failure == null) {
            syncNow()
            if (!busy) {
                resolveWaiters(state.lastError)
                onSyncSettled(state.lastError)
            }
        } else {
            resolveWaiters(failure)
            onSyncSettled(failure)
        }
    }

    private fun done() {
        if (disconnectInFlight) return
        busy = false
        if (state.syncing) update(state.copy(syncing = false))
        resolveWaiters(null)
        onSyncSettled(null)
    }

    private fun resolveWaiters(failure: RemoteSyncFailure?) {
        if (syncWaiters.isEmpty()) return
        val waiters = syncWaiters.toList()
        syncWaiters.clear()
        waiters.forEach { it(failure) }
    }

    private fun update(next: RemoteSyncState) {
        if (next == state) return
        state = next
        listeners.toList().forEach { it(next) }
    }

    private fun summaries(memory: WebDavSyncMemory): List<RemoteSyncDevice> = memory.devices.values
        .map { RemoteSyncDevice(it.record.deviceId, it.record.name, it.record.tabs.size, it.record.updatedAtMillis) }
        .sortedByDescending { it.updatedAtMillis }

    private companion object {
        /** Syncs in a row after this device's file changed under the upload. */
        const val MAX_RETRIES = 2
    }

    private class PendingConnect(val address: String, val login: String, val appPassword: String, val phrase: String) {
        override fun toString() = "PendingConnect"
    }
}
