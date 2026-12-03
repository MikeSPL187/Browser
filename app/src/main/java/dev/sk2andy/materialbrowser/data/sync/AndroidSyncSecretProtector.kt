package dev.sk2andy.materialbrowser.data.sync

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dev.sk2andy.materialbrowser.sync.SyncBase64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

class AndroidSyncSecretProtector(
    private val alias: String = "candy_sync_local_v1",
) {
    fun encrypt(plaintext: ByteArray, aad: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(aad)
        return JSONObject()
            .put("cryptoVersion", 1)
            .put("nonce", SyncBase64.encode(cipher.iv))
            .put("ciphertext", SyncBase64.encode(cipher.doFinal(plaintext)))
            .toString()
            .toByteArray(Charsets.UTF_8)
    }

    fun decrypt(envelope: ByteArray, aad: ByteArray): ByteArray {
        val value = JSONObject(envelope.toString(Charsets.UTF_8))
        require(value.keys().asSequence().toSet() == setOf("cryptoVersion", "nonce", "ciphertext"))
        require(value.getInt("cryptoVersion") == 1)
        val nonce = SyncBase64.decode(value.getString("nonce"), expectedBytes = 12)
        val ciphertext = SyncBase64.decode(
            value.getString("ciphertext"),
            maxBytes = MAX_PLAINTEXT_BYTES + GCM_TAG_BYTES,
        )
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext)
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return synchronized(KEY_GENERATION_LOCK) {
            val lockedStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (lockedStore.getKey(alias, null) as? SecretKey)?.let { return@synchronized it }
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(
                KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(true)
                    .build(),
            )
            generator.generateKey()
        }
    }

    companion object {
        private val KEY_GENERATION_LOCK = Any()
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BYTES = 16
        private const val NONCE_BYTES = 12

        /** The largest plaintext any store saves (the cache's); a vault is much smaller. */
        private const val MAX_PLAINTEXT_BYTES = 8 * 1_024 * 1_024

        /** Room for the JSON keys, quotes and the version around the two Base64 values. */
        private const val ENVELOPE_JSON_BYTES = 128

        /**
         * The size of the envelope [encrypt] writes for at most [maxPlaintextBytes]: Base64 grows
         * the ciphertext and its tag by a third, so a store must not read with its plaintext limit.
         */
        fun maxEnvelopeBytes(maxPlaintextBytes: Int): Int =
            base64Length(maxPlaintextBytes + GCM_TAG_BYTES) + base64Length(NONCE_BYTES) +
                ENVELOPE_JSON_BYTES

        private fun base64Length(bytes: Int): Int = (bytes + 2) / 3 * 4
    }
}
