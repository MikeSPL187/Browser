package dev.sk2andy.materialbrowser.browser.sync.webdav

import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavBookmarkEntry
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavDeviceRecord
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavSyncFormat
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavSyncHeader
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferTab
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AndroidWebDavSyncCryptoTest {
    @Test
    fun hkdfSha256MatchesRfc5869TestCase1FirstBlock() {
        val ikm = ByteArray(22) { 0x0b }
        val salt = ByteArray(13) { it.toByte() }
        val info = ByteArray(10) { (0xf0 + it).toByte() }

        val derived = AndroidWebDavSyncCrypto.hkdfSha256(ikm, salt, info)

        assertEquals(
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf",
            derived.joinToString("") { "%02x".format(it) },
        )
    }

    @Test
    fun hkdfSha256HandlesEmptySaltAndPerDeviceDomainSeparation() {
        val vaultKey = ByteArray(WebDavSyncFormat.KEY_BYTES) { (it + 1).toByte() }
        val spaceId = ByteArray(WebDavSyncFormat.SPACE_BYTES) { (it + 0x10).toByte() }
        val salt = ByteArray(WebDavSyncFormat.SALT_BYTES) { (it + 0x20).toByte() }
        val header = WebDavSyncHeader(
            spaceId = spaceId,
            salt = salt,
            checkNonce = ByteArray(12) { 1 },
            checkCiphertext = ByteArray(32) { 2 },
            version = WebDavSyncFormat.VERSION,
            keyEpoch = 1,
            wrappedKeyNonce = ByteArray(12) { 3 },
            wrappedKeyCiphertext = ByteArray(48) { 4 },
        )
        val deviceA = "A".repeat(22)
        val deviceB = "B".repeat(22)
        val record = WebDavDeviceRecord(
            deviceId = deviceA,
            name = "Phone",
            sequence = 1L,
            updatedAtMillis = 1_800_000_000_000L,
            tabs = listOf(LocalTransferTab("https://example.com/", "Example")),
            bookmarks = mapOf(
                WebDavBookmarkEntry("https://example.org/", "Example", "", 10L, modifiedLogical = 1, modifiedByDeviceId = deviceA)
                    .let { it.key to it },
            ),
        )

        val sealed = WebDavSyncFormat.sealRecord(record, header, vaultKey, AndroidWebDavSyncCrypto)
        assertEquals(record, WebDavSyncFormat.openRecord(sealed, deviceA, header, vaultKey, AndroidWebDavSyncCrypto))
        assertNull(WebDavSyncFormat.openRecord(sealed, deviceB, header, vaultKey, AndroidWebDavSyncCrypto))
        assertNull(WebDavSyncFormat.openRecord(sealed, deviceA, header.copy(keyEpoch = 2), vaultKey, AndroidWebDavSyncCrypto))

        val emptySaltA = AndroidWebDavSyncCrypto.hkdfSha256(vaultKey, ByteArray(0), "a".encodeToByteArray())
        val zeroSaltA = AndroidWebDavSyncCrypto.hkdfSha256(vaultKey, ByteArray(32), "a".encodeToByteArray())
        val emptySaltB = AndroidWebDavSyncCrypto.hkdfSha256(vaultKey, ByteArray(0), "b".encodeToByteArray())
        assertArrayEquals(zeroSaltA, emptySaltA)
        assertFalse(emptySaltA.contentEquals(emptySaltB))
        assertNotNull(WebDavSyncWorker.UNIQUE_WORK_NAME)
    }
}
