package dev.sk2andy.materialbrowser.browser.engine

internal enum class EvictionKillAction {
    MarkEvicted,
    RecoverImmediately,
    EscalateToCrash,
}

internal sealed interface EvictionRestorePlan {
    data object RestorePendingState : EvictionRestorePlan
    data object RestoreLatestState : EvictionRestorePlan
    data object RetryFailedPage : EvictionRestorePlan
    data object LoadPendingInitialUrl : EvictionRestorePlan
    data class LoadFallbackUrl(val url: String) : EvictionRestorePlan
    data object None : EvictionRestorePlan
}

/**
 * Pure-Kotlin state machine distinguishing Android LMK renderer evictions from fatal crashes
 * across both GeckoView (`onKill`) and System WebView (`onRenderProcessGone` with `!didCrash()`).
 */
internal class ContentEvictionRecovery(
    private val maxImmediateActiveRecoveries: Int = DEFAULT_MAX_IMMEDIATE_ACTIVE_RECOVERIES,
    private val activeRecoveryWindowMillis: Long = DEFAULT_ACTIVE_RECOVERY_WINDOW_MILLIS,
) {
    var isEvicted: Boolean = false
        private set

    private val immediateActiveKillTimestamps = ArrayDeque<Long>()

    fun onKilled(active: Boolean, nowElapsedMillis: Long): EvictionKillAction {
        if (!active) {
            isEvicted = true
            return EvictionKillAction.MarkEvicted
        }
        while (
            immediateActiveKillTimestamps.isNotEmpty() &&
            nowElapsedMillis - immediateActiveKillTimestamps.first() > activeRecoveryWindowMillis
        ) {
            immediateActiveKillTimestamps.removeFirst()
        }
        immediateActiveKillTimestamps.addLast(nowElapsedMillis)
        if (immediateActiveKillTimestamps.size > maxImmediateActiveRecoveries) {
            isEvicted = false
            immediateActiveKillTimestamps.clear()
            return EvictionKillAction.EscalateToCrash
        }
        isEvicted = true
        return EvictionKillAction.RecoverImmediately
    }

    fun onActivated(): Boolean {
        if (!isEvicted) return false
        isEvicted = false
        return true
    }

    fun onManualLoadOrRestoreStarted() {
        isEvicted = false
    }

    fun onRecoveredStableLoad() {
        isEvicted = false
        immediateActiveKillTimestamps.clear()
    }

    fun reset() {
        isEvicted = false
        immediateActiveKillTimestamps.clear()
    }

    companion object {
        const val DEFAULT_MAX_IMMEDIATE_ACTIVE_RECOVERIES = 2
        const val DEFAULT_ACTIVE_RECOVERY_WINDOW_MILLIS = 10_000L

        fun chooseRestorePlan(
            hasPendingRestoredState: Boolean,
            hasLatestSessionState: Boolean,
            hasPendingFailedRetry: Boolean,
            hasPendingInitialUrl: Boolean,
            fallbackUrl: String?,
        ): EvictionRestorePlan = when {
            hasPendingRestoredState -> EvictionRestorePlan.RestorePendingState
            hasLatestSessionState -> EvictionRestorePlan.RestoreLatestState
            hasPendingFailedRetry -> EvictionRestorePlan.RetryFailedPage
            hasPendingInitialUrl -> EvictionRestorePlan.LoadPendingInitialUrl
            !fallbackUrl.isNullOrBlank() -> EvictionRestorePlan.LoadFallbackUrl(fallbackUrl)
            else -> EvictionRestorePlan.None
        }
    }
}
