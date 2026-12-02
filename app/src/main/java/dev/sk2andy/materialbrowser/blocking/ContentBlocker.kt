package dev.sk2andy.materialbrowser.blocking

import android.content.Context
import android.os.Looper
import androidx.annotation.VisibleForTesting
import dev.sk2andy.materialbrowser.browser.integration.BrowserUriPolicy
import java.io.ByteArrayOutputStream
import java.util.concurrent.CompletableFuture

class ContentBlocker(context: Context) {
    private data class CompiledCosmeticRules(
        val rules: EasyListCosmeticRules,
        val genericPayload: GenericCosmeticPayload,
    )

    private val appContext = context.applicationContext
    private val candyDefaultRules by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        BundledCandyRules.parseOrEmpty(readAssetOrEmpty("candy_default_rules.txt"))
    }
    private val compiledCosmeticRulesFuture by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        CompletableFuture.supplyAsync {
            val rules = EasyListCosmeticRules.merge(
                runCatching {
                    EasyListCosmeticRules.parse(
                        readAssetOrEmpty("easylist_cosmetic_rules.txt"),
                        EasyListCosmeticRules.EASYLIST_V2_HEADER,
                    )
                }.getOrElse { EasyListCosmeticRules.merge() },
                runCatching {
                    EasyListCosmeticRules.parse(
                        readAssetOrEmpty("uassets_cosmetic_rules.txt"),
                        EasyListCosmeticRules.UASSETS_HEADER,
                    )
                }.getOrElse { EasyListCosmeticRules.merge() },
            )
            CompiledCosmeticRules(
                rules = rules,
                genericPayload = GenericCosmeticPayload.create(rules.genericSelectors()),
            )
        }
    }
    private val bundledBlockingSnapshot = BundledBlockingSnapshotProvider.get(appContext)
    private val consentCss by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        loadConsentCss(appContext)
    }
    private val consentScriptFuture by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        CompletableFuture.supplyAsync {
            ConsentBlockerScript.create(
                cssBytes = consentCss,
                siteRules = candyDefaultRules.cookieCosmeticRules,
            )
        }
    }
    val consentScript: String
        get() = consentScriptFuture.join()
    val consentRemovalScript: String = ConsentBlockerScript.removalScript

    fun prepareConsentScript() {
        consentScriptFuture
    }

    fun prepareCosmeticRules() {
        compiledCosmeticRulesFuture
    }

    val isBundledBlockingReady: Boolean
        get() = bundledBlockingSnapshot.isReady

    fun onBundledBlockingReady(action: () -> Unit) {
        bundledBlockingSnapshot.onReady(action)
    }

    fun consentScriptIfReady(): String? = if (consentScriptFuture.isDone) {
        runCatching { consentScriptFuture.getNow("") }.getOrNull()?.takeIf(String::isNotEmpty)
    } else {
        null
    }

    fun onConsentScriptReady(action: (String) -> Unit) {
        consentScriptFuture.thenAccept { script ->
            if (script.isNotEmpty()) action(script)
        }
    }

    fun onCosmeticRulesReady(action: () -> Unit) {
        compiledCosmeticRulesFuture.thenRun(action)
    }

    @VisibleForTesting
    internal fun awaitCosmeticRulesForTesting() {
        compiledCosmeticRulesFuture.join()
    }

    data class BlockedRequestDecision(
        val blocked: Boolean,
        val source: String? = null,
    )

    fun decideRequest(
        requestUrl: String,
        requestHost: String?,
        pageHost: String?,
        sitePaused: Boolean = false,
        blockerEnabled: Boolean = true,
        strictBlocking: Boolean = false,
    ): BlockedRequestDecision {
        val snapshot = snapshotForCaller() ?: return BlockedRequestDecision(false)
        return ContentBlockerDecisionRules.decideRequest(
            requestUrl = requestUrl,
            requestHost = requestHost,
            pageHost = pageHost,
            snapshot = snapshot,
            sitePaused = sitePaused,
            blockerEnabled = blockerEnabled,
            strictBlocking = strictBlocking,
        )
    }

    fun decideRequest(
        requestUrl: String,
        pageUrl: String?,
        sitePaused: Boolean = false,
        blockerEnabled: Boolean = true,
        strictBlocking: Boolean = false,
    ): BlockedRequestDecision {
        val requestHost = BrowserUriPolicy.parseHttpParts(requestUrl)?.asciiHost
        val pageHost = pageUrl?.let(BrowserUriPolicy::parseHttpParts)?.asciiHost
        return decideRequest(
            requestUrl = requestUrl,
            requestHost = requestHost,
            pageHost = pageHost,
            sitePaused = sitePaused,
            blockerEnabled = blockerEnabled,
            strictBlocking = strictBlocking,
        )
    }

    fun shouldBlock(
        requestUrl: String,
        requestHost: String?,
        pageHost: String?,
        sitePaused: Boolean = false,
        blockerEnabled: Boolean = true,
        strictBlocking: Boolean = false,
    ): Boolean = decideRequest(
        requestUrl = requestUrl,
        requestHost = requestHost,
        pageHost = pageHost,
        sitePaused = sitePaused,
        blockerEnabled = blockerEnabled,
        strictBlocking = strictBlocking,
    ).blocked

    fun shouldBlock(
        requestUrl: String,
        pageUrl: String?,
        sitePaused: Boolean = false,
        blockerEnabled: Boolean = true,
        strictBlocking: Boolean = false,
    ): Boolean = decideRequest(
        requestUrl = requestUrl,
        pageUrl = pageUrl,
        sitePaused = sitePaused,
        blockerEnabled = blockerEnabled,
        strictBlocking = strictBlocking,
    ).blocked

    fun shouldBlockPopup(
        targetUrl: String,
        openerUrl: String?,
        sitePaused: Boolean = false,
        blockerEnabled: Boolean = true,
        strictBlocking: Boolean = false,
    ): Boolean = decidePopup(
        targetUrl = targetUrl,
        openerUrl = openerUrl,
        sitePaused = sitePaused,
        blockerEnabled = blockerEnabled,
        strictBlocking = strictBlocking,
    ) == AdvancedFilterAction.Block

    internal fun decidePopup(
        targetUrl: String,
        openerUrl: String?,
        sitePaused: Boolean = false,
        blockerEnabled: Boolean = true,
        strictBlocking: Boolean = false,
    ): AdvancedFilterAction? {
        val snapshot = snapshotForCaller() ?: return null
        return ContentBlockerDecisionRules.decidePopup(
            targetUrl = targetUrl,
            openerUrl = openerUrl,
            snapshot = snapshot,
            sitePaused = sitePaused,
            blockerEnabled = blockerEnabled,
            strictBlocking = strictBlocking,
        )
    }

    internal fun decidePopunder(
        openerTargetUrl: String,
        childUrl: String?,
    ): AdvancedFilterAction? = snapshotForCaller()?.advancedRules
        ?.decidePopunder(openerTargetUrl, childUrl)

    fun shouldBlockPopupWithoutTarget(openerUrl: String?): Boolean =
        snapshotForCaller()?.advancedRules?.shouldBlockPopupWithoutTarget(openerUrl) == true

    fun windowOpenDefuserScript(
        pageUrl: String?,
        sitePaused: Boolean = false,
        blockerEnabled: Boolean = true,
        strictBlocking: Boolean = false,
    ): String {
        val snapshot = bundledBlockingSnapshot.snapshotIfReady() ?: return ""
        if (!ContentBlockerDecisionRules.allowsSiteProtection(pageUrl, snapshot.exemptSites, sitePaused, blockerEnabled, strictBlocking)) {
            return ""
        }
        return CandyWindowOpenDefuserScript.script.takeIf {
            snapshot.advancedRules.shouldDefuseWindowOpen(pageUrl)
        }.orEmpty()
    }

    fun shouldBlockHosts(
        requestHost: String?,
        pageHost: String?,
        strictBlocking: Boolean = false,
    ): Boolean = snapshotForCaller()?.requestBlocker?.shouldBlockHosts(requestHost, pageHost, strictBlocking) == true

    private fun snapshotForCaller(): BundledBlockingSnapshot? = BundledBlockingSnapshotRules.resolveSnapshot(
        isMainThread = Looper.myLooper() == Looper.getMainLooper(),
        readySnapshot = bundledBlockingSnapshot.snapshotIfReady(),
        awaitSnapshot = bundledBlockingSnapshot::snapshot,
    )

    fun adCosmeticSelectors(
        pageUrl: String?,
        sitePaused: Boolean = false,
        blockerEnabled: Boolean = true,
        strictBlocking: Boolean = false,
    ): List<String> {
        val exemptSites = bundledBlockingSnapshot.snapshotIfReady()?.exemptSites ?: ExemptSites.None
        if (!ContentBlockerDecisionRules.allowsSiteProtection(pageUrl, exemptSites, sitePaused, blockerEnabled, strictBlocking)) {
            return emptyList()
        }
        val compiled = compiledCosmeticRulesIfReady()?.rules?.scopedSelectors(pageUrl).orEmpty()
        return (
            HIGH_CONFIDENCE_AD_SELECTORS +
                candyDefaultRules.adCosmeticSelectors(pageUrl) +
                compiled
        ).distinct()
    }

    internal fun genericCosmeticPayload(): String =
        compiledCosmeticRulesFuture.join().genericPayload.encoded

    internal fun genericCosmeticPolicyForHost(host: String?): String = runCatching {
        GenericCosmeticPolicyEncoding.encode(
            compiledCosmeticRulesFuture.join().rules.genericPolicyForHost(host),
        )
    }.getOrDefault(GenericCosmeticPolicyEncoding.DISABLED)

    fun genericCosmeticDocumentStartScript(
        pausedHosts: Collection<String> = emptyList(),
        bridgeToken: String,
    ): String = if (compiledCosmeticRulesIfReady() == null) {
        ""
    } else {
        GenericCosmeticScript.create(
            pausedHosts = pausedHosts,
            bridgeToken = bridgeToken,
        )
    }

    val genericCosmeticCleanupScript: String
        get() = GenericCosmeticScript.cleanupScript

    fun adCosmeticDocumentStartScript(
        pageUrl: String?,
        pausedHosts: Collection<String> = emptyList(),
        sitePaused: Boolean = false,
        blockerEnabled: Boolean = true,
        strictBlocking: Boolean = false,
    ): String = CandyCosmeticScript.create(
        selectors = adCosmeticSelectors(
            pageUrl = pageUrl,
            sitePaused = sitePaused,
            blockerEnabled = blockerEnabled,
            strictBlocking = strictBlocking,
        ),
        pausedHosts = pausedHosts,
    )

    fun adProceduralDocumentStartScript(
        pageUrl: String?,
        sitePaused: Boolean = false,
        blockerEnabled: Boolean = true,
        strictBlocking: Boolean = false,
    ): String {
        val snapshot = bundledBlockingSnapshot.snapshotIfReady() ?: return ""
        if (!ContentBlockerDecisionRules.allowsSiteProtection(pageUrl, snapshot.exemptSites, sitePaused, blockerEnabled, strictBlocking)) {
            return ""
        }
        return CandyProceduralCosmeticScript.create(
            snapshot.proceduralRules.matchingRules(pageUrl),
        )
    }

    @VisibleForTesting
    internal fun awaitBundledBlockingForTesting() {
        bundledBlockingSnapshot.snapshot()
    }

    private fun compiledCosmeticRulesIfReady(): CompiledCosmeticRules? {
        val future = compiledCosmeticRulesFuture
        if (!future.isDone) return null
        return runCatching { future.getNow(null) }.getOrNull()
    }

    private fun readAssetOrEmpty(assetName: String): String = runCatching {
        BlockingListAssets.open(appContext.assets, assetName).bufferedReader().use { it.readText() }
    }.getOrDefault("")

    private fun loadConsentCss(context: Context): ByteArray = ByteArrayOutputStream().use { output ->
        listOf("easylist_cookie_banner.css", "cookie_banner_overrides.css").forEach { assetName ->
            context.assets.open(assetName).use { it.copyTo(output) }
            output.write('\n'.code)
        }
        output.toByteArray()
    }

    private companion object {
        val HIGH_CONFIDENCE_AD_SELECTORS = listOf(
            ":is(img, iframe, embed)[src*=\"/ads_banner.\" i]",
            ":is(img, iframe, embed)[src*=\"_ads_banner.\" i]",
            "object[data*=\"/ads_banner.\" i]",
            "object[data*=\"_ads_banner.\" i]",
            "#ad_banner + #AlternateMessage",
        )
    }
}

internal object ContentBlockerDecisionRules {
    fun allowsSiteProtection(
        pageUrl: String?,
        exemptSites: ExemptSites,
        sitePaused: Boolean,
        blockerEnabled: Boolean,
        strictBlocking: Boolean = false,
    ): Boolean = blockerEnabled && !sitePaused && (strictBlocking || !exemptSites.containsUrl(pageUrl))

    fun decideRequest(
        requestUrl: String,
        requestHost: String?,
        pageHost: String?,
        snapshot: BundledBlockingSnapshot,
        sitePaused: Boolean = false,
        blockerEnabled: Boolean = true,
        strictBlocking: Boolean = false,
    ): ContentBlocker.BlockedRequestDecision {
        if (!blockerEnabled || sitePaused) return ContentBlocker.BlockedRequestDecision(false)
        if (!requestUrl.startsWith("http://", ignoreCase = true) &&
            !requestUrl.startsWith("https://", ignoreCase = true)
        ) return ContentBlocker.BlockedRequestDecision(false)
        if (!strictBlocking &&
            (snapshot.exemptSites.containsHost(requestHost) || snapshot.exemptSites.containsHost(pageHost))
        ) {
            return ContentBlocker.BlockedRequestDecision(false)
        }
        val advancedDecision = snapshot.advancedRules.decideRequest(
            requestUrl = requestUrl,
            requestHost = requestHost,
            pageHost = pageHost,
        )
        return when (advancedDecision) {
            AdvancedFilterAction.Allow -> if (strictBlocking) {
                val hostSource = snapshot.requestBlocker.decideHosts(
                    requestHost = requestHost,
                    pageHost = pageHost,
                    strictBlocking = true,
                )
                if (hostSource != null) {
                    ContentBlocker.BlockedRequestDecision(true, hostSource.ifEmpty { null })
                } else {
                    ContentBlocker.BlockedRequestDecision(false)
                }
            } else {
                ContentBlocker.BlockedRequestDecision(false)
            }
            AdvancedFilterAction.Block -> ContentBlocker.BlockedRequestDecision(
                blocked = true,
                source = BlockingRequestSource.UASSETS_ADVANCED,
            )
            null -> {
                val hostSource = snapshot.requestBlocker.decideHosts(
                    requestHost = requestHost,
                    pageHost = pageHost,
                    strictBlocking = strictBlocking,
                )
                if (hostSource != null) {
                    ContentBlocker.BlockedRequestDecision(true, hostSource.ifEmpty { null })
                } else {
                    ContentBlocker.BlockedRequestDecision(false)
                }
            }
        }
    }

    fun shouldBlockRequest(
        requestUrl: String,
        requestHost: String?,
        pageHost: String?,
        snapshot: BundledBlockingSnapshot,
        sitePaused: Boolean = false,
        blockerEnabled: Boolean = true,
        strictBlocking: Boolean = false,
    ): Boolean = decideRequest(
        requestUrl = requestUrl,
        requestHost = requestHost,
        pageHost = pageHost,
        snapshot = snapshot,
        sitePaused = sitePaused,
        blockerEnabled = blockerEnabled,
        strictBlocking = strictBlocking,
    ).blocked

    fun decidePopup(
        targetUrl: String,
        openerUrl: String?,
        snapshot: BundledBlockingSnapshot,
        sitePaused: Boolean = false,
        blockerEnabled: Boolean = true,
        strictBlocking: Boolean = false,
    ): AdvancedFilterAction? {
        if (!blockerEnabled || sitePaused) return AdvancedFilterAction.Allow
        if (!strictBlocking &&
            (snapshot.exemptSites.containsUrl(targetUrl) || snapshot.exemptSites.containsUrl(openerUrl))
        ) {
            return AdvancedFilterAction.Allow
        }
        snapshot.advancedRules.decidePopup(targetUrl, openerUrl)?.let { return it }
        val targetHost = BrowserUriPolicy.parseHttpParts(targetUrl)?.asciiHost
        val openerHost = openerUrl?.let(BrowserUriPolicy::parseHttpParts)?.asciiHost
        return AdvancedFilterAction.Block.takeIf {
            snapshot.requestBlocker.shouldBlockHosts(targetHost, openerHost, strictBlocking = strictBlocking)
        }
    }
}
