package dev.sk2andy.materialbrowser.blocking

import java.net.IDN
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.Locale

enum class PrivacyRequestCategory {
    Advertising,
    Analytics,
    Social,
    Cryptomining,
    Fingerprinting,
    Other,
}

object BlockingRequestSource {
    const val UASSETS_HOSTS = "uassets_hosts"
    const val UASSETS_PAIRS = "uassets_pairs"
    const val UASSETS_ADVANCED = "uassets_advanced"
    const val EASYLIST_HOSTS = "easylist_hosts"
    const val EASYLIST_NETWORK = "easylist_network"
    const val HAGEZI_HOSTS = "hagezi_hosts"
    const val CURATED_HOSTS = "curated_hosts"
    const val CONSENT_RULES = "consent_rules"
    const val USER_RULE = "user_rule"
    const val GECKO_ETP_AD = "gecko_etp_ad"
    const val GECKO_ETP_ANALYTIC = "gecko_etp_analytic"
    const val GECKO_ETP_SOCIAL = "gecko_etp_social"
    const val GECKO_ETP_CRYPTOMINING = "gecko_etp_cryptomining"
    const val GECKO_ETP_FINGERPRINTING = "gecko_etp_fingerprinting"
}

enum class PrivacyPartyRelation {
    FirstParty,
    ThirdParty,
    Unknown,
}

data class SanitizedPrivacyRequest(
    val requestHost: String,
    val pageHost: String?,
    val source: String? = null,
)

data class PrivacyDomainSummary(
    val host: String,
    val blockedCount: Int,
    val allowedCount: Int = 0,
    val category: PrivacyRequestCategory,
    val partyRelation: PrivacyPartyRelation,
    val ruleDecision: PrivacyRuleDecisionSummary? = null,
)

enum class PrivacyRuleDecisionAction { Block, Allow }

data class PrivacyRuleDecisionSummary(
    val ruleId: String?,
    val label: String,
    val action: PrivacyRuleDecisionAction,
)

data class PrivacyXRaySnapshot(
    val totalBlocked: Int = 0,
    val categoryCounts: Map<PrivacyRequestCategory, Int> = emptyMap(),
    val partyCounts: Map<PrivacyPartyRelation, Int> = emptyMap(),
    val domains: List<PrivacyDomainSummary> = emptyList(),
    val omittedDomainRequests: Int = 0,
) {
    companion object {
        val Empty = PrivacyXRaySnapshot()
    }
}

data class SiteProtectionState(
    val host: String? = null,
    val isPaused: Boolean = false,
    val isPersistent: Boolean = false,
    val canPersist: Boolean = false,
    val cookieBannerRemovalDisabled: Boolean = false,
    val forceVerticalScrolling: Boolean = false,
    val forcePageZooming: Boolean = false,
    val forceSafeArea: Boolean = false,
    val thirdPartyLoginAllowed: Boolean = false,
    val captchaCompatibilityAllowed: Boolean = false,
)

data class SitePrivacyOverrides(
    val cookieBannerRemovalDisabled: Boolean? = null,
    val forceVerticalScrolling: Boolean? = null,
    val forcePageZooming: Boolean? = null,
    val forceSafeArea: Boolean? = null,
    val thirdPartyLoginAllowed: Boolean? = null,
    val captchaCompatibilityAllowed: Boolean? = null,
    /** The site's protection level is Strict (v5 site protection, V17); null is Standard. */
    val strictProtection: Boolean? = null,
    /** AMP pages of this site stay AMP pages; null follows the global de-AMP. */
    val deAmpDisabled: Boolean? = null,
    /** The engine's fingerprinting protection is off for this site (Gecko only). */
    val fingerprintingProtectionDisabled: Boolean? = null,
) {
    val isDefault: Boolean
        get() = cookieBannerRemovalDisabled == null &&
            forceVerticalScrolling == null &&
            forcePageZooming == null &&
            forceSafeArea == null &&
            thirdPartyLoginAllowed == null &&
            captchaCompatibilityAllowed == null &&
            strictProtection == null &&
            deAmpDisabled == null &&
            fingerprintingProtectionDisabled == null
}

object SitePrivacyOverrideRules {
    fun overrideForSelection(enabled: Boolean, bundledDefault: Boolean): Boolean? =
        enabled.takeIf { it != bundledDefault }

    fun forceVerticalScrolling(
        overrides: SitePrivacyOverrides?,
        bundledDefault: Boolean,
    ): Boolean = overrides?.forceVerticalScrolling ?: bundledDefault

    fun forcePageZooming(overrides: SitePrivacyOverrides?): Boolean =
        overrides?.forcePageZooming ?: false

    fun forceSafeArea(overrides: SitePrivacyOverrides?): Boolean =
        overrides?.forceSafeArea ?: false

    fun thirdPartyLoginAllowed(overrides: SitePrivacyOverrides?): Boolean =
        overrides?.thirdPartyLoginAllowed ?: false

    fun captchaCompatibilityAllowed(overrides: SitePrivacyOverrides?): Boolean =
        overrides?.captchaCompatibilityAllowed ?: false

    fun cookieBannerRemovalDisabled(
        overrides: SitePrivacyOverrides?,
        bundledDefault: Boolean,
    ): Boolean = overrides?.cookieBannerRemovalDisabled ?: bundledDefault

    fun withOverride(
        current: Map<String, SitePrivacyOverrides>,
        host: String,
        overrides: SitePrivacyOverrides,
        limit: Int = SiteExceptionRules.MAX_PER_PROFILE,
    ): Map<String, SitePrivacyOverrides> {
        val normalizedHost = PrivacyRequestSanitizer.normalizeHost(host) ?: return current
        if (limit <= 0) return emptyMap()
        return buildMap {
            current.asSequence()
                .mapNotNull { (candidate, value) ->
                    PrivacyRequestSanitizer.normalizeHost(candidate)?.let { it to value }
                }
                .filter { (candidate, value) -> candidate != normalizedHost && !value.isDefault }
                .take(if (overrides.isDefault) limit else limit - 1)
                .forEach { (candidate, value) -> put(candidate, value) }
            if (!overrides.isDefault) put(normalizedHost, overrides)
        }
    }
}

object PrivacyRequestSanitizer {
    fun sanitize(
        requestUrl: String,
        pageUrl: String?,
        source: String? = null,
    ): SanitizedPrivacyRequest? {
        val requestHost = webHost(requestUrl) ?: return null
        return SanitizedPrivacyRequest(
            requestHost = requestHost,
            pageHost = pageUrl?.let(::webHost),
            source = source?.trim()?.takeIf(String::isNotEmpty)?.take(64),
        )
    }

    fun webHost(url: String): String? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase(Locale.ROOT) !in WEB_SCHEMES) return null
        val host = uri.host ?: runCatching { uri.toURL().host }.getOrNull()
        return normalizeHost(host)
    }

    fun normalizeHost(host: String?): String? {
        val candidate = host?.trim()?.trim('.')?.lowercase(Locale.ROOT)?.takeIf(String::isNotEmpty)
            ?: return null
        return runCatching { IDN.toASCII(candidate, IDN.USE_STD3_ASCII_RULES).lowercase(Locale.ROOT) }
            .getOrNull()
            ?.takeIf { ascii ->
                ascii.length <= MAX_HOST_LENGTH &&
                    ascii.split('.').all { label ->
                        label.isNotEmpty() && label.length <= MAX_LABEL_LENGTH &&
                            label.first() != '-' && label.last() != '-'
                    }
            }
    }

    private const val MAX_HOST_LENGTH = 253
    private const val MAX_LABEL_LENGTH = 63
    private val WEB_SCHEMES = setOf("http", "https")
}

object PrivacyRequestClassifier {
    private val cryptominingHosts = setOf(
        "coinhive.com",
        "coin-hive.com",
        "coinhiveproxy.com",
        "authedmine.com",
        "cryptonight.net",
        "crypto-webminer.com",
        "jsecoin.com",
        "minero.cc",
        "nfwebminer.com",
        "webmine.cz",
        "webminepool.com",
        "webminerpool.com",
        "webminer.pages.dev",
        "monerominer.rocks",
        "coinimp.com",
        "minr.pw",
        "ppoi.org",
        "cryptoloot.pro",
        "crypto-loot.com",
    )
    private val cryptominingTokens = listOf(
        "coinhive",
        "authedmine",
        "cryptonight",
        "webminer",
        "cryptominer",
        "monerominer",
        "coinimp",
    )

    private val fingerprintingHosts = setOf(
        "fingerprint.com",
        "fingerprintjs.com",
        "fpjs.io",
        "fpjscdn.net",
        "ipfingerprint.com",
        "customfingerprints.bablosoft.com",
        "fingerprinter-production.herokuapp.com",
        "iovation.com",
        "mpsnare.iesnare.com",
        "threatmetrix.com",
        "online-metrix.net",
        "perimeterx.net",
        "px-cdn.net",
        "px-cloud.net",
        "datadome.co",
        "arkoselabs.com",
        "funcaptcha.com",
        "deviceinfo.me",
        "browserleaks.com",
    )
    private val fingerprintingTokens = listOf(
        "fingerprint",
        "fpjs",
        "deviceprint",
        "browserprint",
    )

    private val socialHosts = setOf(
        "facebook.com",
        "facebook.net",
        "fbcdn.net",
        "fbsbx.com",
        "instagram.com",
        "cdninstagram.com",
        "linkedin.com",
        "licdn.com",
        "pinterest.com",
        "pinimg.com",
        "tiktok.com",
        "tiktokv.com",
        "byteoversea.com",
        "twitter.com",
        "twimg.com",
        "ads-twitter.com",
        "t.co",
        "x.com",
        "snapchat.com",
        "sc-cdn.net",
        "reddit.com",
        "redditstatic.com",
        "vk.com",
        "vk.ru",
        "ok.ru",
        "addthis.com",
        "addtoany.com",
        "sharethis.com",
        "disqus.com",
    )

    private val analyticsHosts = setOf(
        // Curated analytics/telemetry/measurement vendors from blocked_hosts.txt
        "adjust.com",
        "app-measurement.com",
        "appsflyer.com",
        "branch.io",
        "chartbeat.com",
        "chartbeat.net",
        "clarity.ms",
        "clicktale.net",
        "crashlytics.com",
        "google-analytics.com",
        "googletagmanager.com",
        "googletagservices.com",
        "hotjar.com",
        "hotjar.io",
        "imrworldwide.com",
        "insightexpressai.com",
        "kochava.com",
        "mixpanel.com",
        "mouseflow.com",
        "newrelic.com",
        "nr-data.net",
        "parsely.com",
        "pixel.quantserve.com",
        "quantcast.com",
        "quantserve.com",
        "scorecardresearch.com",
        "segment.com",
        "xp.apple.com",
        // Extended analytics & telemetry domains
        "amplitude.com",
        "segment.io",
        "mc.yandex.ru",
        "metrika.yandex.ru",
        "sentry.io",
        "bugsnag.com",
        "fullstory.com",
        "logrocket.com",
        "heap.io",
        "heapanalytics.com",
        "plausible.io",
        "matomo.cloud",
        "omtrdc.net",
        "2o7.net",
        "optimizely.com",
        "posthog.com",
        "datadoghq-browser-agent.com",
    )
    private val analyticsTokens = listOf(
        "analytics",
        "telemetry",
        "metrics",
        "statcounter",
        "heatmap",
    )
    private val analyticsPathSubstrings = listOf(
        "/gtag/js",
        "/analytics.js",
    )
    private val analyticsPathRegex = Regex("/(?:beacon|collect|matomo|piwik)(?:[/?&#._-]|$)")

    private val advertisingHosts = setOf(
        // Curated ad/verification/DMP vendors from blocked_hosts.txt
        "2mdn.net",
        "adform.net",
        "adnxs.com",
        "adroll.com",
        "adsafeprotected.com",
        "adservice.google.com",
        "adsrvr.org",
        "adtech.de",
        "advertising.com",
        "amazon-adsystem.com",
        "atdmt.com",
        "bat.bing.com",
        "bluekai.com",
        "casalemedia.com",
        "criteo.com",
        "criteo.net",
        "demdex.net",
        "doubleclick.net",
        "doubleverify.com",
        "everesttech.net",
        "exelator.com",
        "flashtalking.com",
        "googleadservices.com",
        "googlesyndication.com",
        "indexww.com",
        "inner-active.mobi",
        "intentiq.com",
        "krxd.net",
        "lijit.com",
        "mathtag.com",
        "media.net",
        "moatads.com",
        "mookie1.com",
        "nexac.com",
        "openx.net",
        "outbrain.com",
        "permutive.com",
        "pubmatic.com",
        "revcontent.com",
        "rubiconproject.com",
        "sharethrough.com",
        "smartadserver.com",
        "spotxchange.com",
        "stickyadstv.com",
        "taboola.com",
        "tapad.com",
        "teads.tv",
        "tidaltv.com",
        "tradedoubler.com",
        "trafficjunky.com",
        "tribalfusion.com",
        "turn.com",
        "unityads.unity3d.com",
        "yieldlab.net",
        "yieldmo.com",
        "zedo.com",
        // Extended ad networks & SSPs
        "an.yandex.ru",
        "adfox.ru",
        "applovin.com",
        "ironsrc.com",
        "vungle.com",
        "chartboost.com",
        "inmobi.com",
        "smaato.net",
        "mgid.com",
        "zergnet.com",
        "triplelift.com",
        "sovrn.com",
        "kargo.com",
        "gumgum.com",
        "bidswitch.net",
        "crwdcntrl.net",
        "rlcdn.com",
        "flurry.com",
        "adcolony.com",
    )
    private val advertisingLabelRegex = Regex("^ads?[0-9-]*$")
    private val advertisingTokens = listOf(
        "adserver",
        "adservice",
        "adsystem",
        "adtech",
        "prebid",
        "bidder",
        "retarget",
    )
    private val advertisingPathSubstrings = listOf(
        "/gampad/ads",
        "/pagead/",
        "/prebid",
        "/ads_banner",
    )

    private val advertisingFallbackSources = setOf(
        BlockingRequestSource.UASSETS_HOSTS,
        BlockingRequestSource.UASSETS_PAIRS,
        BlockingRequestSource.UASSETS_ADVANCED,
        BlockingRequestSource.EASYLIST_NETWORK,
        BlockingRequestSource.EASYLIST_HOSTS,
        BlockingRequestSource.CONSENT_RULES,
    )

    fun classify(
        host: String,
        source: String? = null,
        requestUrl: String? = null,
    ): PrivacyRequestCategory {
        val normalizedSource = source?.trim()?.lowercase(Locale.ROOT)?.takeIf(String::isNotEmpty)
        when (normalizedSource) {
            "cryptomining", BlockingRequestSource.GECKO_ETP_CRYPTOMINING ->
                return PrivacyRequestCategory.Cryptomining
            "fingerprinting", BlockingRequestSource.GECKO_ETP_FINGERPRINTING ->
                return PrivacyRequestCategory.Fingerprinting
            "social", BlockingRequestSource.GECKO_ETP_SOCIAL ->
                return PrivacyRequestCategory.Social
            "analytics", BlockingRequestSource.GECKO_ETP_ANALYTIC ->
                return PrivacyRequestCategory.Analytics
            "advertising", BlockingRequestSource.GECKO_ETP_AD ->
                return PrivacyRequestCategory.Advertising
        }

        val normalizedHost = PrivacyRequestSanitizer.normalizeHost(host)
            ?: host.trim().trim('.').lowercase(Locale.ROOT)
        val labels = if (normalizedHost.isNotEmpty()) normalizedHost.split('.') else emptyList()
        val pathAndQuery = extractPathAndQuery(requestUrl)

        if (
            normalizedHost.matchesKnownHost(cryptominingHosts) ||
            labels.containsAnyToken(cryptominingTokens) ||
            pathAndQuery.containsAnyToken(cryptominingTokens)
        ) {
            return PrivacyRequestCategory.Cryptomining
        }

        if (
            normalizedHost.matchesKnownHost(fingerprintingHosts) ||
            labels.containsAnyToken(fingerprintingTokens) ||
            pathAndQuery.containsAnyToken(fingerprintingTokens)
        ) {
            return PrivacyRequestCategory.Fingerprinting
        }

        if (normalizedHost.matchesKnownHost(socialHosts)) {
            return PrivacyRequestCategory.Social
        }

        if (
            normalizedHost.matchesKnownHost(analyticsHosts) ||
            labels.containsAnyToken(analyticsTokens) ||
            pathAndQuery.containsAnyToken(analyticsTokens) ||
            pathAndQuery.containsAnyToken(analyticsPathSubstrings) ||
            (pathAndQuery != null && analyticsPathRegex.containsMatchIn(pathAndQuery))
        ) {
            return PrivacyRequestCategory.Analytics
        }

        if (
            normalizedHost.matchesKnownHost(advertisingHosts) ||
            labels.any(advertisingLabelRegex::matches) ||
            labels.containsAnyToken(advertisingTokens) ||
            pathAndQuery.containsAnyToken(advertisingTokens) ||
            pathAndQuery.containsAnyToken(advertisingPathSubstrings)
        ) {
            return PrivacyRequestCategory.Advertising
        }

        return if (normalizedSource in advertisingFallbackSources) {
            PrivacyRequestCategory.Advertising
        } else {
            PrivacyRequestCategory.Other
        }
    }

    private fun String.matchesKnownHost(knownHosts: Set<String>): Boolean =
        isNotEmpty() && knownHosts.any { known -> this == known || endsWith(".$known") }

    private fun List<String>.containsAnyToken(tokens: List<String>): Boolean =
        any { label -> tokens.any { token -> token in label } }

    private fun String?.containsAnyToken(tokens: List<String>): Boolean =
        this != null && tokens.any { token -> token in this }

    private fun extractPathAndQuery(requestUrl: String?): String? {
        if (requestUrl.isNullOrBlank()) return null
        val uri = runCatching { URI(requestUrl) }.getOrNull() ?: return requestUrl.lowercase(Locale.ROOT)
        val path = uri.rawPath.orEmpty()
        val query = uri.rawQuery
        val combined = if (query.isNullOrEmpty()) path else "$path?$query"
        return combined.lowercase(Locale.ROOT).takeIf(String::isNotEmpty)
    }
}

object PrivacyPartyClassifier {
    fun classify(requestHost: String, pageHost: String?): PrivacyPartyRelation = when {
        pageHost == null -> PrivacyPartyRelation.Unknown
        SiteExceptionRules.hostMatches(requestHost, pageHost) ||
            SiteExceptionRules.hostMatches(pageHost, requestHost) -> PrivacyPartyRelation.FirstParty
        CandyPublicSuffixRules.registrableDomain(requestHost) == null ||
            CandyPublicSuffixRules.registrableDomain(pageHost) == null -> PrivacyPartyRelation.Unknown
        CandyPublicSuffixRules.registrableDomain(requestHost) ==
            CandyPublicSuffixRules.registrableDomain(pageHost) -> PrivacyPartyRelation.FirstParty
        else -> PrivacyPartyRelation.ThirdParty
    }
}

object PrivacyRetention {
    const val MAX_DOMAINS_PER_TAB = 24

    fun mayRetainDomain(
        retainedHosts: Collection<String>,
        candidateHost: String,
        limit: Int = MAX_DOMAINS_PER_TAB,
    ): Boolean = candidateHost in retainedHosts || retainedHosts.size < limit.coerceAtLeast(0)

    /**
     * X-Ray tells what was blocked on the current site, so a main-frame navigation to another site
     * starts the tab's record over, while pages of one site keep adding up. A non-web address
     * leaves the record for the next web page to decide.
     */
    fun resetsOnNavigation(previousPageUrl: String?, nextPageUrl: String?): Boolean {
        val next = nextPageUrl?.let(::siteOf) ?: return false
        return previousPageUrl?.let(::siteOf) != next
    }

    private fun siteOf(url: String): String? = PrivacyRequestSanitizer.webHost(url)
        ?.let { host -> CandyPublicSuffixRules.registrableDomain(host) ?: host }
}

object PrivacyAggregation {
    fun aggregateBatch(
        current: PrivacyXRaySnapshot,
        requests: Iterable<SanitizedPrivacyRequest>,
        domainLimit: Int = PrivacyRetention.MAX_DOMAINS_PER_TAB,
    ): PrivacyXRaySnapshot {
        var totalBlocked = current.totalBlocked
        var omittedDomainRequests = current.omittedDomainRequests
        val categoryCounts = current.categoryCounts.toMutableMap()
        val partyCounts = current.partyCounts.toMutableMap()
        val domains = current.domains.associateByTo(linkedMapOf(), PrivacyDomainSummary::host)

        requests.forEach { request ->
            val category = PrivacyRequestClassifier.classify(
                host = request.requestHost,
                source = request.source,
                requestUrl = null,
            )
            val party = PrivacyPartyClassifier.classify(request.requestHost, request.pageHost)
            totalBlocked = totalBlocked.saturatedIncrement()
            categoryCounts[category] = categoryCounts.getOrDefault(category, 0).saturatedIncrement()
            partyCounts[party] = partyCounts.getOrDefault(party, 0).saturatedIncrement()
            val existing = domains[request.requestHost]
            if (existing != null) {
                domains[request.requestHost] = existing.copy(
                    blockedCount = existing.blockedCount.saturatedIncrement(),
                    partyRelation = when {
                        existing.partyRelation == party -> party
                        else -> PrivacyPartyRelation.Unknown
                    },
                )
            } else if (PrivacyRetention.mayRetainDomain(
                    retainedHosts = domains.keys,
                    candidateHost = request.requestHost,
                    limit = domainLimit,
                )
            ) {
                domains[request.requestHost] = PrivacyDomainSummary(
                    host = request.requestHost,
                    blockedCount = 1,
                    category = category,
                    partyRelation = party,
                )
            } else {
                omittedDomainRequests = omittedDomainRequests.saturatedIncrement()
            }
        }

        return snapshot(
            totalBlocked = totalBlocked,
            categoryCounts = categoryCounts,
            partyCounts = partyCounts,
            domains = domains.values,
            omittedDomainRequests = omittedDomainRequests,
        )
    }

    fun snapshot(
        totalBlocked: Int,
        categoryCounts: Map<PrivacyRequestCategory, Int>,
        partyCounts: Map<PrivacyPartyRelation, Int>,
        domains: Collection<PrivacyDomainSummary>,
        omittedDomainRequests: Int,
    ): PrivacyXRaySnapshot = PrivacyXRaySnapshot(
        totalBlocked = totalBlocked,
        categoryCounts = categoryCounts.filterValues { it > 0 }.toMap(),
        partyCounts = partyCounts.filterValues { it > 0 }.toMap(),
        domains = domains.sortedWith(
                compareByDescending<PrivacyDomainSummary> { it.blockedCount + it.allowedCount }
                    .thenBy(PrivacyDomainSummary::host),
            ),
        omittedDomainRequests = omittedDomainRequests,
    )

    fun stablePartyRelation(counts: Map<PrivacyPartyRelation, Int>): PrivacyPartyRelation {
        val observed = counts.filterValues { it > 0 }.keys
        return observed.singleOrNull() ?: PrivacyPartyRelation.Unknown
    }

    private fun Int.saturatedIncrement(): Int = if (this == Int.MAX_VALUE) this else this + 1
}

class PrivacyXRayRepository(
    private val domainLimit: Int = PrivacyRetention.MAX_DOMAINS_PER_TAB,
) {
    private val accumulators = ConcurrentHashMap<String, TabAccumulator>()

    fun record(
        tabId: String,
        requestUrl: String,
        pageUrl: String?,
        source: String? = null,
    ): Boolean {
        val request = PrivacyRequestSanitizer.sanitize(requestUrl, pageUrl, source) ?: return false
        accumulators.computeIfAbsent(tabId) { TabAccumulator(domainLimit) }.record(
            request = request,
            wasBlocked = true,
            decision = null,
            requestUrl = requestUrl,
        )
        return true
    }

    fun recordDecision(
        tabId: String,
        requestUrl: String,
        pageUrl: String?,
        wasBlocked: Boolean,
        decision: PrivacyRuleDecisionSummary,
        source: String? = null,
    ): Boolean {
        val request = PrivacyRequestSanitizer.sanitize(requestUrl, pageUrl, source) ?: return false
        accumulators.computeIfAbsent(tabId) { TabAccumulator(domainLimit) }.record(
            request = request,
            wasBlocked = wasBlocked,
            decision = decision,
            requestUrl = requestUrl,
        )
        return true
    }

    fun snapshot(tabId: String): PrivacyXRaySnapshot =
        accumulators[tabId]?.snapshot() ?: PrivacyXRaySnapshot.Empty

    fun remove(tabId: String) {
        accumulators.remove(tabId)
    }

    fun clear() {
        accumulators.clear()
    }

    private class TabAccumulator(private val domainLimit: Int) {
        private val categoryCounts = IntArray(PrivacyRequestCategory.entries.size)
        private val partyCounts = IntArray(PrivacyPartyRelation.entries.size)
        private val domains = linkedMapOf<String, DomainAccumulator>()
        private var totalBlocked = 0
        private var omittedDomainRequests = 0

        @Synchronized
        fun record(
            request: SanitizedPrivacyRequest,
            wasBlocked: Boolean,
            decision: PrivacyRuleDecisionSummary?,
            requestUrl: String? = null,
        ) {
            val category = PrivacyRequestClassifier.classify(
                host = request.requestHost,
                source = request.source,
                requestUrl = requestUrl,
            )
            val party = PrivacyPartyClassifier.classify(request.requestHost, request.pageHost)
            if (wasBlocked) {
                totalBlocked = totalBlocked.saturatedIncrement()
                categoryCounts[category.ordinal] = categoryCounts[category.ordinal].saturatedIncrement()
                partyCounts[party.ordinal] = partyCounts[party.ordinal].saturatedIncrement()
            }
            val existing = domains[request.requestHost]
            if (existing != null) {
                existing.record(party, wasBlocked, decision)
            } else if (PrivacyRetention.mayRetainDomain(
                    retainedHosts = domains.keys,
                    candidateHost = request.requestHost,
                    limit = domainLimit,
                )
            ) {
                domains[request.requestHost] = DomainAccumulator(category).also {
                    it.record(party, wasBlocked, decision)
                }
            } else if (wasBlocked) {
                val evictableAllowedHost = domains.entries.firstOrNull { (_, acc) ->
                    !acc.hasBlockedRequests
                }?.key
                if (evictableAllowedHost != null) {
                    domains.remove(evictableAllowedHost)
                    domains[request.requestHost] = DomainAccumulator(category).also {
                        it.record(party, wasBlocked, decision)
                    }
                } else {
                    omittedDomainRequests = omittedDomainRequests.saturatedIncrement()
                }
            }
        }

        @Synchronized
        fun snapshot(): PrivacyXRaySnapshot = PrivacyAggregation.snapshot(
            totalBlocked = totalBlocked,
            categoryCounts = PrivacyRequestCategory.entries.associateWith { category ->
                categoryCounts[category.ordinal]
            },
            partyCounts = PrivacyPartyRelation.entries.associateWith { party ->
                partyCounts[party.ordinal]
            },
            domains = domains.map { (host, aggregate) -> aggregate.summary(host) },
            omittedDomainRequests = omittedDomainRequests,
        )

        private class DomainAccumulator(private val category: PrivacyRequestCategory) {
            private val partyCounts = IntArray(PrivacyPartyRelation.entries.size)
            private var blockedCount = 0
            private var allowedCount = 0
            private var ruleDecision: PrivacyRuleDecisionSummary? = null

            val hasBlockedRequests: Boolean
                get() = blockedCount > 0

            fun record(
                party: PrivacyPartyRelation,
                wasBlocked: Boolean,
                decision: PrivacyRuleDecisionSummary?,
            ) {
                if (wasBlocked && blockedCount < Int.MAX_VALUE) blockedCount++
                if (!wasBlocked && allowedCount < Int.MAX_VALUE) allowedCount++
                if (partyCounts[party.ordinal] < Int.MAX_VALUE) partyCounts[party.ordinal]++
                if (decision != null) ruleDecision = decision
            }

            fun summary(host: String): PrivacyDomainSummary {
                val parties = PrivacyPartyRelation.entries.associateWith { party ->
                    partyCounts[party.ordinal]
                }
                return PrivacyDomainSummary(
                    host = host,
                    blockedCount = blockedCount,
                    allowedCount = allowedCount,
                    category = category,
                    partyRelation = PrivacyAggregation.stablePartyRelation(parties),
                    ruleDecision = ruleDecision,
                )
            }
        }

        private fun Int.saturatedIncrement(): Int = if (this == Int.MAX_VALUE) this else this + 1
    }
}

object SiteExceptionRules {
    const val MAX_PER_PROFILE = 64

    fun normalizedException(host: String?): String? = PrivacyRequestSanitizer.normalizeHost(host)

    fun mayPersist(isIncognito: Boolean): Boolean = !isIncognito

    fun hostMatches(pageHost: String, exceptionHost: String): Boolean =
        pageHost == exceptionHost || pageHost.endsWith(".$exceptionHost")

    fun isPaused(pageHost: String?, exceptions: Collection<String>): Boolean {
        val normalizedPageHost = PrivacyRequestSanitizer.normalizeHost(pageHost) ?: return false
        return exceptions.any { exception ->
            normalizedException(exception)?.let { hostMatches(normalizedPageHost, it) } == true
        }
    }

    fun withException(
        current: Collection<String>,
        host: String,
        limit: Int = MAX_PER_PROFILE,
    ): Set<String> {
        val normalizedHost = normalizedException(host) ?: return current.toSet()
        if (limit <= 0) return emptySet()
        return (current.asSequence()
            .mapNotNull(::normalizedException)
            .filterNot { it == normalizedHost }
            .take(limit - 1) + sequenceOf(normalizedHost))
            .toCollection(linkedSetOf())
    }
}

object RequestProtectionRules {
    fun shouldBlock(
        isForMainFrame: Boolean,
        blockerEnabled: Boolean,
        sitePaused: Boolean,
        isListedRequest: Boolean,
    ): Boolean = !isForMainFrame && blockerEnabled && !sitePaused && isListedRequest
}

object PrivacyPolicyRules {
    fun acceptsThirdPartyCookies(
        blockThirdPartyCookies: Boolean,
        sitePaused: Boolean,
        thirdPartyLoginAllowed: Boolean = false,
        captchaCompatibilityAllowed: Boolean = false,
    ): Boolean = !blockThirdPartyCookies || sitePaused || thirdPartyLoginAllowed ||
        captchaCompatibilityAllowed
}
