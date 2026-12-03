/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.sk2andy.materialbrowser.ui.theme.v5

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V5WindowSizeClassTest {
    @Test
    fun `width breakpoints split compact medium and expanded cleanly`() {
        assertEquals(V5WidthSizeClass.Compact, V5WindowSizeClass.widthClassFor(0f))
        assertEquals(V5WidthSizeClass.Compact, V5WindowSizeClass.widthClassFor(390f))
        assertEquals(V5WidthSizeClass.Compact, V5WindowSizeClass.widthClassFor(599f))
        assertEquals(V5WidthSizeClass.Compact, V5WindowSizeClass.widthClassFor(599.9f))

        assertEquals(V5WidthSizeClass.Medium, V5WindowSizeClass.widthClassFor(600f))
        assertEquals(V5WidthSizeClass.Medium, V5WindowSizeClass.widthClassFor(720f))
        assertEquals(V5WidthSizeClass.Medium, V5WindowSizeClass.widthClassFor(839f))
        assertEquals(V5WidthSizeClass.Medium, V5WindowSizeClass.widthClassFor(839.9f))

        assertEquals(V5WidthSizeClass.Expanded, V5WindowSizeClass.widthClassFor(840f))
        assertEquals(V5WidthSizeClass.Expanded, V5WindowSizeClass.widthClassFor(1280f))
    }

    @Test
    fun `height breakpoints split compact medium and expanded cleanly`() {
        assertEquals(V5HeightSizeClass.Compact, V5WindowSizeClass.heightClassFor(0f))
        assertEquals(V5HeightSizeClass.Compact, V5WindowSizeClass.heightClassFor(479f))
        assertEquals(V5HeightSizeClass.Compact, V5WindowSizeClass.heightClassFor(479.9f))

        assertEquals(V5HeightSizeClass.Medium, V5WindowSizeClass.heightClassFor(480f))
        assertEquals(V5HeightSizeClass.Medium, V5WindowSizeClass.heightClassFor(899f))
        assertEquals(V5HeightSizeClass.Medium, V5WindowSizeClass.heightClassFor(899.9f))

        assertEquals(V5HeightSizeClass.Expanded, V5WindowSizeClass.heightClassFor(900f))
        assertEquals(V5HeightSizeClass.Expanded, V5WindowSizeClass.heightClassFor(1200f))
    }

    @Test
    fun `non finite or negative dimensions clamp safely to compact`() {
        assertEquals(V5WidthSizeClass.Compact, V5WindowSizeClass.widthClassFor(-10f))
        assertEquals(V5WidthSizeClass.Compact, V5WindowSizeClass.widthClassFor(Float.NaN))
        assertEquals(V5WidthSizeClass.Compact, V5WindowSizeClass.widthClassFor(Float.POSITIVE_INFINITY))
        assertEquals(V5HeightSizeClass.Compact, V5WindowSizeClass.heightClassFor(-1f))
        assertEquals(V5HeightSizeClass.Compact, V5WindowSizeClass.heightClassFor(Float.NaN))
        assertEquals(V5HeightSizeClass.Compact, V5WindowSizeClass.heightClassFor(Float.NEGATIVE_INFINITY))

        val sanitized = V5WindowSizeClass.fromDp(widthDp = Float.NaN, heightDp = -42f)
        assertEquals(0f, sanitized.widthDp, 0f)
        assertEquals(0f, sanitized.heightDp, 0f)
        assertEquals(V5WidthSizeClass.Compact, sanitized.widthSizeClass)
        assertEquals(V5HeightSizeClass.Compact, sanitized.heightSizeClass)
    }

    @Test
    fun `derived tablet layout flags and margins follow width class`() {
        val compact = V5WindowSizeClass.fromDp(widthDp = 599f, heightDp = 844f)
        assertTrue(compact.isCompactWidth)
        assertFalse(compact.isTabletLayout)
        assertFalse(compact.showsTabletTabStrip)
        assertFalse(compact.showsTabletSidebarByDefault)
        assertEquals(V5Spacing.marginPhone, compact.horizontalMargin)

        val medium = V5WindowSizeClass.fromDp(widthDp = 600f, heightDp = 844f)
        assertFalse(medium.isCompactWidth)
        assertTrue(medium.isTabletLayout)
        assertTrue(medium.showsTabletTabStrip)
        assertFalse(medium.showsTabletSidebarByDefault)
        assertEquals(V5Spacing.marginTablet, medium.horizontalMargin)

        val expanded = V5WindowSizeClass.fromDp(widthDp = 840f, heightDp = 900f)
        assertFalse(expanded.isCompactWidth)
        assertTrue(expanded.isTabletLayout)
        assertTrue(expanded.showsTabletTabStrip)
        assertTrue(expanded.showsTabletSidebarByDefault)
        assertEquals(V5Spacing.marginTablet, expanded.horizontalMargin)
    }

    @Test
    fun `phones rotated to landscape stay in phone layout despite wide width`() {
        val landscapePhone = V5WindowSizeClass.fromDp(widthDp = 915f, heightDp = 412f)
        assertEquals(V5WidthSizeClass.Expanded, landscapePhone.widthSizeClass)
        assertEquals(V5HeightSizeClass.Compact, landscapePhone.heightSizeClass)
        assertFalse(landscapePhone.isTabletLayout)
        assertFalse(landscapePhone.showsTabletTabStrip)
        assertFalse(landscapePhone.showsTabletSidebarByDefault)
        assertEquals(V5Spacing.marginPhone, landscapePhone.horizontalMargin)
    }
}
