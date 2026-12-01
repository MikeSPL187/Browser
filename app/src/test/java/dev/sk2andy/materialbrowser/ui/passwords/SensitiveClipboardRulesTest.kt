package dev.sk2andy.materialbrowser.ui.passwords

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SensitiveClipboardRulesTest {
    @Test
    fun `expires at deadline or when elapsed clock moves backwards`() {
        val copiedAt = 10_000L
        val deadline = copiedAt + SensitiveClipboardRules.CLEAR_AFTER_MILLIS

        assertFalse(SensitiveClipboardRules.isExpired(copiedAt, deadline, nowMillis = copiedAt))
        assertFalse(SensitiveClipboardRules.isExpired(copiedAt, deadline, nowMillis = deadline - 1L))
        assertTrue(SensitiveClipboardRules.isExpired(copiedAt, deadline, nowMillis = deadline))
        assertTrue(SensitiveClipboardRules.isExpired(copiedAt, deadline, nowMillis = deadline + 5_000L))
        assertTrue(SensitiveClipboardRules.isExpired(copiedAt, deadline, nowMillis = copiedAt - 1L))
        assertFalse(SensitiveClipboardRules.isExpired(null, null, nowMillis = deadline))
    }

    @Test
    fun `clears only Vola clips or hidden background clip descriptions`() {
        assertTrue(SensitiveClipboardRules.shouldClear(SensitiveClipboardRules.LABEL))
        assertTrue(SensitiveClipboardRules.shouldClear(null))
        assertFalse(SensitiveClipboardRules.shouldClear("User note"))
    }
}
