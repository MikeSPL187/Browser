package dev.sk2andy.materialbrowser.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TabCrashStateTest {
    @Test
    fun `crash state is isolated per tab and clears once`() {
        val state = TabCrashState()

        state.markCrashed("tab-1")
        assertTrue(state.isCrashed("tab-1"))
        assertFalse(state.isCrashed("tab-2"))

        assertTrue(state.clear("tab-1"))
        assertFalse(state.isCrashed("tab-1"))
        assertFalse(state.clear("tab-1"))
    }

    @Test
    fun `clearAll removes every crashed tab`() {
        val state = TabCrashState()
        state.markCrashed("tab-1")
        state.markCrashed("tab-2")

        state.clearAll()

        assertFalse(state.isCrashed("tab-1"))
        assertFalse(state.isCrashed("tab-2"))
    }
}
