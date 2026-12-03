/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package dev.sk2andy.materialbrowser.autofill

import android.app.assist.AssistStructure
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.view.autofill.AutofillId
import android.view.autofill.AutofillManager
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.browser.credentials.VaultAuthPlanner
import dev.sk2andy.materialbrowser.browser.credentials.VaultBiometricPromptRunner
import dev.sk2andy.materialbrowser.browser.credentials.VaultUnlockCoordinator
import dev.sk2andy.materialbrowser.browser.credentials.vault.AndroidCredentialVault
import dev.sk2andy.materialbrowser.browser.credentials.vault.CredentialVaultSession
import dev.sk2andy.materialbrowser.browser.credentials.vault.KeystoreVaultKeyWrapper
import dev.sk2andy.materialbrowser.browser.credentials.vault.LocalCredentialVault
import dev.sk2andy.materialbrowser.browser.credentials.vault.VaultKeyWrapper
import dev.sk2andy.materialbrowser.browser.credentials.vault.VaultOpenResult
import dev.sk2andy.materialbrowser.browser.credentials.vault.VaultSlotType
import dev.sk2andy.materialbrowser.browser.safety.IdnDisplayRules
import dev.sk2andy.materialbrowser.data.AppDataTransferLock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Translucent, `FLAG_SECURE`, non-exported activity launched by Android Autofill when the user
 * taps the locked Vola Passwords suggestion. Authenticates via [VaultBiometricPromptRunner],
 * unwraps the vault off the main thread via [VaultUnlockCoordinator], updates
 * [CredentialVaultSession] on the main thread, and returns the matched
 * [android.service.autofill.FillResponse] via [AutofillManager.EXTRA_AUTHENTICATION_RESULT].
 */
class VolaAutofillUnlockActivity : FragmentActivity() {
    private var activeBiometricPrompt: BiometricPrompt? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)

        val nonce = intent?.getStringExtra(VolaAutofillUnlockNonces.EXTRA_UNLOCK_NONCE)
        if (savedInstanceState != null || AppDataTransferLock.isActive(this)) {
            VolaAutofillUnlockNonces.store.invalidate(nonce)
            finishCanceled()
            return
        }

        val structure = extractAssistStructure(intent)
        if (structure == null) {
            VolaAutofillUnlockNonces.store.invalidate(nonce)
            finishCanceled()
            return
        }

        val parsed = VolaAutofillParser.parse(VolaAutofillStructureAdapter.from(structure))
        val target = AutofillUnlockRequestVerifier.verifyAndConsume(
            callingPackage = callingActivity?.packageName,
            parsed = parsed,
            boundCaller = intent?.getStringExtra(VolaAutofillUnlockNonces.EXTRA_BOUND_CALLER),
            boundTarget = intent?.getStringExtra(VolaAutofillUnlockNonces.EXTRA_BOUND_TARGET),
            nonce = nonce,
            selfPackageName = packageName,
            nonceStore = VolaAutofillUnlockNonces.store,
            resolveCallerSigning = { verifiedCaller ->
                VolaAutofillPackageVerifier.signingInfoFor(this, verifiedCaller)
            },
        )
        if (target == null) {
            finishCanceled()
            return
        }

        val vault = AndroidCredentialVault.get(this)
        if (!vault.exists) {
            finishCanceled()
            return
        }

        if (CredentialVaultSession.isOpen(vault)) {
            CredentialVaultSession.touch(vault)
            deliverUnlockedResponse(vault, parsed, target)
            return
        }

        startUnlockFlow(vault, parsed, target)
    }

    override fun onDestroy() {
        activeBiometricPrompt?.cancelAuthentication()
        activeBiometricPrompt = null
        super.onDestroy()
    }

    private fun isUnlockClosed(): Boolean =
        isDestroyed || isFinishing || AppDataTransferLock.isActive(this)

    private fun unlockSubtitle(target: AutofillTarget): CharSequence {
        val base = getString(R.string.passwords_prompt_subtitle)
        val displayTarget = when (target) {
            is AutofillTarget.Web -> {
                val host = IdnDisplayRules.displayHost(target.host)
                if (target.port == AutofillTarget.DEFAULT_HTTPS_PORT) host else "$host:${target.port}"
            }
            is AutofillTarget.AndroidApp -> target.packageName
        }
        return "$base • $displayTarget"
    }

    private fun startUnlockFlow(
        vault: LocalCredentialVault,
        parsed: ParsedAutofillForm<AutofillId>,
        target: AutofillTarget,
    ) {
        val prepareFinished = AtomicBoolean(false)
        val subtitle = unlockSubtitle(target)
        VaultUnlockCoordinator.launchPrepare(
            scope = lifecycleScope,
            isClosed = { isUnlockClosed() || !vault.exists },
            load = {
                val slotTypes = vault.slotTypes()
                val biometricPayload = vault.slotPayload(VaultSlotType.BIOMETRIC)
                val deviceKeyAllowsBiometric = if (
                    VaultSlotType.DEVICE in slotTypes && VaultSlotType.BIOMETRIC !in slotTypes
                ) {
                    KeystoreVaultKeyWrapper().allowsStrongBiometricAuth()
                } else {
                    false
                }
                Triple(slotTypes, biometricPayload, deviceKeyAllowsBiometric)
            },
            finished = prepareFinished,
            onReady = { (slotTypes, biometricPayload, deviceKeyAllowsBiometric) ->
                if (CredentialVaultSession.isOpen(vault)) {
                    CredentialVaultSession.touch(vault)
                    deliverUnlockedResponse(vault, parsed, target)
                    return@launchPrepare
                }
                VaultBiometricPromptRunner.authenticateForUnlock(
                    activity = this@VolaAutofillUnlockActivity,
                    slotTypes = slotTypes,
                    biometricSlotPayload = biometricPayload,
                    deviceKeyAllowsBiometric = deviceKeyAllowsBiometric,
                    subtitle = subtitle,
                    isClosed = ::isUnlockClosed,
                    onPromptUpdated = { activeBiometricPrompt = it },
                    onWrapperReady = { wrapper ->
                        unlockVaultAndRespond(
                            vault = vault,
                            wrapper = wrapper,
                            parsed = parsed,
                            target = target,
                            subtitle = subtitle,
                            retriedDeviceCredential = false,
                        )
                    },
                    onNoScreenLock = { finishCanceled() },
                    onKeyLostOrRefused = { finishCanceled() },
                    onError = { finishCanceled() },
                )
            },
            onFailed = { finishCanceled() },
        )
    }

    private fun unlockVaultAndRespond(
        vault: LocalCredentialVault,
        wrapper: VaultKeyWrapper,
        parsed: ParsedAutofillForm<AutofillId>,
        target: AutofillTarget,
        subtitle: CharSequence,
        retriedDeviceCredential: Boolean,
    ) {
        val attemptFinished = AtomicBoolean(false)
        VaultUnlockCoordinator.launchUnlock(
            scope = lifecycleScope,
            isClosed = ::isUnlockClosed,
            unlock = { if (isUnlockClosed()) VaultOpenResult.Superseded else vault.unlock(wrapper) },
            lockVaultOnly = { vault.lock() },
            lockSessionOnMain = {
                CredentialVaultSession.lockNow()
                vault.lock()
            },
            touchSession = { CredentialVaultSession.touch(vault) },
            finished = attemptFinished,
            onOpened = { deliverUnlockedResponse(vault, parsed, target) },
            onFailed = { outcome ->
                val (_, deviceAvailable) = VaultBiometricPromptRunner.availability(this)
                if (
                    !isUnlockClosed() &&
                    VaultAuthPlanner.shouldRetryWithDeviceCredential(
                        outcome = outcome,
                        usedWrapperSlotType = wrapper.slotType,
                        alreadyRetried = retriedDeviceCredential,
                        deviceCredentialAvailable = deviceAvailable,
                    )
                ) {
                    VaultBiometricPromptRunner.authenticateForDeviceCredentialRetry(
                        activity = this,
                        subtitle = subtitle,
                        isClosed = ::isUnlockClosed,
                        onPromptUpdated = { activeBiometricPrompt = it },
                        onWrapperReady = { retryWrapper ->
                            unlockVaultAndRespond(
                                vault = vault,
                                wrapper = retryWrapper,
                                parsed = parsed,
                                target = target,
                                subtitle = subtitle,
                                retriedDeviceCredential = true,
                            )
                        },
                        onNoScreenLock = { finishCanceled() },
                        onError = { finishCanceled() },
                    )
                } else {
                    finishCanceled()
                }
            },
        )
    }

    private fun deliverUnlockedResponse(
        vault: LocalCredentialVault,
        parsed: ParsedAutofillForm<AutofillId>,
        target: AutofillTarget,
    ) {
        val response = VolaAutofillResponseBuilder.buildUnlockedResponse(
            context = this,
            form = parsed,
            target = target,
            logins = vault.allLogins(),
        )
        if (response == null) {
            // Auth succeeded, but no saved logins matched this target: returning RESULT_OK without
            // EXTRA_AUTHENTICATION_RESULT dismisses the unlock suggestion instead of looping.
            setResult(RESULT_OK, Intent())
            finish()
            return
        }
        val reply = Intent().putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, response)
        setResult(RESULT_OK, reply)
        finish()
    }

    private fun finishCanceled() {
        if (!isFinishing) {
            setResult(RESULT_CANCELED)
            finish()
        }
    }

    private fun extractAssistStructure(source: Intent?): AssistStructure? {
        if (source == null) return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            source.getParcelableExtra(AutofillManager.EXTRA_ASSIST_STRUCTURE, AssistStructure::class.java)
        } else {
            @Suppress("DEPRECATION")
            source.getParcelableExtra(AutofillManager.EXTRA_ASSIST_STRUCTURE)
        }
    }
}
