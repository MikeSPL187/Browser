package dev.sk2andy.materialbrowser.shared.sync.webdav

import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferBookmark
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferTab
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebDavSyncEngineTest {
    private val server = FakeWebDavServer()
    private val crypto = FakeSyncCrypto()
    private val engine = WebDavSyncEngine(server, crypto)
    private var now = 1_800_000_000_000L

    /** One phone: its bookmarks and tabs, the account and the memory the adapter would keep. */
    private inner class Phone(val name: String, phrase: String = PHRASE, val limit: Int = Int.MAX_VALUE) {
        val deviceId = WebDavSyncFormat.newDeviceId(crypto)
        val bookmarks = ArrayList<LocalTransferBookmark>()
        val tabs = ArrayList<LocalTransferTab>()
        var memory = WebDavSyncMemory()
        var devices: List<WebDavDeviceRecord> = emptyList()
        var account: WebDavAccount = connected(engine.connect(ADDRESS, LOGIN, PASSWORD, phrase.encodeToByteArray(), deviceId))

        fun sync(): RemoteSyncFailure? {
            now += 60_000
            val pulled = engine.pull(account, WebDavLocalState(name, tabs.toList(), bookmarks.toList()), memory, now)
            if (pulled is WebDavPullOutcome.Failed) return pulled.reason
            val plan = (pulled as WebDavPullOutcome.Pulled).plan
            devices = plan.devices
            bookmarks.removeAll { it.url in plan.changes.remove }
            plan.changes.update.forEach { changed -> bookmarks.replaceAll { if (it.url == changed.url) changed else it } }
            plan.changes.add.forEach { if (bookmarks.size < limit) bookmarks += it }
            val pushed = engine.push(account, plan, bookmarks.toList(), now)
            memory = pushed.memory
            return pushed.failure ?: if (pushed.again) sync() else null
        }
    }

    @Test
    fun twoPhonesShareTabsAndBookmarksThroughTheServer() {
        val first = Phone("Pixel 8").apply {
            tabs += LocalTransferTab("https://example.com/a", "Page A")
            bookmarks += LocalTransferBookmark("https://example.org/", "Example", "Work")
        }
        assertNull(first.sync())
        val second = Phone("Tablet").apply { bookmarks += LocalTransferBookmark("https://example.net/", "Net") }

        assertNull(second.sync())
        assertNull(first.sync())

        assertEquals(setOf("https://example.org/", "https://example.net/"), first.bookmarks.map { it.url }.toSet())
        assertEquals(first.bookmarks.toSet(), second.bookmarks.toSet())
        assertEquals("Work", second.bookmarks.single { it.url == "https://example.org/" }.folder)
        val seen = second.devices.single()
        assertEquals(listOf("Pixel 8", first.deviceId), listOf(seen.name, seen.deviceId))
        assertEquals(listOf(LocalTransferTab("https://example.com/a", "Page A")), seen.tabs)
        assertEquals("Tablet", first.devices.single().name)
        assertTrue(server.files.keys.none { "example.org" in it || "Pixel" in it }, "file names give nothing away")
        assertTrue(server.files.values.none { "example.org" in it.first.decodeToString() }, "the server sees no address")
    }

    @Test
    fun aDeletionReachesTheOtherPhoneAndDoesNotComeBack() {
        val first = Phone("A").apply { bookmarks += LocalTransferBookmark("https://example.org/", "Example") }
        first.sync()
        val second = Phone("B")
        second.sync()
        assertEquals(1, second.bookmarks.size)

        first.bookmarks.clear()
        first.sync()
        second.sync()
        first.sync()

        assertTrue(second.bookmarks.isEmpty())
        assertTrue(first.bookmarks.isEmpty())
    }

    @Test
    fun aPhoneSyncingForTheFirstTimePreservesItsOwnBookmarksAndRespectsNewerTombstones() {
        val first = Phone("A").apply { bookmarks += LocalTransferBookmark("https://example.org/", "Example") }
        first.sync()
        first.bookmarks.clear()
        first.sync()

        val late = Phone("B").apply {
            bookmarks += LocalTransferBookmark("https://example.org/", "Example")
            bookmarks += LocalTransferBookmark("https://only-here.example/", "Mine")
        }
        // First sync assigns real initial HLC timestamp (now), newer than the earlier tombstone.
        late.sync()
        first.sync()

        assertEquals(setOf("https://example.org/", "https://only-here.example/"), late.bookmarks.map { it.url }.toSet())
        assertEquals(setOf("https://example.org/", "https://only-here.example/"), first.bookmarks.map { it.url }.toSet())

        // A newer deletion created after late's initial sync wins cleanly.
        first.bookmarks.removeAll { it.url == "https://example.org/" }
        first.sync()
        late.sync()

        assertEquals(listOf("https://only-here.example/"), late.bookmarks.map { it.url })
        assertEquals(listOf("https://only-here.example/"), first.bookmarks.map { it.url })
    }

    @Test
    fun aRenameOrMoveTravelsAndTheLaterChangeWins() {
        val first = Phone("A").apply { bookmarks += LocalTransferBookmark("https://example.org/", "Example") }
        first.sync()
        val second = Phone("B")
        second.sync()

        second.bookmarks[0] = LocalTransferBookmark("https://example.org/", "Renamed", "Work")
        second.sync()
        first.sync()

        assertEquals(LocalTransferBookmark("https://example.org/", "Renamed", "Work"), first.bookmarks.single())
    }

    @Test
    fun aBookmarkThatDidNotFitIsNotTakenForADeletion() {
        val first = Phone("A").apply {
            bookmarks += LocalTransferBookmark("https://one.example/", "One")
            bookmarks += LocalTransferBookmark("https://two.example/", "Two")
        }
        first.sync()
        val small = Phone("B", limit = 1)
        small.sync()
        small.sync()
        first.sync()

        assertEquals(1, small.bookmarks.size)
        assertEquals(2, first.bookmarks.size, "the phone that is full must not delete on the others")
    }

    @Test
    fun theNextcloudFilesRootIsFoundFromTheBareAddress() {
        val nextcloud = FakeWebDavServer(nextcloudUser = LOGIN)
        val outcome = WebDavSyncEngine(nextcloud, crypto).connect("https://cloud.example.com", LOGIN, PASSWORD, PHRASE.encodeToByteArray(), "a".repeat(22))

        val account = connected(outcome)
        assertEquals("https://cloud.example.com/remote.php/dav/files/anna/", account.root)
        assertEquals("cloud.example.com", account.host)
        assertTrue(nextcloud.files.containsKey("${account.root}Vola/vola.json"))
    }

    @Test
    fun aWrongPhraseTouchesNothing() {
        Phone("A").sync()
        val before = server.requests.size

        val outcome = engine.connect(ADDRESS, LOGIN, PASSWORD, "another long phrase".encodeToByteArray(), "b".repeat(22))

        assertEquals(WebDavConnectOutcome.Failed(RemoteSyncFailure.PhraseMismatch), outcome)
        assertTrue(server.requests.drop(before).all { it.method == "GET" || it.method == "PROPFIND" })
    }

    @Test
    fun aDamagedHeaderIsAMismatchNotANewStart() {
        Phone("A")
        server.write("${server.root}Vola/vola.json", "{\"v\":1}")

        assertEquals(
            WebDavConnectOutcome.Failed(RemoteSyncFailure.PhraseMismatch),
            engine.connect(ADDRESS, LOGIN, PASSWORD, PHRASE.encodeToByteArray(), "b".repeat(22)),
        )
    }

    @Test
    fun aHeaderOfANewerVolaAsksForAnUpdateNotForThePhrase() {
        Phone("A")
        server.write("${server.root}Vola/vola.json", "{\"v\":3,\"space\":\"x\",\"kdf\":{},\"next\":true}")

        assertEquals(
            WebDavConnectOutcome.Failed(RemoteSyncFailure.NewerFormat),
            engine.connect(ADDRESS, LOGIN, PASSWORD, PHRASE.encodeToByteArray(), "b".repeat(22)),
        )
    }

    @Test
    fun whatTheServerAnswersIsToldApart() {
        val phone = Phone("A").apply { bookmarks += LocalTransferBookmark("https://example.org/", "Example") }

        server.answer = { if (it.method == "PUT") WebDavResponse(507) else null }
        assertEquals(RemoteSyncFailure.ServerFull, phone.sync())
        server.answer = { if (it.method == "PUT") WebDavResponse(423) else null }
        assertEquals(RemoteSyncFailure.ServerBusy, phone.sync())
        server.answer = { WebDavResponse(429) }
        assertEquals(RemoteSyncFailure.ServerBusy, phone.sync())
        server.answer = { WebDavResponse(503) }
        assertEquals(RemoteSyncFailure.ServerBusy, phone.sync())
        server.answer = { WebDavResponse(500) }
        assertEquals(RemoteSyncFailure.ServerError, phone.sync())
        server.answer = { if (it.url.endsWith("vola.json")) null else WebDavResponse(404) }
        assertEquals(RemoteSyncFailure.FolderNotFound, phone.sync())
        server.answer = { if (it.url.endsWith("vola.json")) WebDavResponse(404) else null }
        assertEquals(RemoteSyncFailure.RemoteDataDeleted, phone.sync())
        server.answer = { null }
        assertNull(phone.sync())
        assertEquals(1, phone.bookmarks.size)
    }

    @Test
    fun connectionProblemsAreToldApart() {
        fun connect(address: String = ADDRESS, password: String = PASSWORD, transport: WebDavTransport = server) =
            WebDavSyncEngine(transport, crypto).connect(address, LOGIN, password, PHRASE.encodeToByteArray(), "c".repeat(22))

        assertEquals(WebDavConnectOutcome.Failed(RemoteSyncFailure.LoginRejected), connect(password = "wrong"))
        assertEquals(WebDavConnectOutcome.Failed(RemoteSyncFailure.NotHttps), connect(address = "http://cloud.example.com"))
        assertEquals(
            WebDavConnectOutcome.Failed(RemoteSyncFailure.NotWebDav),
            connect(transport = { WebDavResponse(200, body = "<html>Hello</html>".encodeToByteArray()) }),
        )
        assertEquals(WebDavConnectOutcome.Failed(RemoteSyncFailure.Unreachable), connect(transport = { error("no network") }))
    }

    @Test
    fun twoFirstPhonesAtOnceEndInOneSpace() {
        val racer = WebDavSyncEngine(server, crypto)
        server.beforeRequest = { request ->
            if (request.method == "PUT" && request.url.endsWith("vola.json")) {
                server.beforeRequest = {}
                connected(racer.connect(ADDRESS, LOGIN, PASSWORD, PHRASE.encodeToByteArray(), "d".repeat(22)))
            }
        }

        val account = Phone("A").account

        assertEquals(WebDavSyncFormat.decodeHeader(server.files.getValue("${server.root}Vola/vola.json").first.decodeToString()), account.header)
    }

    @Test
    fun anUnchangedDeviceIsNotDownloadedAgain() {
        Phone("A").apply { bookmarks += LocalTransferBookmark("https://example.org/", "Example") }.sync()
        val second = Phone("B")
        second.sync()
        val before = server.requests.size

        second.sync()

        val gets = server.requests.drop(before).filter { it.method == "GET" && "/devices/" in it.url }
        assertTrue(gets.isEmpty(), "fetched again: ${gets.map { it.url }}")
    }

    @Test
    fun anOlderCopyOfADeviceFileIsIgnored() {
        val first = Phone("A").apply { bookmarks += LocalTransferBookmark("https://old.example/", "Old") }
        first.sync()
        val path = "${server.root}Vola/devices/${first.deviceId}.json"
        val old = server.files.getValue(path).first.decodeToString()
        first.bookmarks[0] = LocalTransferBookmark("https://new.example/", "New")
        first.sync()
        val second = Phone("B")
        second.sync()

        server.write(path, old)
        second.sync()

        assertEquals(listOf("https://new.example/"), second.bookmarks.map { it.url })
        assertEquals("https://new.example/", second.devices.single().bookmarks.values.single { !it.deleted }.url)
    }

    @Test
    fun aDeviceFileCopiedUnderAnotherIdDoesNotOpen() {
        val first = Phone("A").apply { bookmarks += LocalTransferBookmark("https://example.org/", "Example") }
        first.sync()
        val copy = "${server.root}Vola/devices/${"e".repeat(22)}.json"
        server.write(copy, server.files.getValue("${server.root}Vola/devices/${first.deviceId}.json").first.decodeToString())
        val second = Phone("B")

        second.sync()

        assertEquals(listOf(first.deviceId), second.devices.map { it.deviceId })
    }

    @Test
    fun startingOverFromOnePhoneAsksTheOthersForThePhraseAgain() {
        val first = Phone("A").apply { bookmarks += LocalTransferBookmark("https://example.org/", "Example") }
        first.sync()
        val second = Phone("B")
        second.sync()

        first.account = connected(engine.startOver(first.account, PHRASE.encodeToByteArray()))
        first.memory = WebDavSyncMemory()
        assertNull(first.sync())

        assertEquals(RemoteSyncFailure.PhraseMismatch, second.sync())
        assertEquals(1, second.bookmarks.size, "a mismatch changes nothing on the phone")
        second.account = connected(engine.connect(ADDRESS, LOGIN, PASSWORD, PHRASE.encodeToByteArray(), second.deviceId))
        second.memory = WebDavSyncMemory()
        assertNull(second.sync())
        assertEquals(listOf("A"), second.devices.map { it.name })
    }

    @Test
    fun startingOverAfterAMismatchUsesTheNewPhrase() {
        val first = Phone("A")
        first.sync()
        val phrase = "a brand new phrase".encodeToByteArray()
        assertEquals(
            WebDavConnectOutcome.Failed(RemoteSyncFailure.PhraseMismatch),
            engine.connect(ADDRESS, LOGIN, PASSWORD, phrase, "f".repeat(22)),
        )

        connected(engine.startOver(ADDRESS, LOGIN, PASSWORD, phrase, "f".repeat(22)))

        assertEquals(RemoteSyncFailure.PhraseMismatch, first.sync())
        assertTrue(server.files.keys.none { "/devices/${first.deviceId}" in it })
    }

    @Test
    fun dataDeletedFromServerTransitionsConnectedDeviceToRemoteDataDeleted() {
        val first = Phone("A").apply { bookmarks += LocalTransferBookmark("https://example.org/", "Example") }
        first.sync()
        val second = Phone("B")
        second.sync()

        assertTrue(engine.remove(second.account, everything = true))
        assertTrue(server.files.isEmpty())
        assertEquals(RemoteSyncFailure.RemoteDataDeleted, first.sync())

        assertTrue(server.files.isEmpty(), "must not silently resurrect deleted remote space")
        assertEquals(1, first.bookmarks.size)
    }

    @Test
    fun disconnectingTakesOnlyThisPhoneOffTheServer() {
        val first = Phone("A")
        first.sync()
        val second = Phone("B")
        second.sync()

        assertTrue(engine.remove(second.account, everything = false))
        first.sync()

        assertTrue(first.devices.isEmpty())
        assertTrue(server.files.containsKey("${server.root}Vola/vola.json"))
        server.offline = true
        assertFalse(engine.remove(first.account, everything = false))
    }

    @Test
    fun aWriteThePhoneHasNotSeenIsNotOverwritten() {
        val first = Phone("A")
        first.sync()
        val path = "${server.root}Vola/devices/${first.deviceId}.json"
        server.beforeRequest = { request ->
            if (request.method == "PUT" && request.url == path) {
                server.beforeRequest = {}
                server.write(path, server.files.getValue(path).first.decodeToString())
            }
        }

        first.bookmarks += LocalTransferBookmark("https://example.org/", "Example")
        assertNull(first.sync())

        val second = Phone("B")
        second.sync()
        assertEquals(listOf("https://example.org/"), second.bookmarks.map { it.url })
        assertTrue(server.requests.count { it.method == "PUT" && it.url == path } >= 3, "the second upload came after a fresh read")
    }

    @Test
    fun withoutAnEtagOnUploadTheNextSyncStillWorks() {
        server.returnsEtagOnPut = false
        val first = Phone("A").apply { bookmarks += LocalTransferBookmark("https://example.org/", "Example") }
        assertNull(first.sync())
        first.bookmarks += LocalTransferBookmark("https://example.net/", "Net")
        assertNull(first.sync())

        val second = Phone("B")
        second.sync()
        assertEquals(2, second.bookmarks.size)
    }

    @Test
    fun anUnreachableServerKeepsThePhoneAsItWas() {
        val first = Phone("A").apply { bookmarks += LocalTransferBookmark("https://example.org/", "Example") }
        first.sync()
        server.offline = true

        assertEquals(RemoteSyncFailure.Unreachable, first.sync())
        assertEquals(1, first.bookmarks.size)
    }

    @Test
    fun existingOwnDeviceFileWithWeakEtagUpdatesWithoutIfNoneMatchStar() {
        val phone = Phone("A")
        assertNull(phone.sync())
        val path = "${server.root}Vola/devices/${phone.deviceId}.json"
        val existingBytes = server.files.getValue(path).first
        server.files[path] = existingBytes to "W/\"weak-1\""
        val capturedPutHeaders = mutableListOf<Map<String, String>>()
        server.beforeRequest = { request ->
            if (request.method == "PUT" && request.url == path) {
                capturedPutHeaders += request.headers
            }
        }

        phone.bookmarks += LocalTransferBookmark("https://example.org/", "Weak")
        assertNull(phone.sync())
        assertTrue(capturedPutHeaders.isNotEmpty())
        assertFalse(capturedPutHeaders.last().containsKey("If-None-Match"))
        assertFalse(capturedPutHeaders.last().containsKey("If-Match"))
    }

    @Test
    fun peerSequencesRejectsRollbackEvenAfterDeviceCacheEviction() {
        val first = Phone("A").apply { bookmarks += LocalTransferBookmark("https://old.example/", "Old") }
        assertNull(first.sync())
        val path = "${server.root}Vola/devices/${first.deviceId}.json"
        val olderPayload = server.files.getValue(path).first.decodeToString()

        first.bookmarks[0] = LocalTransferBookmark("https://new.example/", "New")
        assertNull(first.sync())

        val second = Phone("B")
        assertNull(second.sync())
        assertEquals(listOf("https://new.example/"), second.bookmarks.map { it.url })
        assertEquals(2L, second.memory.peerSequences[first.deviceId])

        // Simulate cache eviction of devices while isolated watermark peerSequences remains intact.
        second.memory = second.memory.copy(devices = emptyMap())
        server.write(path, olderPayload)
        assertNull(second.sync())

        assertEquals(listOf("https://new.example/"), second.bookmarks.map { it.url })
        assertTrue(second.devices.isEmpty(), "rolled-back device file must remain rejected")
    }

    @Test
    fun v1SpaceAndV1DeviceRecordAreReadableByEngine() {
        val (v1Header, v1Key) = WebDavSyncFormat.newV1HeaderForTesting(PHRASE.encodeToByteArray(), crypto)
        val firstId = WebDavSyncFormat.newDeviceId(crypto)
        val v1Record = WebDavDeviceRecord(
            deviceId = firstId,
            name = "Old Phone",
            sequence = 1L,
            updatedAtMillis = now,
            tabs = listOf(LocalTransferTab("https://legacy.example/tab", "Legacy Tab")),
            bookmarks = mapOf(
                WebDavBookmarkEntry("https://legacy.example/", "Legacy", "Work", 10L).let { it.key to it },
            ),
        )
        server.collections += "${server.root}Vola/"
        server.collections += "${server.root}Vola/devices/"
        server.write("${server.root}Vola/vola.json", WebDavSyncFormat.encodeHeader(v1Header))
        server.write("${server.root}Vola/devices/$firstId.json", WebDavSyncFormat.sealRecord(v1Record, v1Header, v1Key, crypto))

        val second = Phone("New Phone")
        assertEquals(WebDavSyncFormat.VERSION_V1, second.account.header.version)
        assertNull(second.sync())

        assertEquals(listOf("https://legacy.example/"), second.bookmarks.map { it.url })
        assertEquals(listOf("Old Phone"), second.devices.map { it.name })
    }

    @Test
    fun startOverReplacesSpaceIdSaltAndVaultKey() {
        val first = Phone("A")
        assertNull(first.sync())
        val previousSpaceId = first.account.header.spaceId.copyOf()
        val previousSalt = first.account.header.salt.copyOf()
        val previousKey = first.account.key.copyOf()

        val restarted = connected(engine.startOver(first.account, "new distinct passphrase".encodeToByteArray()))

        assertEquals(WebDavSyncFormat.VERSION, restarted.header.version)
        assertFalse(previousSpaceId.contentEquals(restarted.header.spaceId))
        assertFalse(previousSalt.contentEquals(restarted.header.salt))
        assertFalse(previousKey.contentEquals(restarted.key))
    }

    @Test
    fun openOrCreateZeroesVaultKeyWhenCreateHeaderThrows() {
        val generatedKeys = ArrayList<ByteArray>()
        val spyCrypto = object : WebDavSyncCrypto {
            override fun randomBytes(size: Int) = crypto.randomBytes(size).also {
                if (size == WebDavSyncFormat.KEY_BYTES) generatedKeys += it
            }
            override fun hmacSha256(key: ByteArray, data: ByteArray) = crypto.hmacSha256(key, data)
            override fun aesGcmSeal(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, aad: ByteArray) =
                crypto.aesGcmSeal(key, nonce, plaintext, aad)
            override fun aesGcmOpen(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray, aad: ByteArray) =
                crypto.aesGcmOpen(key, nonce, ciphertext, aad)
            override fun argon2id(phrase: ByteArray, salt: ByteArray) = crypto.argon2id(phrase, salt)
            override fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray) =
                crypto.hkdfSha256(ikm, salt, info)
        }
        server.answer = { req ->
            if (req.method == "MKCOL") WebDavResponse(500) else null
        }

        val outcome = WebDavSyncEngine(server, spyCrypto)
            .connect(ADDRESS, LOGIN, PASSWORD, PHRASE.encodeToByteArray(), "g".repeat(22))

        assertEquals(WebDavConnectOutcome.Failed(RemoteSyncFailure.ServerError), outcome)
        assertTrue(generatedKeys.isNotEmpty())
        assertTrue(generatedKeys.all { key -> key.all { it == 0.toByte() } }, "vaultKey must be zeroed when createHeader throws")
    }

    private fun connected(outcome: WebDavConnectOutcome): WebDavAccount = assertIs<WebDavConnectOutcome.Connected>(outcome).account

    private companion object {
        const val ADDRESS = "https://cloud.example.com"
        const val LOGIN = "anna"
        const val PASSWORD = "app-password"
        const val PHRASE = "correct horse battery"
    }
}
