package dev.sk2andy.materialbrowser.browser.gecko

internal enum class GeckoWebAuthnDeliveryDecision {
    Wait,
    Complete,
    Reject,
    Ignore,
}

internal enum class GeckoWebAuthnActivityResultOutcome {
    Complete,
    Cancel,
    Error,
}

/** Keeps Activity results behind exact pending-request and resumed-host boundaries. */
internal object GeckoWebAuthnDeliveryRules {
    private const val RESULT_OK = -1
    private const val RESULT_CANCELED = 0

    fun decide(
        hasPendingRequest: Boolean,
        hasActivityResult: Boolean,
        isHostResumed: Boolean,
        isHostClosed: Boolean,
        isPendingRequestCurrent: Boolean,
    ): GeckoWebAuthnDeliveryDecision {
        if (isHostClosed || !hasPendingRequest) return GeckoWebAuthnDeliveryDecision.Ignore
        if (!isPendingRequestCurrent) return GeckoWebAuthnDeliveryDecision.Reject
        if (!hasActivityResult || !isHostResumed) return GeckoWebAuthnDeliveryDecision.Wait
        return GeckoWebAuthnDeliveryDecision.Complete
    }

    fun outcomeForResultCode(resultCode: Int): GeckoWebAuthnActivityResultOutcome = when (resultCode) {
        RESULT_OK -> GeckoWebAuthnActivityResultOutcome.Complete
        RESULT_CANCELED -> GeckoWebAuthnActivityResultOutcome.Cancel
        else -> GeckoWebAuthnActivityResultOutcome.Error
    }
}
