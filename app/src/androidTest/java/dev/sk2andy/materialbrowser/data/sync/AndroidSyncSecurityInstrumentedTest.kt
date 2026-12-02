package dev.sk2andy.materialbrowser.data.sync

import dev.sk2andy.materialbrowser.sync.AndroidArgon2RecoveryKeyDeriver
import dev.sk2andy.materialbrowser.sync.SyncBase64
import dev.sk2andy.materialbrowser.sync.SyncMutationCodec
import dev.sk2andy.materialbrowser.sync.SyncPendingMutation
import dev.sk2andy.materialbrowser.sync.SyncRecoveryKdf
import java.security.KeyStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

@RunWith(AndroidJUnit4::class)
class AndroidSyncSecurityInstrumentedTest {
    @Before
    fun clearState() {
        deleteKey(TEST_KEY_ALIAS)
        deleteKey(TEST_OTHER_ALIAS)
    }

    @After
    fun cleanUp() {
        deleteKey(TEST_KEY_ALIAS)
        deleteKey(TEST_OTHER_ALIAS)
    }

    @Test
    fun argon2idMatchesExtensionRecoveryVector() {
        val passphrase = "interop passphrase".toByteArray()
        val result = AndroidArgon2RecoveryKeyDeriver().derive(
            passphrase,
            SyncRecoveryKdf(
                salt = SyncBase64.encode(ByteArray(16) { it.toByte() }),
                memoryKiB = 65_536,
                iterations = 3,
                parallelism = 4,
            ),
        )
        assertEquals(
            "d2797f27149b30db25bdac57fc9000814895efd14aa340505319c143b1e4c983",
            result.joinToString("") { "%02x".format(it) },
        )
        passphrase.fill(0)
        result.fill(0)
    }

    @Test
    fun keystoreCiphertextRoundTripsAndRejectsWrongKeyOrTampering() {
        val protector = AndroidSyncSecretProtector(TEST_KEY_ALIAS)
        val encrypted = protector.encrypt("secret".toByteArray(), "aad".toByteArray())
        assertEquals("secret", protector.decrypt(encrypted, "aad".toByteArray()).decodeToString())

        val wrong = AndroidSyncSecretProtector(TEST_OTHER_ALIAS)
        assertTrue(runCatching { wrong.decrypt(encrypted, "aad".toByteArray()) }.isFailure)
        assertTrue(runCatching { protector.decrypt(encrypted, "other-aad".toByteArray()) }.isFailure)

        val tampered = encrypted.copyOf()
        tampered[tampered.lastIndex / 2] = (tampered[tampered.lastIndex / 2].toInt() xor 1).toByte()
        assertTrue(runCatching { protector.decrypt(tampered, "aad".toByteArray()) }.isFailure)
    }

    @Test
    fun mutationEncodingMatchesJavaScriptOnAndroidRuntime() {
        val encoded = SyncMutationCodec.encode(
            SyncPendingMutation.Navigate(
                mutationId = "navigate-1",
                targetDeviceId = "target-1",
                candyId = "tab-1",
                title = "Candy/\n\"🍬",
                url = "https://example.com/path",
            ),
        )

        assertEquals(
            "{\"schemaVersion\":2,\"mutationId\":\"navigate-1\",\"targetDeviceId\":\"target-1\"," +
                "\"type\":\"navigate\",\"candyId\":\"tab-1\",\"title\":\"Candy/\\n\\\"🍬\"," +
                "\"url\":\"https://example.com/path\"}",
            encoded,
        )
    }

    private fun deleteKey(alias: String) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (store.containsAlias(alias)) store.deleteEntry(alias)
    }

    private companion object {
        const val TEST_KEY_ALIAS = "candy_sync_test_key"
        const val TEST_OTHER_ALIAS = "candy_sync_test_other_key"
    }
}
