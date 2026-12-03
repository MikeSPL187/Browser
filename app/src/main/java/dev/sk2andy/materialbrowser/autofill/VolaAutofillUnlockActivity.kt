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
import dev.sk2andy.materialbrowser.browser.credentials.VaultBiometricPromptRunner
import dev.sk2andy.materialbrowser.browser.credentials.vault.AndroidCredentialVault
import dev.sk2andy.materialbrowser.browser.credentials.vault.CredentialVaultSession
import dev.sk2andy.materialbrowser.browser.credentials.vault.LocalCredentialVault
import dev.sk2andy.materialbrowser.browser.credentials.vault.VaultKeyWrapper
import dev.sk2andy.materialbrowser.browser.credentials.vault.VaultOpenResult
import dev.sk2andy.materialbrowser.browser.credentials.vault.VaultSlotType
import dev.sk2andy.materialbrowser.data.AppDataTransferLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Translucent, `FLAG_SECURE`, non-exported activity launched by Android Autofill when the user
 * taps the locked Vola Passwords suggestion. Authenticates via [VaultBiometricPromptRunner],
 * unwraps the vault off the main thread, updates [CredentialVaultSession] on the main thread, and
 * returns the matched [android.service.autofill.FillResponse] via
 * [AutofillManager.EXTRA_AUTHENTICATION_RESULT].
 */
class VolaAutofillUnlockActivity : FragmentActivity() {
    private var activeBiometricPrompt: BiometricPrompt? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)

        if (AppDataTransferLock.isActive(this)) {
            finishCanceled()
            return
        }

        val structure = extractAssistStructure(intent)
        if (structure == null) {
            finishCanceled()
            return
        }

        val parsed = VolaAutofillParser.parse(VolaAutofillStructureAdapter.from(structure))
        val target = AutofillMatchRules.resolveTarget(parsed, selfPackageName = packageName)
        if (!parsed.hasCredentialsFields || target == null) {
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

    private fun startUnlockFlow(
        vault: LocalCredentialVault,
        parsed: ParsedAutofillForm<AutofillId>,
        target: AutofillTarget,
    ) {
        lifecycleScope.launch {
            val (slotTypes, biometricPayload) = withContext(Dispatchers.IO) {
                vault.slotTypes() to vault.slotPayload(VaultSlotType.BIOMETRIC)
            }
            if (isDestroyed || isFinishing || !vault.exists || AppDataTransferLock.isActive(this@VolaAutofillUnlockActivity)) {
                finishCanceled()
                return@launch
            }
            VaultBiometricPromptRunner.authenticateForUnlock(
                activity = this@VolaAutofillUnlockActivity,
                slotTypes = slotTypes,
                biometricSlotPayload = biometricPayload,
                isClosed = { isDestroyed || isFinishing },
                onPromptUpdated = { activeBiometricPrompt = it },
                onWrapperReady = { wrapper -> unlockVaultAndRespond(vault, wrapper, parsed, target) },
                onNoScreenLock = { finishCanceled() },
                onKeyLostOrRefused = { finishCanceled() },
                onError = { finishCanceled() },
            )
        }
    }

    private fun unlockVaultAndRespond(
        vault: LocalCredentialVault,
        wrapper: VaultKeyWrapper,
        parsed: ParsedAutofillForm<AutofillId>,
        target: AutofillTarget,
    ) {
        lifecycleScope.launch {
            val result = withContext(NonCancellable + Dispatchers.IO) {
                if (AppDataTransferLock.isActive(this@VolaAutofillUnlockActivity)) {
                    return@withContext null
                }
                vault.unlock(wrapper).also { outcome ->
                    if (
                        outcome == VaultOpenResult.Opened &&
                        (isDestroyed || isFinishing || AppDataTransferLock.isActive(this@VolaAutofillUnlockActivity))
                    ) {
                        vault.lock()
                    }
                }
            }
            if (isDestroyed || isFinishing) {
                if (result == VaultOpenResult.Opened) {
                    CredentialVaultSession.lockNow()
                }
                return@launch
            }
            if (result == VaultOpenResult.Opened && !AppDataTransferLock.isActive(this@VolaAutofillUnlockActivity)) {
                CredentialVaultSession.touch(vault)
                deliverUnlockedResponse(vault, parsed, target)
            } else {
                if (result == VaultOpenResult.Opened) {
                    withContext(NonCancellable + Dispatchers.IO) { vault.lock() }
                    CredentialVaultSession.lockNow()
                }
                finishCanceled()
            }
        }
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
