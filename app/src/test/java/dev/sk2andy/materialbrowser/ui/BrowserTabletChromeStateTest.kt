/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.sk2andy.materialbrowser.ui

import androidx.compose.runtime.mutableStateOf
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserTabletChromeStateTest {
    @Test
    fun `dismissOverlays closes modal drawer sidebar when not docked beside content`() {
        val state = BrowserTabletChromeState(sidebarOpenState = mutableStateOf(true))
        state.menuExpanded = true
        state.profileSheetVisible = true
        state.groupSheetTarget = TabGroupSheetTarget.Edit("group-1")

        state.dismissOverlays(dockSidebarBesideContent = false)

        assertFalse(state.sidebarOpen)
        assertFalse(state.menuExpanded)
        assertFalse(state.profileSheetVisible)
        assertNull(state.groupSheetTarget)
    }

    @Test
    fun `dismissOverlays keeps docked sidebar open on expanded tablets`() {
        val state = BrowserTabletChromeState(sidebarOpenState = mutableStateOf(true))
        state.menuExpanded = true
        state.profileSheetVisible = true
        state.groupSheetTarget = TabGroupSheetTarget.Move("tab-1")

        state.dismissOverlays(dockSidebarBesideContent = true)

        assertTrue(state.sidebarOpen)
        assertFalse(state.menuExpanded)
        assertFalse(state.profileSheetVisible)
        assertNull(state.groupSheetTarget)
    }
}
