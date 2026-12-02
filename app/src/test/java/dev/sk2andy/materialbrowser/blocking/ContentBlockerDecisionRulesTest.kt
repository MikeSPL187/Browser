package dev.sk2andy.materialbrowser.blocking

import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyPolicy
import java.util.Base64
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

    @Test
    fun `strict blocking disables financial_sites exemption across requests popups and site protection`() {
        val advancedPopupAndDefuser = AdvancedFilterRules.parse(
            buildString {
                appendLine(AdvancedFilterRules.HEADER)
                appendLine("# Rules: 2")
                appendLine(advancedRule("B", "P", "adv-popup.example", "*", pages = "bank.example"))
                appendLine(advancedRule("B", "P", "*", "*", pages = "bank.example", behavior = "W"))
            },
        )
        val financialSnapshot = snapshot.copy(
            requestBlocker = RequestBlocker(
                hostRules = sequenceOf("ads.example", "popup.example", "pay.example"),
                allowedHostPairs = sequenceOf("ads.example\tnews.example"),
                allowedFirstPartyFamilyPairs = sequenceOf("ads.example\tpartner.example"),
            ),
            advancedRules = advancedPopupAndDefuser,
        )

        // Standard mode honors financial_sites.txt exemptions.
        assertFalse(
            ContentBlockerDecisionRules.allowsSiteProtection(
                pageUrl = "https://secure.bank.example/login",
                exemptSites = financialSnapshot.exemptSites,
                sitePaused = false,
                blockerEnabled = true,
                strictBlocking = false,
            ),
        )
        assertFalse(
            ContentBlockerDecisionRules.shouldBlockRequest(
                requestUrl = "https://ads.example/banner.js",
                requestHost = "ads.example",
                pageHost = "bank.example",
                snapshot = financialSnapshot,
                strictBlocking = false,
            ),
        )
        assertFalse(
            ContentBlockerDecisionRules.shouldBlockRequest(
                requestUrl = "https://pay.example/tracker.js",
                requestHost = "pay.example",
                pageHost = "news.example",
                snapshot = financialSnapshot,
                strictBlocking = false,
            ),
        )
        assertEquals(
            AdvancedFilterAction.Allow,
            ContentBlockerDecisionRules.decidePopup(
                targetUrl = "https://popup.example/offer",
                openerUrl = "https://bank.example/3ds",
                snapshot = financialSnapshot,
                strictBlocking = false,
            ),
        )
        assertEquals(
            AdvancedFilterAction.Allow,
            ContentBlockerDecisionRules.decidePopup(
                targetUrl = "https://adv-popup.example/offer",
                openerUrl = "https://bank.example/3ds",
                snapshot = financialSnapshot,
                strictBlocking = false,
            ),
        )

        // Strict mode disables financial_sites.txt exemptions while keeping pause/blockerEnabled and same-site safe.
        assertTrue(
            ContentBlockerDecisionRules.allowsSiteProtection(
                pageUrl = "https://secure.bank.example/login",
                exemptSites = financialSnapshot.exemptSites,
                sitePaused = false,
                blockerEnabled = true,
                strictBlocking = true,
            ),
        )
        assertTrue(financialSnapshot.advancedRules.shouldDefuseWindowOpen("https://secure.bank.example/login"))
        assertFalse(
            ContentBlockerDecisionRules.allowsSiteProtection(
                pageUrl = "https://secure.bank.example/login",
                exemptSites = financialSnapshot.exemptSites,
                sitePaused = true,
                blockerEnabled = true,
                strictBlocking = true,
            ),
        )
        assertFalse(
            ContentBlockerDecisionRules.allowsSiteProtection(
                pageUrl = "https://secure.bank.example/login",
                exemptSites = financialSnapshot.exemptSites,
                sitePaused = false,
                blockerEnabled = false,
                strictBlocking = true,
            ),
        )
        assertTrue(
            ContentBlockerDecisionRules.shouldBlockRequest(
                requestUrl = "https://ads.example/banner.js",
                requestHost = "ads.example",
                pageHost = "bank.example",
                snapshot = financialSnapshot,
                strictBlocking = true,
            ),
        )
        assertTrue(
            ContentBlockerDecisionRules.shouldBlockRequest(
                requestUrl = "https://pay.example/tracker.js",
                requestHost = "pay.example",
                pageHost = "news.example",
                snapshot = financialSnapshot,
                strictBlocking = true,
            ),
        )
        assertFalse(
            ContentBlockerDecisionRules.shouldBlockRequest(
                requestUrl = "https://cdn.bank.example/app.js",
                requestHost = "cdn.bank.example",
                pageHost = "bank.example",
                snapshot = financialSnapshot,
                strictBlocking = true,
            ),
        )
        assertEquals(
            AdvancedFilterAction.Block,
            ContentBlockerDecisionRules.decidePopup(
                targetUrl = "https://popup.example/offer",
                openerUrl = "https://bank.example/3ds",
                snapshot = financialSnapshot,
                strictBlocking = true,
            ),
        )
        assertEquals(
            AdvancedFilterAction.Block,
            ContentBlockerDecisionRules.decidePopup(
                targetUrl = "https://adv-popup.example/offer",
                openerUrl = "https://bank.example/3ds",
                snapshot = financialSnapshot,
                strictBlocking = true,
            ),
        )
    }

    @Test
    fun `decideRequest returns canonical source tags for every filter list and strict override`() {
        val taggedSnapshot = BundledBlockingSnapshot(
            requestBlocker = RequestBlocker(
                taggedHostLists = listOf(
                    BlockingRequestSource.CURATED_HOSTS to sequenceOf("curated.example"),
                    BlockingRequestSource.UASSETS_HOSTS to sequenceOf("uassets.example"),
                ),
                taggedIndexedHostRules = listOf(
                    BlockingRequestSource.EASYLIST_HOSTS to SortedHostIndex.from("easylist.example\n".toByteArray()),
                    BlockingRequestSource.HAGEZI_HOSTS to SortedHostIndex.from("hagezi.example\n".toByteArray()),
                ),
                blockedHostPairs = sequenceOf("pair.example\tnews.example"),
                blockedHostPairsSource = BlockingRequestSource.UASSETS_PAIRS,
            ),
            advancedRules = AdvancedFilterRules.parse(
                buildString {
                    appendLine(AdvancedFilterRules.HEADER)
                    appendLine("# Rules: 2")
                    appendLine(advancedRule("B", "N", "adv.example", "|/ad.js"))
                    appendLine(advancedRule("A", "N", "uassets.example", "|/allowed-in-standard.js"))
                },
            ),
            proceduralRules = ProceduralCosmeticRules.Empty,
            exemptSites = ExemptSites.None,
        )

        assertEquals(
            ContentBlocker.BlockedRequestDecision(true, BlockingRequestSource.UASSETS_ADVANCED),
            ContentBlockerDecisionRules.decideRequest(
                requestUrl = "https://cdn.adv.example/ad.js",
                requestHost = "cdn.adv.example",
                pageHost = "news.example",
                snapshot = taggedSnapshot,
            ),
        )
        assertEquals(
            ContentBlocker.BlockedRequestDecision(true, BlockingRequestSource.CURATED_HOSTS),
            ContentBlockerDecisionRules.decideRequest(
                requestUrl = "https://sub.curated.example/px",
                requestHost = "sub.curated.example",
                pageHost = "news.example",
                snapshot = taggedSnapshot,
            ),
        )
        assertEquals(
            ContentBlocker.BlockedRequestDecision(true, BlockingRequestSource.UASSETS_HOSTS),
            ContentBlockerDecisionRules.decideRequest(
                requestUrl = "https://sub.uassets.example/px",
                requestHost = "sub.uassets.example",
                pageHost = "news.example",
                snapshot = taggedSnapshot,
            ),
        )
        assertEquals(
            ContentBlocker.BlockedRequestDecision(true, BlockingRequestSource.EASYLIST_HOSTS),
            ContentBlockerDecisionRules.decideRequest(
                requestUrl = "https://sub.easylist.example/px",
                requestHost = "sub.easylist.example",
                pageHost = "news.example",
                snapshot = taggedSnapshot,
            ),
        )
        assertEquals(
            ContentBlocker.BlockedRequestDecision(true, BlockingRequestSource.HAGEZI_HOSTS),
            ContentBlockerDecisionRules.decideRequest(
                requestUrl = "https://sub.hagezi.example/px",
                requestHost = "sub.hagezi.example",
                pageHost = "news.example",
                snapshot = taggedSnapshot,
            ),
        )
        assertEquals(
            ContentBlocker.BlockedRequestDecision(true, BlockingRequestSource.UASSETS_PAIRS),
            ContentBlockerDecisionRules.decideRequest(
                requestUrl = "https://sub.pair.example/px",
                requestHost = "sub.pair.example",
                pageHost = "news.example",
                snapshot = taggedSnapshot,
            ),
        )
        assertEquals(
            ContentBlocker.BlockedRequestDecision(false, null),
            ContentBlockerDecisionRules.decideRequest(
                requestUrl = "https://uassets.example/allowed-in-standard.js",
                requestHost = "uassets.example",
                pageHost = "news.example",
                snapshot = taggedSnapshot,
                strictBlocking = false,
            ),
        )
        assertEquals(
            ContentBlocker.BlockedRequestDecision(true, BlockingRequestSource.UASSETS_HOSTS),
            ContentBlockerDecisionRules.decideRequest(
                requestUrl = "https://uassets.example/allowed-in-standard.js",
                requestHost = "uassets.example",
                pageHost = "news.example",
                snapshot = taggedSnapshot,
                strictBlocking = true,
            ),
        )
    }

    private fun advancedRule(
        action: String,
        scope: String,
        targetHost: String,
        pattern: String,
        pages: String = "-",
        excludedPages: String = "-",
        party: String = "*",
        behavior: String = "-",
    ): String = listOf(
        action,
        scope,
        targetHost,
        Base64.getUrlEncoder().withoutPadding()
            .encodeToString(pattern.toByteArray(Charsets.UTF_8)),
        pages,
        excludedPages,
        party,
        behavior,
    ).joinToString("\t")
}
