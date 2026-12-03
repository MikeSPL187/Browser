/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package dev.sk2andy.materialbrowser.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SnoozeWakeNotifierTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `wake token persists across simulated process death and rejects wrong or missing tokens`() {
        val dir = temporaryFolder.newFolder("no_backup")
        InternalActionTokenStore.clearCacheForTesting()

        val initialToken = InternalActionTokenStore.getOrCreate(dir, SnoozeWakeNotifier.TOKEN_FILE_NAME)
        assertEquals(InternalActionTokenStore.TOKEN_HEX_LENGTH, initialToken.length)
        assertTrue(File(dir, SnoozeWakeNotifier.TOKEN_FILE_NAME).isFile)

        // Simulate process death by clearing the in-memory cache.
        InternalActionTokenStore.clearCacheForTesting()
        val reloadedToken = InternalActionTokenStore.getOrCreate(dir, SnoozeWakeNotifier.TOKEN_FILE_NAME)
        assertEquals(initialToken, reloadedToken)

        assertTrue(SnoozeWakeNotifier.isAuthorizedWakeToken(initialToken, reloadedToken))
        assertFalse(SnoozeWakeNotifier.isAuthorizedWakeToken(null, reloadedToken))
        assertFalse(SnoozeWakeNotifier.isAuthorizedWakeToken("", reloadedToken))
        assertFalse(SnoozeWakeNotifier.isAuthorizedWakeToken("0".repeat(64), reloadedToken))
        assertFalse(SnoozeWakeNotifier.isAuthorizedWakeToken(initialToken, expectedToken = ""))
    }

    @Test
    fun `corrupt token file is replaced with a fresh valid token`() {
        val dir = temporaryFolder.newFolder("no_backup_corrupt")
        val file = File(dir, SnoozeWakeNotifier.TOKEN_FILE_NAME)
        file.writeText("not-a-valid-hex-token")
        InternalActionTokenStore.clearCacheForTesting()

        val regenerated = InternalActionTokenStore.getOrCreate(dir, SnoozeWakeNotifier.TOKEN_FILE_NAME)
        assertEquals(InternalActionTokenStore.TOKEN_HEX_LENGTH, regenerated.length)
        assertNotEquals("not-a-valid-hex-token", regenerated)
        assertEquals(regenerated, file.readText().trim())
    }
}
