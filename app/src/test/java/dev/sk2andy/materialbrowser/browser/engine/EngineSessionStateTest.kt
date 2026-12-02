package dev.sk2andy.materialbrowser.browser.engine

import android.os.Bundle
import dev.sk2andy.materialbrowser.browser.AndroidBrowserEngineKind
import dev.sk2andy.materialbrowser.browser.AndroidBrowserEngineRules
import dev.sk2andy.materialbrowser.browser.permissions.SitePermission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineSessionStateTest {
    @Test
    fun `EngineSessionState Encoded preserves opaque payload`() {
        val state: EngineSessionState = EngineSessionState.Encoded("""{"history":["https://example.com/"]}""")

        val rendered = when (state) {
            is EngineSessionState.Encoded -> "encoded:${state.payload}"
            is EngineSessionState.PlatformBundle -> "bundle:${state.expectedUrl}:${state.transient}"
        }

        assertEquals("""encoded:{"history":["https://example.com/"]}""", rendered)
    }

    @Test
    fun `EngineSessionState PlatformBundle preserves bundle reference, expectedUrl, and transient flag`() {
        val rawBundle = uninitializedBundle()
        val persistent = EngineSessionState.PlatformBundle(
            bundle = rawBundle,
            expectedUrl = "https://example.com/article",
        )
        val transient = EngineSessionState.PlatformBundle(
            bundle = rawBundle,
            expectedUrl = "https://example.com/transient",
            transient = true,
        )

        assertSame(rawBundle, persistent.bundle)
        assertEquals("https://example.com/article", persistent.expectedUrl)
        assertFalse(persistent.transient)

        assertSame(rawBundle, transient.bundle)
        assertEquals("https://example.com/transient", transient.expectedUrl)
        assertTrue(transient.transient)
    }

    @Test
    fun `AndroidBrowserEngineRules capability dispatch distinguishes GeckoView and SystemWebView`() {
        val gecko = AndroidBrowserEngineRules.capabilities(
            kind = AndroidBrowserEngineKind.GeckoView,
            systemWebViewToppingsSupported = false,
        )
        val webViewWithToppings = AndroidBrowserEngineRules.capabilities(
            kind = AndroidBrowserEngineKind.SystemWebView,
            systemWebViewToppingsSupported = true,
        )
        val webViewWithoutToppings = AndroidBrowserEngineRules.capabilities(
            kind = AndroidBrowserEngineKind.SystemWebView,
            systemWebViewToppingsSupported = false,
        )

        assertTrue(gecko.firefoxExtensions)
        assertTrue(gecko.toppings)
        assertTrue(gecko.dnsOverHttps)
        assertTrue(gecko.httpsOnly)
        assertTrue(gecko.onDeviceTranslation)
        assertTrue(gecko.hideDistractions)
        assertTrue(SitePermission.Notifications in gecko.sitePermissions)

        assertFalse(webViewWithToppings.firefoxExtensions)
        assertTrue(webViewWithToppings.toppings)
        assertFalse(webViewWithToppings.dnsOverHttps)
        assertFalse(webViewWithToppings.httpsOnly)
        assertFalse(webViewWithToppings.onDeviceTranslation)
        assertFalse(webViewWithToppings.hideDistractions)
        assertFalse(SitePermission.Notifications in webViewWithToppings.sitePermissions)

        assertFalse(webViewWithoutToppings.toppings)
        assertFalse(webViewWithoutToppings.firefoxExtensions)
    }

    private fun uninitializedBundle(): Bundle {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val theUnsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocateInstance.invoke(theUnsafe, Bundle::class.java) as Bundle
    }
}
