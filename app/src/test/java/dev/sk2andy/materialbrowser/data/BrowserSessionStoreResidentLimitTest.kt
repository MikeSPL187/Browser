package dev.sk2andy.materialbrowser.data

import android.content.SharedPreferences
import dev.sk2andy.materialbrowser.browser.BrowserSessionResidencyRules
import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserSessionStoreResidentLimitTest {
    @Test
    fun `unset preference resolves to adaptive default limit`() {
        val prefs = InMemorySharedPreferences()

        val lowRamStore = BrowserSessionStore(
            preferences = prefs,
            defaultResidentTabLimit = BrowserSessionResidencyRules.adaptiveLimit(
                memoryClassMb = 512,
                isLowRamDevice = true,
            ),
        )
        val standardRamStore = BrowserSessionStore(
            preferences = prefs,
            defaultResidentTabLimit = BrowserSessionResidencyRules.adaptiveLimit(
                memoryClassMb = 192,
                isLowRamDevice = false,
            ),
        )
        val highRamStore = BrowserSessionStore(
            preferences = prefs,
            defaultResidentTabLimit = BrowserSessionResidencyRules.adaptiveLimit(
                memoryClassMb = 256,
                isLowRamDevice = false,
            ),
        )

        assertEquals(2, lowRamStore.loadResidentTabLimit())
        assertEquals(4, standardRamStore.loadResidentTabLimit())
        assertEquals(5, highRamStore.loadResidentTabLimit())
    }

    @Test
    fun `explicit user preference overrides adaptive default even when equal to static default`() {
        val prefs = InMemorySharedPreferences()
        val store = BrowserSessionStore(
            preferences = prefs,
            defaultResidentTabLimit = BrowserSessionResidencyRules.adaptiveLimit(
                memoryClassMb = 512,
                isLowRamDevice = false,
            ),
        )
        assertEquals(5, store.loadResidentTabLimit())

        store.saveResidentTabLimit(4)
        assertEquals(4, store.loadResidentTabLimit())

        store.saveResidentTabLimit(9)
        assertEquals(9, store.loadResidentTabLimit())
    }

    @Test
    fun `corrupt stored value falls back to adaptive default and bounds are clamped`() {
        val prefs = InMemorySharedPreferences()
        prefs.edit().putString("resident_tab_limit", "not-an-int").commit()
        val store = BrowserSessionStore(
            preferences = prefs,
            defaultResidentTabLimit = 5,
        )
        assertEquals(5, store.loadResidentTabLimit())

        store.saveResidentTabLimit(999)
        assertEquals(BrowserSessionResidencyRules.MAX_LIMIT, store.loadResidentTabLimit())
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val values = mutableMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = HashMap(values)
        override fun getString(key: String, defValue: String?): String? = values[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?) = defValues
        override fun getInt(key: String, defValue: Int): Int =
            if (values.containsKey(key)) values[key] as Int else defValue
        override fun getLong(key: String, defValue: Long): Long =
            if (values.containsKey(key)) values[key] as Long else defValue
        override fun getFloat(key: String, defValue: Float): Float =
            if (values.containsKey(key)) values[key] as Float else defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean =
            if (values.containsKey(key)) values[key] as Boolean else defValue
        override fun contains(key: String): Boolean = key in values
        override fun edit(): SharedPreferences.Editor = Editor()
        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener,
        ) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener,
        ) = Unit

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
                if (clearAll) values.clear()
                changes.forEach { (key, value) ->
                    if (value == null) values.remove(key) else values[key] = value
                }
                return true
            }
        }
    }
}
