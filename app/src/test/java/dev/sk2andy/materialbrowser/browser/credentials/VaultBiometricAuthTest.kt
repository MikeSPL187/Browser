package dev.sk2andy.materialbrowser.browser.credentials

import dev.sk2andy.materialbrowser.browser.credentials.vault.KeystoreBiometricKeyWrapper
import dev.sk2andy.materialbrowser.browser.credentials.vault.VaultCrypto
import dev.sk2andy.materialbrowser.browser.credentials.vault.VaultKeyOutcome
import dev.sk2andy.materialbrowser.browser.credentials.vault.VaultOpenResult
import dev.sk2andy.materialbrowser.browser.credentials.vault.VaultSlotType
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultBiometricAuthTest {
    @Test
    fun `planCreate selects BiometricCrypto with DeviceCredential fallback when strong biometric available`() {
        assertEquals(
            VaultCreatePlan.Prompt(
                primary = VaultAuthMode.BiometricCrypto,
                fallback = VaultAuthMode.DeviceCredentialOnly,
            ),
            VaultAuthPlanner.planCreate(strongBiometricAvailable = true, deviceCredentialAvailable = true),
        )
        assertEquals(
            VaultCreatePlan.Prompt(
                primary = VaultAuthMode.BiometricCrypto,
                fallback = null,
            ),
            VaultAuthPlanner.planCreate(strongBiometricAvailable = true, deviceCredentialAvailable = false),
        )
        assertEquals(
            VaultCreatePlan.Prompt(
                primary = VaultAuthMode.DeviceCredentialOnly,
                fallback = null,
            ),
            VaultAuthPlanner.planCreate(strongBiometricAvailable = false, deviceCredentialAvailable = true),
        )
        assertEquals(
            VaultCreatePlan.Unavailable,
            VaultAuthPlanner.planCreate(strongBiometricAvailable = false, deviceCredentialAvailable = false),
        )
    }

    @Test
    fun `planUnlock handles biometric, fallback, legacy upgraded v0_5_0, and invalidated recovery cases`() {
        // New vault with both BIOMETRIC and DEVICE slots, biometrics available -> BiometricCrypto + Device fallback
        assertEquals(
            VaultUnlockPlan.Prompt(
                primary = VaultAuthMode.BiometricCrypto,
                fallback = VaultAuthMode.DeviceCredentialOnly,
            ),
            VaultAuthPlanner.planUnlock(
                slotTypes = setOf(VaultSlotType.BIOMETRIC, VaultSlotType.DEVICE, VaultSlotType.RECOVERY_PHRASE),
                strongBiometricAvailable = true,
                deviceCredentialAvailable = true,
            ),
        )

        // Biometric-only vault (e.g. device credential not enrolled or rebind) -> BiometricCrypto with null fallback
        assertEquals(
            VaultUnlockPlan.Prompt(
                primary = VaultAuthMode.BiometricCrypto,
                fallback = null,
            ),
            VaultAuthPlanner.planUnlock(
                slotTypes = setOf(VaultSlotType.BIOMETRIC, VaultSlotType.RECOVERY_PHRASE),
                strongBiometricAvailable = true,
                deviceCredentialAvailable = true,
            ),
        )

        // Biometric + Device vault after user removed fingerprints -> DeviceCredentialOnly
        assertEquals(
            VaultUnlockPlan.Prompt(
                primary = VaultAuthMode.DeviceCredentialOnly,
                fallback = null,
            ),
            VaultAuthPlanner.planUnlock(
                slotTypes = setOf(VaultSlotType.BIOMETRIC, VaultSlotType.DEVICE, VaultSlotType.RECOVERY_PHRASE),
                strongBiometricAvailable = false,
                deviceCredentialAvailable = true,
            ),
        )

        // Biometric-only vault after user removed fingerprints -> Unavailable (triggers deviceKeyLost recovery)
        assertEquals(
            VaultUnlockPlan.Unavailable,
            VaultAuthPlanner.planUnlock(
                slotTypes = setOf(VaultSlotType.BIOMETRIC, VaultSlotType.RECOVERY_PHRASE),
                strongBiometricAvailable = false,
                deviceCredentialAvailable = true,
            ),
        )

        // Upgraded v0.5.0 vault (DEVICE slot without BIOMETRIC slot) -> LegacyBiometricOrDevice
        assertEquals(
            VaultUnlockPlan.Prompt(
                primary = VaultAuthMode.LegacyBiometricOrDevice,
                fallback = null,
            ),
            VaultAuthPlanner.planUnlock(
                slotTypes = setOf(VaultSlotType.DEVICE, VaultSlotType.RECOVERY_PHRASE),
                strongBiometricAvailable = true,
                deviceCredentialAvailable = true,
            ),
        )
        assertEquals(
            VaultUnlockPlan.Prompt(
                primary = VaultAuthMode.LegacyBiometricOrDevice,
                fallback = null,
            ),
            VaultAuthPlanner.planUnlock(
                slotTypes = setOf(VaultSlotType.DEVICE, VaultSlotType.RECOVERY_PHRASE),
                strongBiometricAvailable = false,
                deviceCredentialAvailable = true,
            ),
        )

        // No screen lock / biometrics at all or recovery-only vault -> Unavailable
        assertEquals(
            VaultUnlockPlan.Unavailable,
            VaultAuthPlanner.planUnlock(
                slotTypes = setOf(VaultSlotType.DEVICE, VaultSlotType.RECOVERY_PHRASE),
                strongBiometricAvailable = false,
                deviceCredentialAvailable = false,
            ),
        )
        assertEquals(
            VaultUnlockPlan.Unavailable,
            VaultAuthPlanner.planUnlock(
                slotTypes = setOf(VaultSlotType.RECOVERY_PHRASE),
                strongBiometricAvailable = true,
                deviceCredentialAvailable = true,
            ),
        )
    }

    @Test
    fun `keystore biometric key wrapper requires authenticated cipher and round-trips with aes-gcm cipher`() {
        val vaultKey = ByteArray(VaultCrypto.KEY_BYTES) { (it + 1).toByte() }
        val unauthenticated = KeystoreBiometricKeyWrapper()
        assertEquals(VaultSlotType.BIOMETRIC, unauthenticated.slotType)
        assertEquals(VaultKeyOutcome.NeedsAuthentication, unauthenticated.wrap(vaultKey))
        assertEquals(
            VaultKeyOutcome.NeedsAuthentication,
            unauthenticated.unwrap(ByteArray(VaultCrypto.NONCE_BYTES + VaultCrypto.KEY_BYTES + VaultCrypto.TAG_BYTES)),
        )
        assertEquals(
            KeystoreBiometricKeyWrapper.CipherPrep.Unavailable,
            unauthenticated.prepareDecryptCipher(byteArrayOf(1, 2, 3)),
        )

        val secretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val encCipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, secretKey)
        }
        val wrapped = KeystoreBiometricKeyWrapper(encCipher).wrap(vaultKey)
        assertTrue(wrapped is VaultKeyOutcome.Done)
        val payload = (wrapped as VaultKeyOutcome.Done).value
        assertEquals(VaultCrypto.NONCE_BYTES + VaultCrypto.KEY_BYTES + VaultCrypto.TAG_BYTES, payload.size)

        val decCipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(
                Cipher.DECRYPT_MODE,
                secretKey,
                GCMParameterSpec(VaultCrypto.TAG_BYTES * 8, payload, 0, VaultCrypto.NONCE_BYTES),
            )
        }
        val unwrapped = KeystoreBiometricKeyWrapper(decCipher).unwrap(payload)
        assertTrue(unwrapped is VaultKeyOutcome.Done)
        assertArrayEquals(vaultKey, (unwrapped as VaultKeyOutcome.Done).value)

        // Tampered payload fails safely with Refused.
        val tampered = payload.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 0x01).toByte() }
        val decCipher2 = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(
                Cipher.DECRYPT_MODE,
                secretKey,
                GCMParameterSpec(VaultCrypto.TAG_BYTES * 8, tampered, 0, VaultCrypto.NONCE_BYTES),
            )
        }
        assertEquals(VaultKeyOutcome.Refused, KeystoreBiometricKeyWrapper(decCipher2).unwrap(tampered))
        assertEquals(VaultKeyOutcome.Refused, KeystoreBiometricKeyWrapper(decCipher2).unwrap(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun `planUnlock selects DeviceCredentialOnly for device-credential-only Keystore keys even when biometrics are enrolled`() {
        // Vault created via DeviceCredentialOnly (AUTH_DEVICE_CREDENTIAL key), then user enrolls biometrics.
        assertEquals(
            VaultUnlockPlan.Prompt(
                primary = VaultAuthMode.DeviceCredentialOnly,
                fallback = null,
            ),
            VaultAuthPlanner.planUnlock(
                slotTypes = setOf(VaultSlotType.DEVICE, VaultSlotType.RECOVERY_PHRASE),
                strongBiometricAvailable = true,
                deviceCredentialAvailable = true,
                deviceKeyAllowsBiometric = false,
            ),
        )
        // If device credential is not available and key does not allow biometrics -> Unavailable.
        assertEquals(
            VaultUnlockPlan.Unavailable,
            VaultAuthPlanner.planUnlock(
                slotTypes = setOf(VaultSlotType.DEVICE, VaultSlotType.RECOVERY_PHRASE),
                strongBiometricAvailable = true,
                deviceCredentialAvailable = false,
                deviceKeyAllowsBiometric = false,
            ),
        )
        // Legacy key permitting AUTH_BIOMETRIC_STRONG still selects LegacyBiometricOrDevice.
        assertEquals(
            VaultUnlockPlan.Prompt(
                primary = VaultAuthMode.LegacyBiometricOrDevice,
                fallback = null,
            ),
            VaultAuthPlanner.planUnlock(
                slotTypes = setOf(VaultSlotType.DEVICE, VaultSlotType.RECOVERY_PHRASE),
                strongBiometricAvailable = true,
                deviceCredentialAvailable = true,
                deviceKeyAllowsBiometric = true,
            ),
        )
    }

    @Test
    fun `shouldRetryWithDeviceCredential permits a single retry on NeedsAuthentication for DEVICE slot`() {
        assertTrue(
            VaultAuthPlanner.shouldRetryWithDeviceCredential(
                outcome = VaultOpenResult.NeedsAuthentication,
                usedWrapperSlotType = VaultSlotType.DEVICE,
                alreadyRetried = false,
                deviceCredentialAvailable = true,
            ),
        )
        assertFalse(
            VaultAuthPlanner.shouldRetryWithDeviceCredential(
                outcome = VaultOpenResult.NeedsAuthentication,
                usedWrapperSlotType = VaultSlotType.DEVICE,
                alreadyRetried = true,
                deviceCredentialAvailable = true,
            ),
        )
        assertFalse(
            VaultAuthPlanner.shouldRetryWithDeviceCredential(
                outcome = VaultOpenResult.NeedsAuthentication,
                usedWrapperSlotType = VaultSlotType.BIOMETRIC,
                alreadyRetried = false,
                deviceCredentialAvailable = true,
            ),
        )
        assertFalse(
            VaultAuthPlanner.shouldRetryWithDeviceCredential(
                outcome = VaultOpenResult.NeedsAuthentication,
                usedWrapperSlotType = VaultSlotType.DEVICE,
                alreadyRetried = false,
                deviceCredentialAvailable = false,
            ),
        )
        assertFalse(
            VaultAuthPlanner.shouldRetryWithDeviceCredential(
                outcome = VaultOpenResult.Refused,
                usedWrapperSlotType = VaultSlotType.DEVICE,
                alreadyRetried = false,
                deviceCredentialAvailable = true,
            ),
        )
    }
}
