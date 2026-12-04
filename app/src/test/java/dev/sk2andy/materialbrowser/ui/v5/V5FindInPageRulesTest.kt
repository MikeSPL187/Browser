package dev.sk2andy.materialbrowser.ui.v5

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V5FindInPageRulesTest {
    @Test
    fun `russian not found moves to top row on compact phones so query never crushes`() {
        assertTrue(
            V5FindInPageRules.countOnOwnLine(
                fontScale = 1.0f,
                rowWidthDp = 360f,
                hasQuery = true,
                hasCountIndicator = true,
                doneWidthDp = 76f,
                countWidthDp = 86f,
            ),
        )
        assertTrue(
            V5FindInPageRules.countOnOwnLine(
                fontScale = 1.0f,
                rowWidthDp = 412f,
                hasQuery = true,
                hasCountIndicator = true,
                doneWidthDp = 76f,
                countWidthDp = 86f,
            ),
        )
    }

    @Test
    fun `compact match counts stay inline on typical phone width and promote at large font`() {
        assertFalse(
            V5FindInPageRules.countOnOwnLine(
                fontScale = 1.0f,
                rowWidthDp = 412f,
                hasQuery = true,
                hasCountIndicator = true,
                doneWidthDp = 56f,
                countWidthDp = 40f,
            ),
        )
        assertTrue(
            V5FindInPageRules.countOnOwnLine(
                fontScale = 1.5f,
                rowWidthDp = 412f,
                hasQuery = true,
                hasCountIndicator = true,
                doneWidthDp = 56f,
                countWidthDp = 40f,
            ),
        )
        assertFalse(
            V5FindInPageRules.countOnOwnLine(
                fontScale = 1.0f,
                rowWidthDp = 360f,
                hasQuery = false,
                hasCountIndicator = false,
                doneWidthDp = 76f,
                countWidthDp = 0f,
            ),
        )
    }
}
