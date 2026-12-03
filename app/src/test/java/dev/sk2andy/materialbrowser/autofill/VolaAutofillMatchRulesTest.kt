/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package dev.sk2andy.materialbrowser.autofill

import dev.sk2andy.materialbrowser.shared.credentials.VaultLogin
import dev.sk2andy.materialbrowser.shared.credentials.VaultLoginHint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun `matches only exact HTTPS host and port and rejects cross-subdomain or cross-port logins`() {
        val exactOld = login("1", "https://login.example.com", "exact@example.com", lastUsedAtMillis = 10L)
        val exactDefaultPort = login("1b", "https://login.example.com:443", "exact443@example.com", lastUsedAtMillis = 20L)
        val differentPort = login("1c", "https://login.example.com:8443", "port8443@example.com", lastUsedAtMillis = 999L)
        val rootRecent = login("2", "https://example.com", "root@example.com", lastUsedAtMillis = 999L)
        val siblingSubdomain = login("2b", "https://user-content.example.com", "sibling@example.com", lastUsedAtMillis = 999L)
        val otherSite = login("3", "https://evil-example.com", "evil@example.com", lastUsedAtMillis = 1000L)
        val suffixSpoof = login("4", "https://example.com.attacker.net", "spoof@example.com")

        val target = AutofillMatchRules.resolveWebTarget("login.example.com", "https")
        assertNotNull(target)
        assertEquals("login.example.com", target!!.host)
        assertEquals(443, target.port)
        assertEquals("example.com", target.registrableDomain)
        assertEquals("https://login.example.com", target.canonicalKey)

        val matched = AutofillMatchRules.matchingLogins(
            listOf(rootRecent, siblingSubdomain, otherSite, suffixSpoof, differentPort, exactOld, exactDefaultPort),
            target,
        )
        assertEquals(listOf("1b", "1"), matched.map(VaultLogin::id))

        val portTarget = AutofillMatchRules.resolveWebTarget("login.example.com:8443", "https")
        assertNotNull(portTarget)
        assertEquals(8443, portTarget!!.port)
        assertEquals("https://login.example.com:8443", portTarget.canonicalKey)
        assertEquals("login.example.com:8443", portTarget.displaySite)
        assertEquals(
            listOf("1c"),
            AutofillMatchRules.matchingLogins(
                listOf(exactOld, exactDefaultPort, differentPort),
                portTarget,
            ).map(VaultLogin::id),
        )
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
        val bankExactTarget = AutofillMatchRules.resolveWebTarget("bank.co.uk", "https")!!
        val bankSubTarget = AutofillMatchRules.resolveWebTarget("auth.bank.co.uk", "https")!!
        val otherUkTarget = AutofillMatchRules.resolveWebTarget("other.co.uk", "https")!!
        assertEquals(listOf("bank"), AutofillMatchRules.matchingLogins(listOf(bankUk), bankExactTarget).map(VaultLogin::id))
        assertEquals(emptyList<VaultLogin>(), AutofillMatchRules.matchingLogins(listOf(bankUk), bankSubTarget))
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
            AutofillGateDecision.Ignore,
            AutofillMatchRules.gateDecision(
                transferLockActive = false,
                vaultExists = true,
                vaultUnlocked = false,
                hasCredentialFields = true,
                hasValidTarget = true,
                hasMatchingHints = false,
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
                hasMatchingHints = true,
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
                hasMatchingHints = false,
            ),
        )
    }

    @Test
    fun `matchingHints suppresses unlock prompt for androidapp targets and non-matching web origins`() {
        val hints = listOf(
            VaultLoginHint(
                id = "h1",
                origin = "https://bank.example.com",
                formActionOrigin = null,
                httpRealm = null,
                username = "alice",
                lastUsedAtMillis = 100L,
            ),
            VaultLoginHint(
                id = "h2",
                origin = "https://bank.example.com:8443",
                formActionOrigin = null,
                httpRealm = null,
                username = "alice-port",
                lastUsedAtMillis = 100L,
            ),
            VaultLoginHint(
                id = "h3",
                origin = "https://bank.example.com",
                formActionOrigin = null,
                httpRealm = "basic",
                username = "realm-user",
                lastUsedAtMillis = 100L,
            ),
        )

        val exactWeb = AutofillMatchRules.resolveWebTarget("bank.example.com", "https")!!
        val portWeb = AutofillMatchRules.resolveWebTarget("bank.example.com:8443", "https")!!
        val subWeb = AutofillMatchRules.resolveWebTarget("evil.bank.example.com", "https")!!
        val nativeApp = AutofillMatchRules.resolveAndroidAppTarget("com.example.chat", "io.github.mikespl187.vola")!!

        assertEquals(listOf("h1"), AutofillMatchRules.matchingHints(hints, exactWeb).map(VaultLoginHint::id))
        assertEquals(listOf("h2"), AutofillMatchRules.matchingHints(hints, portWeb).map(VaultLoginHint::id))
        assertEquals(emptyList<VaultLoginHint>(), AutofillMatchRules.matchingHints(hints, subWeb))
        assertEquals(emptyList<VaultLoginHint>(), AutofillMatchRules.matchingHints(hints, nativeApp))
    }

    @Test
    fun `resolveTarget rejects spoofed webDomain from untrusted or wrong-certificate callers`() {
        val chromeDigest = "f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83"
        val firefoxDigest = "A7:8B:62:A5:16:5B:44:94:B2:FE:AD:9E:76:A2:80:D2:2D:93:7F:EE:62:51:AE:CE:59:94:46:B2:EA:31:9B:04"
        val attackerDigest = "0000000000000000000000000000000000000000000000000000000000000000"
        val volaPackage = "io.github.mikespl187.vola"

        fun webForm(callingPackage: String?) = ParsedAutofillForm(
            usernameIds = listOf("u"),
            passwordIds = listOf("p"),
            webDomain = "accounts.google.com",
            webScheme = "https",
            packageName = callingPackage,
        )

        // Malicious native app spoofing webDomain with no cert or any cert -> rejected!
        assertNull(
            AutofillMatchRules.resolveTarget(
                form = webForm("com.attacker.phish"),
                selfPackageName = volaPackage,
                callingSigningDigestsSha256 = setOf(attackerDigest),
            ),
        )
        assertNull(
            AutofillMatchRules.resolveTarget(
                form = webForm("com.attacker.phish"),
                selfPackageName = volaPackage,
                callingSigningDigestsSha256 = setOf(chromeDigest),
            ),
        )
        // Missing calling package -> rejected!
        assertNull(
            AutofillMatchRules.resolveTarget(
                form = webForm(null),
                selfPackageName = volaPackage,
                callingSigningDigestsSha256 = setOf(chromeDigest),
            ),
        )
        // Known browser package name with wrong or missing signing digest -> rejected!
        assertNull(
            AutofillMatchRules.resolveTarget(
                form = webForm("com.android.chrome"),
                selfPackageName = volaPackage,
                callingSigningDigestsSha256 = setOf(attackerDigest),
            ),
        )
        assertNull(
            AutofillMatchRules.resolveTarget(
                form = webForm("com.android.chrome"),
                selfPackageName = volaPackage,
                callingSigningDigestsSha256 = emptySet(),
            ),
        )
        // Multi-signer APK mixing a trusted cert with an untrusted co-signer -> rejected!
        assertNull(
            AutofillMatchRules.resolveTarget(
                form = webForm("com.android.chrome"),
                selfPackageName = volaPackage,
                callingSigningDigestsSha256 = setOf(chromeDigest, attackerDigest),
                hasMultipleSigners = true,
            ),
        )

        // Verified Chrome and Firefox (including colon-formatted uppercase digest) -> accepted!
        val chromeTarget = AutofillMatchRules.resolveTarget(
            form = webForm("com.android.chrome"),
            selfPackageName = volaPackage,
            callingSigningDigestsSha256 = setOf(chromeDigest),
        )
        assertEquals(AutofillTarget.Web("accounts.google.com", "google.com"), chromeTarget)

        val firefoxTarget = AutofillMatchRules.resolveTarget(
            form = webForm("org.mozilla.firefox"),
            selfPackageName = volaPackage,
            callingSigningDigestsSha256 = setOf(firefoxDigest),
        )
        assertEquals(AutofillTarget.Web("accounts.google.com", "google.com"), firefoxTarget)

        // Vola itself -> accepted for HTTPS webDomain (even without external cert lookup).
        val selfTarget = AutofillMatchRules.resolveTarget(
            form = webForm(volaPackage),
            selfPackageName = volaPackage,
        )
        assertEquals(AutofillTarget.Web("accounts.google.com", "google.com"), selfTarget)

        // Native app WITHOUT webDomain still resolves strictly as AndroidApp.
        val nativeForm = ParsedAutofillForm(
            usernameIds = listOf("u"),
            passwordIds = listOf("p"),
            webDomain = null,
            webScheme = null,
            packageName = "com.example.chat",
        )
        assertEquals(
            AutofillTarget.AndroidApp("com.example.chat", "androidapp://com.example.chat"),
            AutofillMatchRules.resolveTarget(nativeForm, selfPackageName = volaPackage),
        )

        // Pure helper rejects malformed digests.
        assertNull(TrustedAutofillBrowsers.normalizeDigest("not-a-sha256"))
        assertFalse(
            TrustedAutofillBrowsers.isTrustedWebDomainCaller(
                callingPackageName = "com.android.chrome",
                callingSigningDigestsSha256 = setOf("short"),
                selfPackageName = volaPackage,
            ),
        )
        assertTrue(
            TrustedAutofillBrowsers.isTrustedWebDomainCaller(
                callingPackageName = volaPackage,
                callingSigningDigestsSha256 = emptySet(),
                selfPackageName = volaPackage,
            ),
        )
    }

    @Test
    fun `registrableDomain uses full PSL to isolate multi-tenant shared hosting and ccTLD tenants`() {
        // 3-label private suffix: s3.amazonaws.com
        val s3Victim = login("s3-victim", "https://victim.s3.amazonaws.com", "victim")
        val s3AttackerTarget = AutofillMatchRules.resolveWebTarget("attacker.s3.amazonaws.com", "https")!!
        assertEquals("attacker.s3.amazonaws.com", s3AttackerTarget.registrableDomain)
        assertEquals(emptyList<VaultLogin>(), AutofillMatchRules.matchingLogins(listOf(s3Victim), s3AttackerTarget))
        assertNull(AutofillMatchRules.registrableDomain("s3.amazonaws.com"))

        // Private multi-tenant suffixes listed in Mozilla PSL (absent from the old hardcoded set)
        listOf(
            "blogspot.com",
            "herokuapp.com",
            "firebaseapp.com",
            "duckdns.org",
        ).forEach { suffix ->
            assertNull("PSL root $suffix must return null", AutofillMatchRules.registrableDomain(suffix))
            val victimLogin = login("v-$suffix", "https://victim.$suffix", "victim")
            val attackerTarget = AutofillMatchRules.resolveWebTarget("attacker.$suffix", "https")!!
            assertEquals("attacker.$suffix", attackerTarget.registrableDomain)
            assertEquals(
                "Tenants on $suffix must stay isolated",
                emptyList<VaultLogin>(),
                AutofillMatchRules.matchingLogins(listOf(victimLogin), attackerTarget),
            )
        }

        // ccTLD second-level public suffixes absent from the old hardcoded set
        listOf("com.vn", "co.id", "com.my", "edu.cn").forEach { suffix ->
            assertNull("ccTLD suffix $suffix must return null", AutofillMatchRules.registrableDomain(suffix))
            val bankLogin = login("bank-$suffix", "https://bank.$suffix", "alice")
            val bankExact = AutofillMatchRules.resolveWebTarget("bank.$suffix", "https")!!
            val bankSub = AutofillMatchRules.resolveWebTarget("auth.bank.$suffix", "https")!!
            val attackerSite = AutofillMatchRules.resolveWebTarget("attacker.$suffix", "https")!!
            assertEquals("bank.$suffix", bankSub.registrableDomain)
            assertEquals(listOf("bank-$suffix"), AutofillMatchRules.matchingLogins(listOf(bankLogin), bankExact).map(VaultLogin::id))
            assertEquals(emptyList<VaultLogin>(), AutofillMatchRules.matchingLogins(listOf(bankLogin), bankSub))
            assertEquals(emptyList<VaultLogin>(), AutofillMatchRules.matchingLogins(listOf(bankLogin), attackerSite))
        }

        // Unlisted TLD returns null registrableDomain -> exact host still matches, sibling subdomain does not.
        assertNull(AutofillMatchRules.registrableDomain("app.corp.invalid"))
        val exactUnlisted = login("u1", "https://app.corp.invalid", "alice")
        val exactTarget = AutofillMatchRules.resolveWebTarget("app.corp.invalid", "https")!!
        val siblingTarget = AutofillMatchRules.resolveWebTarget("other.corp.invalid", "https")!!
        assertEquals(listOf("u1"), AutofillMatchRules.matchingLogins(listOf(exactUnlisted), exactTarget).map(VaultLogin::id))
        assertEquals(emptyList<VaultLogin>(), AutofillMatchRules.matchingLogins(listOf(exactUnlisted), siblingTarget))
    }
}
