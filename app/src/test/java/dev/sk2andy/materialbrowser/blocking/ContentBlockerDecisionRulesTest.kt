package dev.sk2andy.materialbrowser.blocking

import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContentBlockerDecisionRulesTest {
    private val snapshot = BundledBlockingSnapshot(
        requestBlocker = RequestBlocker(
            hostRules = sequenceOf("ads.example", "popup.example"),
            allowedHostPairs = sequenceOf("ads.example\tnews.example"),
            allowedFirstPartyFamilyPairs = sequenceOf("ads.example\tpartner.example"),
        ),
        advancedRules = AdvancedFilterRules.Empty,
        proceduralRules = ProceduralCosmeticRules.Empty,
        exemptSites = ExemptSites.parse("bank.example\npay.example"),
    )

    @Test
    fun `exempt sites pause and disabled blocker bypass request and popup blocking`() {
        assertTrue(
            ContentBlockerDecisionRules.shouldBlockRequest(
                requestUrl = "https://ads.example/banner.js",
                requestHost = "ads.example",
                pageHost = "blog.example",
                snapshot = snapshot,
            ),
        )
        assertFalse(
            ContentBlockerDecisionRules.shouldBlockRequest(
                requestUrl = "https://ads.example/banner.js",
                requestHost = "ads.example",
                pageHost = "bank.example",
                snapshot = snapshot,
            ),
        )
        assertFalse(
            ContentBlockerDecisionRules.shouldBlockRequest(
                requestUrl = "https://ads.example/banner.js",
                requestHost = "ads.example",
                pageHost = "blog.example",
                snapshot = snapshot,
                sitePaused = true,
            ),
        )
        assertFalse(
            ContentBlockerDecisionRules.shouldBlockRequest(
                requestUrl = "https://ads.example/banner.js",
                requestHost = "ads.example",
                pageHost = "blog.example",
                snapshot = snapshot,
                blockerEnabled = false,
            ),
        )
        assertEquals(
            AdvancedFilterAction.Block,
            ContentBlockerDecisionRules.decidePopup(
                targetUrl = "https://popup.example/offer",
                openerUrl = "https://blog.example/watch",
                snapshot = snapshot,
            ),
        )
        assertEquals(
            AdvancedFilterAction.Allow,
            ContentBlockerDecisionRules.decidePopup(
                targetUrl = "https://popup.example/offer",
                openerUrl = "https://bank.example/3ds",
                snapshot = snapshot,
            ),
        )
        assertEquals(
            AdvancedFilterAction.Allow,
            ContentBlockerDecisionRules.decidePopup(
                targetUrl = "https://popup.example/offer",
                openerUrl = "https://blog.example/watch",
                snapshot = snapshot,
                sitePaused = true,
            ),
        )
    }

    @Test
    fun `strict blocking ignores filter exceptions and first-party family while keeping same-site allowed`() {
        assertFalse(
            ContentBlockerDecisionRules.shouldBlockRequest(
                requestUrl = "https://ads.example/banner.js",
                requestHost = "ads.example",
                pageHost = "news.example",
                snapshot = snapshot,
                strictBlocking = false,
            ),
        )
        assertTrue(
            ContentBlockerDecisionRules.shouldBlockRequest(
                requestUrl = "https://ads.example/banner.js",
                requestHost = "ads.example",
                pageHost = "news.example",
                snapshot = snapshot,
                strictBlocking = true,
            ),
        )
        assertFalse(
            ContentBlockerDecisionRules.shouldBlockRequest(
                requestUrl = "https://ads.example/banner.js",
                requestHost = "ads.example",
                pageHost = "partner.example",
                snapshot = snapshot,
                strictBlocking = false,
            ),
        )
        assertTrue(
            ContentBlockerDecisionRules.shouldBlockRequest(
                requestUrl = "https://ads.example/banner.js",
                requestHost = "ads.example",
                pageHost = "partner.example",
                snapshot = snapshot,
                strictBlocking = true,
            ),
        )
        assertFalse(
            ContentBlockerDecisionRules.shouldBlockRequest(
                requestUrl = "https://ads.example/self.js",
                requestHost = "ads.example",
                pageHost = "ads.example",
                snapshot = snapshot,
                strictBlocking = true,
            ),
        )
    }

    @Test
    fun `allowsSiteProtection respects exempt sites pause and blocker flag`() {
        assertTrue(
            ContentBlockerDecisionRules.allowsSiteProtection(
                pageUrl = "https://blog.example/post",
                exemptSites = snapshot.exemptSites,
                sitePaused = false,
                blockerEnabled = true,
            ),
        )
        assertFalse(
            ContentBlockerDecisionRules.allowsSiteProtection(
                pageUrl = "https://secure.bank.example/login",
                exemptSites = snapshot.exemptSites,
                sitePaused = false,
                blockerEnabled = true,
            ),
        )
        assertFalse(
            ContentBlockerDecisionRules.allowsSiteProtection(
                pageUrl = "https://blog.example/post",
                exemptSites = snapshot.exemptSites,
                sitePaused = true,
                blockerEnabled = true,
            ),
        )
    }

    @Test
    fun `GeckoPrivacyPolicy isPausedFor matches exact host and subdomains`() {
        val policy = GeckoPrivacyPolicy(
            pageHost = "news.example",
            blockAdsAndTrackers = true,
            hideCookieConsent = true,
            cookieBannerRemovalDisabled = false,
            pausedHosts = setOf("news.example"),
            candyRules = emptyList(),
        )
        assertTrue(policy.isPausedFor("https://news.example/article"))
        assertTrue(policy.isPausedFor("https://sub.news.example/article"))
        assertFalse(policy.isPausedFor("https://othernews.example/article"))
        assertFalse(policy.isPausedFor("https://blog.example/"))
    }

    @Test
    fun `snapshot resolution never blocks main thread before lists are ready`() {
        var awaited = 0
        val mainUnready = BundledBlockingSnapshotRules.resolveSnapshot(
            isMainThread = true,
            readySnapshot = null,
            awaitSnapshot = {
                awaited++
                snapshot
            },
        )
        assertNull(mainUnready)
        assertEquals(0, awaited)

        val mainReady = BundledBlockingSnapshotRules.resolveSnapshot(
            isMainThread = true,
            readySnapshot = snapshot,
            awaitSnapshot = {
                awaited++
                snapshot
            },
        )
        assertEquals(snapshot, mainReady)
        assertEquals(0, awaited)

        val backgroundUnready = BundledBlockingSnapshotRules.resolveSnapshot(
            isMainThread = false,
            readySnapshot = null,
            awaitSnapshot = {
                awaited++
                snapshot
            },
        )
        assertEquals(snapshot, backgroundUnready)
        assertEquals(1, awaited)
    }
}
