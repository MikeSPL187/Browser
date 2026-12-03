package dev.sk2andy.materialbrowser.data

import android.content.SharedPreferences
import dev.sk2andy.materialbrowser.browser.BrowserTab
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserSessionStoreLockTest {
    @Test
    fun `distinct store instances serialize concurrent mutations under STORE_LOCK`() {
        val preferences = ContentionCheckingPreferences()
        val firstStore = BrowserSessionStore(preferences)
        val secondStore = BrowserSessionStore(preferences)
        val executor = Executors.newFixedThreadPool(4)
        val startGate = CountDownLatch(1)
        val workers = 4
        val iterations = 40
        val errors = mutableListOf<Throwable>()

        try {
            val futures = (0 until workers).map { worker ->
                val store = if (worker % 2 == 0) firstStore else secondStore
                executor.submit {
                    startGate.await()
                    try {
                        repeat(iterations) { step ->
                            when (step % 5) {
                                0 -> store.saveMutedDomains(mapOf("default" to setOf("site-$worker-$step.example")))
                                1 -> store.saveHistory(
                                    listOf(
                                        HistoryEntry(
                                            url = "https://example.com/$worker/$step",
                                            title = "Item",
                                            lastVisitedAt = step.toLong(),
                                            profileId = "default",
                                        ),
                                    ),
                                )
                                2 -> store.saveHistorySessionActive(step % 2 == 0)
                                3 -> store.saveFavoriteLibraryCommitted(
                                    library = FavoriteLibrary(
                                        listOf(
                                            FavoriteEntry(
                                                url = "https://fav-$worker-$step.example/",
                                                title = "Fav",
                                                addedAt = step.toLong(),
                                            ),
                                        ),
                                    ),
                                    profileId = "default",
                                )
                                4 -> store.saveTabsAndSnoozedImmediately(
                                    tabs = listOf(BrowserTab(id = "tab-$worker", lastAccessedAt = step.toLong())),
                                    selectedTabId = "tab-$worker",
                                    snoozedTabs = emptyList(),
                                )
                            }
                        }
                    } catch (error: Throwable) {
                        synchronized(errors) { errors += error }
                    }
                }
            }
            startGate.countDown()
            futures.forEach { it.get(10, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }

        assertTrue("Unexpected concurrency errors: $errors", errors.isEmpty())
        assertEquals(0, preferences.overlappingCommits.get())
    }

    @Test
    fun `commitHistory with HistoryStorage does not hold STORE_LOCK or COMMIT_LOCK across write`() {
        val preferences = ContentionCheckingPreferences()
        val writeEntered = CountDownLatch(1)
        val allowWriteFinish = CountDownLatch(1)
        val storage = object : HistoryStorage {
            @Volatile
            var writtenText: String? = null
            override fun stamp(): String = "1"
            override fun read(preferences: SharedPreferences, legacyKey: String): String? = writtenText
            override fun write(text: String, clearing: Boolean): Boolean {
                writeEntered.countDown()
                allowWriteFinish.await(5, TimeUnit.SECONDS)
                writtenText = text
                return true
            }
        }
        val store = BrowserSessionStore(preferences = preferences, historyFile = storage)
        val writerExecutor = Executors.newSingleThreadExecutor()
        try {
            val writeFuture = writerExecutor.submit<Boolean> {
                store.commitHistory(
                    listOf(HistoryEntry("https://example.com/", "Example", 10L, "default")),
                )
            }
            assertTrue(writeEntered.await(5, TimeUnit.SECONDS))

            // While HistoryStorage.write is blocked, STORE_LOCK and COMMIT_LOCK remain free.
            store.saveMutedDomains(mapOf("default" to setOf("ads.example")))
            assertEquals(setOf("ads.example"), store.loadMutedDomains()["default"])

            allowWriteFinish.countDown()
            assertTrue(writeFuture.get(5, TimeUnit.SECONDS))
            assertTrue(storage.writtenText?.contains("https://example.com/") == true)
        } finally {
            allowWriteFinish.countDown()
            writerExecutor.shutdownNow()
        }
    }

    private class ContentionCheckingPreferences : SharedPreferences {
        private val values = mutableMapOf<String, Any?>()
        private val activeCommitters = AtomicInteger(0)
        val overlappingCommits = AtomicInteger(0)

        override fun getAll(): MutableMap<String, *> = HashMap(values)
        override fun getString(key: String, defValue: String?): String? = values[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?) = defValues
        override fun getInt(key: String, defValue: Int) = defValue
        override fun getLong(key: String, defValue: Long) = defValue
        override fun getFloat(key: String, defValue: Float) = defValue
        override fun getBoolean(key: String, defValue: Boolean) = values[key] as? Boolean ?: defValue
        override fun contains(key: String) = key in values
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
            override fun putStringSet(key: String, values: MutableSet<String>?) = this
            override fun putInt(key: String, value: Int) = this
            override fun putLong(key: String, value: Long) = this
            override fun putFloat(key: String, value: Float) = this
            override fun putBoolean(key: String, value: Boolean) = apply { changes[key] = value }
            override fun remove(key: String) = apply { changes[key] = null }
            override fun clear() = this
            override fun apply() {
                commit()
            }

            override fun commit(): Boolean {
                if (activeCommitters.incrementAndGet() > 1) {
                    overlappingCommits.incrementAndGet()
                }
                try {
                    changes.forEach { (key, value) ->
                        if (value == null) values.remove(key) else values[key] = value
                    }
                    return true
                } finally {
                    activeCommitters.decrementAndGet()
                }
            }
        }
    }
}
