package dev.sk2andy.materialbrowser.browser.engine

import dev.sk2andy.materialbrowser.BuildConfig
import dev.sk2andy.materialbrowser.browser.AndroidBrowserEngineKind
import dev.sk2andy.materialbrowser.browser.permissions.SitePermission
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FullEngineFlavorTest {
    @Test
    fun `full flavor exposes GeckoView capabilities and multi-profile support`() {
        assertFalse(BuildConfig.SYSTEM_WEBVIEW_ONLY)

        val capabilities = engineFlavor.capabilitiesFor(AndroidBrowserEngineKind.GeckoView)
        assertTrue(capabilities.firefoxExtensions)
        assertTrue(capabilities.toppings)
        assertTrue(capabilities.dnsOverHttps)
        assertTrue(capabilities.httpsOnly)
        assertTrue(capabilities.siteDataDeletion)
        assertTrue(capabilities.onDeviceTranslation)
        assertTrue(capabilities.hideDistractions)
        assertTrue(SitePermission.Notifications in capabilities.sitePermissions)

        assertTrue(engineFlavor.supportsMultiProfile(AndroidBrowserEngineKind.GeckoView))
        assertNotNull(engineFlavor.runtimeIdentity())
    }
}
