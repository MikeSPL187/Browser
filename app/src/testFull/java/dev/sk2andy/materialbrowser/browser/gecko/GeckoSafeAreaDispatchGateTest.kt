package dev.sk2andy.materialbrowser.browser.gecko

import dev.sk2andy.materialbrowser.browser.engine.GeckoViewInsets
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeckoSafeAreaDispatchGateTest {
    @Test
    fun `identical consecutive insets are deduplicated until changed or reset`() {
        val gate = GeckoSafeAreaDispatchGate()
        val initial = GeckoViewInsets(left = 0, top = 72, right = 0, bottom = 48)
        val updated = GeckoViewInsets(left = 0, top = 72, right = 0, bottom = 0)

        assertTrue(gate.shouldDispatch(initial))
        assertFalse(gate.shouldDispatch(initial))
        assertFalse(gate.shouldDispatch(initial.copy()))

        assertTrue(gate.shouldDispatch(updated))
        assertFalse(gate.shouldDispatch(updated))

        gate.reset()
        assertTrue(gate.shouldDispatch(updated))
        assertFalse(gate.shouldDispatch(updated))
    }
}
