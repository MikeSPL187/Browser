package dev.sk2andy.materialbrowser.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PredictiveBackMotionTest {
    @Test
    fun `progress is clamped to motion bounds`() {
        assertEquals(
            PredictiveBackTransform(scale = 1f, translationX = 0f),
            PredictiveBackMotion.transform(
                progress = -0.5f,
                width = 1_000f,
                swipeEdgeSign = 1,
            ),
        )
        assertEquals(
            PredictiveBackTransform(scale = 0.9f, translationX = 50f),
            PredictiveBackMotion.transform(
                progress = 1.5f,
                width = 1_000f,
                swipeEdgeSign = 1,
            ),
        )
    }

    @Test
    fun `motion scales and translates with progress`() {
        assertEquals(
            PredictiveBackTransform(scale = 0.95f, translationX = 25f),
            PredictiveBackMotion.transform(
                progress = 0.5f,
                width = 1_000f,
                swipeEdgeSign = 1,
            ),
        )
    }

    @Test
    fun `swipe edge controls horizontal direction`() {
        assertEquals(
            50f,
            PredictiveBackMotion.transform(
                progress = 1f,
                width = 1_000f,
                swipeEdgeSign = 1,
            ).translationX,
        )
        assertEquals(
            -50f,
            PredictiveBackMotion.transform(
                progress = 1f,
                width = 1_000f,
                swipeEdgeSign = -1,
            ).translationX,
        )
    }

    @Test
    fun `entry moves from right edge to resting position`() {
        assertEquals(
            1_000f,
            PredictiveBackMotion.entryTranslation(progress = 0f, width = 1_000f),
        )
        assertEquals(
            500f,
            PredictiveBackMotion.entryTranslation(progress = 0.5f, width = 1_000f),
        )
        assertEquals(
            0f,
            PredictiveBackMotion.entryTranslation(progress = 1f, width = 1_000f),
        )
    }

    @Test
    fun `predictive commit only animates the remaining distance`() {
        assertEquals(220, PredictiveBackMotion.remainingDurationMillis(progress = -1f))
        assertEquals(110, PredictiveBackMotion.remainingDurationMillis(progress = 0.5f))
        assertEquals(0, PredictiveBackMotion.remainingDurationMillis(progress = 2f))
    }

    @Test
    fun `overlay targets clamp progress and track swipe edge direction`() {
        assertEquals(0f, PredictiveBackMotionRules.clampedProgress(-0.25f))
        assertEquals(0.6f, PredictiveBackMotionRules.clampedProgress(0.6f))
        assertEquals(1f, PredictiveBackMotionRules.clampedProgress(1.5f))

        assertEquals(1, PredictiveBackMotionRules.edgeSign(swipeEdge = 0))
        assertEquals(-1, PredictiveBackMotionRules.edgeSign(swipeEdge = 1))

        assertEquals(0f, PredictiveBackMotionRules.cancelTargetProgress())
        assertEquals(1f, PredictiveBackMotionRules.commitTargetProgress())

        for (target in listOf(
            PredictiveBackOverlayTarget.TabOverview,
            PredictiveBackOverlayTarget.AddressEditor,
            PredictiveBackOverlayTarget.ReaderStudio,
            PredictiveBackOverlayTarget.Settings,
        )) {
            assertEquals(true, PredictiveBackMotionRules.isTracked(target))
        }
    }
}
