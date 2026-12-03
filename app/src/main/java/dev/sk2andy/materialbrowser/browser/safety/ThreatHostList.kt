package dev.sk2andy.materialbrowser.browser.safety

import android.content.Context
import dev.sk2andy.materialbrowser.blocking.SortedHostIndex
import dev.sk2andy.materialbrowser.browser.safety.ota.SignedListOtaConfig
import dev.sk2andy.materialbrowser.browser.safety.ota.SignedListOtaStore
import java.net.IDN
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Known phishing, malware and scam hosts (HaGeZi Threat Intelligence Feeds, stage S2), bundled with
 * the app and checked on the phone: no address leaves it. The list loads off the main thread;
 * initial lookups wait boundedly up to [initialWaitMillis] before failing open.
 */
internal class ThreatHostList(
    private val index: CompletableFuture<SortedHostIndex>,
    private val initialWaitMillis: Long = DEFAULT_INITIAL_WAIT_MILLIS,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    private val activeIndex = AtomicReference<SortedHostIndex?>(null)
    private val initialWaitDeadlineNanos = AtomicLong(UNSET_DEADLINE)

    /** True when [host] or one of its parent domains is on the list. */
    fun contains(host: String): Boolean {
        val loaded = resolveIndex() ?: return false
        var candidate = asciiHost(host) ?: return false
        while (true) {
            if (candidate in loaded) return true
            val dot = candidate.indexOf('.')
            if (dot < 0) return false
            candidate = candidate.substring(dot + 1)
        }
    }

    /** Atomically replaces the active host index, e.g. after a verified OTA list update. */
    fun swapIndex(newIndex: SortedHostIndex) {
        activeIndex.set(newIndex)
    }

    private fun resolveIndex(): SortedHostIndex? {
        activeIndex.get()?.let { return it }
        completedIndexOrNull()?.let { loaded ->
            return publishInitial(loaded)
        }
        if (initialWaitMillis <= 0L) return null
        val now = nanoTime()
        var deadline = initialWaitDeadlineNanos.get()
        if (deadline == UNSET_DEADLINE) {
            val candidate = now + TimeUnit.MILLISECONDS.toNanos(initialWaitMillis)
            deadline = if (initialWaitDeadlineNanos.compareAndSet(UNSET_DEADLINE, candidate)) {
                candidate
            } else {
                initialWaitDeadlineNanos.get()
            }
        }
        val remainingNanos = deadline - now
        if (remainingNanos <= 0L) {
            return activeIndex.get() ?: completedIndexOrNull()?.let(::publishInitial)
        }
        return try {
            publishInitial(index.get(remainingNanos, TimeUnit.NANOSECONDS))
        } catch (_: TimeoutException) {
            activeIndex.get()
        } catch (_: CancellationException) {
            activeIndex.get()
        } catch (_: ExecutionException) {
            activeIndex.get()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            activeIndex.get()
        }
    }

    private fun publishInitial(loaded: SortedHostIndex): SortedHostIndex =
        if (activeIndex.compareAndSet(null, loaded)) loaded else activeIndex.get() ?: loaded

    private fun completedIndexOrNull(): SortedHostIndex? =
        if (index.isDone && !index.isCompletedExceptionally && !index.isCancelled) {
            runCatching { index.getNow(null) }.getOrNull()
        } else {
            null
        }

    /** The list stores hosts in ASCII (punycode for international names), lowercase. */
    private fun asciiHost(host: String): String? = runCatching {
        IDN.toASCII(host.trim().trim('.'), IDN.ALLOW_UNASSIGNED).lowercase(Locale.ROOT)
    }.getOrNull()?.takeIf(String::isNotEmpty)

    companion object {
        private const val ASSET = "threat_hosts.txt"
        private const val UNSET_DEADLINE = Long.MIN_VALUE
        internal const val DEFAULT_INITIAL_WAIT_MILLIS = 250L
        internal const val LIST_ID = "threat_hosts"
        internal const val BUNDLED_VERSION = 2026120100L

        @Volatile
        private var instance: ThreatHostList? = null

        fun get(context: Context): ThreatHostList = instance ?: synchronized(this) {
            instance ?: run {
                val appContext = context.applicationContext
                ThreatHostList(CompletableFuture.supplyAsync { loadIndex(appContext) })
            }.also { instance = it }
        }

        fun reloadFromOtaIfInitialized(context: Context) {
            val current = instance ?: return
            val appContext = context.applicationContext
            CompletableFuture.runAsync {
                val otaStore = SignedListOtaStore.defaultFor(appContext)
                val otaBytes = otaStore.readVerified(
                    listId = LIST_ID,
                    publicKeys = SignedListOtaConfig.defaultPublicKeys(),
                    minVersion = BUNDLED_VERSION,
                ) ?: return@runAsync
                runCatching { SortedHostIndex.from(otaBytes) }
                    .onSuccess(current::swapIndex)
                    .onFailure { otaStore.delete(LIST_ID) }
            }
        }

        private fun loadIndex(appContext: Context): SortedHostIndex {
            val otaStore = SignedListOtaStore.defaultFor(appContext)
            val otaBytes = otaStore.readVerified(
                listId = LIST_ID,
                publicKeys = SignedListOtaConfig.defaultPublicKeys(),
                minVersion = BUNDLED_VERSION,
            )
            if (otaBytes != null) {
                runCatching { SortedHostIndex.from(otaBytes) }
                    .onSuccess { return it }
                    .onFailure { otaStore.delete(LIST_ID) }
            }
            return runCatching {
                appContext.assets.open(ASSET).use { SortedHostIndex.from(it.readBytes()) }
            }.getOrDefault(SortedHostIndex.Empty)
        }
    }
}
