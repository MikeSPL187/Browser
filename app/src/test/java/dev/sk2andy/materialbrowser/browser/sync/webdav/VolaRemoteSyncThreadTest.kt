package dev.sk2andy.materialbrowser.browser.sync.webdav

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import dev.sk2andy.materialbrowser.browser.BrowserProfile
import dev.sk2andy.materialbrowser.browser.BrowserTab
import dev.sk2andy.materialbrowser.browser.WorkspaceAccent
import dev.sk2andy.materialbrowser.browser.transfer.LocalTransferLibraryRules
import dev.sk2andy.materialbrowser.data.BrowserSessionStore
import dev.sk2andy.materialbrowser.data.FavoriteEntry
import dev.sk2andy.materialbrowser.data.FavoriteLibrary
import dev.sk2andy.materialbrowser.data.FavoriteProfileKeys
import dev.sk2andy.materialbrowser.shared.sync.webdav.RemoteSyncConnectResult
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavBookmarkChanges
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavConnectOutcome
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavLocalState
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavPullOutcome
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavRemoteSync
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavRequest
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavResponse
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavStoredAccount
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavSyncCrypto
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavSyncEngine
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavSyncFormat
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavSyncLibrary
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavSyncMemory
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavSyncRunner
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavSyncStore
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavTransport
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferBookmark
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VolaRemoteSyncThreadTest {
    @Test
    fun `ControllerLibrary apply executes commit off main thread and posts reloadFavorites to main`() {
        val prefs = ThreadRecordingPreferences()
        val store = BrowserSessionStore(prefs)
        val scope = "default"
        store.saveFavoriteLibraryCommitted(
            library = FavoriteLibrary(
                listOf(FavoriteEntry(url = "https://initial.example/", title = "Initial", addedAt = 1L)),
            ),
            profileId = scope,
        )
        prefs.clearRecordedThreads()

        val workerExecutor = Executors.newSingleThreadExecutor { task -> Thread(task, WORKER_THREAD_NAME) }
        val mainExecutor = Executors.newSingleThreadExecutor { task -> Thread(task, MAIN_THREAD_NAME) }
        try {
            val reloadThreads = CopyOnWriteArrayList<String>()
            val reloadLatch = CountDownLatch(1)
            val host = object : VolaRemoteSync.LibraryHost {
                override val store: BrowserSessionStore = store
                override val activeProfileId: String = scope
                override val activeTabs: List<BrowserTab> = emptyList()
                override fun reloadFavorites() {
                    reloadThreads += Thread.currentThread().name
                    reloadLatch.countDown()
                }
            }
            val controllerLibrary = VolaRemoteSync.ControllerLibrary(
                host = host,
                context = uninitializedContext(),
                postMain = { block -> mainExecutor.execute(block) },
            )
            val runner = object : WebDavSyncRunner {
                override fun background(block: () -> Unit) = workerExecutor.execute(block)
                override fun main(block: () -> Unit) = mainExecutor.execute(block)
            }
            val server = InMemoryWebDavServer()
            val crypto = TestSyncCrypto()
            val syncStore = InMemoryWebDavSyncStore()
            val remoteSync = WebDavRemoteSync(
                engine = WebDavSyncEngine(server, crypto),
                store = syncStore,
                runner = runner,
                newDeviceId = { WebDavSyncFormat.newDeviceId(crypto) },
                nowMillis = { 1_800_000_000_000L },
            )
            // Wrap ControllerLibrary only for local() so localTransferDeviceName(Context) doesn't hit Android stubs.
            val libraryProxy = object : WebDavSyncLibrary {
                override fun currentScope(): String = controllerLibrary.currentScope()
                override fun local(scope: String): WebDavLocalState = WebDavLocalState(
                    deviceName = "Test Device",
                    tabs = emptyList(),
                    bookmarks = LocalTransferLibraryRules.bookmarks(store.loadFavoriteLibrary(scope)),
                )
                override fun apply(scope: String, changes: WebDavBookmarkChanges): List<LocalTransferBookmark> =
                    controllerLibrary.apply(scope, changes)
            }
            remoteSync.attach(libraryProxy)

            // Ensure WebDavRemoteSync init() finishes on worker + main before connect().
            workerExecutor.submit {}.get(5, TimeUnit.SECONDS)
            mainExecutor.submit { remoteSync.onAppOpened() }.get(5, TimeUnit.SECONDS)

            // Seed a second device on the server so pull produces a non-empty change set.
            val peerEngine = WebDavSyncEngine(server, crypto)
            val peerConnect = peerEngine.connect(
                address = ADDRESS,
                login = LOGIN,
                appPassword = PASSWORD,
                phrase = PHRASE.encodeToByteArray(),
                deviceId = WebDavSyncFormat.newDeviceId(crypto),
            ) as WebDavConnectOutcome.Connected
            val peerPulled = peerEngine.pull(
                account = peerConnect.account,
                local = WebDavLocalState(
                    deviceName = "Peer",
                    tabs = emptyList(),
                    bookmarks = listOf(LocalTransferBookmark("https://remote.example/", "Remote")),
                ),
                memory = WebDavSyncMemory(),
                nowMillis = 1_800_000_000_000L,
            ) as WebDavPullOutcome.Pulled
            peerEngine.push(
                account = peerConnect.account,
                plan = peerPulled.plan,
                applied = listOf(LocalTransferBookmark("https://remote.example/", "Remote")),
                nowMillis = 1_800_000_000_000L,
            )

            val connectedLatch = CountDownLatch(1)
            val connectOutcome = AtomicReference<RemoteSyncConnectResult?>()
            mainExecutor.execute {
                remoteSync.connect(
                    address = ADDRESS,
                    login = LOGIN,
                    appPassword = PASSWORD,
                    phrase = PHRASE,
                ) { result ->
                    connectOutcome.set(result)
                    connectedLatch.countDown()
                }
            }

            assertTrue(connectedLatch.await(5, TimeUnit.SECONDS))
            assertEquals(RemoteSyncConnectResult.Connected, connectOutcome.get())
            assertTrue("Expected reloadFavorites() to be posted to main thread", reloadLatch.await(5, TimeUnit.SECONDS))

            assertTrue(
                "Favorite commit must run on background worker thread, got ${prefs.commitThreads}",
                prefs.commitThreads.isNotEmpty() && prefs.commitThreads.all { it == WORKER_THREAD_NAME },
            )
            assertEquals(listOf(MAIN_THREAD_NAME), reloadThreads.toList())
            assertEquals(
                setOf("https://initial.example/", "https://remote.example/"),
                store.loadFavoriteLibrary(scope).favorites.map { it.url }.toSet(),
            )
        } finally {
            workerExecutor.shutdownNow()
            mainExecutor.shutdownNow()
        }
    }

    @Test
    fun `ControllerLibrary apply preserves expectedCurrent CAS conflict guard against concurrent UI edits`() {
        val prefs = ThreadRecordingPreferences()
        val store = BrowserSessionStore(prefs)
        val scope = "default"
        val initial = FavoriteLibrary(
            listOf(FavoriteEntry(url = "https://a.example/", title = "A", addedAt = 1L)),
        )
        store.saveFavoriteLibraryCommitted(initial, profileId = scope)

        val reloadCount = AtomicInteger(0)
        val controllerLibrary = VolaRemoteSync.ControllerLibrary(
            host = object : VolaRemoteSync.LibraryHost {
                override val store: BrowserSessionStore = store
                override val activeProfileId: String = scope
                override val activeTabs: List<BrowserTab> = emptyList()
                override fun reloadFavorites() {
                    reloadCount.incrementAndGet()
                }
            },
            context = uninitializedContext(),
            postMain = { it() },
        )

        // Simulate a concurrent UI edit mutating preferences between loadFavoriteLibrary and the
        // expectedCurrent CAS check inside saveFavoriteLibraryCommitted.
        val concurrentEdit = FavoriteLibrary(
            listOf(FavoriteEntry(url = "https://ui-edited.example/", title = "UI", addedAt = 2L)),
        )
        prefs.onSecondFavoriteRead = { key ->
            val helperPrefs = ThreadRecordingPreferences()
            BrowserSessionStore(helperPrefs).saveFavoriteLibraryCommitted(concurrentEdit, profileId = scope)
            prefs.putRawString(key, helperPrefs.getString(key, null))
        }

        val result = controllerLibrary.apply(
            scope = scope,
            changes = WebDavBookmarkChanges(
                add = listOf(LocalTransferBookmark("https://sync-added.example/", "Sync")),
                remove = emptyList(),
                update = emptyList(),
            ),
        )

        // CAS rejected the stale write, so the UI edit survived and reloadFavorites was not triggered.
        assertEquals(listOf("https://a.example/"), result.map { it.url })
        assertEquals(0, reloadCount.get())
        assertEquals(
            listOf("https://ui-edited.example/"),
            store.loadFavoriteLibrary(scope).favorites.map { it.url },
        )
    }

    @Test
    fun `ControllerLibrary apply guards reloadFavorites when active profile changes or controller detaches`() {
        val prefs = ThreadRecordingPreferences()
        val store = BrowserSessionStore(prefs)
        val scope = "default"
        store.saveFavoriteLibraryCommitted(
            library = FavoriteLibrary(listOf(FavoriteEntry(url = "https://a.example/", title = "A", addedAt = 1L))),
            profileId = scope,
        )

        val posted = ArrayDeque<() -> Unit>()
        var currentStore: BrowserSessionStore? = store
        var currentProfile = scope
        val reloadCount = AtomicInteger(0)
        val controllerLibrary = VolaRemoteSync.ControllerLibrary(
            host = object : VolaRemoteSync.LibraryHost {
                override val store: BrowserSessionStore? get() = currentStore
                override val activeProfileId: String get() = currentProfile
                override val activeTabs: List<BrowserTab> = emptyList()
                override fun reloadFavorites() {
                    reloadCount.incrementAndGet()
                }
            },
            context = uninitializedContext(),
            postMain = { posted += it },
        )

        controllerLibrary.apply(
            scope = scope,
            changes = WebDavBookmarkChanges(
                add = listOf(LocalTransferBookmark("https://b.example/", "B")),
                remove = emptyList(),
                update = emptyList(),
            ),
        )
        assertEquals(1, posted.size)

        // Profile switched before main-thread callback ran -> reloadFavorites must not fire.
        currentProfile = "work"
        posted.removeFirst().invoke()
        assertEquals(0, reloadCount.get())

        // Controller destroyed (store == null) before main-thread callback ran -> reloadFavorites must not fire.
        currentProfile = scope
        controllerLibrary.apply(
            scope = scope,
            changes = WebDavBookmarkChanges(
                add = listOf(LocalTransferBookmark("https://c.example/", "C")),
                remove = emptyList(),
                update = emptyList(),
            ),
        )
        currentStore = null
        posted.removeFirst().invoke()
        assertEquals(0, reloadCount.get())
    }

    @Test
    fun `ControllerLibrary delegates non-active profile sync via store without cross-profile leakage`() {
        val prefs = ThreadRecordingPreferences()
        val store = BrowserSessionStore(prefs)
        val personal = BrowserProfile(id = "default", emoji = "P", name = "Personal", accent = WorkspaceAccent.Blue)
        val work = BrowserProfile(id = "work", emoji = "W", name = "Work", accent = WorkspaceAccent.Green)
        store.saveProfiles(listOf(personal, work), activeProfileId = "work")
        store.saveTabsImmediately(
            tabs = listOf(
                BrowserTab(
                    id = "t-default",
                    lastAccessedAt = 1L,
                    url = "https://personal.example/",
                    title = "Personal Tab",
                    profileId = "default",
                ),
                BrowserTab(
                    id = "t-work",
                    lastAccessedAt = 2L,
                    url = "https://work.example/",
                    title = "Work Tab",
                    profileId = "work",
                ),
            ),
            selectedTabId = "t-work",
        )
        store.saveFavoriteLibraryCommitted(
            library = FavoriteLibrary(
                listOf(FavoriteEntry(url = "https://personal-fav.example/", title = "Personal Fav", addedAt = 1L)),
            ),
            profileId = "default",
        )
        store.saveFavoriteLibraryCommitted(
            library = FavoriteLibrary(
                listOf(FavoriteEntry(url = "https://work-fav.example/", title = "Work Fav", addedAt = 2L)),
            ),
            profileId = "work",
        )

        val reloadCount = AtomicInteger(0)
        val controllerLibrary = VolaRemoteSync.ControllerLibrary(
            host = object : VolaRemoteSync.LibraryHost {
                override val store: BrowserSessionStore = store
                override val activeProfileId: String = "work"
                override val activeTabs: List<BrowserTab> = listOf(
                    BrowserTab(
                        id = "t-work-live",
                        lastAccessedAt = 3L,
                        url = "https://work-live.example/",
                        title = "Live",
                        profileId = "work",
                    ),
                )
                override fun reloadFavorites() {
                    reloadCount.incrementAndGet()
                }
            },
            context = uninitializedContext(),
            postMain = { it() },
            deviceName = { "Pixel 8" },
        )

        val nonActiveState = controllerLibrary.local("default")
        requireNotNull(nonActiveState)
        assertEquals("Pixel 8", nonActiveState.deviceName)
        assertEquals(listOf("https://personal.example/"), nonActiveState.tabs.map { it.url })
        assertEquals(listOf("https://personal-fav.example/"), nonActiveState.bookmarks.map { it.url })
        assertEquals(null, controllerLibrary.local("deleted-profile"))

        val applied = controllerLibrary.apply(
            scope = "default",
            changes = WebDavBookmarkChanges(
                add = listOf(LocalTransferBookmark("https://remote-personal.example/", "Remote")),
                remove = emptyList(),
                update = emptyList(),
            ),
        )

        assertEquals(
            setOf("https://personal-fav.example/", "https://remote-personal.example/"),
            applied.map { it.url }.toSet(),
        )
        assertEquals(
            setOf("https://personal-fav.example/", "https://remote-personal.example/"),
            store.loadFavoriteLibrary("default").favorites.map { it.url }.toSet(),
        )
        assertEquals(
            listOf("https://work-fav.example/"),
            store.loadFavoriteLibrary("work").favorites.map { it.url },
        )
        assertEquals(0, reloadCount.get())
    }

    private fun uninitializedContext(): Context {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val theUnsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocateInstance.invoke(theUnsafe, ContextWrapper::class.java) as Context
    }

    private class ThreadRecordingPreferences : SharedPreferences {
        private val lock = Any()
        private val values = mutableMapOf<String, Any?>()
        private var favoriteReads = 0
        val commitThreads = CopyOnWriteArrayList<String>()
        @Volatile
        var onSecondFavoriteRead: ((String) -> Unit)? = null

        fun clearRecordedThreads() {
            commitThreads.clear()
        }

        fun putRawString(key: String, value: String?) {
            synchronized(lock) {
                if (value == null) values.remove(key) else values[key] = value
            }
        }

        override fun getAll(): MutableMap<String, *> = synchronized(lock) { HashMap(values) }

        override fun getString(key: String, defValue: String?): String? {
            if (FavoriteProfileKeys.isFavoritesKey(key) && onSecondFavoriteRead != null) {
                val trigger = synchronized(lock) {
                    favoriteReads++
                    if (favoriteReads == 2) onSecondFavoriteRead.also { onSecondFavoriteRead = null } else null
                }
                trigger?.invoke(key)
            }
            return synchronized(lock) { values[key] as? String ?: defValue }
        }

        override fun getStringSet(key: String, defValues: MutableSet<String>?) = defValues
        override fun getInt(key: String, defValue: Int) = synchronized(lock) { values[key] as? Int ?: defValue }
        override fun getLong(key: String, defValue: Long) = synchronized(lock) { values[key] as? Long ?: defValue }
        override fun getFloat(key: String, defValue: Float) = synchronized(lock) { values[key] as? Float ?: defValue }
        override fun getBoolean(key: String, defValue: Boolean) = synchronized(lock) { values[key] as? Boolean ?: defValue }
        override fun contains(key: String) = synchronized(lock) { key in values }
        override fun edit(): SharedPreferences.Editor = Editor()
        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener,
        ) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener,
        ) = Unit

        private inner class Editor : SharedPreferences.Editor {
            private val changes = mutableMapOf<String, Any?>()

            override fun putString(key: String, value: String?) = apply { changes[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = apply { changes[key] = values }
            override fun putInt(key: String, value: Int) = apply { changes[key] = value }
            override fun putLong(key: String, value: Long) = apply { changes[key] = value }
            override fun putFloat(key: String, value: Float) = apply { changes[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { changes[key] = value }
            override fun remove(key: String) = apply { changes[key] = null }
            override fun clear() = this
            override fun apply() {
                commit()
            }

            override fun commit(): Boolean {
                commitThreads += Thread.currentThread().name
                synchronized(lock) {
                    changes.forEach { (key, value) ->
                        if (value == null) values.remove(key) else values[key] = value
                    }
                }
                return true
            }
        }
    }

    private class InMemoryWebDavSyncStore : WebDavSyncStore {
        @Volatile
        private var account: WebDavStoredAccount? = null
        @Volatile
        private var memory: WebDavSyncMemory? = null

        override fun loadAccount(): WebDavStoredAccount? = account
        override fun saveAccount(stored: WebDavStoredAccount): Boolean {
            account = stored
            return true
        }
        override fun loadMemory(): WebDavSyncMemory? = memory
        override fun saveMemory(memory: WebDavSyncMemory): Boolean {
            this.memory = memory
            return true
        }
        override fun clear() {
            account = null
            memory = null
        }
    }

    private class InMemoryWebDavServer : WebDavTransport {
        private val lock = Any()
        private val origin = ADDRESS
        private val root = "$origin/"
        private val files = LinkedHashMap<String, Pair<ByteArray, String>>()
        private val collections = LinkedHashSet<String>().apply { add(root) }
        private var version = 0

        override fun send(request: WebDavRequest): WebDavResponse = synchronized(lock) {
            if (request.headers["Authorization"] != WebDavSyncEngine.authorization(LOGIN, PASSWORD)) {
                return@synchronized WebDavResponse(401)
            }
            val url = request.url
            if (!url.startsWith(root)) return@synchronized WebDavResponse(404)
            when (request.method) {
                "PROPFIND" -> propfind(url, request.headers["Depth"])
                "GET" -> files[url]?.let { WebDavResponse(200, it.second, it.first) } ?: WebDavResponse(404)
                "PUT" -> put(url, request)
                "MKCOL" -> when {
                    url in collections || url in files -> WebDavResponse(405)
                    parent(url) !in collections -> WebDavResponse(409)
                    else -> WebDavResponse(201).also { collections += url }
                }
                "DELETE" -> delete(url)
                else -> WebDavResponse(405)
            }
        }

        private fun put(url: String, request: WebDavRequest): WebDavResponse {
            if (parent(url) !in collections) return WebDavResponse(409)
            val existing = files[url]
            if (request.headers["If-None-Match"] == "*" && existing != null) return WebDavResponse(412)
            request.headers["If-Match"]?.let { expected -> if (existing?.second != expected) return WebDavResponse(412) }
            val etag = newEtag()
            files[url] = (request.body ?: ByteArray(0)) to etag
            return WebDavResponse(if (existing == null) 201 else 204, etag)
        }

        private fun delete(url: String): WebDavResponse {
            if (files.remove(url) != null) return WebDavResponse(204)
            if (url !in collections || url == root) return WebDavResponse(404)
            collections.removeAll { it.startsWith(url) }
            files.keys.removeAll { it.startsWith(url) }
            return WebDavResponse(204)
        }

        private fun propfind(url: String, depth: String?): WebDavResponse {
            val self = when {
                url in collections -> entry(url, collection = true, etag = null)
                url in files -> entry(url, collection = false, etag = files.getValue(url).second)
                else -> return WebDavResponse(404)
            }
            val children = if (depth == "1" && url in collections) {
                collections.filter { it != url && parent(it) == url }.map { entry(it, collection = true, etag = null) } +
                    files.filterKeys { parent(it) == url }.map { (path, file) -> entry(path, collection = false, etag = file.second) }
            } else {
                emptyList()
            }
            val xml = "<?xml version=\"1.0\"?><d:multistatus xmlns:d=\"DAV:\">${(listOf(self) + children).joinToString("")}</d:multistatus>"
            return WebDavResponse(207, body = xml.encodeToByteArray())
        }

        private fun entry(url: String, collection: Boolean, etag: String?): String {
            val type = if (collection) "<d:resourcetype><d:collection/></d:resourcetype>" else "<d:resourcetype/>"
            val tag = etag?.let { "<d:getetag>${it.replace("\"", "&quot;")}</d:getetag>" } ?: ""
            return "<d:response><d:href>${url.removePrefix(origin)}</d:href><d:propstat><d:prop>$type$tag</d:prop>" +
                "<d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"
        }

        private fun parent(url: String): String = url.trimEnd('/').substringBeforeLast('/') + "/"
        private fun newEtag(): String = "\"e${++version}\""
    }

    private class TestSyncCrypto : WebDavSyncCrypto {
        private var counter = 0

        override fun randomBytes(size: Int): ByteArray = ByteArray(size) { (it * 31 + ++counter).toByte() }

        override fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
            var state = 0x811C9DC5.toInt()
            for (byte in key + byteArrayOf(0x5C) + data) state = (state xor byte.toInt()) * 0x01000193
            return ByteArray(32) { index ->
                state = (state xor index) * 0x01000193
                (state ushr 8).toByte()
            }
        }

        override fun aesGcmSeal(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray {
            val stream = hmacSha256(key, nonce)
            val body = ByteArray(plaintext.size) { (plaintext[it].toInt() xor stream[it % stream.size].toInt()).toByte() }
            val tag = hmacSha256(key, "tag".encodeToByteArray() + nonce + aad + body).copyOf(16)
            return body + tag
        }

        override fun aesGcmOpen(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray, aad: ByteArray): ByteArray? {
            if (ciphertext.size < 16) return null
            val body = ciphertext.copyOf(ciphertext.size - 16)
            val expected = hmacSha256(key, "tag".encodeToByteArray() + nonce + aad + body).copyOf(16)
            if (!ciphertext.copyOfRange(ciphertext.size - 16, ciphertext.size).contentEquals(expected)) return null
            val stream = hmacSha256(key, nonce)
            return ByteArray(body.size) { (body[it].toInt() xor stream[it % stream.size].toInt()).toByte() }
        }

        override fun argon2id(phrase: ByteArray, salt: ByteArray): ByteArray =
            hmacSha256(salt, "argon2id".encodeToByteArray() + phrase)

        override fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray): ByteArray {
            val prk = hmacSha256(if (salt.isEmpty()) ByteArray(32) else salt, ikm)
            return hmacSha256(prk, info + byteArrayOf(0x01))
        }
    }

    private companion object {
        const val ADDRESS = "https://cloud.example.com"
        const val LOGIN = "anna"
        const val PASSWORD = "app-password"
        const val PHRASE = "correct horse battery"
        const val WORKER_THREAD_NAME = "vola-webdav-sync"
        const val MAIN_THREAD_NAME = "vola-main-thread"
    }
}
