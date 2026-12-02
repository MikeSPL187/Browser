package dev.sk2andy.materialbrowser.browser.sync.webdav

import dev.sk2andy.materialbrowser.browser.transfer.AndroidLocalTransferCrypto
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavSyncCrypto
import dev.sk2andy.materialbrowser.shared.sync.webdav.WebDavSyncFormat
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferCrypto
import dev.sk2andy.materialbrowser.sync.AndroidArgon2RecoveryKeyDeriver
import dev.sk2andy.materialbrowser.sync.SyncBase64
import dev.sk2andy.materialbrowser.sync.SyncRecoveryKdf

/**
 * [WebDavSyncCrypto] on the platform: the local transfer's `javax.crypto` primitives, HKDF-SHA-256
 * via HMAC-SHA-256 extract-and-expand, and Argon2id at the WebDAV sync's fixed cost.
 */
internal object AndroidWebDavSyncCrypto : WebDavSyncCrypto, LocalTransferCrypto by AndroidLocalTransferCrypto {
    private val deriver = AndroidArgon2RecoveryKeyDeriver()

    override fun argon2id(phrase: ByteArray, salt: ByteArray): ByteArray = deriver.derive(
        phrase,
        SyncRecoveryKdf(
            salt = SyncBase64.encode(salt),
            memoryKiB = WebDavSyncFormat.KDF_MEMORY_KIB,
            iterations = WebDavSyncFormat.KDF_ITERATIONS,
            parallelism = WebDavSyncFormat.KDF_PARALLELISM,
        ),
    )

    override fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray): ByteArray {
        val effectiveSalt = if (salt.isEmpty()) ByteArray(HMAC_SHA256_BYTES) else salt
        val prk = hmacSha256(effectiveSalt, ikm)
        return try {
            hmacSha256(prk, info + byteArrayOf(1))
        } finally {
            prk.fill(0)
        }
    }

    private const val HMAC_SHA256_BYTES = 32
}
