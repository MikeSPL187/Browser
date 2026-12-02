/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package dev.sk2andy.materialbrowser.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenMediaRulesTest {
    @Test
    fun `private pages always redact notification titles`() {
        assertEquals(
            "Private page",
            ListenMediaRules.sanitizeNotificationTitle(
                title = "Confidential Medical Record",
                isPrivate = true,
                redactedTitle = "Private page",
            ),
        )
        assertEquals(
            "Public Article",
            ListenMediaRules.sanitizeNotificationTitle(
                title = "  Public Article  ",
                isPrivate = false,
                redactedTitle = "Private page",
            ),
        )
        assertEquals(
            "Private page",
            ListenMediaRules.sanitizeNotificationTitle(
                title = "   ",
                isPrivate = false,
                redactedTitle = "Private page",
            ),
        )
    }

    @Test
    fun `persisted speed normalizes to known speed steps or defaults to 1x`() {
        assertEquals(1.5f, ListenMediaRules.normalizePersistedSpeed(1.5f), 0.001f)
        assertEquals(1.2f, ListenMediaRules.normalizePersistedSpeed(1.21f), 0.001f)
        assertEquals(1f, ListenMediaRules.normalizePersistedSpeed(Float.NaN), 0.001f)
        assertEquals(1f, ListenMediaRules.normalizePersistedSpeed(-2f), 0.001f)
        assertEquals(1f, ListenMediaRules.normalizePersistedSpeed(5f), 0.001f)
    }

    @Test
    fun `seek by plus or minus 15 seconds advances and rewinds on word boundaries`() {
        val text = (1..200).joinToString(" ") { index -> "word$index" }
        val forward = ListenMediaRules.seekBySeconds(
            text = text,
            currentOffset = 0,
            deltaSeconds = ListenMediaRules.DEFAULT_SKIP_SECONDS,
            speed = 1f,
        )
        assertTrue(forward > 0)
        assertTrue(forward < text.length)
        assertTrue(forward == 0 || text[forward - 1].isWhitespace())

        val back = ListenMediaRules.seekBySeconds(
            text = text,
            currentOffset = forward,
            deltaSeconds = -ListenMediaRules.DEFAULT_SKIP_SECONDS,
            speed = 1f,
        )
        assertTrue(back < forward)
        assertEquals(0, ListenMediaRules.seekBySeconds(text, 5, -15, 1f))
        assertEquals(text.length, ListenMediaRules.seekBySeconds(text, text.length - 2, 15, 1f))
    }

    @Test
    fun `previous and next paragraph boundaries navigate cleanly`() {
        val p1 = "First paragraph with enough text to pass the rewind threshold cleanly."
        val p2 = "Second paragraph starts right after the blank line."
        val p3 = "Third and final paragraph."
        val text = "$p1\n\n$p2\n\n$p3"
        val p2Start = text.indexOf(p2)
        val p3Start = text.indexOf(p3)

        assertEquals(p2Start, ListenMediaRules.nextParagraphOffset(text, 0))
        assertEquals(p3Start, ListenMediaRules.nextParagraphOffset(text, p2Start))
        assertEquals(text.length, ListenMediaRules.nextParagraphOffset(text, p3Start))

        // Near the start of p2 -> jumps back to p1.
        assertEquals(0, ListenMediaRules.previousParagraphOffset(text, p2Start + 5))
        // Deep inside p2 -> rewinds to start of p2 first.
        assertEquals(p2Start, ListenMediaRules.previousParagraphOffset(text, p2Start + 35))
        assertEquals(0, ListenMediaRules.previousParagraphOffset(text, 0))
    }
}
