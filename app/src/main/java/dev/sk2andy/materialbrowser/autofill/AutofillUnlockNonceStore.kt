/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package dev.sk2andy.materialbrowser.autofill

import java.security.SecureRandom
import java.util.Locale

/**
 * In-process, single-use, time-bounded registry binding an Android Autofill authentication
 * `PendingIntent` to the verified calling package and canonical [AutofillTarget.canonicalKey].
 *
 * Prevents untrusted autofill clients from replaying an `IntentSender` or substituting a forged
 * `AssistStructure` via `Intent.fillIn` to request credentials for another site or caller.
 */
internal class AutofillUnlockNonceStore(
    private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
    private val maxEntries: Int = MAX_ENTRIES,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
) {
    private data class BoundRequest(
        val callerPackage: String,
        val targetKey: String,
        val issuedAtMillis: Long,
    )

    private val entries = LinkedHashMap<String, BoundRequest>()

    @Synchronized
    fun issue(callerPackage: String, targetKey: String): String {
        val normalizedCaller = callerPackage.trim().lowercase(Locale.ROOT)
        val normalizedTarget = targetKey.trim()
        require(normalizedCaller.isNotEmpty()) { "callerPackage must not be blank" }
        require(normalizedTarget.isNotEmpty()) { "targetKey must not be blank" }

        val now = nowMillis()
        purgeExpiredLocked(now)
        while (entries.size >= maxEntries) {
            val oldestKey = entries.entries.firstOrNull()?.key ?: break
            entries.remove(oldestKey)
        }

        val tokenBytes = ByteArray(TOKEN_BYTES)
        random.nextBytes(tokenBytes)
        val token = tokenBytes.joinToString(separator = "") { byte -> "%02x".format(Locale.ROOT, byte) }
        entries[token] = BoundRequest(
            callerPackage = normalizedCaller,
            targetKey = normalizedTarget,
            issuedAtMillis = now,
        )
        return token
    }

    /**
     * Atomically consumes [nonce] (strictly single-use) and returns `true` only if it existed,
     * has not expired, and matches both [callerPackage] and [targetKey].
     *
     * Even when [callerPackage] or [targetKey] does not match, an existing [nonce] is removed so
     * a malicious caller cannot probe or retry it.
     */
    @Synchronized
    fun consume(
        nonce: String?,
        callerPackage: String?,
        targetKey: String?,
    ): Boolean {
        val now = nowMillis()
        purgeExpiredLocked(now)
        val trimmedNonce = nonce?.trim()?.takeIf { it.length == TOKEN_HEX_LENGTH } ?: return false
        val record = entries.remove(trimmedNonce) ?: return false
        if (now < record.issuedAtMillis || now - record.issuedAtMillis > ttlMillis) return false

        val normalizedCaller = callerPackage?.trim()?.lowercase(Locale.ROOT)
            ?.takeIf(String::isNotEmpty) ?: return false
        val normalizedTarget = targetKey?.trim()?.takeIf(String::isNotEmpty) ?: return false
        return record.callerPackage == normalizedCaller && record.targetKey == normalizedTarget
    }

    /** Burns [nonce] unconditionally (used on early validation failure before target resolution). */
    @Synchronized
    fun invalidate(nonce: String?) {
        val trimmedNonce = nonce?.trim()?.takeIf { it.length == TOKEN_HEX_LENGTH } ?: return
        entries.remove(trimmedNonce)
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    private fun purgeExpiredLocked(now: Long) {
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            if (now < entry.issuedAtMillis || now - entry.issuedAtMillis > ttlMillis) {
                iterator.remove()
            }
        }
    }

    internal companion object {
        /** Matches VaultAutoLock.DEFAULT_TIMEOUT_MILLIS (5 minutes) so pausing on a login form does not fail silently. */
        const val DEFAULT_TTL_MILLIS = 300_000L
        const val MAX_ENTRIES = 64
        private const val TOKEN_BYTES = 32
        private const val TOKEN_HEX_LENGTH = TOKEN_BYTES * 2
    }
}

internal object VolaAutofillUnlockNonces {
    const val EXTRA_UNLOCK_NONCE = "dev.sk2andy.materialbrowser.autofill.EXTRA_UNLOCK_NONCE"
    const val EXTRA_BOUND_TARGET = "dev.sk2andy.materialbrowser.autofill.EXTRA_BOUND_TARGET"
    const val EXTRA_BOUND_CALLER = "dev.sk2andy.materialbrowser.autofill.EXTRA_BOUND_CALLER"

    val store = AutofillUnlockNonceStore()
}

/**
 * Pure JVM-testable verification gate for [VolaAutofillUnlockActivity]:
 * 1. Verifies the unforgeable ATMS [callingPackage] matches both `parsed.packageName` and the
 *    service-bound `boundCaller`.
 * 2. Resolves caller signing certificates for [callingPackage] (never the untrusted structure).
 * 3. Re-resolves [AutofillTarget] and verifies it matches the service-bound [boundTarget].
 * 4. Atomically consumes the single-use [nonce] from [nonceStore].
 */
internal object AutofillUnlockRequestVerifier {
    fun <ID : Any> verifyAndConsume(
        callingPackage: String?,
        parsed: ParsedAutofillForm<ID>,
        boundCaller: String?,
        boundTarget: String?,
        nonce: String?,
        selfPackageName: String,
        nonceStore: AutofillUnlockNonceStore,
        resolveCallerSigning: (String) -> CallerSigningInfo,
        trustedBrowserDigests: Map<String, Set<String>> = TrustedAutofillBrowsers.TRUSTED_BROWSER_SIGNING_DIGESTS,
    ): AutofillTarget? {
        val caller = callingPackage?.trim()?.takeIf(String::isNotEmpty)
        val parsedPackage = parsed.packageName?.trim()?.takeIf(String::isNotEmpty)
        val expectedCaller = boundCaller?.trim()?.takeIf(String::isNotEmpty)
        val expectedTarget = boundTarget?.trim()?.takeIf(String::isNotEmpty)

        if (
            caller == null ||
            parsedPackage == null ||
            expectedCaller == null ||
            expectedTarget == null ||
            !caller.equals(parsedPackage, ignoreCase = true) ||
            !caller.equals(expectedCaller, ignoreCase = true) ||
            !parsed.hasCredentialsFields
        ) {
            nonceStore.invalidate(nonce)
            return null
        }

        val callerSigning = if (
            parsed.webDomain != null &&
            !caller.equals(selfPackageName, ignoreCase = true)
        ) {
            resolveCallerSigning(caller)
        } else {
            CallerSigningInfo(emptySet(), hasMultipleSigners = false)
        }

        val target = AutofillMatchRules.resolveTarget(
            form = parsed.copy(packageName = caller),
            selfPackageName = selfPackageName,
            callingSigningDigestsSha256 = callerSigning.digestsSha256,
            hasMultipleSigners = callerSigning.hasMultipleSigners,
            trustedBrowserDigests = trustedBrowserDigests,
        )
        if (target == null || target.canonicalKey != expectedTarget) {
            nonceStore.invalidate(nonce)
            return null
        }

        if (!nonceStore.consume(nonce = nonce, callerPackage = caller, targetKey = target.canonicalKey)) {
            return null
        }
        return target
    }
}
