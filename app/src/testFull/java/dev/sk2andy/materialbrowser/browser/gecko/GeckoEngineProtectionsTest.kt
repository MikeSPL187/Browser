package dev.sk2andy.materialbrowser.browser.gecko

import java.io.File
import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mozilla.geckoview.CandyGeckoPrefsBridge
import org.mozilla.geckoview.GeckoRuntimeSettings

class GeckoEngineProtectionsTest {
    private val stripped = GeckoEngineProtections.strippedQueryParameters

    @Test
    fun `click identifiers of the big ad networks are stripped`() {
        listOf("fbclid", "gclid", "msclkid", "yclid", "ysclid", "twclid", "ttclid", "mc_eid")
            .forEach { parameter -> assertTrue(parameter, parameter in stripped) }
    }

    @Test
    fun `campaign tags that do not identify a person stay`() {
        assertFalse(stripped.any { parameter -> parameter.startsWith("utm_") })
    }

    @Test
    fun `the list holds plain unique lowercase names`() {
        assertEquals(stripped.size, stripped.toSet().size)
        stripped.forEach { parameter ->
            assertEquals(parameter, parameter.lowercase())
            assertTrue(parameter, parameter.matches(Regex("[a-z0-9_]+")))
        }
    }

    @Test
    fun `ech startup prefs pin both ECH and HTTP3 ECH prefs to true`() {
        assertEquals("network.dns.echconfig.enabled", GeckoEngineProtections.ECH_CONFIG_PREF)
        assertEquals("network.dns.http3_echconfig.enabled", GeckoEngineProtections.HTTP3_ECH_CONFIG_PREF)
        assertEquals(
            mapOf(
                "network.dns.echconfig.enabled" to true,
                "network.dns.http3_echconfig.enabled" to true,
            ),
            GeckoEngineProtections.echStartupPrefs,
        )
    }

    @Test
    fun `gecko prefs bridge exposes boolean startup pref setter and factory applies ech prefs`() {
        val boolMethod = CandyGeckoPrefsBridge::class.java.getMethod(
            "setStartupPref",
            GeckoRuntimeSettings::class.java,
            String::class.java,
            Boolean::class.javaPrimitiveType,
        )
        assertTrue(Modifier.isPublic(boolMethod.modifiers))
        assertTrue(Modifier.isStatic(boolMethod.modifiers))

        val factoryFile = sequenceOf(
            File("src/full/java/dev/sk2andy/materialbrowser/browser/gecko/GeckoRuntimeSettingsFactory.kt"),
            File("app/src/full/java/dev/sk2andy/materialbrowser/browser/gecko/GeckoRuntimeSettingsFactory.kt"),
        ).firstOrNull(File::isFile)
        assertNotNull("GeckoRuntimeSettingsFactory.kt should exist", factoryFile)
        val source = factoryFile!!.readText(Charsets.UTF_8)
        assertTrue(source.contains("fun GeckoRuntimeSettings.applyEngineProtections()"))
        assertTrue(source.contains("applyEchPrefs()"))
        assertTrue(source.contains("fun GeckoRuntimeSettings.applyEchPrefs()"))
        assertTrue(source.contains("GeckoEngineProtections.echStartupPrefs.forEach"))
        assertTrue(source.contains("CandyGeckoPrefsBridge.setStartupPref(this, name, value)"))
    }
}
