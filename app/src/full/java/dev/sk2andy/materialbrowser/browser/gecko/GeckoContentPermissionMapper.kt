package dev.sk2andy.materialbrowser.browser.gecko

import dev.sk2andy.materialbrowser.browser.permissions.SitePermission
import org.mozilla.geckoview.GeckoSession.PermissionDelegate

internal object GeckoContentPermissionMapper {
    fun toSitePermission(geckoPermission: Int): SitePermission? = when (geckoPermission) {
        PermissionDelegate.PERMISSION_GEOLOCATION -> SitePermission.Location
        PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION -> SitePermission.Notifications
        PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS -> SitePermission.ProtectedMedia
        PermissionDelegate.PERMISSION_LOCAL_NETWORK_ACCESS -> SitePermission.LocalNetworkAccess
        PermissionDelegate.PERMISSION_LOCAL_DEVICE_ACCESS -> SitePermission.LocalDeviceAccess
        PermissionDelegate.PERMISSION_STORAGE_ACCESS -> SitePermission.StorageAccess
        PermissionDelegate.PERMISSION_PERSISTENT_STORAGE -> SitePermission.PersistentStorage
        else -> null
    }

    fun requestOrigin(
        geckoPermission: Int,
        uri: String,
        thirdPartyOrigin: String?,
    ): String = if (geckoPermission == PermissionDelegate.PERMISSION_STORAGE_ACCESS) {
        thirdPartyOrigin?.takeIf(String::isNotBlank) ?: uri
    } else {
        uri
    }
}
