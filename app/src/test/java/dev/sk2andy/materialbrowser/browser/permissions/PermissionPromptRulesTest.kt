package dev.sk2andy.materialbrowser.browser.permissions

import org.junit.Assert.assertEquals
import org.junit.Test

class PermissionPromptRulesTest {
    @Test
    fun `the question follows what the site asks for`() {
        assertEquals(PermissionQuestion.Location, PermissionPromptRules.question(setOf(SitePermission.Location)))
        assertEquals(
            PermissionQuestion.CameraAndMicrophone,
            PermissionPromptRules.question(setOf(SitePermission.Microphone, SitePermission.Camera)),
        )
        assertEquals(
            PermissionQuestion.Notifications,
            PermissionPromptRules.question(setOf(SitePermission.Notifications)),
        )
        assertEquals(
            PermissionQuestion.LocalNetworkAccess,
            PermissionPromptRules.question(setOf(SitePermission.LocalNetworkAccess)),
        )
        assertEquals(
            PermissionQuestion.LocalDeviceAccess,
            PermissionPromptRules.question(setOf(SitePermission.LocalDeviceAccess)),
        )
        assertEquals(
            PermissionQuestion.StorageAccess,
            PermissionPromptRules.question(setOf(SitePermission.StorageAccess)),
        )
        assertEquals(
            PermissionQuestion.PersistentStorage,
            PermissionPromptRules.question(setOf(SitePermission.PersistentStorage)),
        )
        assertEquals(
            PermissionQuestion.Other,
            PermissionPromptRules.question(setOf(SitePermission.Location, SitePermission.Camera)),
        )
        assertEquals(PermissionQuestion.Other, PermissionPromptRules.question(setOf(SitePermission.MidiSysex)))
        assertEquals(PermissionQuestion.Other, PermissionPromptRules.question(setOf(SitePermission.ProtectedMedia)))
    }

    @Test
    fun `notifications are granted for good or not at all`() {
        assertEquals(
            listOf(PermissionPromptChoice.AllowAlways, PermissionPromptChoice.Block),
            PermissionPromptRules.choices(setOf(SitePermission.Notifications)),
        )
        assertEquals(
            listOf(PermissionPromptChoice.AllowAlways, PermissionPromptChoice.AllowOnce, PermissionPromptChoice.Block),
            PermissionPromptRules.choices(setOf(SitePermission.Camera)),
        )
    }

    @Test
    fun `the most sensitive permission heads the sheet`() {
        assertEquals(
            SitePermission.Camera,
            PermissionPromptRules.heroPermission(setOf(SitePermission.Location, SitePermission.Camera)),
        )
        assertEquals(
            SitePermission.LocalNetworkAccess,
            PermissionPromptRules.heroPermission(
                setOf(SitePermission.LocalDeviceAccess, SitePermission.LocalNetworkAccess),
            ),
        )
        assertEquals(
            SitePermission.StorageAccess,
            PermissionPromptRules.heroPermission(
                setOf(SitePermission.PersistentStorage, SitePermission.StorageAccess),
            ),
        )
        assertEquals(
            SitePermission.PersistentStorage,
            PermissionPromptRules.heroPermission(
                setOf(SitePermission.ProtectedMedia, SitePermission.PersistentStorage),
            ),
        )
        assertEquals(SitePermission.Location, PermissionPromptRules.heroPermission(emptySet()))
    }

    @Test
    fun `the v5 sheet leads with only this time where it is offered`() {
        val camera = PermissionPromptRules.choices(setOf(SitePermission.Camera))
        assertEquals(PermissionPromptChoice.AllowOnce, PermissionPromptRules.mainChoice(camera))
        val notifications = PermissionPromptRules.choices(setOf(SitePermission.Notifications))
        assertEquals(PermissionPromptChoice.AllowAlways, PermissionPromptRules.mainChoice(notifications))
    }
}
