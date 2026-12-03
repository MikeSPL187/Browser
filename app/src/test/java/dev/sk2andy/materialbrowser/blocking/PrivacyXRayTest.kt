package dev.sk2andy.materialbrowser.blocking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyXRayTest {
    @Test
    fun `explicit force scroll override wins over bundled default`() {
        assertTrue(SitePrivacyOverrideRules.forceVerticalScrolling(null, bundledDefault = true))
        assertFalse(
            SitePrivacyOverrideRules.forceVerticalScrolling(
                SitePrivacyOverrides(forceVerticalScrolling = false),
                bundledDefault = true,
            ),
        )
        assertTrue(
            SitePrivacyOverrideRules.forceVerticalScrolling(
                SitePrivacyOverrides(forceVerticalScrolling = true),
                bundledDefault = false,
            ),
        )
    }

    @Test
    fun `page zooming is forced only by explicit override`() {
        assertFalse(SitePrivacyOverrideRules.forcePageZooming(null))
        assertFalse(
            SitePrivacyOverrideRules.forcePageZooming(
                SitePrivacyOverrides(forcePageZooming = false),
            ),
        )
        assertTrue(
            SitePrivacyOverrideRules.forcePageZooming(
                SitePrivacyOverrides(forcePageZooming = true),
            ),
        )
    }

    @Test
    fun `safe area is forced only by explicit override`() {
        assertFalse(SitePrivacyOverrideRules.forceSafeArea(null))
        assertFalse(
            SitePrivacyOverrideRules.forceSafeArea(
                SitePrivacyOverrides(forceSafeArea = false),
            ),
        )
        assertTrue(
            SitePrivacyOverrideRules.forceSafeArea(
                SitePrivacyOverrides(forceSafeArea = true),
            ),
        )
    }

    @Test
    fun `explicit cookie removal override wins over bundled default`() {
        assertTrue(SitePrivacyOverrideRules.cookieBannerRemovalDisabled(null, bundledDefault = true))
        assertFalse(
            SitePrivacyOverrideRules.cookieBannerRemovalDisabled(
                SitePrivacyOverrides(cookieBannerRemovalDisabled = false),
                bundledDefault = true,
            ),
        )
        assertTrue(
            SitePrivacyOverrideRules.cookieBannerRemovalDisabled(
                SitePrivacyOverrides(cookieBannerRemovalDisabled = true),
                bundledDefault = false,
            ),
        )
    }

    @Test
    fun `selection stores only values that differ from bundled default`() {
        assertEquals(null, SitePrivacyOverrideRules.overrideForSelection(false, false))
        assertEquals(true, SitePrivacyOverrideRules.overrideForSelection(true, false))
        assertEquals(null, SitePrivacyOverrideRules.overrideForSelection(true, true))
        assertEquals(false, SitePrivacyOverrideRules.overrideForSelection(false, true))
    }

    @Test
    fun `site privacy overrides normalize replace and keep new value within limit`() {
        val existing = linkedMapOf(
            "one.example" to SitePrivacyOverrides(cookieBannerRemovalDisabled = true),
            "two.example" to SitePrivacyOverrides(forceVerticalScrolling = true),
        )

        val updated = SitePrivacyOverrideRules.withOverride(
            current = existing,
            host = "News.Example",
            overrides = SitePrivacyOverrides(forcePageZooming = true),
            limit = 2,
        )

        assertEquals(setOf("one.example", "news.example"), updated.keys)
        assertEquals(true, updated.getValue("news.example").forcePageZooming)
        assertTrue(
            SitePrivacyOverrideRules.withOverride(
                current = updated,
                host = "NEWS.EXAMPLE",
                overrides = SitePrivacyOverrides(),
                limit = 2,
            ).keys == setOf("one.example"),
        )
    }

    @Test
    fun `sanitizer retains hosts but no path query fragment or credentials`() {
        val sanitized = PrivacyRequestSanitizer.sanitize(
            "https://user:secret@Metrics.Example/private/account?email=a%40b.test#token",
            "https://News.Example/article/customer-42?session=secret#comments",
        )

        assertEquals("metrics.example", sanitized?.requestHost)
        assertEquals("news.example", sanitized?.pageHost)
        assertFalse(sanitized.toString().contains("private"))
        assertFalse(sanitized.toString().contains("secret"))
        assertFalse(sanitized.toString().contains("customer"))
    }

    @Test
    fun `sanitizer rejects non-web malformed and invalid hosts`() {
        assertNull(PrivacyRequestSanitizer.sanitize("data:text/plain,hello", null))
        assertNull(PrivacyRequestSanitizer.sanitize("not a url", null))
        assertNull(PrivacyRequestSanitizer.normalizeHost("-invalid.example"))
    }

    @Test
    fun `sanitizer normalizes internationalized host names`() {
        assertEquals(
            "xn--bcher-kva.example",
            PrivacyRequestSanitizer.webHost("https://bücher.example/private?token=secret"),
        )
    }

    @Test
    fun `classifier only uses explicit hosts and complete labels`() {
        assertEquals(
            PrivacyRequestCategory.Advertising,
            PrivacyRequestClassifier.classify("cdn.doubleclick.net"),
        )
        assertEquals(
            PrivacyRequestCategory.Analytics,
            PrivacyRequestClassifier.classify("cdn.google-analytics.com"),
        )
        assertEquals(
            PrivacyRequestCategory.Social,
            PrivacyRequestClassifier.classify("connect.facebook.net"),
        )
        assertEquals(
            PrivacyRequestCategory.Other,
            PrivacyRequestClassifier.classify("shadow.example"),
        )
    }

    @Test
    fun `aggregation is bounded and keeps totals for omitted domains`() {
        val repository = PrivacyXRayRepository(domainLimit = 2)
        assertTrue(repository.record("tab", "https://a.doubleclick.net/ad", "https://news.test"))
        assertTrue(repository.record("tab", "https://b.google-analytics.com/pixel", "https://news.test"))
        assertTrue(repository.record("tab", "https://c.unknown.test/secret", "https://news.test"))
        assertTrue(repository.record("tab", "https://a.doubleclick.net/again", "https://news.test"))

        val snapshot = repository.snapshot("tab")
        assertEquals(4, snapshot.totalBlocked)
        assertEquals(2, snapshot.domains.size)
        assertEquals(1, snapshot.omittedDomainRequests)
        assertEquals(2, snapshot.domains.first { it.host == "a.doubleclick.net" }.blockedCount)
        assertEquals(2, snapshot.categoryCounts[PrivacyRequestCategory.Advertising])
    }

    @Test
    fun `pure aggregation sorts domains and marks mixed party history unknown`() {
        val snapshot = PrivacyAggregation.snapshot(
            totalBlocked = 3,
            categoryCounts = mapOf(PrivacyRequestCategory.Other to 3),
            partyCounts = mapOf(PrivacyPartyRelation.ThirdParty to 3),
            domains = listOf(
                PrivacyDomainSummary(
                    host = "low.example",
                    blockedCount = 1,
                    category = PrivacyRequestCategory.Other,
                    partyRelation = PrivacyPartyRelation.Unknown,
                ),
                PrivacyDomainSummary(
                    host = "high.example",
                    blockedCount = 2,
                    category = PrivacyRequestCategory.Other,
                    partyRelation = PrivacyPartyRelation.ThirdParty,
                ),
            ),
            omittedDomainRequests = 0,
        )

        assertEquals(listOf("high.example", "low.example"), snapshot.domains.map { it.host })
        assertEquals(
            PrivacyPartyRelation.Unknown,
            PrivacyAggregation.stablePartyRelation(
                mapOf(
                    PrivacyPartyRelation.FirstParty to 1,
                    PrivacyPartyRelation.ThirdParty to 1,
                ),
            ),
        )
    }

    @Test
    fun `pure batch aggregation applies classification retention and mixed party rules`() {
        val first = PrivacyAggregation.aggregateBatch(
            current = PrivacyXRaySnapshot.Empty,
            requests = listOf(
                SanitizedPrivacyRequest("cdn.doubleclick.net", "news.example"),
                SanitizedPrivacyRequest("cdn.doubleclick.net", "doubleclick.net"),
                SanitizedPrivacyRequest("overflow.example", "news.example"),
            ),
            domainLimit = 1,
        )

        assertEquals(3, first.totalBlocked)
        assertEquals(1, first.domains.size)
        assertEquals(1, first.omittedDomainRequests)
        assertEquals(PrivacyPartyRelation.Unknown, first.domains.single().partyRelation)
        assertEquals(2, first.categoryCounts[PrivacyRequestCategory.Advertising])
    }

    @Test
    fun `site exceptions respect dot boundary and direction`() {
        assertTrue(SiteExceptionRules.isPaused("news.example.com", setOf("example.com")))
        assertTrue(SiteExceptionRules.isPaused("example.com", setOf("example.com")))
        assertFalse(SiteExceptionRules.isPaused("notexample.com", setOf("example.com")))
        assertFalse(SiteExceptionRules.isPaused("example.com", setOf("news.example.com")))
    }

    @Test
    fun `main document is never blocked even when listed`() {
        assertFalse(
            RequestProtectionRules.shouldBlock(
                isForMainFrame = true,
                blockerEnabled = true,
                sitePaused = false,
                isListedRequest = true,
            ),
        )
        assertTrue(
            RequestProtectionRules.shouldBlock(
                isForMainFrame = false,
                blockerEnabled = true,
                sitePaused = false,
                isListedRequest = true,
            ),
        )
    }

    @Test
    fun `cookie policy allows third party cookies for explicit login compatibility`() {
        assertFalse(PrivacyPolicyRules.acceptsThirdPartyCookies(true, false))
        assertTrue(PrivacyPolicyRules.acceptsThirdPartyCookies(true, true))
        assertTrue(PrivacyPolicyRules.acceptsThirdPartyCookies(false, false))
        assertTrue(
            PrivacyPolicyRules.acceptsThirdPartyCookies(
                blockThirdPartyCookies = true,
                sitePaused = false,
                thirdPartyLoginAllowed = true,
            ),
        )
        assertTrue(
            PrivacyPolicyRules.acceptsThirdPartyCookies(
                blockThirdPartyCookies = true,
                sitePaused = false,
                captchaCompatibilityAllowed = true,
            ),
        )
    }

    @Test
    fun `party relation does not suffix-match lookalike host`() {
        assertEquals(
            PrivacyPartyRelation.FirstParty,
            PrivacyPartyClassifier.classify("cdn.example.com", "example.com"),
        )
        assertEquals(
            PrivacyPartyRelation.ThirdParty,
            PrivacyPartyClassifier.classify("notexample.com", "example.com"),
        )
        assertEquals(
            PrivacyPartyRelation.ThirdParty,
            PrivacyPartyClassifier.classify("tracker.example.net", "news.example.com"),
        )
        assertEquals(
            PrivacyPartyRelation.Unknown,
            PrivacyPartyClassifier.classify("tracker.example", null),
        )
        assertEquals(
            PrivacyPartyRelation.ThirdParty,
            PrivacyPartyClassifier.classify("cdn.publisher.co.uk", "news.other.co.uk"),
        )
    }

    @Test
    fun `repository retains concrete allow decision without increasing blocked total`() {
        val repository = PrivacyXRayRepository()
        repository.recordDecision(
            tabId = "tab",
            requestUrl = "https://tracker.example/pixel",
            pageUrl = "https://news.example/article",
            wasBlocked = false,
            decision = PrivacyRuleDecisionSummary(
                ruleId = "allow-1",
                label = "Privacy X-Ray",
                action = PrivacyRuleDecisionAction.Allow,
            ),
        )

        val snapshot = repository.snapshot("tab")
        assertEquals(0, snapshot.totalBlocked)
        assertEquals(1, snapshot.domains.single().allowedCount)
        assertEquals("allow-1", snapshot.domains.single().ruleDecision?.ruleId)
    }

    @Test
    fun `persistent exception retention is bounded and keeps newest host`() {
        val retained = SiteExceptionRules.withException(
            current = listOf("one.example", "two.example"),
            host = "three.example",
            limit = 2,
        )

        assertEquals(setOf("one.example", "three.example"), retained)
        assertTrue(SiteExceptionRules.mayPersist(isIncognito = false))
        assertFalse(SiteExceptionRules.mayPersist(isIncognito = true))
    }

    @Test
    fun `repository removes tab and all in-memory state`() {
        val repository = PrivacyXRayRepository()
        repository.record("tab", "https://tracker.example/pixel", "https://news.example")
        repository.remove("tab")

        assertEquals(PrivacyXRaySnapshot.Empty, repository.snapshot("tab"))
    }

    @Test
    fun `x-ray starts over when the tab leaves the site, not between its pages`() {
        val reset = PrivacyRetention::resetsOnNavigation
        assertTrue(reset("https://news.example/a", "https://other.example/"))
        assertTrue(reset("https://alice.workers.dev/", "https://bob.workers.dev/"))
        assertTrue(reset(null, "https://example.com/"))
        assertTrue(reset("about:blank", "https://example.com/"))
        assertFalse(reset("https://www.example.com/a", "https://shop.example.com/b"))
        assertFalse(reset("https://example.com/a", "https://example.com/a#top"))
        assertFalse(reset("https://example.com/", null))
        assertFalse(reset("https://example.com/", "intent://scan/#Intent;end"))
        assertFalse(reset("http://192.168.0.1/", "http://192.168.0.1/admin"))
        assertTrue(reset("http://192.168.0.1/", "http://192.168.0.2/"))
    }

    @Test
    fun `sanitizer retains source without storing request url or secrets`() {
        val sanitized = PrivacyRequestSanitizer.sanitize(
            requestUrl = "https://user:secret@d13jhr4vol1304.cloudfront.net/private/collect?token=abc#frag",
            pageUrl = "https://news.example/story?session=xyz",
            source = "  ${BlockingRequestSource.UASSETS_HOSTS}  ",
        )

        requireNotNull(sanitized)
        assertEquals("d13jhr4vol1304.cloudfront.net", sanitized.requestHost)
        assertEquals("news.example", sanitized.pageHost)
        assertEquals(BlockingRequestSource.UASSETS_HOSTS, sanitized.source)
        assertFalse(sanitized.toString().contains("private"))
        assertFalse(sanitized.toString().contains("secret"))
        assertFalse(sanitized.toString().contains("token"))
        assertFalse(sanitized.toString().contains("session"))

        val clamped = PrivacyRequestSanitizer.sanitize(
            requestUrl = "https://ads.example/a.js",
            pageUrl = "https://news.example/",
            source = "s".repeat(80),
        )
        assertEquals("s".repeat(64), clamped?.source)
    }

    @Test
    fun `classifier covers all six categories with host url and source precedence`() {
        // Explicit category/ETP source identifiers
        assertEquals(
            PrivacyRequestCategory.Cryptomining,
            PrivacyRequestClassifier.classify("cdn.example", source = BlockingRequestSource.GECKO_ETP_CRYPTOMINING),
        )
        assertEquals(
            PrivacyRequestCategory.Cryptomining,
            PrivacyRequestClassifier.classify("cdn.example", source = "cryptomining"),
        )
        assertEquals(
            PrivacyRequestCategory.Fingerprinting,
            PrivacyRequestClassifier.classify("cdn.example", source = BlockingRequestSource.GECKO_ETP_FINGERPRINTING),
        )
        assertEquals(
            PrivacyRequestCategory.Fingerprinting,
            PrivacyRequestClassifier.classify("cdn.example", source = "fingerprinting"),
        )
        assertEquals(
            PrivacyRequestCategory.Social,
            PrivacyRequestClassifier.classify("cdn.example", source = BlockingRequestSource.GECKO_ETP_SOCIAL),
        )
        assertEquals(
            PrivacyRequestCategory.Analytics,
            PrivacyRequestClassifier.classify("cdn.example", source = BlockingRequestSource.GECKO_ETP_ANALYTIC),
        )
        assertEquals(
            PrivacyRequestCategory.Advertising,
            PrivacyRequestClassifier.classify("cdn.example", source = BlockingRequestSource.GECKO_ETP_AD),
        )

        // Cryptomining and Fingerprinting hosts win even when matched by EasyList or HaGeZi host lists
        for (source in listOf(BlockingRequestSource.EASYLIST_HOSTS, BlockingRequestSource.HAGEZI_HOSTS, null)) {
            for (minerHost in listOf("coinhive.com", "webminer.pages.dev", "authedmine.com")) {
                assertEquals(
                    "$minerHost ($source)",
                    PrivacyRequestCategory.Cryptomining,
                    PrivacyRequestClassifier.classify(minerHost, source = source),
                )
            }
            for (fpHost in listOf("fpjs.io", "fingerprintjs.com", "ipfingerprint.com")) {
                assertEquals(
                    "$fpHost ($source)",
                    PrivacyRequestCategory.Fingerprinting,
                    PrivacyRequestClassifier.classify(fpHost, source = source),
                )
            }
        }

        // Social & Analytics
        assertEquals(
            PrivacyRequestCategory.Social,
            PrivacyRequestClassifier.classify("connect.facebook.net", source = BlockingRequestSource.EASYLIST_HOSTS),
        )
        assertEquals(
            PrivacyRequestCategory.Analytics,
            PrivacyRequestClassifier.classify("mc.yandex.ru", source = BlockingRequestSource.UASSETS_HOSTS),
        )
        assertEquals(
            PrivacyRequestCategory.Analytics,
            PrivacyRequestClassifier.classify(
                host = "cdn.example",
                source = BlockingRequestSource.UASSETS_ADVANCED,
                requestUrl = "https://cdn.example/gtag/js?id=G-123",
            ),
        )
        assertEquals(
            PrivacyRequestCategory.Analytics,
            PrivacyRequestClassifier.classify(
                host = "cdn.example",
                source = BlockingRequestSource.CURATED_HOSTS,
                requestUrl = "https://cdn.example/collect?v=2",
            ),
        )

        // Obfuscated ad CDN falls back to Advertising for uAssets/EasyList/consent sources
        for (adSource in listOf(
            BlockingRequestSource.UASSETS_HOSTS,
            BlockingRequestSource.UASSETS_PAIRS,
            BlockingRequestSource.UASSETS_ADVANCED,
            BlockingRequestSource.EASYLIST_HOSTS,
            BlockingRequestSource.EASYLIST_NETWORK,
            BlockingRequestSource.CONSENT_RULES,
        )) {
            assertEquals(
                adSource,
                PrivacyRequestCategory.Advertising,
                PrivacyRequestClassifier.classify("d13jhr4vol1304.cloudfront.net", source = adSource),
            )
        }

        // Unknown host without ad-only source stays Other
        for (otherSource in listOf(
            null,
            BlockingRequestSource.HAGEZI_HOSTS,
            BlockingRequestSource.CURATED_HOSTS,
            BlockingRequestSource.USER_RULE,
        )) {
            assertEquals(
                "$otherSource",
                PrivacyRequestCategory.Other,
                PrivacyRequestClassifier.classify("shadow.example", source = otherSource),
            )
        }
    }

    @Test
    fun `repository record updates categoryCounts and domain summaries across all six categories`() {
        val repository = PrivacyXRayRepository()
        assertTrue(
            repository.record(
                tabId = "tab",
                requestUrl = "https://d13jhr4vol1304.cloudfront.net/a.js?secret=1",
                pageUrl = "https://news.example/",
                source = BlockingRequestSource.UASSETS_HOSTS,
            ),
        )
        assertTrue(
            repository.record(
                tabId = "tab",
                requestUrl = "https://metrics-proxy.example/analytics.js",
                pageUrl = "https://news.example/",
                source = BlockingRequestSource.EASYLIST_NETWORK,
            ),
        )
        assertTrue(
            repository.record(
                tabId = "tab",
                requestUrl = "https://connect.facebook.net/sdk.js",
                pageUrl = "https://news.example/",
                source = BlockingRequestSource.CURATED_HOSTS,
            ),
        )
        assertTrue(
            repository.record(
                tabId = "tab",
                requestUrl = "https://coinhive.com/lib/coinhive.min.js",
                pageUrl = "https://news.example/",
                source = BlockingRequestSource.HAGEZI_HOSTS,
            ),
        )
        assertTrue(
            repository.record(
                tabId = "tab",
                requestUrl = "https://fpjs.io/v3/agent.js",
                pageUrl = "https://news.example/",
                source = BlockingRequestSource.EASYLIST_HOSTS,
            ),
        )
        assertTrue(
            repository.record(
                tabId = "tab",
                requestUrl = "https://shadow.example/opaque.js",
                pageUrl = "https://news.example/",
                source = BlockingRequestSource.HAGEZI_HOSTS,
            ),
        )

        val snapshot = repository.snapshot("tab")
        assertEquals(6, snapshot.totalBlocked)
        assertEquals(
            mapOf(
                PrivacyRequestCategory.Advertising to 1,
                PrivacyRequestCategory.Analytics to 1,
                PrivacyRequestCategory.Social to 1,
                PrivacyRequestCategory.Cryptomining to 1,
                PrivacyRequestCategory.Fingerprinting to 1,
                PrivacyRequestCategory.Other to 1,
            ),
            snapshot.categoryCounts,
        )
        val byHost = snapshot.domains.associateBy(PrivacyDomainSummary::host)
        assertEquals(PrivacyRequestCategory.Advertising, byHost.getValue("d13jhr4vol1304.cloudfront.net").category)
        assertEquals(PrivacyRequestCategory.Analytics, byHost.getValue("metrics-proxy.example").category)
        assertEquals(PrivacyRequestCategory.Social, byHost.getValue("connect.facebook.net").category)
        assertEquals(PrivacyRequestCategory.Cryptomining, byHost.getValue("coinhive.com").category)
        assertEquals(PrivacyRequestCategory.Fingerprinting, byHost.getValue("fpjs.io").category)
        assertEquals(PrivacyRequestCategory.Other, byHost.getValue("shadow.example").category)
        assertFalse(snapshot.toString().contains("secret"))
        assertFalse(snapshot.toString().contains("analytics.js"))
    }

    @Test
    fun `unblocked overflow does not inflate omittedDomainRequests and never starves blocked hosts`() {
        val repository = PrivacyXRayRepository(domainLimit = 2)
        val allowDecision = PrivacyRuleDecisionSummary(
            ruleId = "allow-1",
            label = "Privacy X-Ray",
            action = PrivacyRuleDecisionAction.Allow,
        )

        // Fill capacity with two blocked hosts, then record an unblocked host beyond limit.
        assertTrue(repository.record("tab1", "https://ad1.example/a.js", "https://news.example"))
        assertTrue(repository.record("tab1", "https://ad2.example/b.js", "https://news.example"))
        assertTrue(
            repository.recordDecision(
                tabId = "tab1",
                requestUrl = "https://allowed-overflow.example/pixel",
                pageUrl = "https://news.example",
                wasBlocked = false,
                decision = allowDecision,
            ),
        )
        val snap1 = repository.snapshot("tab1")
        assertEquals(2, snap1.totalBlocked)
        assertEquals(0, snap1.omittedDomainRequests)

        // Fill capacity with allowed-only hosts, then record a blocked host -> blocked host replaces
        // an allowed-only host instead of getting dropped into omittedDomainRequests.
        assertTrue(
            repository.recordDecision(
                tabId = "tab2",
                requestUrl = "https://allow-a.example/x",
                pageUrl = "https://news.example",
                wasBlocked = false,
                decision = allowDecision,
            ),
        )
        assertTrue(
            repository.recordDecision(
                tabId = "tab2",
                requestUrl = "https://allow-b.example/y",
                pageUrl = "https://news.example",
                wasBlocked = false,
                decision = allowDecision,
            ),
        )
        assertTrue(repository.record("tab2", "https://blocked-c.example/ad.js", "https://news.example"))
        val snap2 = repository.snapshot("tab2")
        assertEquals(1, snap2.totalBlocked)
        assertEquals(0, snap2.omittedDomainRequests)
        assertTrue(snap2.domains.any { it.host == "blocked-c.example" && it.blockedCount == 1 })
    }
}
