package dev.sk2andy.materialbrowser.ui.theme.v5

import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM checks for v5 accessibility theme rules: high contrast and motion gating. */
class V5ThemeAccessibilityRulesTest {
    @After
    fun tearDown() {
        V5Motion.preferenceAnimationsEnabled = true
    }

    @Test
    fun `animations require both app preference and system animator scale`() {
        assertTrue(V5Motion.isAnimationsEnabled(prefEnabled = true, animatorScaleEnabled = true))
        assertFalse(V5Motion.isAnimationsEnabled(prefEnabled = false, animatorScaleEnabled = true))
        assertFalse(V5Motion.isAnimationsEnabled(prefEnabled = true, animatorScaleEnabled = false))
        assertFalse(V5Motion.isAnimationsEnabled(prefEnabled = false, animatorScaleEnabled = false))
    }

    @Test
    fun `preferenceAnimationsEnabled defaults to true and updates cleanly`() {
        assertTrue(V5Motion.preferenceAnimationsEnabled)
        V5Motion.preferenceAnimationsEnabled = false
        assertFalse(V5Motion.preferenceAnimationsEnabled)
        assertFalse(V5Motion.isAnimationsEnabled(V5Motion.preferenceAnimationsEnabled, animatorScaleEnabled = true))
    }

    @Test
    fun `high contrast boosts secondary labels and separator distance across palettes`() {
        listOf(
            V5Colors.light(),
            V5Colors.dark(),
            V5Colors.privateBrowsing(),
        ).forEach { base ->
            val boosted = with(V5Colors) { base.highContrast() }
            assertEquals(base.label, boosted.labelSecondary)
            assertNotEquals(base.separator, boosted.separator)
            val baseDistance = abs(base.separator.red - base.background.red) +
                abs(base.separator.green - base.background.green) +
                abs(base.separator.blue - base.background.blue)
            val boostedDistance = abs(boosted.separator.red - boosted.background.red) +
                abs(boosted.separator.green - boosted.background.green) +
                abs(boosted.separator.blue - boosted.background.blue)
            assertTrue(boostedDistance > baseDistance)
            assertEquals(boosted.label, boosted.toMaterial().onSurfaceVariant)
        }
    }
}
