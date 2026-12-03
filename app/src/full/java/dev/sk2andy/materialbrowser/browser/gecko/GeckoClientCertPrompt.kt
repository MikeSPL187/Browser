package dev.sk2andy.materialbrowser.browser.gecko

import android.content.Context
import android.os.Handler
import android.security.KeyChain
import android.security.KeyChainAliasCallback
import dev.sk2andy.materialbrowser.BrowsingHistoryLifecycle
import dev.sk2andy.materialbrowser.browser.credentials.AndroidCredentialPromptHost
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import java.util.concurrent.atomic.AtomicBoolean

internal object GeckoClientCertRules {
    fun parseHostAndPort(rawHost: String): Pair<String, Int>? {
        val trimmed = rawHost.trim().takeIf(String::isNotEmpty) ?: return null
        if (trimmed.startsWith("[")) {
            val closing = trimmed.indexOf(']')
            if (closing <= 1) return null
            val host = trimmed.substring(1, closing).trim().takeIf(String::isNotEmpty) ?: return null
            val suffix = trimmed.substring(closing + 1)
            if (suffix.isEmpty()) return host to -1
            if (!suffix.startsWith(":")) return host to -1
            val port = suffix.substring(1).toIntOrNull()?.takeIf { it in 1..65535 } ?: -1
            return host to port
        }
        val firstColon = trimmed.indexOf(':')
        if (firstColon < 0) return trimmed to -1
        if (firstColon != trimmed.lastIndexOf(':')) {
            return trimmed to -1
        }
        val host = trimmed.substring(0, firstColon).trim().takeIf(String::isNotEmpty) ?: return null
        val port = trimmed.substring(firstColon + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: -1
        return host to port
    }

    fun canPrompt(
        closed: Boolean,
        active: Boolean,
        hasActivity: Boolean,
        isActivityFinishingOrDestroyed: Boolean,
        host: String,
    ): Boolean = !closed &&
        active &&
        hasActivity &&
        !isActivityFinishingOrDestroyed &&
        parseHostAndPort(host) != null
}

internal object GeckoClientCertPrompt {
    fun request(
        prompt: GeckoSession.PromptDelegate.CertificateRequest,
        context: Context?,
        mainHandler: Handler,
        isSessionClosed: () -> Boolean,
        isSessionActive: () -> Boolean,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        val activity = context?.let(AndroidCredentialPromptHost::activityContext)
        val canPrompt = GeckoClientCertRules.canPrompt(
            closed = isSessionClosed(),
            active = isSessionActive(),
            hasActivity = activity != null,
            isActivityFinishingOrDestroyed = activity?.let { it.isFinishing || it.isDestroyed } ?: true,
            host = prompt.host,
        )
        val parsed = if (canPrompt) GeckoClientCertRules.parseHostAndPort(prompt.host) else null
        if (activity == null || parsed == null) {
            return GeckoResult.fromValue(prompt.dismiss())
        }
        val (host, port) = parsed
        val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
        val completed = AtomicBoolean(false)
        val releaseExternalFlow = BrowsingHistoryLifecycle.beginTransientExternalActivityFlow(
            activity = activity,
            includeVaultFlow = true,
            releaseOnResumeAfterPause = false,
        )
        val callback = KeyChainAliasCallback { alias ->
            mainHandler.post {
                releaseExternalFlow()
                if (!completed.compareAndSet(false, true)) return@post
                val response = if (!isSessionClosed() && !alias.isNullOrBlank()) {
                    prompt.confirm(alias)
                } else {
                    prompt.dismiss()
                }
                result.complete(response)
            }
        }
        runCatching {
            KeyChain.choosePrivateKeyAlias(
                activity,
                callback,
                null,
                prompt.issuers?.takeIf { it.isNotEmpty() },
                host,
                port,
                null,
            )
        }.onFailure {
            releaseExternalFlow()
            if (completed.compareAndSet(false, true)) {
                result.complete(prompt.dismiss())
            }
        }
        return result
    }
}
