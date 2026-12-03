/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.sk2andy.materialbrowser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppDataTransferHandoverStateTest {
    @Test
    fun `destroy before handoff releases pending lock token and allows normal teardown`() {
        val state = AppDataTransferHandoverState()
        val released = mutableListOf<String>()

        state.beginHandover("lock-token-1")
        assertTrue(state.active)

        val skipNormalDestroy = state.onHostDestroy { released += it }

        assertFalse(skipNormalDestroy)
        assertFalse(state.active)
        assertEquals(listOf("lock-token-1"), released)

        // Subsequent late callback cancel is idempotent and does not double-release.
        state.cancelHandover { released += it }
        assertEquals(listOf("lock-token-1"), released)
    }

    @Test
    fun `destroy after startActivity handoff skips normal teardown without releasing lock`() {
        val state = AppDataTransferHandoverState()
        val released = mutableListOf<String>()

        state.beginHandover("lock-token-2")
        state.markHandedOff()

        val skipNormalDestroy = state.onHostDestroy { released += it }

        assertTrue(skipNormalDestroy)
        assertTrue(state.active)
        assertTrue(released.isEmpty())
    }

    @Test
    fun `yielded handover skips normal teardown without releasing lock`() {
        val state = AppDataTransferHandoverState()
        val released = mutableListOf<String>()

        state.markYieldedHandover()

        assertTrue(state.onHostDestroy { released += it })
        assertTrue(released.isEmpty())
    }
}
