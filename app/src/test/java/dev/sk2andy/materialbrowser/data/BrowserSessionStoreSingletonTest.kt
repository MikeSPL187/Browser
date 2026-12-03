package dev.sk2andy.materialbrowser.data

import android.content.SharedPreferences
import dev.sk2andy.materialbrowser.browser.BrowserProfile
import dev.sk2andy.materialbrowser.browser.BrowserTab
import dev.sk2andy.materialbrowser.browser.DEFAULT_BROWSER_PROFILE
import dev.sk2andy.materialbrowser.browser.DEFAULT_PROFILE_ID
import dev.sk2andy.materialbrowser.browser.TabStack
import dev.sk2andy.materialbrowser.browser.TabStackColor
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Delay
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserSessionStoreSingletonTest {
    @Test
    fun `debounced scheduleSessionPersist coalesces rapid writes into a single commit`() {
        val prefs = TrackingSharedPreferences()
        val dispatcher = ManualClockDispatcher()
        val store = BrowserSessionStore(
            preferences = prefs,
            ioDispatcher = dispatcher,
            debounceDelayMillis = 80L,
        )
        val tabs1 = listOf(BrowserTab(id = "t1", lastAccessedAt = 10L, url = "https://one.example/"))
        val tabs2 = listOf(
            BrowserTab(id = "t1", lastAccessedAt = 10L, url = "https://one.example/"),
            BrowserTab(id = "t2", lastAccessedAt = 20L, url = "https://two.example/"),
        )
        val tabs3 = listOf(
            BrowserTab(id = "t1", lastAccessedAt = 10L, url = "https://one.example/"),
            BrowserTab(id = "t2", lastAccessedAt = 20L, url = "https://two.example/"),
            BrowserTab(id = "t3", lastAccessedAt = 30L, url = "https://three.example/"),
        )
        val stacks3 = listOf(
            TabStack(
                id = "s1",
                profileId = DEFAULT_PROFILE_ID,
                name = "Research",
                color = TabStackColor.Grape,
                tabIds = listOf("t2", "t3"),
            ),
        )
        val profiles3 = listOf(
            DEFAULT_BROWSER_PROFILE,
            BrowserProfile(id = "work", emoji = "W", name = "Work"),
        )

        store.scheduleSessionPersist(tabs1, "t1", emptyList(), listOf(DEFAULT_BROWSER_PROFILE), DEFAULT_PROFILE_ID)
        dispatcher.runCurrent()
        dispatcher.advanceTimeBy(40L)
        assertEquals(0, prefs.commitCount.get())

        store.scheduleSessionPersist(tabs2, "t2", emptyList(), listOf(DEFAULT_BROWSER_PROFILE), DEFAULT_PROFILE_ID)
        dispatcher.runCurrent()
        dispatcher.advanceTimeBy(40L)
        assertEquals(0, prefs.commitCount.get())

        store.scheduleSessionPersist(tabs3, "t3", stacks3, profiles3, "work")
        dispatcher.runCurrent()
        dispatcher.advanceTimeBy(79L)
        assertEquals(0, prefs.commitCount.get())

        dispatcher.advanceTimeBy(1L)
        assertEquals(1, prefs.commitCount.get())

        // Advancing well past the debounce window must not produce any duplicate commit.
        dispatcher.advanceTimeBy(1_000L)
        assertEquals(1, prefs.commitCount.get())

        // Verify persisted values directly from raw preferences (fresh store with same prefs).
        val readerStore = BrowserSessionStore(preferences = prefs)
        val (persistedTabs, persistedSelection) = readerStore.loadTabs(nowMillis = 1L)
        assertEquals(listOf("t1", "t2", "t3"), persistedTabs.map(BrowserTab::id))
        assertEquals("t3", persistedSelection)
        assertEquals(listOf("s1"), readerStore.loadTabStacks(persistedTabs).map(TabStack::id))
        val (persistedProfiles, persistedActive) = readerStore.loadProfiles()
        assertEquals(listOf(DEFAULT_PROFILE_ID, "work"), persistedProfiles.map(BrowserProfile::id))
        assertEquals("work", persistedActive)
    }

    @Test
    fun `read after write returns staged snapshot during debounce window`() {
        val prefs = TrackingSharedPreferences()
        val ioExecutor = Executors.newSingleThreadExecutor { Thread(it, "test-store-io") }
        try {
            val store = BrowserSessionStore(
                preferences = prefs,
                ioDispatcher = ioExecutor.asCoroutineDispatcher(),
                debounceDelayMillis = 5_000L,
            )
            val tabs = listOf(
                BrowserTab(id = "staged-1", lastAccessedAt = 100L, url = "https://staged.example/1"),
                BrowserTab(id = "staged-2", lastAccessedAt = 200L, url = "https://staged.example/2"),
            )
            val stacks = listOf(
                TabStack(
                    id = "staged-stack",
                    profileId = DEFAULT_PROFILE_ID,
                    name = "Staged",
                    color = TabStackColor.Blueberry,
                    tabIds = listOf("staged-1", "staged-2"),
                ),
            )
            val profiles = listOf(
                DEFAULT_BROWSER_PROFILE,
                BrowserProfile(id = "personal", emoji = "P", name = "Personal"),
            )

            store.scheduleSessionPersist(
                tabs = tabs,
                selectedTabId = "staged-2",
                tabStacks = stacks,
                profiles = profiles,
                activeProfileId = "personal",
            )

            // Nothing committed to SharedPreferences yet.
            assertEquals(0, prefs.commitCount.get())

            val (loadedTabs, loadedSelected) = store.loadTabs(nowMillis = 1L)
            assertEquals(listOf("staged-1", "staged-2"), loadedTabs.map(BrowserTab::id))
            assertEquals("staged-2", loadedSelected)

            val loadedStacks = store.loadTabStacks(loadedTabs)
            assertEquals(listOf("staged-stack"), loadedStacks.map(TabStack::id))

            val storedProfiles = store.loadStoredProfiles()
            assertEquals(listOf(DEFAULT_PROFILE_ID, "personal"), storedProfiles.profiles.map(BrowserProfile::id))
            assertEquals("personal", storedProfiles.activeProfileId)

            assertTrue(store.flushSessionPersist())
            assertEquals(1, prefs.commitCount.get())
        } finally {
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun `direct immediate writes invalidate matching staged fields so flush never clobbers newer writes`() {
        val prefs = TrackingSharedPreferences()
        val ioExecutor = Executors.newSingleThreadExecutor { Thread(it, "test-store-io") }
        try {
            val store = BrowserSessionStore(
                preferences = prefs,
                ioDispatcher = ioExecutor.asCoroutineDispatcher(),
                debounceDelayMillis = 5_000L,
            )
            val staleTabs = listOf(BrowserTab(id = "stale", lastAccessedAt = 10L, url = "https://stale.example/"))
            val staleStacks = listOf(
                TabStack(
                    id = "stale-stack",
                    profileId = DEFAULT_PROFILE_ID,
                    name = "Stale",
                    color = TabStackColor.Cherry,
                    tabIds = listOf("stale"),
                ),
            )
            val staleProfiles = listOf(DEFAULT_BROWSER_PROFILE, BrowserProfile(id = "stale-p", emoji = "S", name = "Stale"))

            store.scheduleSessionPersist(staleTabs, "stale", staleStacks, staleProfiles, "stale-p")

            // Immediate tab write and profile write happen before the debounced snapshot flushes.
            val newerTabs = listOf(BrowserTab(id = "fresh", lastAccessedAt = 50L, url = "https://fresh.example/"))
            store.saveTabs(newerTabs, "fresh")
            val newerProfiles = listOf(DEFAULT_BROWSER_PROFILE, BrowserProfile(id = "fresh-p", emoji = "F", name = "Fresh"))
            store.saveProfiles(newerProfiles, "fresh-p")

            assertTrue(store.flushSessionPersist())

            val readerStore = BrowserSessionStore(preferences = prefs)
            val (persistedTabs, persistedSelected) = readerStore.loadTabs(nowMillis = 1L)
            assertEquals(listOf("fresh"), persistedTabs.map(BrowserTab::id))
            assertEquals("fresh", persistedSelected)

            val (persistedProfiles, persistedActive) = readerStore.loadProfiles()
            assertEquals(listOf(DEFAULT_PROFILE_ID, "fresh-p"), persistedProfiles.map(BrowserProfile::id))
            assertEquals("fresh-p", persistedActive)
        } finally {
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun `flushSessionPersist cancels pending debounce and commits immediately`() {
        val prefs = TrackingSharedPreferences()
        val ioExecutor = Executors.newSingleThreadExecutor { Thread(it, "test-store-io") }
        try {
            val store = BrowserSessionStore(
                preferences = prefs,
                ioDispatcher = ioExecutor.asCoroutineDispatcher(),
                debounceDelayMillis = 10_000L,
            )
            val tabs = listOf(BrowserTab(id = "flush-tab", lastAccessedAt = 42L, url = "https://flush.example/"))

            store.scheduleSessionPersist(
                tabs = tabs,
                selectedTabId = "flush-tab",
                tabStacks = emptyList(),
                profiles = listOf(DEFAULT_BROWSER_PROFILE),
                activeProfileId = DEFAULT_PROFILE_ID,
            )
            assertEquals(0, prefs.commitCount.get())

            val startedNanos = System.nanoTime()
            assertTrue(store.flushSessionPersist())
            val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos)

            assertTrue("flushSessionPersist should not wait for 10s debounce (took ${elapsedMillis}ms)", elapsedMillis < 2_000L)
            assertEquals(1, prefs.commitCount.get())
            val readerStore = BrowserSessionStore(preferences = prefs)
            assertEquals(listOf("flush-tab"), readerStore.loadTabs(nowMillis = 1L).first.map(BrowserTab::id))
        } finally {
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun `saveProfiles caches unreadable entries without re-decoding KEY_PROFILES redundantly`() {
        val prefs = TrackingSharedPreferences()
        val initialRaw = """[{"id":"$DEFAULT_PROFILE_ID","emoji":"C","name":"Default"},{"broken":true}]"""
        prefs.edit().putString(BrowserSessionStore.KEY_PROFILES, initialRaw).commit()
        prefs.resetReadCounts()

        val ioExecutor = Executors.newSingleThreadExecutor { Thread(it, "test-store-io") }
        try {
            val store = BrowserSessionStore(
                preferences = prefs,
                ioDispatcher = ioExecutor.asCoroutineDispatcher(),
                debounceDelayMillis = 0L,
            )
            val loaded = store.loadStoredProfiles()
            assertTrue(loaded.hasUnreadableEntries)
            assertEquals(1, prefs.readCount(BrowserSessionStore.KEY_PROFILES))

            // Repeated saveProfiles calls must reuse cachedUnreadableProfileEntries and not re-read KEY_PROFILES.
            repeat(5) { idx ->
                store.saveProfiles(
                    listOf(
                        DEFAULT_BROWSER_PROFILE,
                        BrowserProfile(id = "p-$idx", emoji = "W", name = "Work $idx"),
                    ),
                    activeProfileId = "p-$idx",
                )
            }
            assertEquals(1, prefs.readCount(BrowserSessionStore.KEY_PROFILES))

            // Subsequent scheduleSessionPersist + flush must also avoid re-reading KEY_PROFILES.
            store.scheduleSessionPersist(
                tabs = listOf(BrowserTab(id = "t", lastAccessedAt = 1L)),
                selectedTabId = "t",
                tabStacks = emptyList(),
                profiles = listOf(DEFAULT_BROWSER_PROFILE, BrowserProfile(id = "p-final", emoji = "F", name = "Final")),
                activeProfileId = "p-final",
            )
            assertTrue(store.flushSessionPersist())
            assertEquals(1, prefs.readCount(BrowserSessionStore.KEY_PROFILES))

            // Verify the unreadable entry was preserved across all saves.
            val freshReader = BrowserSessionStore(preferences = prefs)
            val reread = freshReader.loadStoredProfiles()
            assertTrue(reread.hasUnreadableEntries)
            assertEquals(listOf(DEFAULT_PROFILE_ID, "p-final"), reread.profiles.map(BrowserProfile::id))
            assertEquals("p-final", reread.activeProfileId)

            // External SharedPreferences write invalidates cache so new unreadable entry is picked up.
            val externalRaw = """[{"id":"$DEFAULT_PROFILE_ID","emoji":"C","name":"Default"}]"""
            prefs.edit().putString(BrowserSessionStore.KEY_PROFILES, externalRaw).commit()
            assertFalse(store.loadStoredProfiles().hasUnreadableEntries)
            // Reads: (1) initial store.loadStoredProfiles, (2) freshReader.loadStoredProfiles, (3) post-invalidation reload.
            assertEquals(3, prefs.readCount(BrowserSessionStore.KEY_PROFILES))
        } finally {
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun `concurrent scheduleSessionPersist load and flush never overlap commits or fail`() {
        val prefs = TrackingSharedPreferences()
        val ioExecutor = Executors.newSingleThreadExecutor { Thread(it, "test-store-io") }
        val workers = Executors.newFixedThreadPool(4)
        val startGate = CountDownLatch(1)
        val errors = CopyOnWriteArrayList<Throwable>()

        try {
            val store = BrowserSessionStore(
                preferences = prefs,
                ioDispatcher = ioExecutor.asCoroutineDispatcher(),
                debounceDelayMillis = 15L,
            )
            val futures = (0 until 4).map { worker ->
                workers.submit {
                    startGate.await()
                    try {
                        repeat(30) { step ->
                            val tab = BrowserTab(
                                id = "tab-$worker-$step",
                                lastAccessedAt = step.toLong() + 1L,
                                url = "https://example.com/$worker/$step",
                            )
                            store.scheduleSessionPersist(
                                tabs = listOf(tab),
                                selectedTabId = tab.id,
                                tabStacks = emptyList(),
                                profiles = listOf(DEFAULT_BROWSER_PROFILE),
                                activeProfileId = DEFAULT_PROFILE_ID,
                            )
                            val (loadedTabs, _) = store.loadTabs(nowMillis = 1L)
                            assertNotNull(loadedTabs)
                            if (step % 7 == 0) {
                                assertTrue(store.flushSessionPersist())
                            }
                        }
                    } catch (error: Throwable) {
                        errors += error
                    }
                }
            }
            startGate.countDown()
            futures.forEach { it.get(15, TimeUnit.SECONDS) }
            assertTrue(store.flushSessionPersist())
        } finally {
            workers.shutdownNow()
            ioExecutor.shutdownNow()
        }

        assertTrue("Unexpected concurrency errors: $errors", errors.isEmpty())
        assertEquals(0, prefs.overlappingCommits.get())
    }

    @OptIn(InternalCoroutinesApi::class)
    private class ManualClockDispatcher : CoroutineDispatcher(), Delay {
        private data class DelayedContinuation(
            val dueMillis: Long,
            val sequence: Long,
            val continuation: CancellableContinuation<Unit>,
        )

        private val lock = Any()
        private val dispatched = ArrayDeque<Runnable>()
        private val delayed = mutableListOf<DelayedContinuation>()
        private var currentTimeMillis = 0L
        private var nextSequence = 0L

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            synchronized(lock) { dispatched.addLast(block) }
        }

        override fun scheduleResumeAfterDelay(
            timeMillis: Long,
            continuation: CancellableContinuation<Unit>,
        ) {
            val entry = synchronized(lock) {
                DelayedContinuation(
                    dueMillis = currentTimeMillis + timeMillis.coerceAtLeast(0L),
                    sequence = nextSequence++,
                    continuation = continuation,
                ).also { delayed += it }
            }
            continuation.invokeOnCancellation {
                synchronized(lock) { delayed.remove(entry) }
            }
        }

        fun runCurrent() {
            while (true) {
                val task = synchronized(lock) { dispatched.removeFirstOrNull() } ?: break
                task.run()
            }
        }

        fun advanceTimeBy(deltaMillis: Long) {
            require(deltaMillis >= 0L)
            runCurrent()
            val targetTime = synchronized(lock) { currentTimeMillis + deltaMillis }
            while (true) {
                val next = synchronized(lock) {
                    val ready = delayed
                        .filter { it.dueMillis <= targetTime }
                        .minWithOrNull(compareBy<DelayedContinuation> { it.dueMillis }.thenBy { it.sequence })
                    if (ready != null) {
                        delayed.remove(ready)
                        currentTimeMillis = ready.dueMillis
                    } else {
                        currentTimeMillis = targetTime
                    }
                    ready
                } ?: break
                if (next.continuation.isActive) {
                    next.continuation.resume(Unit)
                }
                runCurrent()
            }
        }
    }

    private class TrackingSharedPreferences : SharedPreferences {
        private val lock = Any()
        private val values = mutableMapOf<String, Any?>()
        private val listeners = mutableSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()
        private val readCounts = mutableMapOf<String, AtomicInteger>()
        private val activeCommitters = AtomicInteger(0)
        private val commitSignal = Object()
        private val notifyingDepth = ThreadLocal.withInitial { 0 }
        val overlappingCommits = AtomicInteger(0)
        val commitCount = AtomicInteger(0)

        fun resetReadCounts() {
            synchronized(lock) { readCounts.clear() }
        }

        fun readCount(key: String): Int = synchronized(lock) {
            readCounts[key]?.get() ?: 0
        }

        fun awaitCommits(expectedCount: Int, timeoutMillis: Long): Boolean {
            val deadline = System.currentTimeMillis() + timeoutMillis
            synchronized(commitSignal) {
                while (commitCount.get() < expectedCount) {
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining <= 0L) return false
                    commitSignal.wait(remaining)
                }
                return true
            }
        }

        override fun getAll(): MutableMap<String, *> = synchronized(lock) { HashMap(values) }

        override fun getString(key: String, defValue: String?): String? = synchronized(lock) {
            if (notifyingDepth.get() == 0) {
                readCounts.getOrPut(key) { AtomicInteger(0) }.incrementAndGet()
            }
            values[key] as? String ?: defValue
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
        ) {
            synchronized(lock) { listeners += listener }
        }

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener,
        ) {
            synchronized(lock) { listeners -= listener }
        }

        private inner class Editor : SharedPreferences.Editor {
            private val changes = mutableMapOf<String, Any?>()
            private var clearAll = false

            override fun putString(key: String, value: String?) = apply { changes[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = apply { changes[key] = values }
            override fun putInt(key: String, value: Int) = apply { changes[key] = value }
            override fun putLong(key: String, value: Long) = apply { changes[key] = value }
            override fun putFloat(key: String, value: Float) = apply { changes[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { changes[key] = value }
            override fun remove(key: String) = apply { changes[key] = null }
            override fun clear() = apply { clearAll = true }

            override fun apply() {
                commit()
            }

            override fun commit(): Boolean {
                if (activeCommitters.incrementAndGet() > 1) {
                    overlappingCommits.incrementAndGet()
                }
                val changedKeys = mutableListOf<String?>()
                val snapshotListeners: List<SharedPreferences.OnSharedPreferenceChangeListener>
                try {
                    synchronized(lock) {
                        if (clearAll) {
                            values.clear()
                            changedKeys += null
                        }
                        changes.forEach { (key, value) ->
                            if (value == null) values.remove(key) else values[key] = value
                            changedKeys += key
                        }
                        snapshotListeners = listeners.toList()
                    }
                    notifyingDepth.set(notifyingDepth.get() + 1)
                    try {
                        changedKeys.forEach { key ->
                            snapshotListeners.forEach { listener ->
                                listener.onSharedPreferenceChanged(this@TrackingSharedPreferences, key)
                            }
                        }
                    } finally {
                        notifyingDepth.set(notifyingDepth.get() - 1)
                    }
                    commitCount.incrementAndGet()
                    synchronized(commitSignal) { commitSignal.notifyAll() }
                    return true
                } finally {
                    activeCommitters.decrementAndGet()
                }
            }
        }
    }
}
