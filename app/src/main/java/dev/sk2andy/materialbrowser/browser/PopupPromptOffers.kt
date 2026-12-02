package dev.sk2andy.materialbrowser.browser

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.sk2andy.materialbrowser.blocking.CandyHostCanonicalizer
import dev.sk2andy.materialbrowser.browser.engine.AndroidBrowserEngineSessionPort
import java.net.URI
import java.util.Locale

internal data class PopupPromptOffer(
    val token: Long,
    val tabId: String,
    val targetHost: String?,
)

internal data class PopupPromptContext(
    val openerUrl: String,
    val alwaysBlockPopups: Boolean,
    val blockerEnabled: Boolean,
    val sitePaused: Boolean,
)

internal sealed interface PopupPromptPolicyDecision {
    data object AutoDeny : PopupPromptPolicyDecision
    data class Offer(val targetHost: String?) : PopupPromptPolicyDecision
}

internal object PopupPromptPolicyRules {
    fun decide(
        targetUri: String?,
        openerUrl: String?,
        alwaysBlockPopups: Boolean,
        blockerEnabled: Boolean,
        sitePaused: Boolean,
        filterDecision: (targetUrl: String, openerUrl: String) -> PopupFilterDecision,
    ): PopupPromptPolicyDecision {
        if (alwaysBlockPopups) return PopupPromptPolicyDecision.AutoDeny
        val httpTarget = normalizedHttpUrlAndHost(targetUri)
            ?: return PopupPromptPolicyDecision.Offer(targetHost = null)
        val (normalizedTargetUrl, targetHost) = httpTarget
        if (blockerEnabled && !sitePaused) {
            val opener = openerUrl?.takeIf(String::isNotBlank).orEmpty()
            if (filterDecision(normalizedTargetUrl, opener) == PopupFilterDecision.Block) {
                return PopupPromptPolicyDecision.AutoDeny
            }
        }
        return PopupPromptPolicyDecision.Offer(targetHost = targetHost)
    }

    fun targetHostOrNull(targetUri: String?): String? =
        normalizedHttpUrlAndHost(targetUri)?.second

    private fun normalizedHttpUrlAndHost(raw: String?): Pair<String, String>? {
        val candidate = raw?.trim()?.takeIf(String::isNotEmpty) ?: return null
        if (candidate.equals("about:blank", ignoreCase = true)) return null
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = CandyHostCanonicalizer.canonicalHost(uri.host) ?: return null
        return candidate to host
    }
}

internal class PopupPromptOffers(private val host: Host) {
    constructor(
        contextFor: (tabId: String, session: AndroidBrowserEngineSessionPort, navigationGeneration: Int?) -> PopupPromptContext?,
        filterDecision: (targetUrl: String, openerUrl: String) -> PopupFilterDecision,
    ) : this(
        object : Host {
            override fun contextFor(
                tabId: String,
                session: AndroidBrowserEngineSessionPort,
                navigationGeneration: Int?,
            ): PopupPromptContext? = contextFor(tabId, session, navigationGeneration)

            override fun filterDecision(targetUrl: String, openerUrl: String): PopupFilterDecision =
                filterDecision(targetUrl, openerUrl)
        },
    )

    interface Host {
        fun contextFor(
            tabId: String,
            session: AndroidBrowserEngineSessionPort,
            navigationGeneration: Int?,
        ): PopupPromptContext?

        fun filterDecision(targetUrl: String, openerUrl: String): PopupFilterDecision
    }

    private data class PendingPopupPrompt(
        val offer: PopupPromptOffer,
        val session: AndroidBrowserEngineSessionPort,
        val navigationGeneration: Int,
        val response: BrowserEngineWebPromptResponse,
    )

    var offer by mutableStateOf<PopupPromptOffer?>(null)
        private set
    private var pending: PendingPopupPrompt? = null
    private var sequence = 0L

    fun onPrompt(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        navigationGeneration: Int?,
        request: BrowserEngineWebPromptRequest,
    ) {
        val context = if (navigationGeneration != null) {
            host.contextFor(tabId, session, navigationGeneration)
        } else {
            null
        }
        if (context == null) {
            runCatching(request.response::dismiss)
            return
        }
        val decision = PopupPromptPolicyRules.decide(
            targetUri = request.shareUri,
            openerUrl = context.openerUrl,
            alwaysBlockPopups = context.alwaysBlockPopups,
            blockerEnabled = context.blockerEnabled,
            sitePaused = context.sitePaused,
            filterDecision = host::filterDecision,
        )
        when (decision) {
            PopupPromptPolicyDecision.AutoDeny -> runCatching(request.response::dismiss)
            is PopupPromptPolicyDecision.Offer -> {
                clearCurrentPending()
                sequence++
                val nextOffer = PopupPromptOffer(
                    token = sequence,
                    tabId = tabId,
                    targetHost = decision.targetHost,
                )
                pending = PendingPopupPrompt(
                    offer = nextOffer,
                    session = session,
                    navigationGeneration = navigationGeneration!!,
                    response = request.response,
                )
                offer = nextOffer
            }
        }
    }

    fun allow(token: Long) {
        val current = pending?.takeIf { it.offer.token == token } ?: return
        pending = null
        offer = null
        val stillCurrent = host.contextFor(
            tabId = current.offer.tabId,
            session = current.session,
            navigationGeneration = current.navigationGeneration,
        ) != null
        if (stillCurrent) {
            runCatching { current.response.confirm(null) }
        } else {
            runCatching(current.response::dismiss)
        }
    }

    fun dismiss(token: Long) {
        val current = pending?.takeIf { it.offer.token == token } ?: return
        pending = null
        offer = null
        runCatching(current.response::dismiss)
    }

    fun dismissFor(tabId: String) {
        if (pending?.offer?.tabId == tabId) {
            clearCurrentPending()
        }
    }

    fun clear() {
        clearCurrentPending()
    }

    private fun clearCurrentPending() {
        val previous = pending ?: return
        pending = null
        offer = null
        runCatching(previous.response::dismiss)
    }
}
