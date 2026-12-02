package dev.sk2andy.materialbrowser.ui.theme.v5

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class V5ShapesTest {
    @Test
    fun `smoothCorner returns zero geometry for zero radius`() {
        val corner = smoothCorner(radius = 0f, smoothing = V5_CORNER_SMOOTHING, budget = 50f)
        assertEquals(SmoothCorner(0f, 0f, 0f, 0f, 0f, 0f, 0f), corner)
    }

    @Test
    fun `smoothCorner preserves extent and lowers smoothing before radius on short sides`() {
        val roomy = smoothCorner(radius = 16f, smoothing = V5_CORNER_SMOOTHING, budget = 100f)
        assertEquals(16f, roomy.radius, 0.001f)
        assertEquals(16f * (1f + V5_CORNER_SMOOTHING), roomy.extent, 0.001f)
        assertEquals(90f * (1f - V5_CORNER_SMOOTHING), roomy.arcDegrees, 0.001f)

        val tight = smoothCorner(radius = 16f, smoothing = V5_CORNER_SMOOTHING, budget = 20f)
        assertEquals(16f, tight.radius, 0.001f)
        assertEquals(20f, tight.extent, 0.001f)
        assertTrue(tight.arcDegrees > roomy.arcDegrees)

        val tiny = smoothCorner(radius = 16f, smoothing = V5_CORNER_SMOOTHING, budget = 10f)
        assertEquals(10f, tiny.radius, 0.001f)
        assertEquals(10f, tiny.extent, 0.001f)
        assertEquals(90f, tiny.arcDegrees, 0.001f)
    }

    @Test
    fun `SmoothCornerShape zero radii yields Rectangle outline without path allocation`() {
        val shape = SmoothCornerShape(0.dp)
        val outline = shape.createOutline(
            size = Size(120f, 80f),
            layoutDirection = LayoutDirection.Ltr,
            density = Density(2f),
        )
        assertTrue(outline is Outline.Rectangle)
    }

    @Test
    fun `SmoothCornerShape equality and hashCode are deterministic`() {
        val a = SmoothCornerShape(12.dp, 12.dp, 0.dp, 0.dp)
        val b = SmoothCornerShape(12.dp, 12.dp, 0.dp, 0.dp)
        val c = SmoothCornerShape(16.dp, 12.dp, 0.dp, 0.dp)
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, c)
    }

    @Test
    fun `smoothCornerSteps caches shapes from RectangleShape to full radius`() {
        val steps = V5Shapes.smoothCornerSteps(V5Shapes.radiusXl, steps = 16)
        assertEquals(17, steps.size)
        assertEquals(RectangleShape, V5Shapes.stepShape(steps, -1f))
        assertEquals(RectangleShape, V5Shapes.stepShape(steps, 0f))
        assertEquals(SmoothCornerShape(V5Shapes.radiusXl), V5Shapes.stepShape(steps, 1f))
        assertEquals(SmoothCornerShape(V5Shapes.radiusXl), V5Shapes.stepShape(steps, 2f))
        assertEquals(SmoothCornerShape(V5Shapes.radiusM), V5Shapes.stepShape(steps, 0.5f))
    }
}
