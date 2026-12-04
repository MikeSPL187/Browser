package dev.sk2andy.materialbrowser.browser.gecko

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission

class GeckoPromptOnlyPermissionRulesTest {
    @Test
    fun `gecko keeps no answer of its own for vola-governed permissions`() {
        listOf(
            PermissionDelegate.PERMISSION_GEOLOCATION,
            PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS,
            PermissionDelegate.PERMISSION_LOCAL_NETWORK_ACCESS,
            PermissionDelegate.PERMISSION_LOCAL_DEVICE_ACCESS,
            PermissionDelegate.PERMISSION_PERSISTENT_STORAGE,
        ).forEach { type ->
            assertTrue(GeckoPromptOnlyPermissionRules.needsReset(type, ContentPermission.VALUE_ALLOW))
            assertTrue(GeckoPromptOnlyPermissionRules.needsReset(type, ContentPermission.VALUE_DENY))
            assertFalse(GeckoPromptOnlyPermissionRules.needsReset(type, ContentPermission.VALUE_PROMPT))
        }
    }

    @Test
    fun `notifications, storage access, and tracking keep their own permission persistence`() {
        listOf(
            PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION,
            PermissionDelegate.PERMISSION_STORAGE_ACCESS,
            PermissionDelegate.PERMISSION_TRACKING,
            PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE,
        ).forEach { type ->
            assertFalse(GeckoPromptOnlyPermissionRules.needsReset(type, ContentPermission.VALUE_ALLOW))
        }
    }
}
