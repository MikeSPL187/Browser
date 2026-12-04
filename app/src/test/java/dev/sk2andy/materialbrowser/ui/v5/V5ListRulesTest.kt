package dev.sk2andy.materialbrowser.ui.v5

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class V5ListRulesTest {
    @Test
    fun `long right value never crushes long russian row title below majority share`() {
        val alloc = V5ListRules.allocateTitleAndValuePx(
            availableWidthPx = 220,
            gapPx = 12,
            titlePrefPx = 150,
            valuePrefPx = 260,
        )
        assertTrue("Expected title to keep at least half the budget, got ${alloc.titleWidthPx}", alloc.titleWidthPx >= 110)
        assertEquals(208, alloc.titleWidthPx + alloc.valueWidthPx)
    }

    @Test
    fun `short title yields remaining row width to long value`() {
        val alloc = V5ListRules.allocateTitleAndValuePx(
            availableWidthPx = 220,
            gapPx = 12,
            titlePrefPx = 40,
            valuePrefPx = 260,
        )
        assertEquals(40, alloc.titleWidthPx)
        assertEquals(168, alloc.valueWidthPx)
    }

    @Test
    fun `short title and short value both keep their natural widths`() {
        val alloc = V5ListRules.allocateTitleAndValuePx(
            availableWidthPx = 220,
            gapPx = 12,
            titlePrefPx = 70,
            valuePrefPx = 50,
        )
        assertEquals(70, alloc.titleWidthPx)
        assertEquals(50, alloc.valueWidthPx)
    }
}
