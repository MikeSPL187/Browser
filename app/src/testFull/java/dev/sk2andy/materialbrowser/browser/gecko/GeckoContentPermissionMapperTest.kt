package dev.sk2andy.materialbrowser.browser.gecko

import dev.sk2andy.materialbrowser.browser.permissions.SitePermission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mozilla.geckoview.GeckoSession.PermissionDelegate

class GeckoContentPermissionMapperTest {
    @Test
    fun `maps all seven supported GeckoView content permissions`() {
        assertEquals(
            SitePermission.Location,
            GeckoContentPermissionMapper.toSitePermission(PermissionDelegate.PERMISSION_GEOLOCATION),
        )
        assertEquals(
            SitePermission.Notifications,
            GeckoContentPermissionMapper.toSitePermission(PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION),
        )
        assertEquals(
            SitePermission.ProtectedMedia,
            GeckoContentPermissionMapper.toSitePermission(PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS),
        )
        assertEquals(
            SitePermission.LocalNetworkAccess,
            GeckoContentPermissionMapper.toSitePermission(PermissionDelegate.PERMISSION_LOCAL_NETWORK_ACCESS),
        )
        assertEquals(
            SitePermission.LocalDeviceAccess,
            GeckoContentPermissionMapper.toSitePermission(PermissionDelegate.PERMISSION_LOCAL_DEVICE_ACCESS),
        )
        assertEquals(
            SitePermission.StorageAccess,
            GeckoContentPermissionMapper.toSitePermission(PermissionDelegate.PERMISSION_STORAGE_ACCESS),
        )
        assertEquals(
            SitePermission.PersistentStorage,
            GeckoContentPermissionMapper.toSitePermission(PermissionDelegate.PERMISSION_PERSISTENT_STORAGE),
        )
        assertNull(GeckoContentPermissionMapper.toSitePermission(PermissionDelegate.PERMISSION_TRACKING))
    }

    @Test
    fun `requestOrigin uses non-blank thirdPartyOrigin only for storage access`() {
        assertEquals(
            "https://embed.example/frame",
            GeckoContentPermissionMapper.requestOrigin(
                geckoPermission = PermissionDelegate.PERMISSION_STORAGE_ACCESS,
                uri = "https://top.example/article",
                thirdPartyOrigin = "https://embed.example/frame",
            ),
        )
        assertEquals(
            "https://top.example/article",
            GeckoContentPermissionMapper.requestOrigin(
                geckoPermission = PermissionDelegate.PERMISSION_STORAGE_ACCESS,
                uri = "https://top.example/article",
                thirdPartyOrigin = "   ",
            ),
        )
        assertEquals(
            "https://top.example/article",
            GeckoContentPermissionMapper.requestOrigin(
                geckoPermission = PermissionDelegate.PERMISSION_STORAGE_ACCESS,
                uri = "https://top.example/article",
                thirdPartyOrigin = null,
            ),
        )
        assertEquals(
            "https://top.example/article",
            GeckoContentPermissionMapper.requestOrigin(
                geckoPermission = PermissionDelegate.PERMISSION_LOCAL_NETWORK_ACCESS,
                uri = "https://top.example/article",
                thirdPartyOrigin = "https://embed.example/frame",
            ),
        )
    }
}
