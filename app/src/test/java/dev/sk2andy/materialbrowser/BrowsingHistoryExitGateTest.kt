package dev.sk2andy.materialbrowser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowsingHistoryExitGateTest {
    @Test
    fun `clears on normal background exit and invalidates generation on return`() {
        val gate = BrowsingHistoryExitGate()
        assertTrue(gate.onActivityStarted())

        val stoppedGeneration = gate.onActivityStopped(
            isChangingConfigurations = false,
            transferActive = false,
        )
        assertNotNull(stoppedGeneration)
        assertTrue(gate.isGenerationCurrent(stoppedGeneration!!))

        assertTrue(gate.onActivityStarted())
        assertFalse(gate.isGenerationCurrent(stoppedGeneration))
    }

    @Test
    fun `suppresses clear on exit during transient external flows`() {
        val gate = BrowsingHistoryExitGate()
        assertTrue(gate.onActivityStarted())

        val endPickerFlow = gate.beginTransientExternalFlow()
        assertNull(
            gate.onActivityStopped(
                isChangingConfigurations = false,
                transferActive = false,
            ),
        )

        // Idempotent double-release must not underflow the counter.
        endPickerFlow()
        endPickerFlow()

        assertTrue(gate.onActivityStarted())
        val normalExitGeneration = gate.onActivityStopped(
            isChangingConfigurations = false,
            transferActive = false,
        )
        assertNotNull(normalExitGeneration)
    }

    @Test
    fun `suppresses clear on exit during data transfer or configuration change or in-app activity`() {
        val gate = BrowsingHistoryExitGate()
        assertTrue(gate.onActivityStarted())
        assertFalse(gate.onActivityStarted()) // Second in-app activity (e.g. HistoryActivity)

        assertNull(
            gate.onActivityStopped(
                isChangingConfigurations = false,
                transferActive = false,
            ),
        )
        assertNull(
            gate.onActivityStopped(
                isChangingConfigurations = true,
                transferActive = false,
            ),
        )

        assertTrue(gate.onActivityStarted())
        assertNull(
            gate.onActivityStopped(
                isChangingConfigurations = false,
                transferActive = true,
            ),
        )

        assertTrue(gate.onActivityStarted())
        val exitGen = gate.onActivityStopped(
            isChangingConfigurations = false,
            transferActive = false,
        )
        assertEquals(3L, exitGen)
    }
}
