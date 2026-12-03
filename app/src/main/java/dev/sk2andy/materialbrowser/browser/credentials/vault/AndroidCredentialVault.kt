package dev.sk2andy.materialbrowser.browser.credentials.vault

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.security.keystore.UserNotAuthenticatedException
import android.util.AtomicFile
import dev.sk2andy.materialbrowser.data.writeSafely
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

/**
 * The Android side of the vault: the sealed file in `noBackupFilesDir` and the device key in
 * Android Keystore. `no_backup` is outside cloud backup and device-to-device transfer, and the
 * device key never leaves the hardware. Only Vola's own «Export all app data» carries the sealed
 * file to another phone, where the recovery phrase opens it and binds a new device key.
 */
internal object AndroidCredentialVault {
    private const val FILE_NAME = "credential_vault_v1.bin"
    private const val INDEX_FILE_NAME = "credential_index_v1.bin"

    @Volatile
    private var instance: LocalCredentialVault? = null

    /** The one vault of this app process: the engine and the Passwords screen share its open state. */
    fun get(context: Context): LocalCredentialVault {
        val appContext = context.applicationContext
        CredentialVaultScreenLock.ensureRegistered(appContext)
        CredentialVaultSession.ensureProcessObserverRegistered()
        return instance ?: synchronized(this) {
            instance ?: run {
                val directory = appContext.noBackupFilesDir
                val index = LoginIndex(AtomicFileVaultStorage(File(directory, INDEX_FILE_NAME)), KeystoreLoginIndexKey())
                // One thread keeps index writes in order; its Keystore key must never hold up an unlock.
                val indexWriter = Executors.newSingleThreadExecutor { task -> Thread(task, "vola-login-index").apply { isDaemon = true } }
                // The first read opens the index with its Keystore key: done here, off the main thread, so
                // the sign-in sheet's hints (asked on the main thread) come from memory.
                indexWriter.execute { index.hints() }
                LocalCredentialVault(
                    storage = AtomicFileVaultStorage(File(directory, FILE_NAME)),
                    index = index,
                    indexWriter = indexWriter,
                )
            }.also { instance = it }
        }
    }

    fun wordlist(context: Context): RecoveryWordlist? = runCatching {
        context.assets.open(RecoveryWordlist.ASSET).use { it.readBytes() }
    }.getOrNull()?.let(RecoveryWordlist::from)
}

internal class AtomicFileVaultStorage(file: File) : VaultStorage {
    private val file = AtomicFile(file)

    override fun exists(): Boolean = file.baseFile.exists()

    override fun read(): ByteArray? = try {
        // Never read more than a vault can be: a planted huge file must not exhaust memory.
        file.openRead().use { input -> input.readAtMost(VaultEnvelope.MAX_FILE_BYTES) }
    } catch (_: IOException) {
        null
    }

    override fun write(bytes: ByteArray): Boolean = file.writeSafely { output -> output.write(bytes) }

    override fun delete(): Boolean {
        file.delete()
        return !file.baseFile.exists()
    }
}

private fun InputStream.readAtMost(limit: Int): ByteArray? {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8_192)
    while (true) {
        val read = read(buffer)
        if (read < 0) return output.toByteArray()
        if (output.size() + read > limit) return null
        output.write(buffer, 0, read)
    }
}

/**
 * The device's way in: an AES-256-GCM key in Android Keystore (StrongBox when the phone has one)
 * that works only on an unlocked device and for [AUTH_WINDOW_SECONDS] after the user confirms
 * with strong biometrics or the screen lock. Enrolling a new fingerprint does not destroy it: the
 * screen lock opens it as well, so a new fingerprint grants nothing the PIN did not.
 */
internal class KeystoreVaultKeyWrapper(
    private val alias: String = ALIAS,
) : VaultKeyWrapper {
    override val slotType: Int = VaultSlotType.DEVICE

    override fun wrap(vaultKey: ByteArray): VaultKeyOutcome<ByteArray> = withCipher { cipher ->
        cipher.init(Cipher.ENCRYPT_MODE, key(createIfMissing = true) ?: return@withCipher VaultKeyOutcome.Refused)
        cipher.updateAAD(AAD)
        VaultKeyOutcome.Done(cipher.iv + cipher.doFinal(vaultKey))
    }

    override fun unwrap(payload: ByteArray): VaultKeyOutcome<ByteArray> = withCipher { cipher ->
        if (payload.size != VaultCrypto.NONCE_BYTES + VaultCrypto.KEY_BYTES + VaultCrypto.TAG_BYTES) {
            return@withCipher VaultKeyOutcome.Refused
        }
        val key = key(createIfMissing = false) ?: return@withCipher VaultKeyOutcome.Refused
        cipher.init(
            Cipher.DECRYPT_MODE,
            key,
            GCMParameterSpec(VaultCrypto.TAG_BYTES * 8, payload, 0, VaultCrypto.NONCE_BYTES),
        )
        cipher.updateAAD(AAD)
        VaultKeyOutcome.Done(cipher.doFinal(payload, VaultCrypto.NONCE_BYTES, payload.size - VaultCrypto.NONCE_BYTES))
    }

    /** Drops the device key, for when the vault itself is erased. */
    fun deleteKey() {
        runCatching { keyStore().deleteEntry(alias) }
    }

    /**
     * Whether the stored Keystore key permits [KeyProperties.AUTH_BIOMETRIC_STRONG] authentication.
     * Returns `false` for [KeyProperties.AUTH_DEVICE_CREDENTIAL]-only keys (or when missing /
     * uninspectable), preventing biometric prompts that cannot authorize this key.
     */
    fun allowsStrongBiometricAuth(): Boolean = try {
        val secretKey = key(createIfMissing = false) ?: return false
        val factory = SecretKeyFactory.getInstance(secretKey.algorithm, KEYSTORE)
        val keyInfo = factory.getKeySpec(secretKey, KeyInfo::class.java) as? KeyInfo ?: return false
        (keyInfo.userAuthenticationType and KeyProperties.AUTH_BIOMETRIC_STRONG) != 0
    } catch (_: GeneralSecurityException) {
        false
    } catch (_: IOException) {
        false
    } catch (_: ProviderException) {
        false
    } catch (_: IllegalStateException) {
        false
    }

    private inline fun withCipher(block: (Cipher) -> VaultKeyOutcome<ByteArray>): VaultKeyOutcome<ByteArray> = try {
        block(Cipher.getInstance(TRANSFORMATION))
    } catch (_: UserNotAuthenticatedException) {
        VaultKeyOutcome.NeedsAuthentication
    } catch (_: KeyPermanentlyInvalidatedException) {
        // The screen lock was removed: the key is gone for good and only the recovery phrase opens the vault.
        VaultKeyOutcome.Refused
    } catch (_: GeneralSecurityException) {
        VaultKeyOutcome.Refused
    } catch (_: ProviderException) {
        VaultKeyOutcome.Refused
    } catch (_: IllegalStateException) {
        // Keystore refuses auth-bound keys while the device has no secure screen lock.
        VaultKeyOutcome.Refused
    }

    private fun key(createIfMissing: Boolean): SecretKey? {
        (keyStore().getKey(alias, null) as? SecretKey)?.let { return it }
        if (!createIfMissing) return null
        return try {
            generate(strongBox = true)
        } catch (_: StrongBoxUnavailableException) {
            generate(strongBox = false)
        }
    }

    private fun generate(strongBox: Boolean): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(VaultCrypto.KEY_BYTES * 8)
                .setRandomizedEncryptionRequired(true)
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(
                    AUTH_WINDOW_SECONDS,
                    KeyProperties.AUTH_DEVICE_CREDENTIAL,
                )
                .setInvalidatedByBiometricEnrollment(false)
                .setUnlockedDeviceRequired(true)
                .setIsStrongBoxBacked(strongBox)
                .build(),
        )
        return generator.generateKey()
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    internal companion object {
        const val ALIAS = "vola_credential_vault_v1"
        const val AUTH_WINDOW_SECONDS = 30
        private const val KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private val AAD = "vola-vault/device-slot/v1".toByteArray(Charsets.US_ASCII)
    }
}

/**
 * Strong Biometric slot wrapper bound to a per-operation [BiometricPrompt.CryptoObject] (`timeout = 0`,
 * `AUTH_BIOMETRIC_STRONG`, `setInvalidatedByBiometricEnrollment(true)`).
 */
internal class KeystoreBiometricKeyWrapper(
    private val authenticatedCipher: Cipher? = null,
    private val alias: String = ALIAS,
) : VaultKeyWrapper {
    override val slotType: Int = VaultSlotType.BIOMETRIC

    sealed interface CipherPrep {
        data class Ready(val cipher: Cipher) : CipherPrep
        data object Invalidated : CipherPrep
        data object Unavailable : CipherPrep
    }

    fun prepareEncryptCipher(): CipherPrep = try {
        val secretKey = key(createIfMissing = true) ?: return CipherPrep.Unavailable
        val cipher = Cipher.getInstance(TRANSFORMATION)
        try {
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            CipherPrep.Ready(cipher)
        } catch (_: KeyPermanentlyInvalidatedException) {
            deleteKey()
            val freshKey = key(createIfMissing = true) ?: return CipherPrep.Invalidated
            val freshCipher = Cipher.getInstance(TRANSFORMATION)
            freshCipher.init(Cipher.ENCRYPT_MODE, freshKey)
            CipherPrep.Ready(freshCipher)
        }
    } catch (_: KeyPermanentlyInvalidatedException) {
        CipherPrep.Invalidated
    } catch (_: GeneralSecurityException) {
        CipherPrep.Unavailable
    } catch (_: ProviderException) {
        CipherPrep.Unavailable
    } catch (_: IllegalStateException) {
        CipherPrep.Unavailable
    }

    fun prepareDecryptCipher(slotPayload: ByteArray): CipherPrep {
        if (slotPayload.size != VaultCrypto.NONCE_BYTES + VaultCrypto.KEY_BYTES + VaultCrypto.TAG_BYTES) {
            return CipherPrep.Unavailable
        }
        return try {
            val secretKey = key(createIfMissing = false) ?: return CipherPrep.Invalidated
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                secretKey,
                GCMParameterSpec(VaultCrypto.TAG_BYTES * 8, slotPayload, 0, VaultCrypto.NONCE_BYTES),
            )
            CipherPrep.Ready(cipher)
        } catch (_: KeyPermanentlyInvalidatedException) {
            CipherPrep.Invalidated
        } catch (_: GeneralSecurityException) {
            CipherPrep.Unavailable
        } catch (_: ProviderException) {
            CipherPrep.Unavailable
        } catch (_: IllegalStateException) {
            CipherPrep.Unavailable
        }
    }

    override fun wrap(vaultKey: ByteArray): VaultKeyOutcome<ByteArray> {
        val cipher = authenticatedCipher ?: return VaultKeyOutcome.NeedsAuthentication
        return try {
            cipher.updateAAD(AAD)
            VaultKeyOutcome.Done(cipher.iv + cipher.doFinal(vaultKey))
        } catch (_: GeneralSecurityException) {
            VaultKeyOutcome.Refused
        } catch (_: ProviderException) {
            VaultKeyOutcome.Refused
        } catch (_: IllegalStateException) {
            VaultKeyOutcome.Refused
        }
    }

    override fun unwrap(payload: ByteArray): VaultKeyOutcome<ByteArray> {
        val cipher = authenticatedCipher ?: return VaultKeyOutcome.NeedsAuthentication
        if (payload.size != VaultCrypto.NONCE_BYTES + VaultCrypto.KEY_BYTES + VaultCrypto.TAG_BYTES) {
            return VaultKeyOutcome.Refused
        }
        return try {
            cipher.updateAAD(AAD)
            VaultKeyOutcome.Done(
                cipher.doFinal(payload, VaultCrypto.NONCE_BYTES, payload.size - VaultCrypto.NONCE_BYTES),
            )
        } catch (_: GeneralSecurityException) {
            VaultKeyOutcome.Refused
        } catch (_: ProviderException) {
            VaultKeyOutcome.Refused
        } catch (_: IllegalStateException) {
            VaultKeyOutcome.Refused
        }
    }

    fun deleteKey() {
        runCatching { keyStore().deleteEntry(alias) }
    }

    private fun key(createIfMissing: Boolean): SecretKey? {
        (keyStore().getKey(alias, null) as? SecretKey)?.let { return it }
        if (!createIfMissing) return null
        return try {
            generate(strongBox = true)
        } catch (_: StrongBoxUnavailableException) {
            generate(strongBox = false)
        }
    }

    private fun generate(strongBox: Boolean): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(VaultCrypto.KEY_BYTES * 8)
                .setRandomizedEncryptionRequired(true)
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                .setInvalidatedByBiometricEnrollment(true)
                .setUnlockedDeviceRequired(true)
                .setIsStrongBoxBacked(strongBox)
                .build(),
        )
        return generator.generateKey()
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    internal companion object {
        const val ALIAS = "vola_credential_vault_biometric_v1"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private val AAD = "vola-vault/biometric-slot/v1".toByteArray(Charsets.US_ASCII)
    }
}
