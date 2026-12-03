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

    @Test
    fun `transient external flow store releases flow across configuration change via stable key`() {
        val gate = BrowsingHistoryExitGate()
        val survivingStore = TransientExternalFlowStore()
        assertTrue(gate.onActivityStarted())

        // Original Activity launches picker with key "transient_external_launcher_0".
        survivingStore.begin("transient_external_launcher_0", gate::beginTransientExternalFlow)
        // External picker covers Activity: clear-on-exit is suppressed.
        assertNull(gate.onActivityStopped(isChangingConfigurations = false, transferActive = false))

        // Recreated Activity's callback resolves the same key on the surviving ViewModel store.
        survivingStore.release("transient_external_launcher_0")

        // Next real exit triggers clear-on-exit (counter was not leaked!).
        assertTrue(gate.onActivityStarted())
        assertNotNull(gate.onActivityStopped(isChangingConfigurations = false, transferActive = false))
    }

    @Test
    fun `resume-scoped flow releases only after pause then resume and never clobbers replacement flow`() {
        val gate = BrowsingHistoryExitGate()
        val store = TransientExternalFlowStore()
        assertTrue(gate.onActivityStarted())

        // Simulate launching external Settings inside ActivityResultCallback (before onResume):
        // an immediate onHostResumed before onHostPaused must NOT prematurely release the flow.
        val (_, firstId) = store.beginUntilResume(gate::beginTransientExternalFlow)
        store.onHostResumed()
        assertNull(gate.onActivityStopped(isChangingConfigurations = false, transferActive = false))

        // Settings opens (host pauses), then user returns (host resumes) -> flow releases.
        assertTrue(gate.onActivityStarted())
        store.onHostPaused()
        store.onHostResumed()
        assertNotNull(gate.onActivityStopped(isChangingConfigurations = false, transferActive = false))

        // A stale flow id must never release a newer replacement flow with the same key.
        assertTrue(gate.onActivityStarted())
        val staleId = store.begin("role_key", gate::beginTransientExternalFlow)
        val activeId = store.begin("role_key", gate::beginTransientExternalFlow)
        store.releaseIfId("role_key", staleId)
        assertNull(gate.onActivityStopped(isChangingConfigurations = false, transferActive = false))

        store.releaseIfId("role_key", activeId)
        assertTrue(gate.onActivityStarted())
        assertNotNull(gate.onActivityStopped(isChangingConfigurations = false, transferActive = false))
        assertTrue(firstId > 0L)
    }

    @Test
    fun `vault external flow gate defers background lock during SAF picker`() {
        val gate = dev.sk2andy.materialbrowser.browser.credentials.vault.VaultExternalFlowGate()
        var deferredLocks = 0
        val endPicker = gate.beginExternalFlow { deferredLocks++ }

        assertFalse(gate.onAppBackgrounded())
        // Returning to app foreground clears deferred lock.
        gate.onAppForegrounded()
        endPicker()
        assertEquals(0, deferredLocks)

        // Backgrounding without an active external flow locks immediately.
        assertTrue(gate.onAppBackgrounded())

        // If external flow ends while still backgrounded, deferred lock check fires and locks once.
        val endSecond = gate.beginExternalFlow { deferredLocks++ }
        assertFalse(gate.onAppBackgrounded())
        endSecond()
        assertEquals(1, deferredLocks)
        assertTrue(gate.consumeDeferredLockIfStillBackgrounded())
        assertFalse(gate.consumeDeferredLockIfStillBackgrounded())

        // If onActivityResult ends flow before onStart/onAppForegrounded runs, foregrounding cancels lock.
        val endReturning = gate.beginExternalFlow { deferredLocks++ }
        assertFalse(gate.onAppBackgrounded())
        endReturning()
        assertEquals(2, deferredLocks)
        gate.onAppForegrounded()
        assertFalse(gate.consumeDeferredLockIfStillBackgrounded())

        // If a chained external flow begins before the posted check runs, lock waits until it finishes.
        val endFirstChained = gate.beginExternalFlow { deferredLocks++ }
        assertFalse(gate.onAppBackgrounded())
        endFirstChained()
        assertEquals(3, deferredLocks)
        val endSecondChained = gate.beginExternalFlow { deferredLocks++ }
        assertFalse(gate.consumeDeferredLockIfStillBackgrounded())
        endSecondChained()
        assertEquals(4, deferredLocks)
        assertTrue(gate.consumeDeferredLockIfStillBackgrounded())
    }
}
