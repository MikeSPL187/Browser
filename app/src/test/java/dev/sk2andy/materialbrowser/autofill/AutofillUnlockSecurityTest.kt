/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package dev.sk2andy.materialbrowser.autofill

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutofillUnlockSecurityTest {
    private val volaPackage = "io.github.mikespl187.vola"
    private val chromeDigest = "f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83"
    private val attackerDigest = "0000000000000000000000000000000000000000000000000000000000000000"

    @Test
    fun `nonce store consumes valid single-use nonce once and rejects replay`() {
        var now = 1_000L
        val store = AutofillUnlockNonceStore(ttlMillis = 60_000L, nowMillis = { now })

        val nonce = store.issue("com.android.chrome", "https://bank.example.com")
        assertEquals(64, nonce.length)
        assertNotEquals(nonce, store.issue("com.android.chrome", "https://bank.example.com"))

        // Case-insensitive caller match succeeds once.
        assertTrue(store.consume(nonce, "COM.ANDROID.CHROME", "https://bank.example.com"))
        // Immediate replay is rejected.
        assertFalse(store.consume(nonce, "com.android.chrome", "https://bank.example.com"))
    }

    @Test
    fun `nonce store rejects expired nonces and clock rollback`() {
        var now = 10_000L
        val store = AutofillUnlockNonceStore(nowMillis = { now })

        // Still valid right at the 5-minute default TTL boundary.
        val boundaryNonce = store.issue("com.android.chrome", "https://bank.example.com")
        now = 10_000L + AutofillUnlockNonceStore.DEFAULT_TTL_MILLIS
        assertTrue(store.consume(boundaryNonce, "com.android.chrome", "https://bank.example.com"))

        // Rejected 1 ms past the default TTL boundary.
        val expiredNonce = store.issue("com.android.chrome", "https://bank.example.com")
        now += AutofillUnlockNonceStore.DEFAULT_TTL_MILLIS + 1L
        assertFalse(store.consume(expiredNonce, "com.android.chrome", "https://bank.example.com"))

        val rollbackNonce = store.issue("com.android.chrome", "https://bank.example.com")
        now -= 1L
        assertFalse(store.consume(rollbackNonce, "com.android.chrome", "https://bank.example.com"))
    }

    @Test
    fun `nonce store rejects caller mismatch and target mismatch and burns probed nonce`() {
        val store = AutofillUnlockNonceStore(ttlMillis = 60_000L, nowMillis = { 1_000L })

        val callerMismatchNonce = store.issue("com.android.chrome", "https://bank.example.com")
        assertFalse(store.consume(callerMismatchNonce, "com.attacker.app", "https://bank.example.com"))
        // Probing burns the nonce so even the real caller cannot reuse it.
        assertFalse(store.consume(callerMismatchNonce, "com.android.chrome", "https://bank.example.com"))

        val targetMismatchNonce = store.issue("com.android.chrome", "https://bank.example.com")
        assertFalse(store.consume(targetMismatchNonce, "com.android.chrome", "https://evil.example.com"))
        assertFalse(store.consume(targetMismatchNonce, "com.android.chrome", "https://bank.example.com"))
    }

    @Test
    fun `nonce store bounds capacity by evicting oldest entries`() {
        val store = AutofillUnlockNonceStore(ttlMillis = 60_000L, maxEntries = 2, nowMillis = { 1_000L })

        val first = store.issue("com.android.chrome", "https://one.example.com")
        val second = store.issue("com.android.chrome", "https://two.example.com")
        val third = store.issue("com.android.chrome", "https://three.example.com")

        assertFalse(store.consume(first, "com.android.chrome", "https://one.example.com"))
        assertTrue(store.consume(second, "com.android.chrome", "https://two.example.com"))
        assertTrue(store.consume(third, "com.android.chrome", "https://three.example.com"))
    }

    @Test
    fun `verifier rejects forged AssistStructure packageName even when signing cert for forged package is trusted`() {
        val store = AutofillUnlockNonceStore(nowMillis = { 1_000L })
        val nonce = store.issue("com.attacker.phish", "androidapp://com.attacker.phish")
        val forgedForm = ParsedAutofillForm(
            usernameIds = listOf("u"),
            passwordIds = listOf("p"),
            webDomain = "bank.example.com",
            webScheme = "https",
            packageName = "com.android.chrome",
        )
        var inspectedPackage: String? = null

        val verified = AutofillUnlockRequestVerifier.verifyAndConsume(
            callingPackage = "com.attacker.phish",
            parsed = forgedForm,
            boundCaller = "com.attacker.phish",
            boundTarget = "https://bank.example.com",
            nonce = nonce,
            selfPackageName = volaPackage,
            nonceStore = store,
            resolveCallerSigning = { pkg ->
                inspectedPackage = pkg
                CallerSigningInfo(setOf(chromeDigest), hasMultipleSigners = false)
            },
        )

        assertNull(verified)
        assertNull("Signing lookup must never run for forged structure package", inspectedPackage)
        assertFalse(store.consume(nonce, "com.attacker.phish", "androidapp://com.attacker.phish"))
    }

    @Test
    fun `verifier rejects missing callingPackage, forged boundTarget, wrong cert, and replay`() {
        val store = AutofillUnlockNonceStore(nowMillis = { 1_000L })
        val chromeForm = ParsedAutofillForm(
            usernameIds = listOf("u"),
            passwordIds = listOf("p"),
            webDomain = "bank.example.com",
            webScheme = "https",
            packageName = "com.android.chrome",
        )

        // Missing ATMS callingPackage -> rejected.
        val missingCallerNonce = store.issue("com.android.chrome", "https://bank.example.com")
        assertNull(
            AutofillUnlockRequestVerifier.verifyAndConsume(
                callingPackage = null,
                parsed = chromeForm,
                boundCaller = "com.android.chrome",
                boundTarget = "https://bank.example.com",
                nonce = missingCallerNonce,
                selfPackageName = volaPackage,
                nonceStore = store,
                resolveCallerSigning = { CallerSigningInfo(setOf(chromeDigest), false) },
            ),
        )

        // Target swapped via fillIn AssistStructure (bound to login.example.com, fillIn claims bank.example.com) -> rejected.
        val swappedTargetNonce = store.issue("com.android.chrome", "https://login.example.com")
        assertNull(
            AutofillUnlockRequestVerifier.verifyAndConsume(
                callingPackage = "com.android.chrome",
                parsed = chromeForm,
                boundCaller = "com.android.chrome",
                boundTarget = "https://login.example.com",
                nonce = swappedTargetNonce,
                selfPackageName = volaPackage,
                nonceStore = store,
                resolveCallerSigning = { CallerSigningInfo(setOf(chromeDigest), false) },
            ),
        )

        // Wrong signing cert for caller -> rejected.
        val wrongCertNonce = store.issue("com.android.chrome", "https://bank.example.com")
        assertNull(
            AutofillUnlockRequestVerifier.verifyAndConsume(
                callingPackage = "com.android.chrome",
                parsed = chromeForm,
                boundCaller = "com.android.chrome",
                boundTarget = "https://bank.example.com",
                nonce = wrongCertNonce,
                selfPackageName = volaPackage,
                nonceStore = store,
                resolveCallerSigning = { CallerSigningInfo(setOf(attackerDigest), false) },
            ),
        )

        // Legitimate verified browser request passes exactly once, then replay is rejected.
        val validNonce = store.issue("com.android.chrome", "https://bank.example.com")
        var checkedPackage: String? = null
        val firstTarget = AutofillUnlockRequestVerifier.verifyAndConsume(
            callingPackage = "com.android.chrome",
            parsed = chromeForm,
            boundCaller = "com.android.chrome",
            boundTarget = "https://bank.example.com",
            nonce = validNonce,
            selfPackageName = volaPackage,
            nonceStore = store,
            resolveCallerSigning = { pkg ->
                checkedPackage = pkg
                CallerSigningInfo(setOf(chromeDigest), false)
            },
        )
        assertNotNull(firstTarget)
        assertEquals("https://bank.example.com", firstTarget!!.canonicalKey)
        assertEquals("com.android.chrome", checkedPackage)

        // Replay of the exact same request must be rejected.
        assertNull(
            AutofillUnlockRequestVerifier.verifyAndConsume(
                callingPackage = "com.android.chrome",
                parsed = chromeForm,
                boundCaller = "com.android.chrome",
                boundTarget = "https://bank.example.com",
                nonce = validNonce,
                selfPackageName = volaPackage,
                nonceStore = store,
                resolveCallerSigning = { CallerSigningInfo(setOf(chromeDigest), false) },
            ),
        )
    }

    @Test
    fun `verifier accepts legitimate self-browser HTTPS request without external signing lookup`() {
        val store = AutofillUnlockNonceStore(nowMillis = { 1_000L })
        val nonce = store.issue(volaPackage, "https://bank.example.com:8443")
        val selfForm = ParsedAutofillForm(
            usernameIds = listOf("u"),
            passwordIds = listOf("p"),
            webDomain = "bank.example.com:8443",
            webScheme = "https",
            packageName = volaPackage,
        )
        var signingCalled = false

        val verified = AutofillUnlockRequestVerifier.verifyAndConsume(
            callingPackage = volaPackage,
            parsed = selfForm,
            boundCaller = volaPackage,
            boundTarget = "https://bank.example.com:8443",
            nonce = nonce,
            selfPackageName = volaPackage,
            nonceStore = store,
            resolveCallerSigning = {
                signingCalled = true
                CallerSigningInfo(emptySet(), false)
            },
        )

        assertNotNull(verified)
        assertEquals("https://bank.example.com:8443", verified!!.canonicalKey)
        assertFalse(signingCalled)
    }
}
