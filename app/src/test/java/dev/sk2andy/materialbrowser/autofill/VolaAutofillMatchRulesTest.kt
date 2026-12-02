/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package dev.sk2andy.materialbrowser.autofill

import dev.sk2andy.materialbrowser.shared.credentials.VaultLogin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class VolaAutofillMatchRulesTest {
    private fun login(
        id: String,
        origin: String,
        username: String,
        password: String = "s3cr3t-pass",
        lastUsedAtMillis: Long? = null,
        updatedAtMillis: Long = 100L,
        httpRealm: String? = null,
    ) = VaultLogin(
        id = id,
        origin = origin,
        formActionOrigin = null,
        httpRealm = httpRealm,
        username = username,
        password = password,
        createdAtMillis = 50L,
        updatedAtMillis = updatedAtMillis,
        lastUsedAtMillis = lastUsedAtMillis,
        timesUsed = if (lastUsedAtMillis == null) 0 else 1,
    )

    @Test
    fun `matches exact and registrable HTTPS domains with exact prioritized over subdomain`() {
        val exactOld = login("1", "https://login.example.com", "exact@example.com", lastUsedAtMillis = 10L)
        val rootRecent = login("2", "https://example.com", "root@example.com", lastUsedAtMillis = 999L)
        val otherSite = login("3", "https://evil-example.com", "evil@example.com", lastUsedAtMillis = 1000L)
        val suffixSpoof = login("4", "https://example.com.attacker.net", "spoof@example.com")

        val target = AutofillMatchRules.resolveWebTarget("login.example.com", "https")
        assertNotNull(target)
        assertEquals("login.example.com", target!!.host)
        assertEquals("example.com", target.registrableDomain)

        val matched = AutofillMatchRules.matchingLogins(
            listOf(rootRecent, otherSite, suffixSpoof, exactOld),
            target,
        )
        assertEquals(listOf("1", "2"), matched.map(VaultLogin::id))
    }

    @Test
    fun `rejects insecure http, missing scheme, and non-https schemes so HTTPS credentials never leak`() {
        assertNull(AutofillMatchRules.resolveWebTarget("example.com", null))
        assertNull(AutofillMatchRules.resolveWebTarget("example.com", ""))
        assertNull(AutofillMatchRules.resolveWebTarget("example.com", "http"))
        assertNull(AutofillMatchRules.resolveWebTarget("http://example.com", null))
        assertNull(AutofillMatchRules.resolveWebTarget("example.com", "file"))
        assertNull(AutofillMatchRules.resolveWebTarget("example.com", "javascript"))
        assertNull(AutofillMatchRules.resolveWebTarget("example.com", "about"))
        assertNotNull(AutofillMatchRules.resolveWebTarget("https://example.com", null))

        val httpsTarget = AutofillMatchRules.resolveWebTarget("example.com", "https")!!
        val httpLogin = login("http", "http://example.com", "user@example.com")
        assertEquals(emptyList<VaultLogin>(), AutofillMatchRules.matchingLogins(listOf(httpLogin), httpsTarget))
    }

    @Test
    fun `rejects wildcards and respects multi-label public suffixes and shared hosting`() {
        assertNull(AutofillMatchRules.resolveWebTarget("*.example.com", "https"))
        assertNull(AutofillMatchRules.resolveWebTarget("*", "https"))
        assertNull(AutofillMatchRules.resolveWebTarget("user@example.com", "https"))
        assertNull(AutofillMatchRules.resolveWebTarget("example.com/login", "https"))

        val wildcardVaultEntry = login("wild", "https://*.example.com", "wild@example.com")
        val targetExample = AutofillMatchRules.resolveWebTarget("example.com", "https")!!
        assertEquals(emptyList<VaultLogin>(), AutofillMatchRules.matchingLogins(listOf(wildcardVaultEntry), targetExample))

        val victimPages = login("victim", "https://victim.github.io", "victim")
        val attackerPagesTarget = AutofillMatchRules.resolveWebTarget("attacker.github.io", "https")!!
        assertEquals("attacker.github.io", attackerPagesTarget.registrableDomain)
        assertEquals(emptyList<VaultLogin>(), AutofillMatchRules.matchingLogins(listOf(victimPages), attackerPagesTarget))

        val bankUk = login("bank", "https://bank.co.uk", "alice")
        val bankSubTarget = AutofillMatchRules.resolveWebTarget("auth.bank.co.uk", "https")!!
        val otherUkTarget = AutofillMatchRules.resolveWebTarget("other.co.uk", "https")!!
        assertEquals(listOf("bank"), AutofillMatchRules.matchingLogins(listOf(bankUk), bankSubTarget).map(VaultLogin::id))
        assertEquals(emptyList<VaultLogin>(), AutofillMatchRules.matchingLogins(listOf(bankUk), otherUkTarget))
    }

    @Test
    fun `normalizes unicode IDN hosts and matches IP addresses only on exact equality`() {
        val punycodeLogin = login("idn", "https://xn--e1afmkfd.xn--p1ai", "ivan")
        val idnTarget = AutofillMatchRules.resolveWebTarget("пример.рф", "https")
        assertNotNull(idnTarget)
        assertEquals("xn--e1afmkfd.xn--p1ai", idnTarget!!.host)
        assertEquals(listOf("idn"), AutofillMatchRules.matchingLogins(listOf(punycodeLogin), idnTarget).map(VaultLogin::id))

        val ipLogin = login("ip", "https://192.168.1.10", "admin")
        val sameIp = AutofillMatchRules.resolveWebTarget("192.168.1.10", "https")!!
        val otherIp = AutofillMatchRules.resolveWebTarget("192.168.1.11", "https")!!
        assertNull(sameIp.registrableDomain)
        assertEquals(listOf("ip"), AutofillMatchRules.matchingLogins(listOf(ipLogin), sameIp).map(VaultLogin::id))
        assertEquals(emptyList<VaultLogin>(), AutofillMatchRules.matchingLogins(listOf(ipLogin), otherIp))
    }

    @Test
    fun `matches native apps strictly via androidapp scheme and never leaks web credentials`() {
        val nativeLogin = login("app", "androidapp://com.example.chat", "alice")
        val webLogin = login("web", "https://chat.example.com", "alice")
        val otherApp = login("other", "androidapp://com.example.chat.pro", "alice")

        val target = AutofillMatchRules.resolveAndroidAppTarget(
            rawPackageName = "com.example.chat",
            selfPackageName = "io.github.mikespl187.vola",
        )
        assertNotNull(target)
        assertEquals("androidapp://com.example.chat", target!!.canonicalOrigin)

        val matched = AutofillMatchRules.matchingLogins(listOf(nativeLogin, webLogin, otherApp), target)
        assertEquals(listOf("app"), matched.map(VaultLogin::id))

        assertNull(AutofillMatchRules.resolveAndroidAppTarget("io.github.mikespl187.vola", "io.github.mikespl187.vola"))
        assertNull(AutofillMatchRules.resolveAndroidAppTarget("com.android.systemui", "io.github.mikespl187.vola"))
        assertNull(AutofillMatchRules.resolveAndroidAppTarget("com.example.*", "io.github.mikespl187.vola"))
    }

    @Test
    fun `gateDecision never permits plaintext fill when vault is locked, missing, or transfer lock is active`() {
        assertEquals(
            AutofillGateDecision.Ignore,
            AutofillMatchRules.gateDecision(
                transferLockActive = true,
                vaultExists = true,
                vaultUnlocked = true,
                hasCredentialFields = true,
                hasValidTarget = true,
            ),
        )
        assertEquals(
            AutofillGateDecision.Ignore,
            AutofillMatchRules.gateDecision(
                transferLockActive = false,
                vaultExists = false,
                vaultUnlocked = false,
                hasCredentialFields = true,
                hasValidTarget = true,
            ),
        )
        assertEquals(
            AutofillGateDecision.Ignore,
            AutofillMatchRules.gateDecision(
                transferLockActive = false,
                vaultExists = true,
                vaultUnlocked = true,
                hasCredentialFields = false,
                hasValidTarget = true,
            ),
        )
        assertEquals(
            AutofillGateDecision.Ignore,
            AutofillMatchRules.gateDecision(
                transferLockActive = false,
                vaultExists = true,
                vaultUnlocked = true,
                hasCredentialFields = true,
                hasValidTarget = false,
            ),
        )
        assertEquals(
            AutofillGateDecision.RequireUnlock,
            AutofillMatchRules.gateDecision(
                transferLockActive = false,
                vaultExists = true,
                vaultUnlocked = false,
                hasCredentialFields = true,
                hasValidTarget = true,
            ),
        )
        assertEquals(
            AutofillGateDecision.ReadyToFill,
            AutofillMatchRules.gateDecision(
                transferLockActive = false,
                vaultExists = true,
                vaultUnlocked = true,
                hasCredentialFields = true,
                hasValidTarget = true,
            ),
        )
    }
}
