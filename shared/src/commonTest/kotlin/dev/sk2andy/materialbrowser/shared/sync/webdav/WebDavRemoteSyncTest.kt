package dev.sk2andy.materialbrowser.shared.sync.webdav

import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferBookmark
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferTab
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebDavRemoteSyncTest {
    private val server = FakeWebDavServer()
    private val crypto = FakeSyncCrypto()
    private val runner = QueueRunner()
    private var now = 1_800_000_000_000L

    /** Background and main work in two queues, run by [drain] in order. */
    private class QueueRunner : WebDavSyncRunner {
        val background = ArrayDeque<() -> Unit>()
        val main = ArrayDeque<() -> Unit>()

        override fun background(block: () -> Unit) {
            background += block
        }

        override fun main(block: () -> Unit) {
            main += block
        }

        fun drain() {
            while (background.isNotEmpty() || main.isNotEmpty()) {
                main.removeFirstOrNull()?.invoke()
                background.removeFirstOrNull()?.invoke()
            }
        }
    }

    /** Keeps the files as the adapter would: through the codec, so it round-trips too. */
    private class MemoryStore : WebDavSyncStore {
        var account: String? = null
        var memory: String? = null

        override fun loadAccount() = account?.let(WebDavSyncStateCodec::decodeAccount)

        override fun saveAccount(stored: WebDavStoredAccount): Boolean {
            account = WebDavSyncStateCodec.encodeAccount(stored)
            return true
        }

        override fun loadMemory() = memory?.let(WebDavSyncStateCodec::decodeMemory)

        override fun saveMemory(memory: WebDavSyncMemory): Boolean {
            this.memory = WebDavSyncStateCodec.encodeMemory(memory)
            return true
        }

        override fun clear() {
            account = null
            memory = null
        }
    }

    private class Library(val name: String) : WebDavSyncLibrary {
        val bookmarks = ArrayList<LocalTransferBookmark>()
        val tabs = ArrayList<LocalTransferTab>()

        override fun currentScope() = "profile-1"

        override fun local(scope: String) = WebDavLocalState(name, tabs.toList(), bookmarks.toList())

        override fun apply(scope: String, changes: WebDavBookmarkChanges): List<LocalTransferBookmark> {
            bookmarks.removeAll { it.url in changes.remove }
            changes.update.forEach { changed -> bookmarks.replaceAll { if (it.url == changed.url) changed else it } }
            bookmarks += changes.add
            return bookmarks.toList()
        }
    }

    private inner class Phone(name: String, val store: MemoryStore = MemoryStore()) {
        val library = Library(name)
        val port = WebDavRemoteSync(WebDavSyncEngine(server, crypto), store, runner, { WebDavSyncFormat.newDeviceId(crypto) }, { now })
            .also { it.attach(library) }
        val states = ArrayList<RemoteSyncState>()

        init {
            port.addListener { states += it }
            runner.drain()
        }

        fun connect(phrase: String = PHRASE): RemoteSyncConnectResult {
            var result: RemoteSyncConnectResult? = null
            port.connect(ADDRESS, LOGIN, PASSWORD, phrase) { result = it }
            runner.drain()
            return assertNotNull(result)
        }

        fun sync() {
            now += 60_000
            port.syncNow()
            runner.drain()
        }
    }

    @Test
    fun connectingSyncsAndTheStateSaysSo() {
        val phone = Phone("Pixel 8").apply { library.bookmarks += LocalTransferBookmark("https://example.org/", "Example") }

        assertEquals(RemoteSyncConnectResult.Connected, phone.connect())

        val state = phone.port.state
        assertEquals("cloud.example.com", state.server)
        assertFalse(state.syncing)
        assertNull(state.lastError)
        assertEquals(now, state.lastSyncedAtMillis)
        assertTrue(phone.states.any { it.syncing }, "the screen saw the sync run")
        assertNotNull(phone.store.account)
        assertFalse(phone.store.account!!.contains(PHRASE), "the phrase is never stored")
    }

    @Test
    fun twoPhonesSeeEachOther() {
        val first = Phone("Pixel 8").apply {
            library.tabs += LocalTransferTab("https://example.com/a", "Page A")
            library.bookmarks += LocalTransferBookmark("https://example.org/", "Example")
        }
        first.connect()
        val second = Phone("Tablet")
        second.connect()
        first.sync()

        val seen = second.port.state.devices.single()
        assertEquals(listOf("Pixel 8", "1"), listOf(seen.name, seen.tabCount.toString()))
        assertEquals(listOf(RemoteSyncTab("https://example.com/a", "Page A")), second.port.deviceTabs(seen.id))
        assertEquals(listOf("https://example.org/"), second.library.bookmarks.map { it.url })
        assertEquals("Tablet", first.port.state.devices.single().name)
        assertTrue(second.port.deviceTabs("unknown").isEmpty())
    }

    @Test
    fun aPhoneOpenedAgainRemembersTheServerAndTheDevices() {
        val first = Phone("Pixel 8")
        first.connect()
        val store = MemoryStore()
        Phone("Tablet", store).connect()
        first.sync()

        val reopened = Phone("Tablet", store)

        assertEquals("cloud.example.com", reopened.port.state.server)
        assertEquals(listOf("Pixel 8"), reopened.port.state.devices.map { it.name })
        reopened.port.onAppOpened()
        runner.drain()
        assertNull(reopened.port.state.lastError)
    }

    @Test
    fun aMismatchCanStartOverWithTheTypedPhrase() {
        val first = Phone("Pixel 8")
        first.connect()
        val second = Phone("Tablet")

        assertEquals(RemoteSyncConnectResult.Failed(RemoteSyncFailure.PhraseMismatch), second.connect("another long phrase"))
        assertNull(second.port.state.server)
        var result: RemoteSyncConnectResult? = null
        second.port.startOver { result = it }
        runner.drain()

        assertEquals(RemoteSyncConnectResult.Connected, result)
        assertEquals("cloud.example.com", second.port.state.server)
        first.sync()
        assertEquals(RemoteSyncFailure.PhraseMismatch, first.port.state.lastError)
        assertEquals("cloud.example.com", first.port.state.server, "still connected, asked for the phrase")
    }

    @Test
    fun startingOverWithNothingToStartFromFails() {
        var result: RemoteSyncConnectResult? = null
        Phone("Pixel 8").port.startOver { result = it }

        assertEquals(RemoteSyncConnectResult.Failed(RemoteSyncFailure.Unreachable), result)
    }

    @Test
    fun aSyncAskedForDuringOneRunsOnceAfterIt() {
        val phone = Phone("Pixel 8")
        phone.connect()
        val before = server.requests.count { it.method == "PUT" }

        phone.port.syncNow()
        phone.port.syncNow()
        phone.port.syncNow()
        runner.drain()

        assertEquals(2, server.requests.count { it.method == "PUT" } - before)
    }

    @Test
    fun disconnectingForgetsEverythingAndCanDeleteTheServerData() {
        val first = Phone("Pixel 8")
        first.connect()
        val second = Phone("Tablet")
        second.connect()

        var removed: Boolean? = null
        second.port.disconnect(deleteServerData = false) { removed = it }
        runner.drain()

        assertEquals(true, removed)
        assertEquals(RemoteSyncState(), second.port.state)
        assertNull(second.store.account)
        assertNull(second.store.memory)
        first.sync()
        assertTrue(first.port.state.devices.isEmpty())

        first.port.disconnect(deleteServerData = true) { removed = it }
        runner.drain()
        assertTrue(server.files.isEmpty())
    }

    @Test
    fun deletingTheServerDataWhileItCannotBeReachedKeepsThePhoneConnected() {
        val phone = Phone("Pixel 8")
        phone.connect()
        val connected = phone.port.state
        server.offline = true

        var removed: Boolean? = null
        phone.port.disconnect(deleteServerData = true) { removed = it }
        runner.drain()

        assertEquals(false, removed)
        assertEquals(connected, phone.port.state)
        assertNotNull(phone.store.account, "the app password stays, so the deletion can be asked again")
        assertTrue(server.files.isNotEmpty())

        server.offline = false
        phone.port.disconnect(deleteServerData = true) { removed = it }
        runner.drain()

        assertEquals(true, removed)
        assertEquals(RemoteSyncState(), phone.port.state)
        assertNull(phone.store.account)
        assertTrue(server.files.isEmpty())
    }

    @Test
    fun anUnreachableServerIsReportedAndChangesNothing() {
        val phone = Phone("Pixel 8").apply { library.bookmarks += LocalTransferBookmark("https://example.org/", "Example") }
        phone.connect()
        val synced = phone.port.state.lastSyncedAtMillis
        server.offline = true

        phone.sync()

        assertEquals(RemoteSyncFailure.Unreachable, phone.port.state.lastError)
        assertEquals(synced, phone.port.state.lastSyncedAtMillis)
        assertEquals(1, phone.library.bookmarks.size)
        assertFalse(phone.port.state.syncing)
    }

    @Test
    fun withoutALibraryNothingConnects() {
        val port = WebDavRemoteSync(WebDavSyncEngine(server, crypto), MemoryStore(), runner, { "a".repeat(22) }, { now })
        var result: RemoteSyncConnectResult? = null

        port.connect(ADDRESS, LOGIN, PASSWORD, PHRASE) { result = it }
        runner.drain()

        assertEquals(RemoteSyncConnectResult.Failed(RemoteSyncFailure.Unreachable), result)
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun theStoredStateRoundTrips() {
        val (header, key) = WebDavSyncFormat.newHeader(PHRASE.encodeToByteArray(), crypto)
        val account = WebDavAccount("https://c.example/dav/", "c.example", "anna", "pw", key, header, "a".repeat(22))
        val decoded = assertNotNull(WebDavSyncStateCodec.decodeAccount(WebDavSyncStateCodec.encodeAccount(WebDavStoredAccount(account, "p"))))

        assertEquals(listOf(account.root, account.host, account.login, account.appPassword, account.deviceId, "p"),
            listOf(decoded.account.root, decoded.account.host, decoded.account.login, decoded.account.appPassword, decoded.account.deviceId, decoded.scope))
        assertTrue(decoded.account.key.contentEquals(key))
        assertEquals(header, decoded.account.header)
        assertFalse(account.toString().contains("pw"))

        val memory = WebDavSyncMemory(
            remembered = mapOf(WebDavBookmarkEntry("https://example.org/", "E", "", 3).let { it.key to it }),
            sequence = 4,
            ownEtag = "\"e1\"",
            devices = mapOf("b".repeat(22) to WebDavCachedDevice(null, WebDavDeviceRecord("b".repeat(22), "Tab", 2, 9, emptyList(), emptyMap()))),
        )
        assertEquals(memory, WebDavSyncStateCodec.decodeMemory(WebDavSyncStateCodec.encodeMemory(memory)))
        assertEquals(WebDavSyncMemory(), WebDavSyncStateCodec.decodeMemory(WebDavSyncStateCodec.encodeMemory(WebDavSyncMemory())))
        assertNull(WebDavSyncStateCodec.decodeMemory("{}"))
        assertNull(WebDavSyncStateCodec.decodeAccount("{}"))
    }

    @Test
    fun repeatedPreconditionFailuresReportServerBusyWithoutUpdatingLastSynced() {
        val phone = Phone("Pixel 8")
        phone.connect()
        val initialSyncedAt = phone.port.state.lastSyncedAtMillis
        val deviceId = requireNotNull(phone.store.loadAccount()).account.deviceId
        val path = "${server.root}Vola/devices/$deviceId.json"
        server.beforeRequest = { request ->
            if (request.method == "PUT" && request.url == path) {
                server.write(path, server.files.getValue(path).first.decodeToString())
            }
        }
        now += 10_000L

        phone.sync()

        assertEquals(RemoteSyncFailure.ServerBusy, phone.port.state.lastError)
        assertEquals(initialSyncedAt, phone.port.state.lastSyncedAtMillis)
        assertFalse(phone.port.state.syncing)
    }

    @Test
    fun syncRequestedBeforeInitCompletesRunsOnceAccountLoads() {
        val store = MemoryStore()
        Phone("Pixel 8", store).connect()
        val putsBefore = server.requests.count { it.method == "PUT" }

        val reopenedPort = WebDavRemoteSync(WebDavSyncEngine(server, crypto), store, runner, { "z".repeat(22) }, { now })
        reopenedPort.attach(
            object : WebDavSyncLibrary {
                override fun currentScope() = "default"
                override fun local(scope: String) = WebDavLocalState("Pixel 8", emptyList(), emptyList())
                override fun apply(scope: String, changes: WebDavBookmarkChanges) = emptyList<LocalTransferBookmark>()
            },
        )
        // Called before runner.drain() finishes init: must be queued and executed once init loads the account.
        reopenedPort.onAppOpened()
        runner.drain()

        assertTrue(server.requests.count { it.method == "PUT" } > putsBefore)
        assertNull(reopenedPort.state.lastError)
    }

    @Test
    fun disconnectDuringInFlightSyncNeverResurrectsAccount() {
        val phone = Phone("Pixel 8")
        phone.connect()

        phone.port.syncNow()
        var removed: Boolean? = null
        phone.port.disconnect(deleteServerData = false) { removed = it }
        runner.drain()

        assertEquals(true, removed)
        assertEquals(RemoteSyncState(), phone.port.state)
        assertNull(phone.store.account)
        assertNull(phone.store.memory)
    }

    @Test
    fun detachClearsOnlyMatchingLibrary() {
        val phone = Phone("Pixel 8")
        phone.connect()

        var otherLocalCalls = 0
        val otherLibrary = object : WebDavSyncLibrary {
            override fun currentScope() = "profile-1"
            override fun local(scope: String): WebDavLocalState {
                otherLocalCalls++
                return WebDavLocalState("Other", emptyList(), emptyList())
            }
            override fun apply(scope: String, changes: WebDavBookmarkChanges) = emptyList<LocalTransferBookmark>()
        }

        // Detaching a non-attached library keeps the attached one intact.
        phone.port.detach(otherLibrary)
        val putsBefore = server.requests.count { it.method == "PUT" }
        phone.sync()
        assertTrue(server.requests.count { it.method == "PUT" } > putsBefore)
        assertEquals(0, otherLocalCalls)

        // Detaching the matching library clears it so subsequent syncNow() calls no-op.
        phone.port.detach(phone.library)
        val putsAfterDetach = server.requests.count { it.method == "PUT" }
        phone.sync()
        assertEquals(putsAfterDetach, server.requests.count { it.method == "PUT" })
    }

    @Test
    fun applyRunsStrictlyOnBackgroundQueueWhileLocalRunsOnMain() {
        val peer = Phone("Peer")
        peer.library.bookmarks += LocalTransferBookmark("https://peer.example/", "Peer")
        peer.connect()

        var inBackground = false
        var inMain = false
        val threadCheckingRunner = object : WebDavSyncRunner {
            val backgroundQueue = ArrayDeque<() -> Unit>()
            val mainQueue = ArrayDeque<() -> Unit>()

            override fun background(block: () -> Unit) {
                backgroundQueue += {
                    inBackground = true
                    try {
                        block()
                    } finally {
                        inBackground = false
                    }
                }
            }

            override fun main(block: () -> Unit) {
                mainQueue += {
                    inMain = true
                    try {
                        block()
                    } finally {
                        inMain = false
                    }
                }
            }

            fun drain() {
                while (backgroundQueue.isNotEmpty() || mainQueue.isNotEmpty()) {
                    mainQueue.removeFirstOrNull()?.invoke()
                    backgroundQueue.removeFirstOrNull()?.invoke()
                }
            }
        }

        val observedApplyInBackground = ArrayList<Boolean>()
        val observedApplyInMain = ArrayList<Boolean>()
        val store = MemoryStore()
        val sync = WebDavRemoteSync(WebDavSyncEngine(server, crypto), store, threadCheckingRunner, { "y".repeat(22) }, { now })
        sync.attach(
            object : WebDavSyncLibrary {
                private val items = ArrayList<LocalTransferBookmark>()
                override fun currentScope() = "profile-1"
                override fun local(scope: String): WebDavLocalState {
                    assertFalse(inBackground, "local() should not run on background worker")
                    return WebDavLocalState("Local", emptyList(), items.toList())
                }
                override fun apply(scope: String, changes: WebDavBookmarkChanges): List<LocalTransferBookmark> {
                    observedApplyInBackground += inBackground
                    observedApplyInMain += inMain
                    items += changes.add
                    return items.toList()
                }
            },
        )
        threadCheckingRunner.drain()

        var result: RemoteSyncConnectResult? = null
        sync.connect(ADDRESS, LOGIN, PASSWORD, PHRASE) { result = it }
        threadCheckingRunner.drain()

        assertEquals(RemoteSyncConnectResult.Connected, result)
        assertEquals(listOf(true), observedApplyInBackground)
        assertEquals(listOf(false), observedApplyInMain)
    }

    @Test
    fun remoteDataDeletedOn404SurfacesErrorAndAllowsStartOver() {
        val phone = Phone("Pixel 8").apply { library.bookmarks += LocalTransferBookmark("https://example.org/", "Example") }
        phone.connect()
        server.files.clear()

        phone.sync()

        assertEquals(RemoteSyncFailure.RemoteDataDeleted, phone.port.state.lastError)
        assertTrue(server.files.isEmpty(), "must not recreate deleted server space automatically")

        var result: RemoteSyncConnectResult? = null
        phone.port.startOver("brand new secure phrase") { result = it }
        runner.drain()

        assertEquals(RemoteSyncConnectResult.Connected, result)
        assertNull(phone.port.state.lastError)
        assertTrue(server.files.containsKey("${server.root}Vola/vola.json"))
    }

    @Test
    fun storeReadErrorsDistinguishKeyStoreErrorCorruptedAndMissing() {
        fun portWithResults(
            accountResult: WebDavStoreReadResult<WebDavStoredAccount>,
            memoryResult: WebDavStoreReadResult<WebDavSyncMemory>,
        ): WebDavRemoteSync {
            val failingStore = object : WebDavSyncStore {
                override fun loadAccount(): WebDavStoredAccount? = (accountResult as? WebDavStoreReadResult.Found)?.value
                override fun loadAccountResult() = accountResult
                override fun saveAccount(stored: WebDavStoredAccount) = true
                override fun loadMemory(): WebDavSyncMemory? = (memoryResult as? WebDavStoreReadResult.Found)?.value
                override fun loadMemoryResult() = memoryResult
                override fun saveMemory(memory: WebDavSyncMemory) = true
                override fun clear() = Unit
            }
            return WebDavRemoteSync(WebDavSyncEngine(server, crypto), failingStore, runner, { "k".repeat(22) }, { now })
                .also { runner.drain() }
        }

        val missingPort = portWithResults(WebDavStoreReadResult.Missing, WebDavStoreReadResult.Missing)
        assertNull(missingPort.state.lastError)
        assertFalse(missingPort.state.connected)

        val keyStoreErrorPort = portWithResults(WebDavStoreReadResult.KeyStoreError, WebDavStoreReadResult.Missing)
        assertEquals(RemoteSyncFailure.LocalStorageError, keyStoreErrorPort.state.lastError)
        assertFalse(keyStoreErrorPort.state.connected)

        val corruptedPort = portWithResults(WebDavStoreReadResult.Corrupted, WebDavStoreReadResult.Missing)
        assertEquals(RemoteSyncFailure.LocalStorageCorrupted, corruptedPort.state.lastError)
        assertFalse(corruptedPort.state.connected)

        val (header, key) = WebDavSyncFormat.newHeader(PHRASE.encodeToByteArray(), crypto)
        val stored = WebDavStoredAccount(WebDavAccount("https://cloud.example.com/", "cloud.example.com", LOGIN, PASSWORD, key, header, "k".repeat(22)), "default")
        val memoryKeyStorePort = portWithResults(WebDavStoreReadResult.Found(stored), WebDavStoreReadResult.KeyStoreError)
        assertEquals(RemoteSyncFailure.LocalStorageError, memoryKeyStorePort.state.lastError)
        assertTrue(key.all { it == 0.toByte() }, "in-memory key must be zeroed on memory KeyStoreError")
    }

    @Test
    fun watermarkCodecRoundTripsHlcAndPeerSequencesStrictly() {
        val watermark = WebDavWatermark(
            remembered = mapOf(
                WebDavBookmarkEntry("https://example.org/", "E", "Work", 30L, deleted = false, modifiedLogical = 2, modifiedByDeviceId = "a".repeat(22))
                    .let { it.key to it },
            ),
            sequence = 9L,
            ownEtag = "\"w1\"",
            peerSequences = mapOf("b".repeat(22) to 14L),
        )
        val encoded = WebDavSyncStateCodec.encodeWatermark(watermark)
        assertEquals(watermark, WebDavSyncStateCodec.decodeWatermark(encoded))
        assertNull(WebDavSyncStateCodec.decodeWatermark("{}"))
        assertNull(WebDavSyncStateCodec.decodeWatermark(encoded.replace(":14", ":-1")))
    }

    @Test
    fun awaitCurrentOrTriggerSyncCompletesAfterInitAndInvokesSettledCallback() {
        val store = MemoryStore()
        Phone("Pixel 8", store).connect()
        val settled = ArrayList<RemoteSyncFailure?>()
        val reopened = WebDavRemoteSync(
            engine = WebDavSyncEngine(server, crypto),
            store = store,
            runner = runner,
            newDeviceId = { "m".repeat(22) },
            nowMillis = { now },
            onSyncSettled = { settled += it },
        )
        reopened.attach(Library("Pixel 8"))

        var callbackCalled = false
        var callbackFailure: RemoteSyncFailure? = RemoteSyncFailure.Unreachable
        reopened.awaitCurrentOrTriggerSync { failure ->
            callbackCalled = true
            callbackFailure = failure
        }
        runner.drain()

        assertTrue(callbackCalled)
        assertNull(callbackFailure)
        assertEquals(listOf<RemoteSyncFailure?>(null), settled)
    }

    @Test
    fun disconnectMidFlightDuringConnectStartOverAndSyncPutNeverResurrectsAccount() {
        val phone = Phone("Pixel 8")
        var connectResult: RemoteSyncConnectResult? = null
        var disconnected: Boolean? = null
        var triggered = false
        server.beforeRequest = { request ->
            if (!triggered && request.method == "PUT") {
                triggered = true
                phone.port.disconnect(deleteServerData = false) { disconnected = it }
            }
        }
        phone.port.connect(ADDRESS, LOGIN, PASSWORD, PHRASE) { connectResult = it }
        runner.drain()
        server.beforeRequest = {}

        assertEquals(true, disconnected)
        assertEquals(RemoteSyncConnectResult.Failed(RemoteSyncFailure.Unreachable), connectResult)
        assertEquals(RemoteSyncState(), phone.port.state)
        assertNull(phone.store.account)
        assertNull(phone.store.memory)

        // Now connect cleanly, then disconnect mid-flight during startOver()
        val phone2 = Phone("Pixel 9")
        phone2.connect()
        var startOverResult: RemoteSyncConnectResult? = null
        var startOverDisconnected: Boolean? = null
        triggered = false
        server.beforeRequest = { request ->
            if (!triggered && request.method == "PUT") {
                triggered = true
                phone2.port.disconnect(deleteServerData = false) { startOverDisconnected = it }
            }
        }
        phone2.port.startOver("brand new secure phrase") { startOverResult = it }
        runner.drain()
        server.beforeRequest = {}

        assertEquals(true, startOverDisconnected)
        assertEquals(RemoteSyncConnectResult.Failed(RemoteSyncFailure.Unreachable), startOverResult)
        assertEquals(RemoteSyncState(), phone2.port.state)
        assertNull(phone2.store.account)
        assertNull(phone2.store.memory)

        // Connect cleanly with the rotated passphrase, then disconnect mid-flight during syncNow() PUT
        val phone3 = Phone("Pixel 10")
        assertEquals(RemoteSyncConnectResult.Connected, phone3.connect("brand new secure phrase"))
        phone3.library.bookmarks += LocalTransferBookmark("https://example.org/new", "New")
        var syncDisconnected: Boolean? = null
        triggered = false
        server.beforeRequest = { request ->
            if (!triggered && request.method == "PUT") {
                triggered = true
                phone3.port.disconnect(deleteServerData = false) { syncDisconnected = it }
            }
        }
        phone3.port.syncNow()
        runner.drain()
        server.beforeRequest = {}

        assertEquals(true, syncDisconnected)
        assertEquals(RemoteSyncState(), phone3.port.state)
        assertNull(phone3.store.account)
        assertNull(phone3.store.memory)
    }

    @Test
    fun connectRollsBackAccountAndReportsLocalStorageErrorWhenStoreSaveFails() {
        fun testSaveFailure(saveAccountOk: Boolean, saveMemoryOk: Boolean) {
            var cleared = false
            var savedAccount: WebDavStoredAccount? = null
            val failingStore = object : WebDavSyncStore {
                override fun loadAccount(): WebDavStoredAccount? = null
                override fun saveAccount(stored: WebDavStoredAccount): Boolean {
                    if (saveAccountOk) savedAccount = stored
                    return saveAccountOk
                }
                override fun loadMemory(): WebDavSyncMemory? = null
                override fun saveMemory(memory: WebDavSyncMemory): Boolean = saveMemoryOk
                override fun clear() {
                    cleared = true
                    savedAccount = null
                }
            }
            val port = WebDavRemoteSync(WebDavSyncEngine(server, crypto), failingStore, runner, { "n".repeat(22) }, { now })
            port.attach(Library("Pixel 8"))
            runner.drain()

            var result: RemoteSyncConnectResult? = null
            port.connect(ADDRESS, LOGIN, PASSWORD, PHRASE) { result = it }
            runner.drain()

            assertEquals(RemoteSyncConnectResult.Failed(RemoteSyncFailure.LocalStorageError), result)
            assertFalse(port.state.connected)
            assertNull(savedAccount)
            if (saveAccountOk && !saveMemoryOk) {
                assertTrue(cleared, "store.clear() must roll back saved account when saveMemory fails")
            }
        }

        testSaveFailure(saveAccountOk = false, saveMemoryOk = true)
        testSaveFailure(saveAccountOk = true, saveMemoryOk = false)
    }

    @Test
    fun syncSavesMemoryBeforeSettlingAndReportsLocalStorageErrorWhenSaveFails() {
        val events = ArrayList<String>()
        var failNextSaveMemory = false
        val trackingStore = object : WebDavSyncStore {
            private val delegate = MemoryStore()
            override fun loadAccount() = delegate.loadAccount()
            override fun saveAccount(stored: WebDavStoredAccount) = delegate.saveAccount(stored)
            override fun loadMemory() = delegate.loadMemory()
            override fun saveMemory(memory: WebDavSyncMemory): Boolean {
                events += "saveMemory:${!failNextSaveMemory}"
                if (failNextSaveMemory) return false
                return delegate.saveMemory(memory)
            }
            override fun clear() = delegate.clear()
        }
        val settled = ArrayList<RemoteSyncFailure?>()
        val port = WebDavRemoteSync(
            engine = WebDavSyncEngine(server, crypto),
            store = trackingStore,
            runner = runner,
            newDeviceId = { "s".repeat(22) },
            nowMillis = { now },
            onSyncSettled = { failure ->
                events += "settled:$failure"
                settled += failure
            },
        )
        val library = Library("Pixel 8")
        port.attach(library)
        runner.drain()

        var connectResult: RemoteSyncConnectResult? = null
        port.connect(ADDRESS, LOGIN, PASSWORD, PHRASE) { connectResult = it }
        runner.drain()
        assertEquals(RemoteSyncConnectResult.Connected, connectResult)

        // Normal sync: saveMemory MUST complete BEFORE awaitCurrentOrTriggerSync waiter or onSyncSettled runs.
        events.clear()
        settled.clear()
        library.bookmarks += LocalTransferBookmark("https://example.org/a", "A")
        var waiterFailure: RemoteSyncFailure? = RemoteSyncFailure.Unreachable
        port.awaitCurrentOrTriggerSync { failure ->
            events += "waiter:$failure"
            waiterFailure = failure
        }
        runner.drain()

        assertNull(waiterFailure)
        assertEquals(listOf("saveMemory:true", "waiter:null", "settled:null"), events)
        val lastSyncedBeforeFailure = port.state.lastSyncedAtMillis

        // Failing saveMemory: MUST report LocalStorageError to waiters and onSyncSettled without marking synced.
        events.clear()
        settled.clear()
        failNextSaveMemory = true
        now += 60_000L
        library.bookmarks += LocalTransferBookmark("https://example.org/b", "B")
        var failedWaiter: RemoteSyncFailure? = null
        port.awaitCurrentOrTriggerSync { failure ->
            events += "waiter:$failure"
            failedWaiter = failure
        }
        runner.drain()

        assertEquals(RemoteSyncFailure.LocalStorageError, failedWaiter)
        assertEquals(RemoteSyncFailure.LocalStorageError, port.state.lastError)
        assertEquals(lastSyncedBeforeFailure, port.state.lastSyncedAtMillis)
        assertEquals(
            listOf("saveMemory:false", "waiter:LocalStorageError", "settled:LocalStorageError"),
            events,
        )
    }

    private companion object {
        const val ADDRESS = "https://cloud.example.com"
        const val LOGIN = "anna"
        const val PASSWORD = "app-password"
        const val PHRASE = "correct horse battery"
    }
}
