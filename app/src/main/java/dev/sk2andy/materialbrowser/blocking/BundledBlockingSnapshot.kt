package dev.sk2andy.materialbrowser.blocking

import android.content.Context
import dev.sk2andy.materialbrowser.browser.StartupTimeline
import java.util.concurrent.CompletableFuture

internal data class BundledBlockingSnapshot(
    val requestBlocker: RequestBlocker,
    val advancedRules: AdvancedFilterRules,
    val proceduralRules: ProceduralCosmeticRules,
    val exemptSites: ExemptSites = ExemptSites.None,
)

internal object BundledBlockingSnapshotRules {
    /** Never stalls the UI thread waiting for initial list parsing; background callers await readiness. */
    fun resolveSnapshot(
        isMainThread: Boolean,
        readySnapshot: BundledBlockingSnapshot?,
        awaitSnapshot: () -> BundledBlockingSnapshot,
    ): BundledBlockingSnapshot? = readySnapshot ?: if (isMainThread) null else awaitSnapshot()
}

internal class BundledBlockingSnapshotProvider private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val requestBlockerFuture = CompletableFuture.supplyAsync {
        StartupTimeline.mark("BlockingListsLoadStart")
        runCatching {
            RequestBlocker(
                taggedHostLists = listOf(
                    BlockingRequestSource.CURATED_HOSTS to loadLinesOrEmpty("blocked_hosts.txt"),
                    BlockingRequestSource.UASSETS_HOSTS to loadLinesOrEmpty("uassets_blocked_hosts.txt"),
                ),
                taggedIndexedHostRules = listOf(
                    BlockingRequestSource.EASYLIST_HOSTS to runCatching {
                        SortedHostIndex.from(
                            BlockingListAssets.open(appContext.assets, "easylist_blocked_hosts.txt")
                                .use { it.readBytes() },
                        )
                    }.getOrDefault(SortedHostIndex.Empty),
                    BlockingRequestSource.HAGEZI_HOSTS to runCatching {
                        SortedHostIndex.from(
                            BlockingListAssets.open(appContext.assets, "hagezi_blocked_hosts.txt").use {
                                it.readBytes()
                            },
                        )
                    }.getOrDefault(SortedHostIndex.Empty),
                ),
                blockedHostPairs = loadLinesOrEmpty("uassets_blocked_host_pairs.txt"),
                blockedHostPairsSource = BlockingRequestSource.UASSETS_PAIRS,
                allowedHostPairs = loadLinesOrEmpty(
                    "easylist_allowed_host_pairs.txt",
                    "uassets_allowed_host_pairs.txt",
                ),
                allowedFirstPartyFamilyPairs = loadLinesOrEmpty(
                    "first_party_family_allowed_host_pairs.txt",
                ),
            )
        }.getOrElse { EMPTY_SNAPSHOT.requestBlocker }
    }
    private val advancedRulesFuture = CompletableFuture.supplyAsync {
        runCatching {
            AdvancedFilterRules.parse(readAssetOrEmpty(ADVANCED_ASSET))
        }.getOrDefault(AdvancedFilterRules.Empty)
    }
    private val proceduralRulesFuture = CompletableFuture.supplyAsync {
        runCatching {
            ProceduralCosmeticRules.parse(readAssetOrEmpty(PROCEDURAL_ASSET))
        }.getOrDefault(ProceduralCosmeticRules.Empty)
    }
    private val exemptSitesFuture = CompletableFuture.supplyAsync {
        runCatching {
            ExemptSites.parse(readAssetOrEmpty(EXEMPT_SITES_ASSET))
        }.getOrDefault(ExemptSites.None)
    }
    @Volatile
    private var readySnapshot: BundledBlockingSnapshot? = null
    private val snapshotFuture = advancedRulesFuture
        .thenCombine(proceduralRulesFuture) { advancedRules, proceduralRules ->
            advancedRules to proceduralRules
        }
        .thenCombine(exemptSitesFuture) { (advancedRules, proceduralRules), exemptSites ->
            Triple(advancedRules, proceduralRules, exemptSites)
        }
        .thenCombine(requestBlockerFuture) { (advancedRules, proceduralRules, exemptSites), requestBlocker ->
            BundledBlockingSnapshot(
                requestBlocker = requestBlocker,
                advancedRules = advancedRules,
                proceduralRules = proceduralRules,
                exemptSites = exemptSites,
            )
        }
        .exceptionally { EMPTY_SNAPSHOT }
        .thenApply { snapshot ->
            StartupTimeline.mark("BlockingListsReady")
            readySnapshot = snapshot
            snapshot
        }

    val isReady: Boolean
        get() = readySnapshot != null

    fun snapshot(): BundledBlockingSnapshot = readySnapshot
        ?: StartupTimeline.section("BlockingListsWait") { snapshotFuture.join() }

    fun snapshotIfReady(): BundledBlockingSnapshot? = readySnapshot

    fun onReady(action: () -> Unit) {
        snapshotFuture.thenRun(action)
    }

    private fun readAssetOrEmpty(assetName: String): String = runCatching {
        BlockingListAssets.open(appContext.assets, assetName).bufferedReader().use { it.readText() }
    }.getOrDefault("")

    private fun loadLinesOrEmpty(vararg assetNames: String): Sequence<String> =
        assetNames.asSequence().flatMap { assetName ->
            runCatching {
                BlockingListAssets.open(appContext.assets, assetName).bufferedReader()
                    .use { it.readLines() }
            }.getOrDefault(emptyList()).asSequence()
        }

    companion object {
        private const val ADVANCED_ASSET = "uassets_advanced_filters.txt"
        private const val PROCEDURAL_ASSET = "uassets_procedural_cosmetic_rules.txt"
        private const val EXEMPT_SITES_ASSET = "financial_sites.txt"
        private val EMPTY_SNAPSHOT = BundledBlockingSnapshot(
            requestBlocker = RequestBlocker(emptySequence()),
            advancedRules = AdvancedFilterRules.Empty,
            proceduralRules = ProceduralCosmeticRules.Empty,
            exemptSites = ExemptSites.None,
        )

        @Volatile
        private var instance: BundledBlockingSnapshotProvider? = null

        fun get(context: Context): BundledBlockingSnapshotProvider =
            instance ?: synchronized(this) {
                instance ?: BundledBlockingSnapshotProvider(context).also { instance = it }
            }
    }
}
