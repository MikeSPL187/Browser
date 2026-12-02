package dev.sk2andy.materialbrowser.browser.gecko

import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mozilla.geckoview.CandyGeckoPrefsBridge
import org.mozilla.geckoview.GeckoRuntimeSettings

class GeckoMemoryPrefsTest {
    @Test
    fun `startup int prefs cap bfcache and in-memory cache conservatively`() {
        val prefs = GeckoMemoryPrefs.startupIntPrefs

        assertEquals(1, prefs["browser.sessionhistory.max_total_viewers"])
        assertEquals(16_384, prefs["browser.cache.memory.capacity"])
        assertEquals(2_048, prefs["browser.cache.memory.max_entry_size"])
        assertEquals("dom.ipc.processPrelaunch.enabled", PROCESS_PRELAUNCH_PREF)
    }

    @Test
    fun `startup int pref keys and bounds stay well-formed`() {
        val prefs = GeckoMemoryPrefs.startupIntPrefs
        assertTrue(prefs.isNotEmpty())
        prefs.forEach { (key, value) ->
            assertTrue("pref key must be lowercase dotted: $key", key.matches(Regex("[a-z0-9_.]+")))
            assertTrue("pref value must be positive: $key=$value", value > 0)
        }
        val capacity = prefs.getValue(GeckoMemoryPrefs.MEMORY_CACHE_CAPACITY_KB_PREF)
        val maxEntry = prefs.getValue(GeckoMemoryPrefs.MEMORY_CACHE_MAX_ENTRY_SIZE_KB_PREF)
        assertTrue(maxEntry <= capacity / 4)
    }

    @Test
    fun `gecko prefs bridge exposes public static int and boolean startup pref overloads`() {
        val intMethod = CandyGeckoPrefsBridge::class.java.getMethod(
            "setStartupPref",
            GeckoRuntimeSettings::class.java,
            String::class.java,
            Int::class.javaPrimitiveType,
        )
        val boolMethod = CandyGeckoPrefsBridge::class.java.getMethod(
            "setStartupPref",
            GeckoRuntimeSettings::class.java,
            String::class.java,
            Boolean::class.javaPrimitiveType,
        )

        assertTrue(Modifier.isPublic(intMethod.modifiers))
        assertTrue(Modifier.isStatic(intMethod.modifiers))
        assertTrue(Modifier.isPublic(boolMethod.modifiers))
        assertTrue(Modifier.isStatic(boolMethod.modifiers))
    }
}
