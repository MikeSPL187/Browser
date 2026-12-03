package dev.sk2andy.materialbrowser.browser.credentials

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import dev.sk2andy.materialbrowser.BrowsingHistoryLifecycle
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.browser.credentials.vault.CredentialVaultSession
import dev.sk2andy.materialbrowser.browser.credentials.vault.KeystoreBiometricKeyWrapper
import dev.sk2andy.materialbrowser.browser.credentials.vault.KeystoreVaultKeyWrapper
import dev.sk2andy.materialbrowser.browser.credentials.vault.VaultKeyWrapper
import dev.sk2andy.materialbrowser.browser.credentials.vault.VaultOpenResult
import dev.sk2andy.materialbrowser.browser.credentials.vault.VaultSlotType
import dev.sk2andy.materialbrowser.ui.passwords.PasswordsRules

internal enum class VaultAuthMode {
    BiometricCrypto,
    DeviceCredentialOnly,
    LegacyBiometricOrDevice,
}

internal sealed interface VaultUnlockPlan {
    data class Prompt(val primary: VaultAuthMode, val fallback: VaultAuthMode? = null) : VaultUnlockPlan
    data object Unavailable : VaultUnlockPlan
}

internal sealed interface VaultCreatePlan {
    data class Prompt(val primary: VaultAuthMode, val fallback: VaultAuthMode? = null) : VaultCreatePlan
    data object Unavailable : VaultCreatePlan
}

internal object VaultAuthPlanner {
    fun planUnlock(
        slotTypes: Set<Int>,
        strongBiometricAvailable: Boolean,
        deviceCredentialAvailable: Boolean,
        deviceKeyAllowsBiometric: Boolean = true,
    ): VaultUnlockPlan = when {
        VaultSlotType.BIOMETRIC in slotTypes && strongBiometricAvailable -> {
            VaultUnlockPlan.Prompt(
                primary = VaultAuthMode.BiometricCrypto,
                fallback = if (VaultSlotType.DEVICE in slotTypes && deviceCredentialAvailable) {
                    VaultAuthMode.DeviceCredentialOnly
                } else {
                    null
                },
            )
        }
        VaultSlotType.DEVICE in slotTypes && (strongBiometricAvailable || deviceCredentialAvailable) -> {
            if (VaultSlotType.BIOMETRIC !in slotTypes && deviceKeyAllowsBiometric) {
                VaultUnlockPlan.Prompt(primary = VaultAuthMode.LegacyBiometricOrDevice)
            } else if (deviceCredentialAvailable) {
                VaultUnlockPlan.Prompt(primary = VaultAuthMode.DeviceCredentialOnly)
            } else {
                VaultUnlockPlan.Unavailable
            }
        }
        else -> VaultUnlockPlan.Unavailable
    }

    /**
     * When a [VaultSlotType.DEVICE] unlock attempt returns [VaultOpenResult.NeedsAuthentication]
     * (for example because a biometric confirmation cannot authorize an
     * `AUTH_DEVICE_CREDENTIAL`-only Keystore key), allow one explicit retry with
     * [VaultAuthMode.DeviceCredentialOnly].
     */
    fun shouldRetryWithDeviceCredential(
        outcome: VaultOpenResult?,
        usedWrapperSlotType: Int,
        alreadyRetried: Boolean,
        deviceCredentialAvailable: Boolean,
    ): Boolean = outcome == VaultOpenResult.NeedsAuthentication &&
        usedWrapperSlotType == VaultSlotType.DEVICE &&
        !alreadyRetried &&
        deviceCredentialAvailable

    fun planCreate(
        strongBiometricAvailable: Boolean,
        deviceCredentialAvailable: Boolean,
    ): VaultCreatePlan = when {
        strongBiometricAvailable -> {
            VaultCreatePlan.Prompt(
                primary = VaultAuthMode.BiometricCrypto,
                fallback = if (deviceCredentialAvailable) VaultAuthMode.DeviceCredentialOnly else null,
            )
        }
        deviceCredentialAvailable -> VaultCreatePlan.Prompt(primary = VaultAuthMode.DeviceCredentialOnly)
        else -> VaultCreatePlan.Unavailable
    }
}

internal object VaultBiometricPromptRunner {
    fun availability(context: Context): Pair<Boolean, Boolean> {
        val manager = BiometricManager.from(context)
        val strong = manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
            BiometricManager.BIOMETRIC_SUCCESS
        val device = manager.canAuthenticate(BiometricManager.Authenticators.DEVICE_CREDENTIAL) ==
            BiometricManager.BIOMETRIC_SUCCESS
        return strong to device
    }

    fun canAuthenticate(context: Context): Boolean {
        val (strong, device) = availability(context)
        return strong || device
    }

    fun authenticateForCreate(
        activity: FragmentActivity,
        isClosed: () -> Boolean = { false },
        onPromptUpdated: (BiometricPrompt?) -> Unit = {},
        onWrapperReady: (VaultKeyWrapper) -> Unit,
        onNoScreenLock: () -> Unit,
        onError: (Int?) -> Unit,
    ) {
        if (isClosed()) {
            onError(null)
            return
        }
        val (strong, device) = availability(activity)
        when (val plan = VaultAuthPlanner.planCreate(strong, device)) {
            VaultCreatePlan.Unavailable -> onNoScreenLock()
            is VaultCreatePlan.Prompt -> launchCreateMode(
                activity = activity,
                mode = plan.primary,
                fallback = plan.fallback,
                isClosed = isClosed,
                onPromptUpdated = onPromptUpdated,
                onWrapperReady = onWrapperReady,
                onError = onError,
            )
        }
    }

    fun authenticateForUnlock(
        activity: FragmentActivity,
        slotTypes: Set<Int>,
        biometricSlotPayload: ByteArray?,
        deviceKeyAllowsBiometric: Boolean? = null,
        subtitle: CharSequence? = null,
        isClosed: () -> Boolean = { false },
        onPromptUpdated: (BiometricPrompt?) -> Unit = {},
        onWrapperReady: (VaultKeyWrapper) -> Unit,
        onNoScreenLock: () -> Unit,
        onKeyLostOrRefused: (VaultOpenResult) -> Unit,
        onError: (Int?) -> Unit,
    ) {
        if (isClosed()) {
            onError(null)
            return
        }
        if (slotTypes.isEmpty()) {
            onKeyLostOrRefused(VaultOpenResult.Unreadable)
            return
        }
        val (strong, device) = availability(activity)
        val resolvedDeviceKeyAllowsBiometric = deviceKeyAllowsBiometric ?: if (
            VaultSlotType.DEVICE in slotTypes && VaultSlotType.BIOMETRIC !in slotTypes
        ) {
            KeystoreVaultKeyWrapper().allowsStrongBiometricAuth()
        } else {
            false
        }
        when (val plan = VaultAuthPlanner.planUnlock(slotTypes, strong, device, resolvedDeviceKeyAllowsBiometric)) {
            VaultUnlockPlan.Unavailable -> {
                when {
                    !strong && !device -> onNoScreenLock()
                    VaultSlotType.BIOMETRIC in slotTypes -> onKeyLostOrRefused(VaultOpenResult.Refused)
                    else -> onKeyLostOrRefused(VaultOpenResult.NoSlot)
                }
            }
            is VaultUnlockPlan.Prompt -> launchUnlockMode(
                activity = activity,
                mode = plan.primary,
                fallback = plan.fallback,
                biometricSlotPayload = biometricSlotPayload,
                subtitle = subtitle,
                isClosed = isClosed,
                onPromptUpdated = onPromptUpdated,
                onWrapperReady = onWrapperReady,
                onKeyLostOrRefused = onKeyLostOrRefused,
                onError = onError,
            )
        }
    }

    fun authenticateForDeviceCredentialRetry(
        activity: FragmentActivity,
        subtitle: CharSequence? = null,
        isClosed: () -> Boolean = { false },
        onPromptUpdated: (BiometricPrompt?) -> Unit = {},
        onWrapperReady: (VaultKeyWrapper) -> Unit,
        onNoScreenLock: () -> Unit,
        onError: (Int?) -> Unit,
    ) {
        if (isClosed()) {
            onError(null)
            return
        }
        val (_, device) = availability(activity)
        if (!device) {
            onNoScreenLock()
            return
        }
        showCredentialPrompt(
            activity = activity,
            authenticators = authenticatorsFor(VaultAuthMode.DeviceCredentialOnly),
            subtitle = subtitle,
            onPromptUpdated = onPromptUpdated,
            onSucceeded = { onWrapperReady(KeystoreVaultKeyWrapper()) },
            onError = onError,
        )
    }

    private fun launchCreateMode(
        activity: FragmentActivity,
        mode: VaultAuthMode,
        fallback: VaultAuthMode?,
        isClosed: () -> Boolean,
        onPromptUpdated: (BiometricPrompt?) -> Unit,
        onWrapperReady: (VaultKeyWrapper) -> Unit,
        onError: (Int?) -> Unit,
    ) {
        if (isClosed()) {
            onError(null)
            return
        }
        when (mode) {
            VaultAuthMode.BiometricCrypto -> {
                val prep = KeystoreBiometricKeyWrapper().prepareEncryptCipher()
                if (prep !is KeystoreBiometricKeyWrapper.CipherPrep.Ready) {
                    if (fallback != null) {
                        launchCreateMode(activity, fallback, null, isClosed, onPromptUpdated, onWrapperReady, onError)
                    } else {
                        onError(R.string.passwords_failed)
                    }
                    return
                }
                showBiometricCryptoPrompt(
                    activity = activity,
                    cipher = prep.cipher,
                    hasFallback = fallback != null,
                    onPromptUpdated = onPromptUpdated,
                    onSucceeded = { cipher ->
                        if (cipher != null) {
                            onWrapperReady(KeystoreBiometricKeyWrapper(cipher))
                        } else {
                            onError(R.string.passwords_failed)
                        }
                    },
                    onFallback = {
                        if (fallback != null && !isClosed()) {
                            launchCreateMode(activity, fallback, null, isClosed, onPromptUpdated, onWrapperReady, onError)
                        } else {
                            onError(null)
                        }
                    },
                    onError = onError,
                )
            }
            VaultAuthMode.DeviceCredentialOnly, VaultAuthMode.LegacyBiometricOrDevice -> {
                showCredentialPrompt(
                    activity = activity,
                    authenticators = authenticatorsFor(mode),
                    onPromptUpdated = onPromptUpdated,
                    onSucceeded = { onWrapperReady(KeystoreVaultKeyWrapper()) },
                    onError = onError,
                )
            }
        }
    }

    private fun launchUnlockMode(
        activity: FragmentActivity,
        mode: VaultAuthMode,
        fallback: VaultAuthMode?,
        biometricSlotPayload: ByteArray?,
        subtitle: CharSequence?,
        isClosed: () -> Boolean,
        onPromptUpdated: (BiometricPrompt?) -> Unit,
        onWrapperReady: (VaultKeyWrapper) -> Unit,
        onKeyLostOrRefused: (VaultOpenResult) -> Unit,
        onError: (Int?) -> Unit,
    ) {
        if (isClosed()) {
            onError(null)
            return
        }
        when (mode) {
            VaultAuthMode.BiometricCrypto -> {
                val prep = biometricSlotPayload
                    ?.let { KeystoreBiometricKeyWrapper().prepareDecryptCipher(it) }
                    ?: KeystoreBiometricKeyWrapper.CipherPrep.Invalidated
                if (prep !is KeystoreBiometricKeyWrapper.CipherPrep.Ready) {
                    if (fallback != null) {
                        launchUnlockMode(
                            activity, fallback, null, biometricSlotPayload, subtitle,
                            isClosed, onPromptUpdated, onWrapperReady, onKeyLostOrRefused, onError,
                        )
                    } else {
                        onKeyLostOrRefused(VaultOpenResult.Refused)
                    }
                    return
                }
                showBiometricCryptoPrompt(
                    activity = activity,
                    cipher = prep.cipher,
                    hasFallback = fallback != null,
                    subtitle = subtitle,
                    onPromptUpdated = onPromptUpdated,
                    onSucceeded = { cipher ->
                        if (cipher != null) {
                            onWrapperReady(KeystoreBiometricKeyWrapper(cipher))
                        } else {
                            onError(R.string.passwords_failed)
                        }
                    },
                    onFallback = {
                        if (fallback != null && !isClosed()) {
                            launchUnlockMode(
                                activity, fallback, null, biometricSlotPayload, subtitle,
                                isClosed, onPromptUpdated, onWrapperReady, onKeyLostOrRefused, onError,
                            )
                        } else {
                            onError(null)
                        }
                    },
                    onError = onError,
                )
            }
            VaultAuthMode.DeviceCredentialOnly, VaultAuthMode.LegacyBiometricOrDevice -> {
                showCredentialPrompt(
                    activity = activity,
                    authenticators = authenticatorsFor(mode),
                    subtitle = subtitle,
                    onPromptUpdated = onPromptUpdated,
                    onSucceeded = { onWrapperReady(KeystoreVaultKeyWrapper()) },
                    onError = onError,
                )
            }
        }
    }

    private fun beginPromptExternalFlow(activity: FragmentActivity): () -> Unit {
        val endHistory = BrowsingHistoryLifecycle.beginTransientExternalFlow()
        val endVault = CredentialVaultSession.beginExternalFlow()
        var released = false
        var observer: DefaultLifecycleObserver? = null
        val release: () -> Unit = {
            if (!released) {
                released = true
                observer?.let(activity.lifecycle::removeObserver)
                endVault()
                endHistory()
            }
        }
        observer = object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                release()
            }
        }
        activity.lifecycle.addObserver(observer)
        return release
    }

    private fun showBiometricCryptoPrompt(
        activity: FragmentActivity,
        cipher: javax.crypto.Cipher,
        hasFallback: Boolean,
        subtitle: CharSequence? = null,
        onPromptUpdated: (BiometricPrompt?) -> Unit,
        onSucceeded: (javax.crypto.Cipher?) -> Unit,
        onFallback: () -> Unit,
        onError: (Int?) -> Unit,
    ) {
        val endExternalFlow = beginPromptExternalFlow(activity)
        val negativeText = activity.getString(
            if (hasFallback) R.string.passwords_use_screen_lock else R.string.action_cancel,
        )
        lateinit var prompt: BiometricPrompt
        prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    endExternalFlow()
                    onPromptUpdated(null)
                    onSucceeded(result.cryptoObject?.cipher)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    endExternalFlow()
                    onPromptUpdated(null)
                    val shouldFallback = hasFallback && (
                        errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                            errorCode == BiometricPrompt.ERROR_LOCKOUT ||
                            errorCode == BiometricPrompt.ERROR_LOCKOUT_PERMANENT
                        )
                    if (shouldFallback) {
                        onFallback()
                    } else {
                        onError(PasswordsRules.authenticationError(errorCode))
                    }
                }
            },
        )
        onPromptUpdated(prompt)
        runCatching {
            prompt.authenticate(
                BiometricPrompt.PromptInfo.Builder()
                    .setTitle(activity.getString(R.string.passwords_prompt_title))
                    .setSubtitle(subtitle ?: activity.getString(R.string.passwords_prompt_subtitle))
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                    .setNegativeButtonText(negativeText)
                    .build(),
                BiometricPrompt.CryptoObject(cipher),
            )
        }.onFailure {
            endExternalFlow()
            onPromptUpdated(null)
            onError(R.string.passwords_failed)
        }
    }

    private fun showCredentialPrompt(
        activity: FragmentActivity,
        authenticators: Int,
        subtitle: CharSequence? = null,
        onPromptUpdated: (BiometricPrompt?) -> Unit,
        onSucceeded: () -> Unit,
        onError: (Int?) -> Unit,
    ) {
        val endExternalFlow = beginPromptExternalFlow(activity)
        val prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    endExternalFlow()
                    onPromptUpdated(null)
                    onSucceeded()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    endExternalFlow()
                    onPromptUpdated(null)
                    onError(PasswordsRules.authenticationError(errorCode))
                }
            },
        )
        onPromptUpdated(prompt)
        runCatching {
            prompt.authenticate(
                BiometricPrompt.PromptInfo.Builder()
                    .setTitle(activity.getString(R.string.passwords_prompt_title))
                    .setSubtitle(subtitle ?: activity.getString(R.string.passwords_prompt_subtitle))
                    .setAllowedAuthenticators(authenticators)
                    .build(),
            )
        }.onFailure {
            endExternalFlow()
            onPromptUpdated(null)
            onError(R.string.passwords_failed)
        }
    }

    private fun authenticatorsFor(mode: VaultAuthMode): Int = when (mode) {
        VaultAuthMode.BiometricCrypto -> BiometricManager.Authenticators.BIOMETRIC_STRONG
        VaultAuthMode.DeviceCredentialOnly -> BiometricManager.Authenticators.DEVICE_CREDENTIAL
        VaultAuthMode.LegacyBiometricOrDevice ->
            BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
    }
}
