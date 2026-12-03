/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package dev.sk2andy.materialbrowser.browser.credentials

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import dev.sk2andy.materialbrowser.R
import org.junit.Assert.assertEquals
import org.junit.Test

class VaultReauthPolicyTest {
    @Test
    fun `combined BIOMETRIC_SUCCESS requires combined authenticators for both Export and Erase`() {
        for (action in VaultReauthAction.entries) {
            assertEquals(
                VaultReauthDecision.RequireAuth(VaultReauthPolicy.COMBINED_AUTHENTICATORS),
                VaultReauthPolicy.decide(
                    action = action,
                    isDeviceSecure = true,
                    combinedAuthStatus = BiometricManager.BIOMETRIC_SUCCESS,
                    deviceCredentialStatus = BiometricManager.BIOMETRIC_SUCCESS,
                ),
            )
        }
    }

    @Test
    fun `biometric lockout or hw unavailable falls back to DEVICE_CREDENTIAL when device credential works`() {
        val biometricFailures = listOf(
            BiometricPrompt.ERROR_LOCKOUT,
            BiometricPrompt.ERROR_LOCKOUT_PERMANENT,
            BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE,
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE,
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED,
        )
        for (action in VaultReauthAction.entries) {
            for (failure in biometricFailures) {
                assertEquals(
                    "Action $action with combined status $failure must fall back to DEVICE_CREDENTIAL",
                    VaultReauthDecision.RequireAuth(VaultReauthPolicy.DEVICE_CREDENTIAL_ONLY),
                    VaultReauthPolicy.decide(
                        action = action,
                        isDeviceSecure = true,
                        combinedAuthStatus = failure,
                        deviceCredentialStatus = BiometricManager.BIOMETRIC_SUCCESS,
                    ),
                )
            }
        }
    }

    @Test
    fun `biometric lockout with isDeviceSecure=true and device credential unavailable fails closed for Export and Erase`() {
        for (action in VaultReauthAction.entries) {
            assertEquals(
                VaultReauthDecision.Deny(R.string.passwords_auth_lockout),
                VaultReauthPolicy.decide(
                    action = action,
                    isDeviceSecure = true,
                    combinedAuthStatus = BiometricPrompt.ERROR_LOCKOUT,
                    deviceCredentialStatus = BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE,
                ),
            )
            assertEquals(
                VaultReauthDecision.Deny(R.string.passwords_auth_lockout),
                VaultReauthPolicy.decide(
                    action = action,
                    isDeviceSecure = true,
                    combinedAuthStatus = BiometricPrompt.ERROR_LOCKOUT_PERMANENT,
                    deviceCredentialStatus = BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED,
                ),
            )
            assertEquals(
                VaultReauthDecision.Deny(R.string.passwords_failed),
                VaultReauthPolicy.decide(
                    action = action,
                    isDeviceSecure = true,
                    combinedAuthStatus = BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE,
                    deviceCredentialStatus = BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE,
                ),
            )
        }
    }

    @Test
    fun `unsecured device denies Export fail-closed but allows Erase without auth`() {
        assertEquals(
            VaultReauthDecision.Deny(R.string.passwords_no_screen_lock),
            VaultReauthPolicy.decide(
                action = VaultReauthAction.Export,
                isDeviceSecure = false,
                combinedAuthStatus = BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED,
                deviceCredentialStatus = BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED,
            ),
        )
        assertEquals(
            VaultReauthDecision.AllowWithoutAuth,
            VaultReauthPolicy.decide(
                action = VaultReauthAction.Erase,
                isDeviceSecure = false,
                combinedAuthStatus = BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED,
                deviceCredentialStatus = BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED,
            ),
        )
    }
}
