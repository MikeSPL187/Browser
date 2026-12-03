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

    /**
     * Called when an evicted session becomes active or triggers immediate active recovery.
     * Returns `true` iff the session was evicted and should be recovered now.
     */
    fun onActivated(): Boolean {
        if (!isEvicted) return false
        isEvicted = false
        return true
    }

    /**
     * Called when an explicit navigation, reload, or state restore begins on an evicted session
     * outside of tab activation. Clears [isEvicted] while preserving active OOM-loop timestamps.
     */
    fun onManualLoadOrRestoreStarted() {
        isEvicted = false
    }

    /**
     * Called when a page finishes loading without error. Clears [isEvicted], and only clears
     * active OOM-loop timestamps once the most recent active kill has aged past
     * [activeRecoveryWindowMillis] so pages that OOM shortly after `load` still escalate to crash.
     */
    fun onRecoveredStableLoad(nowElapsedMillis: Long? = null) {
        isEvicted = false
        if (nowElapsedMillis != null) {
            val lastKill = immediateActiveKillTimestamps.lastOrNull()
            if (lastKill != null && nowElapsedMillis - lastKill > activeRecoveryWindowMillis) {
                immediateActiveKillTimestamps.clear()
            }
        }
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
