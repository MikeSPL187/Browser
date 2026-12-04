package dev.sk2andy.materialbrowser.ui.v5

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V5DistractionsPanelRulesTest {
    @Test
    fun `actions stay on a single row when all preferred widths plus gaps fit`() {
        val plan = V5DistractionsPanelRules.planActions(
            maxWidthPx = 360,
            gapPx = 8,
            prefWidthsPx = listOf(80, 120, 90),
        )
        assertTrue(plan.singleRow)
        assertEquals(emptyList<Int>(), plan.secondaryWidthsPx)

        val single = V5DistractionsPanelRules.planActions(
            maxWidthPx = 200,
            gapPx = 8,
            prefWidthsPx = listOf(120),
        )
        assertTrue(single.singleRow)
    }

    @Test
    fun `long russian secondary actions split onto two rows and distribute remaining budget cleanly`() {
        val plan = V5DistractionsPanelRules.planActions(
            maxWidthPx = 320,
            gapPx = 8,
            prefWidthsPx = listOf(110, 180, 100),
        )
        assertFalse(plan.singleRow)
        assertEquals(2, plan.secondaryWidthsPx.size)
        // Secondary row budget is 320 - 8 = 312 -> 110 + 180 = 290, extra 22 split 11 / 11.
        assertEquals(listOf(121, 191), plan.secondaryWidthsPx)
    }

    @Test
    fun `tight secondary actions constrain proportionally without overflowing row width`() {
        val plan = V5DistractionsPanelRules.planActions(
            maxWidthPx = 280,
            gapPx = 8,
            prefWidthsPx = listOf(140, 220, 100),
        )
        assertFalse(plan.singleRow)
        assertEquals(2, plan.secondaryWidthsPx.size)
        assertEquals(272, plan.secondaryWidthsPx.sum())
        assertTrue(plan.secondaryWidthsPx[1] >= plan.secondaryWidthsPx[0])
    }

    @Test
    fun `two-action overflow gives secondary action full width above Done`() {
        val plan = V5DistractionsPanelRules.planActions(
            maxWidthPx = 240,
            gapPx = 8,
            prefWidthsPx = listOf(180, 100),
        )
        assertFalse(plan.singleRow)
        assertEquals(listOf(240), plan.secondaryWidthsPx)
    }
}
