package dev.sk2andy.materialbrowser.browser.gecko

import dev.sk2andy.materialbrowser.browser.AndroidBrowserEngineCapabilities
import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyPolicy
import dev.sk2andy.materialbrowser.browser.gecko.GeckoContentBlockingCounts.BlockedEvent
import dev.sk2andy.materialbrowser.browser.protection.SiteProtectionCounts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.ContentBlockingController.Event

class GeckoSiteProtectionTest {
    private val registrable = mapOf(
        "maps.example.com" to "example.com",
        "www.bbc.co.uk" to "bbc.co.uk",
    )

    @Test
    fun `each excepted site switches every fingerprinting target off for its pages and frames`() {
        val value = GeckoFingerprintingExceptions.prefValue(listOf("maps.example.com")) { registrable[it] }

        assertEquals(
            """[{"firstPartyDomain":"example.com","overrides":"-AllTargets"},""" +
                """{"firstPartyDomain":"example.com","thirdPartyDomain":"*","overrides":"-AllTargets"}]""",
            value,
        )
    }

    @Test
    fun `domains are registrable, unique and sorted`() {
        val value = GeckoFingerprintingExceptions.prefValue(
            listOf("www.bbc.co.uk", "maps.example.com", "MAPS.EXAMPLE.COM", "solo.test"),
        ) { registrable[it] }

        val domains = Regex(""""firstPartyDomain":"([^"]+)"""").findAll(value).map { it.groupValues[1] }.distinct().toList()
        assertEquals(listOf("bbc.co.uk", "example.com", "solo.test"), domains)
    }

    @Test
    fun `no exception, or only unsafe hosts, restores gecko's default`() {
        assertEquals("", GeckoFingerprintingExceptions.prefValue(emptyList()) { null })
        assertEquals("", GeckoFingerprintingExceptions.prefValue(listOf("\"},{\"x", "localhost")) { null })
    }

    @Test
    fun `hosts gecko accepts include long gTLDs and IDN punycode while invalid hosts remain rejected`() {
        val accepted = mapOf(
            "пример.рф" to "xn--e1afmkfd.xn--p1ai",
            "studio.digital" to "studio.digital",
            "core.network" to "core.network",
            "shop.online" to "shop.online",
            "news.museum" to "news.museum",
            "a.digital" to "a.digital",
            "foo.xn--80aswg" to "foo.xn--80aswg",
        )
        accepted.forEach { (host, expectedDomain) ->
            assertTrue(host, GeckoFingerprintingExceptions.supports(host) { null })
            assertEquals(
                """[{"firstPartyDomain":"$expectedDomain","overrides":"-AllTargets"},""" +
                    """{"firstPartyDomain":"$expectedDomain","thirdPartyDomain":"*","overrides":"-AllTargets"}]""",
                GeckoFingerprintingExceptions.prefValue(listOf(host)) { null },
            )
        }
        assertTrue(GeckoFingerprintingExceptions.supports("maps.example.com") { registrable[it] })

        val rejected = listOf(
            "com",
            "xn--p1ai",
            "192.168.0.1",
            "example.c0m",
            "*.example.com",
            "a..com",
            "-a.com",
            "a.-b.com",
            "localhost",
            "example.com:8443",
            "${"a".repeat(60)}.${"b".repeat(60)}.${"c".repeat(60)}.${"d".repeat(60)}.example.com",
        )
        assertEquals("", GeckoFingerprintingExceptions.prefValue(rejected) { null })
        rejected.forEach { host -> assertFalse(host, GeckoFingerprintingExceptions.supports(host) { null }) }
    }

    @Test
    fun `blocked sites count once per kind and domain, partitioned cookies are not blocked`() {
        val sites = mapOf("a.tracker.example" to "tracker.example", "b.tracker.example" to "tracker.example")
        val counts = GeckoContentBlockingCounts.counts(
            listOf(
                BlockedEvent("https://a.tracker.example", Event.BLOCKED_TRACKING_CONTENT, blocked = true),
                BlockedEvent("https://b.tracker.example:8443", Event.BLOCKED_TRACKING_CONTENT, blocked = true),
                BlockedEvent("https://ads.example", Event.BLOCKED_TRACKING_CONTENT, blocked = true),
                BlockedEvent("https://ads.example", Event.BLOCKED_TRACKING_CONTENT, blocked = true),
                BlockedEvent("https://pixel.example", Event.REPLACED_TRACKING_CONTENT, blocked = true),
                BlockedEvent("https://email.example", Event.BLOCKED_EMAILTRACKING_CONTENT, blocked = true),
                BlockedEvent("https://bounce.example", Event.PURGED_BOUNCETRACKER, blocked = true),
                BlockedEvent("https://seen.example", Event.LOADED_LEVEL_1_TRACKING_CONTENT, blocked = false),
                BlockedEvent("https://fp.example", Event.BLOCKED_FINGERPRINTING_CONTENT, blocked = true),
                BlockedEvent("https://fp.example", Event.BLOCKED_SUSPICIOUS_FINGERPRINTING, blocked = true),
                BlockedEvent("https://fp2.example", Event.REPLACED_FINGERPRINTING_CONTENT, blocked = true),
                BlockedEvent("https://miner.example", Event.BLOCKED_CRYPTOMINING_CONTENT, blocked = true),
                BlockedEvent("https://social.example", Event.BLOCKED_SOCIALTRACKING_CONTENT, blocked = true),
                BlockedEvent("https://social.example", Event.COOKIES_BLOCKED_SOCIALTRACKER, blocked = true),
                BlockedEvent("https://cookie.example", Event.COOKIES_BLOCKED_TRACKER, blocked = true),
                BlockedEvent("https://ads.example", Event.COOKIES_PARTITIONED_TRACKER, blocked = true),
                BlockedEvent(null, Event.BLOCKED_TRACKING_CONTENT, blocked = true),
                BlockedEvent("moz-nullprincipal:{x}", Event.BLOCKED_TRACKING_CONTENT, blocked = true),
            ),
        ) { host -> sites[host] }

        assertEquals(
            SiteProtectionCounts(
                trackerSites = 5,
                fingerprinterSites = 2,
                cryptominerSites = 1,
                socialTrackerSites = 1,
                trackingCookieSites = 2,
            ),
            counts,
        )
        assertEquals(11, counts.total)
    }

    @Test
    fun `no log is no counts and empty log yields zero counts`() {
        assertNull(GeckoContentBlockingCounts.fromLog(null))
        assertEquals(SiteProtectionCounts(), GeckoContentBlockingCounts.fromLog(emptyList()))
    }

    @Test
    fun `etp anti-tracking constants cover default fstp cryptomining stp and strict`() {
        assertEquals(
            ContentBlocking.AntiTracking.DEFAULT or
                ContentBlocking.AntiTracking.FINGERPRINTING or
                ContentBlocking.AntiTracking.CRYPTOMINING or
                ContentBlocking.AntiTracking.STP,
            GeckoEtpPolicyRules.DEFAULT_ANTI_TRACKING,
        )
        assertEquals(
            ContentBlocking.AntiTracking.STRICT or ContentBlocking.AntiTracking.STP,
            GeckoEtpPolicyRules.STRICT_ANTI_TRACKING,
        )
    }

    @Test
    fun `useTrackingProtection enables native etp for standard and strict and disables for off or paused`() {
        val standard = GeckoPrivacyPolicy.Disabled.copy(
            pageHost = "news.example",
            engineTrackingProtection = true,
        )
        val strict = standard.copy(strictBlocking = true)
        val off = standard.copy(engineTrackingProtection = false)
        val paused = standard.copy(pausedHosts = setOf("news.example"))

        assertTrue(GeckoEtpPolicyRules.useTrackingProtection(standard, "https://news.example/article"))
        assertTrue(GeckoEtpPolicyRules.useTrackingProtection(standard, null))
        assertTrue(GeckoEtpPolicyRules.useTrackingProtection(strict, "https://news.example/article"))
        assertFalse(GeckoEtpPolicyRules.useTrackingProtection(off, "https://news.example/article"))
        assertFalse(GeckoEtpPolicyRules.useTrackingProtection(paused, "https://sub.news.example/article"))
        assertFalse(GeckoEtpPolicyRules.useTrackingProtection(paused, null))
        assertTrue(GeckoEtpPolicyRules.useTrackingProtection(paused, "https://other.example/"))
    }

    @Test
    fun `desiredEtpLevel elevates to strict only while an active unpaused strict session exists`() {
        val standard = GeckoPrivacyPolicy.Disabled.copy(
            pageHost = "news.example",
            engineTrackingProtection = true,
            strictBlocking = false,
        )
        val strict = standard.copy(
            pageHost = "bank.example",
            strictBlocking = true,
        )
        val pausedStrict = strict.copy(pausedHosts = setOf("bank.example"))
        val offStrict = strict.copy(engineTrackingProtection = false)

        assertEquals(
            GeckoEtpPolicyRules.EtpMode.Default,
            GeckoEtpPolicyRules.desiredEtpLevel(emptyList()),
        )
        assertEquals(
            GeckoEtpPolicyRules.EtpMode.Default,
            GeckoEtpPolicyRules.desiredEtpLevel(listOf(true to standard, false to strict)),
        )
        assertEquals(
            GeckoEtpPolicyRules.EtpMode.Default,
            GeckoEtpPolicyRules.desiredEtpLevel(listOf(true to pausedStrict, true to offStrict)),
        )
        assertEquals(
            GeckoEtpPolicyRules.EtpMode.Strict,
            GeckoEtpPolicyRules.desiredEtpLevel(listOf(false to standard, true to strict)),
        )
        // Switching away or closing reverts to Default.
        assertEquals(
            GeckoEtpPolicyRules.EtpMode.Default,
            GeckoEtpPolicyRules.desiredEtpLevel(listOf(true to standard)),
        )
    }

    @Test
    fun `only gecko turns fingerprinting protection off per site`() {
        assertTrue(AndroidBrowserEngineCapabilities.GeckoView.perSiteFingerprintingProtection)
        assertFalse(AndroidBrowserEngineCapabilities.SystemWebView.perSiteFingerprintingProtection)
    }

    @Test
    fun `cookie behavior uses total cookie protection by default and accepts all on override`() {
        assertEquals(
            ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS,
            GeckoCookieBehaviorRules.desiredBehavior(
                globallyBlocked = true,
                hasActiveSiteException = false,
            ),
        )
        assertEquals(
            ContentBlocking.CookieBehavior.ACCEPT_ALL,
            GeckoCookieBehaviorRules.desiredBehavior(
                globallyBlocked = true,
                hasActiveSiteException = true,
            ),
        )
        assertEquals(
            ContentBlocking.CookieBehavior.ACCEPT_ALL,
            GeckoCookieBehaviorRules.desiredBehavior(
                globallyBlocked = false,
                hasActiveSiteException = false,
            ),
        )
    }

    @Test
    fun `webcompat fingerprinting exceptions protect google auth and captcha hosts by default without collapsing parent domains`() {
        val parentDomains = registrable + mapOf(
            "accounts.google.com" to "google.com",
            "id.google.com" to "google.com",
            "id.l.google.com" to "google.com",
            "challenges.cloudflare.com" to "cloudflare.com",
            "appleid.apple.com" to "apple.com",
            "login.microsoftonline.com" to "microsoftonline.com",
        )
        val value = GeckoFingerprintingExceptions.prefValueWithWebCompat(emptyList()) { parentDomains[it] }
        assertTrue(value.contains(""""firstPartyDomain":"accounts.google.com""""))
        assertTrue(value.contains(""""firstPartyDomain":"id.google.com""""))
        assertTrue(value.contains(""""firstPartyDomain":"id.l.google.com""""))
        assertTrue(value.contains(""""firstPartyDomain":"challenges.cloudflare.com""""))
        assertFalse(value.contains(""""firstPartyDomain":"google.com""""))
        assertFalse(value.contains(""""firstPartyDomain":"cloudflare.com""""))
        assertFalse(value.contains(""""firstPartyDomain":"apple.com""""))
        assertFalse(value.contains(""""firstPartyDomain":"microsoftonline.com""""))

        val withUserSite = GeckoFingerprintingExceptions.prefValueWithWebCompat(
            listOf("maps.example.com"),
        ) { parentDomains[it] }
        assertTrue(withUserSite.contains(""""firstPartyDomain":"example.com""""))
        assertTrue(withUserSite.contains(""""firstPartyDomain":"id.google.com""""))
        assertFalse(withUserSite.contains(""""firstPartyDomain":"google.com""""))
    }
}
