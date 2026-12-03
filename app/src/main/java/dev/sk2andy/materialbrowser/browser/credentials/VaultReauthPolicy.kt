/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package dev.sk2andy.materialbrowser.browser.credentials

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import dev.sk2andy.materialbrowser.R

internal enum class VaultReauthAction {
    Export,
    Erase,
}

internal sealed interface VaultReauthDecision {
    /** Prompt the user with [authenticators] before performing the action. */
    data class RequireAuth(val authenticators: Int) : VaultReauthDecision

    /** Proceed without authentication (permitted ONLY for Erase when no screen lock is set). */
    data object AllowWithoutAuth : VaultReauthDecision

    /** Fail closed: abort the sensitive action and show [messageResId]. */
    data class Deny(val messageResId: Int) : VaultReauthDecision
}

/**
 * Pure fail-closed re-authentication policy for high-impact vault actions ([VaultReauthAction.Export]
 * and [VaultReauthAction.Erase]).
 *
 * - Export NEVER proceeds without interactive authentication.
 * - During biometric lockout or hardware unavailability, falls back to [DEVICE_CREDENTIAL] alone
 *   whenever the device screen lock is available.
 * - Erase proceeds without authentication ONLY when `KeyguardManager.isDeviceSecure == false`.
 */
internal object VaultReauthPolicy {
    const val COMBINED_AUTHENTICATORS: Int =
        BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL

    const val DEVICE_CREDENTIAL_ONLY: Int =
        BiometricManager.Authenticators.DEVICE_CREDENTIAL

    fun decide(
        action: VaultReauthAction,
        isDeviceSecure: Boolean,
        combinedAuthStatus: Int,
        deviceCredentialStatus: Int,
    ): VaultReauthDecision {
        if (combinedAuthStatus == BiometricManager.BIOMETRIC_SUCCESS) {
            return VaultReauthDecision.RequireAuth(COMBINED_AUTHENTICATORS)
        }
        if (deviceCredentialStatus == BiometricManager.BIOMETRIC_SUCCESS) {
            return VaultReauthDecision.RequireAuth(DEVICE_CREDENTIAL_ONLY)
        }
        if (action == VaultReauthAction.Erase && !isDeviceSecure) {
            return VaultReauthDecision.AllowWithoutAuth
        }
        val messageResId = when {
            isLockout(combinedAuthStatus) || isLockout(deviceCredentialStatus) ->
                R.string.passwords_auth_lockout
            !isDeviceSecure || deviceCredentialStatus == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ->
                R.string.passwords_no_screen_lock
            else -> R.string.passwords_failed
        }
        return VaultReauthDecision.Deny(messageResId)
    }

    private fun isLockout(status: Int): Boolean =
        status == BiometricPrompt.ERROR_LOCKOUT ||
            status == BiometricPrompt.ERROR_LOCKOUT_PERMANENT
}
