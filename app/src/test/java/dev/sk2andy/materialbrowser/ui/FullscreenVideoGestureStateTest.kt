package dev.sk2andy.materialbrowser.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class FullscreenVideoGestureStateTest {
    private lateinit var scope: CoroutineScope
    private val pendingDelays = ArrayDeque<Pair<Long, CompletableDeferred<Unit>>>()

    @Before
    fun setUp() {
        pendingDelays.clear()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        pendingDelays.clear()
        scope.cancel()
    }

    private fun fireNextDelay(): Long {
        val (millis, deferred) = pendingDelays.removeFirst()
        deferred.complete(Unit)
        return millis
    }

    @Test
    fun `dismiss rubberband confirms only outward threshold entry`() {
        var rubberbandStarts = 0
        var rubberbandStops = 0
        var confirms = 0
        val state = gestureState(
            haptics = FullscreenVideoGestureHaptics(
                startRubberband = { rubberbandStarts++ },
                stopRubberband = { rubberbandStops++ },
                confirm = { confirms++ },
                levelTick = {},
            ),
        )

        state.setEnabled(true)
        state.begin(pointerX = 500f, width = 1_000f, height = 1_000f)
        state.drag(100f)
        state.drag(31f)
        state.drag(-2f)

        assertEquals(1, confirms)
        assertEquals(2, rubberbandStarts)
        assertEquals(1, rubberbandStops)

        state.setEnabled(false)
        assertEquals(2, rubberbandStops)
    }

    @Test
    fun `rubberband haptic stops deterministically after idle timeout`() {
        var rubberbandStarts = 0
        var rubberbandStops = 0
        val state = gestureState(
            haptics = FullscreenVideoGestureHaptics(
                startRubberband = { rubberbandStarts++ },
                stopRubberband = { rubberbandStops++ },
                confirm = {},
                levelTick = {},
            ),
        )

        state.setEnabled(true)
        state.begin(pointerX = 500f, width = 1_000f, height = 1_000f)
        state.drag(100f)

        assertEquals(1, rubberbandStarts)
        assertEquals(0, rubberbandStops)
        assertEquals(90L, fireNextDelay())
        assertEquals(1, rubberbandStops)
    }

    @Test
    fun `level ticks deduplicate steps and strengthen with applied level`() {
        val strengths = mutableListOf<Float>()
        var brightness = 0.2f
        val state = gestureState(
            currentBrightness = { brightness },
            setBrightness = { requested ->
                brightness = requested
                brightness
            },
            haptics = FullscreenVideoGestureHaptics(
                startRubberband = {},
                stopRubberband = {},
                confirm = {},
                levelTick = strengths::add,
            ),
        )

        state.setEnabled(true)
        state.begin(pointerX = 100f, width = 1_000f, height = 1_000f)
        state.drag(-100f)
        state.drag(0f)
        state.drag(-200f)

        assertEquals(2, strengths.size)
        assertTrue(strengths[1] > strengths[0])
    }

    @Test
    fun `new side gesture clears interrupted dismiss transform`() {
        val state = gestureState()

        state.setEnabled(true)
        state.begin(pointerX = 500f, width = 1_000f, height = 1_000f)
        state.drag(100f)
        assertTrue(state.dismissOffsetPx > 0f)

        state.begin(pointerX = 100f, width = 1_000f, height = 1_000f)

        assertEquals(0f, state.dismissOffsetPx)
    }

    private fun gestureState(
        currentBrightness: () -> Float = { 0.5f },
        setBrightness: (Float) -> Float = { it },
        haptics: FullscreenVideoGestureHaptics = FullscreenVideoGestureHaptics(
            startRubberband = {},
            stopRubberband = {},
            confirm = {},
            levelTick = {},
        ),
    ): FullscreenVideoGestureState = FullscreenVideoGestureState(
        scope = scope,
        currentBrightness = currentBrightness,
        setBrightness = setBrightness,
        currentVolume = { 0.5f },
        setVolume = { it },
        dismissFullscreen = {},
        haptics = haptics,
        delayMillis = { millis ->
            val gate = CompletableDeferred<Unit>()
            pendingDelays.addLast(millis to gate)
            gate.await()
        },
    )
}
