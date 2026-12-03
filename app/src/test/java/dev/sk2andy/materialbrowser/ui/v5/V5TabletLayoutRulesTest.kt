/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.sk2andy.materialbrowser.ui.v5

import dev.sk2andy.materialbrowser.ui.theme.v5.V5Sizes
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Spacing
import dev.sk2andy.materialbrowser.ui.theme.v5.V5WindowSizeClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V5TabletLayoutRulesTest {
    @Test
    fun `tablet chrome activates only on medium and expanded when browser chrome is visible`() {
        val compact = V5WindowSizeClass.fromDp(599f, 844f)
        val medium = V5WindowSizeClass.fromDp(600f, 844f)
        val expanded = V5WindowSizeClass.fromDp(840f, 900f)

        assertFalse(V5TabletLayoutRules.showsTabletChrome(compact, hideBrowserChrome = false))
        assertFalse(V5TabletLayoutRules.showsTabletChrome(compact, hideBrowserChrome = true))
        assertTrue(V5TabletLayoutRules.showsTabletChrome(medium, hideBrowserChrome = false))
        assertFalse(V5TabletLayoutRules.showsTabletChrome(medium, hideBrowserChrome = true))
        assertTrue(V5TabletLayoutRules.showsTabletChrome(expanded, hideBrowserChrome = false))
        assertFalse(V5TabletLayoutRules.showsTabletChrome(expanded, hideBrowserChrome = true))
    }

    @Test
    fun `sidebar opens by default and docks beside content only on expanded windows`() {
        val compact = V5WindowSizeClass.fromDp(412f, 915f)
        val medium = V5WindowSizeClass.fromDp(720f, 844f)
        val expanded = V5WindowSizeClass.fromDp(840f, 844f)

        assertFalse(V5TabletLayoutRules.defaultSidebarOpen(compact))
        assertFalse(V5TabletLayoutRules.docksSidebarBesideContent(compact))

        assertFalse(V5TabletLayoutRules.defaultSidebarOpen(medium))
        assertFalse(V5TabletLayoutRules.docksSidebarBesideContent(medium))

        assertTrue(V5TabletLayoutRules.defaultSidebarOpen(expanded))
        assertTrue(V5TabletLayoutRules.docksSidebarBesideContent(expanded))

        val landscapePhone = V5WindowSizeClass.fromDp(915f, 412f)
        assertFalse(V5TabletLayoutRules.showsTabletChrome(landscapePhone, hideBrowserChrome = false))
        assertFalse(V5TabletLayoutRules.defaultSidebarOpen(landscapePhone))
        assertFalse(V5TabletLayoutRules.docksSidebarBesideContent(landscapePhone))
    }

    @Test
    fun `page margins switch from phone to tablet at 600 dp`() {
        assertEquals(V5Spacing.marginPhone.value, V5TabletLayoutRules.pageMarginDp(390f), 0.001f)
        assertEquals(V5Spacing.marginPhone.value, V5TabletLayoutRules.pageMarginDp(599f), 0.001f)
        assertEquals(V5Spacing.marginTablet.value, V5TabletLayoutRules.pageMarginDp(600f), 0.001f)
        assertEquals(V5Spacing.marginTablet.value, V5TabletLayoutRules.pageMarginDp(840f), 0.001f)
    }

    @Test
    fun `new tab pinned grid scales columns across compact medium and expanded`() {
        assertEquals(4, V5TabletLayoutRules.newTabPinnedColumns(390f))
        assertEquals(4, V5TabletLayoutRules.newTabPinnedColumns(599f))
        assertEquals(5, V5TabletLayoutRules.newTabPinnedColumns(600f))
        assertEquals(5, V5TabletLayoutRules.newTabPinnedColumns(839f))
        assertEquals(6, V5TabletLayoutRules.newTabPinnedColumns(840f))
        assertEquals(6, V5NewTabRules.columnsForWindow(1024f))
        assertEquals(3, V5NewTabRules.columnsForWindow(320f, fontScale = 1.8f))
        assertEquals(5, V5NewTabRules.columnsForWindow(600f, fontScale = 2.0f))
    }

    @Test
    fun `tab overview grid columns respect width class minimums and expand on wide windows`() {
        val minCard = V5Sizes.tabCardMinWidth.value
        val gap = V5Sizes.tabGridGap.value

        assertEquals(2, V5TabOverviewRules.columnsForWindow(360f, 390f, minCard, gap))
        assertEquals(1, V5TabOverviewRules.columnsForWindow(320f, 320f, minCard, gap, fontScale = 1.8f))
        assertEquals(3, V5TabOverviewRules.columnsForWindow(552f, 600f, minCard, gap, fontScale = 2.0f))
        assertEquals(3, V5TabOverviewRules.columnsForWindow(552f, 600f, minCard, gap))
        assertEquals(4, V5TabOverviewRules.columnsForWindow(792f, 840f, minCard, gap))
        assertEquals(6, V5TabOverviewRules.columnsForWindow(1200f, 1280f, minCard, gap))
        // Degenerate geometry never produces fewer than the width-class floor.
        assertEquals(2, V5TabletLayoutRules.overviewColumns(0f, 390f, 0f, -4f))
        assertEquals(3, V5TabletLayoutRules.overviewColumns(0f, 600f, minCard, gap))
        assertEquals(4, V5TabletLayoutRules.overviewColumns(0f, 840f, minCard, gap))
    }

    @Test
    fun `top chrome height combines bar strip progress and hairline tokens`() {
        val withoutStrip = V5Sizes.tabletBar.value + V5Sizes.barProgress.value + V5Spacing.hairline.value
        val withStrip = withoutStrip + V5Sizes.tabletTabStrip.value

        assertEquals(withoutStrip, V5TabletLayoutRules.topChromeHeightDp(showsTabStrip = false), 0.001f)
        assertEquals(withStrip, V5TabletLayoutRules.topChromeHeightDp(showsTabStrip = true), 0.001f)
    }
}
