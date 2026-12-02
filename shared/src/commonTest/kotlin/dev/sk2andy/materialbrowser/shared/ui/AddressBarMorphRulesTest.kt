package dev.sk2andy.materialbrowser.shared.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AddressBarMorphRulesTest {
    @Test
    fun `resisted progress is bounded and rejects non finite input`() {
        assertEquals(0f, AddressBarMorphRules.resistedProgress(-1f))
        assertEquals(0f, AddressBarMorphRules.resistedProgress(Float.NaN))
        assertEquals(0.425f, AddressBarMorphRules.resistedProgress(0.5f), 0.001f)
        assertEquals(1f, AddressBarMorphRules.resistedProgress(2f))
    }

    @Test
    fun `container scale falls back for invalid geometry`() {
        listOf(
            AddressBarMorphRules.containerScale(0.5f, 0f, 56f),
            AddressBarMorphRules.containerScale(0.5f, Float.NaN, 56f),
            AddressBarMorphRules.containerScale(0.5f, 280f, Float.POSITIVE_INFINITY),
        ).forEach { scale -> assertEquals(1f, scale) }
    }

    @Test
    fun `corner morph keeps displayed radii circular under non uniform scale`() {
        val radii = AddressBarMorphRules.cornerRadii(
            progress = 0.5f,
            sourceWidth = 280f,
            sourceHeight = 48f,
            targetSize = 56f,
        )
        val displayedHorizontal = radii.horizontal * AddressBarMorphRules.containerScale(
            progress = 0.5f,
            sourceSize = 280f,
            targetSize = 56f,
        )
        val displayedVertical = radii.vertical * AddressBarMorphRules.containerScale(
            progress = 0.5f,
            sourceSize = 48f,
            targetSize = 56f,
        )

        assertEquals(displayedHorizontal, displayedVertical, 0.001f)
        assertTrue(radii.horizontal in 0f..140f)
        assertTrue(radii.vertical in 0f..24f)
    }

    @Test
    fun `corner morph returns zero radii for invalid geometry`() {
        assertEquals(
            AddressBarMorphCornerRadii(horizontal = 0f, vertical = 0f),
            AddressBarMorphRules.cornerRadii(
                progress = 0.5f,
                sourceWidth = Float.NaN,
                sourceHeight = 48f,
                targetSize = 56f,
            ),
        )
    }
}
