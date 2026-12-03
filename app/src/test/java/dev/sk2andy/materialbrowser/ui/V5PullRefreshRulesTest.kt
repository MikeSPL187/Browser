package dev.sk2andy.materialbrowser.ui

import dev.sk2andy.materialbrowser.ui.theme.v5.V5Haptic
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Motion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V5PullRefreshRulesTest {
    private val threshold = 200f

    @Test
    fun `the page follows the finger at 0_55 up to the threshold`() {
        assertEquals(55f, V5PullRefreshRules.pageOffset(100f, threshold), 0.001f)
        assertEquals(threshold, V5PullRefreshRules.pageOffset(threshold / 0.55f, threshold), 0.01f)
    }

    @Test
    fun `past the threshold the page gets heavier and never stops`() {
        val atThreshold = threshold / 0.55f
        val further = V5PullRefreshRules.pageOffset(atThreshold + 100f, threshold)
        assertEquals(threshold + 100f * 0.55f * 0.55f, further, 0.01f)
        assertTrue(V5PullRefreshRules.pageOffset(atThreshold + 200f, threshold) > further)
    }

    @Test
    fun `no pull for an upward, broken or zero input`() {
        assertEquals(0f, V5PullRefreshRules.pageOffset(-20f, threshold), 0f)
        assertEquals(0f, V5PullRefreshRules.pageOffset(Float.NaN, threshold), 0f)
        assertEquals(0f, V5PullRefreshRules.pageOffset(100f, 0f), 0f)
    }

    @Test
    fun `the reload is armed at the threshold and the shape forms by then`() {
        assertFalse(V5PullRefreshRules.armed(199f, threshold))
        assertTrue(V5PullRefreshRules.armed(200f, threshold))
        assertEquals(0.5f, V5PullRefreshRules.progress(100f, threshold), 0.001f)
        assertEquals(1f, V5PullRefreshRules.progress(400f, threshold), 0.001f)
        assertEquals(0f, V5PullRefreshRules.progress(100f, 0f), 0.001f)
    }

    @Test
    fun `the page waits low enough for the indicator under a tall status bar`() {
        val roomy = V5PullRefreshRules.holdOffset(200f, topInsetPx = 60f, indicatorPx = 100f, marginPx = 10f)
        val tall = V5PullRefreshRules.holdOffset(200f, topInsetPx = 140f, indicatorPx = 100f, marginPx = 10f)
        assertEquals(200f, roomy, 0.001f)
        assertEquals(260f, tall, 0.001f)
    }

    @Test
    fun `the indicator sits in the middle of the gap`() {
        // Gap from 60 (status bar) to 200 (page): its middle is 130, the indicator's top 130 - 50.
        assertEquals(80f, V5PullRefreshRules.indicatorTop(200f, topInsetPx = 60f, indicatorPx = 100f), 0.001f)
    }

    @Test
    fun `reduced motion tracks pull progress without moving page and clears on release cancel reset`() {
        val scope = CoroutineScope(Job())
        try {
            val haptics = mutableListOf<V5Haptic>()
            val state = V5PullRefreshState(scope, onHaptic = { haptics.add(it) })
            state.thresholdPx = threshold
            state.holdPx = threshold
            state.animated = false

            state.pull(200f)
            assertEquals(0f, state.offsetPx, 0f)
            assertEquals(200f, state.pullDistancePx, 0.001f)
            assertEquals(200f * V5Motion.PULL_RESISTANCE, state.effectivePullOffsetPx(animated = false), 0.001f)
            assertEquals(
                0.55f,
                V5PullRefreshRules.progress(state.effectivePullOffsetPx(animated = false), threshold),
                0.001f,
            )

            // Crossing threshold fires ThresholdReached haptic and clamps progress to 1f.
            state.pull(400f)
            assertEquals(0f, state.offsetPx, 0f)
            assertEquals(1f, V5PullRefreshRules.progress(state.effectivePullOffsetPx(animated = false), threshold), 0.001f)
            assertEquals(listOf(V5Haptic.ThresholdReached), haptics)

            state.cancel()
            assertEquals(0f, state.pullDistancePx, 0f)
            assertEquals(0f, state.effectivePullOffsetPx(animated = false), 0f)

            state.pull(100f)
            assertTrue(state.effectivePullOffsetPx(animated = false) > 0f)
            state.release()
            assertEquals(0f, state.pullDistancePx, 0f)
            assertFalse(state.refreshing)

            state.pull(100f)
            state.reset()
            assertEquals(0f, state.pullDistancePx, 0f)
            assertEquals(0f, state.offsetPx, 0f)
        } finally {
            scope.cancel()
        }
    }
}
