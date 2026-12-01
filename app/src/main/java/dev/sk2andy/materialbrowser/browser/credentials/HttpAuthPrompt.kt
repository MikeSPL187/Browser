package dev.sk2andy.materialbrowser.browser.credentials

import dev.sk2andy.materialbrowser.browser.integration.BrowserUriPolicy
import dev.sk2andy.materialbrowser.browser.safety.IdnDisplayRules
import java.net.IDN
import java.util.Locale

data class HttpAuthPrompt(
    val id: Long,
    val tabId: String,
    val host: String,
    val realm: String?,
    val isPageSecure: Boolean,
    val isProxy: Boolean = false,
)

internal data class HttpAuthChallengeDetails(
    val host: String,
    val realm: String?,
    val isPageSecure: Boolean,
)

internal object HttpAuthPromptRules {
    private const val MAX_HOST_LENGTH = 255
    private const val MAX_REALM_LENGTH = 200

    fun challengeDetails(
        host: String?,
        realm: String?,
        pageUrl: String?,
    ): HttpAuthChallengeDetails? {
        val challengeHost = canonicalHost(host) ?: return null
        val page = BrowserUriPolicy.parseHttpParts(pageUrl) ?: return null
        val pageHost = canonicalHost(page.asciiHost) ?: return null
        if (challengeHost != pageHost) return null
        val displayHost = if (':' in pageHost) "[$pageHost]" else IdnDisplayRules.displayHost(pageHost)
        return HttpAuthChallengeDetails(
            host = displayHost,
            realm = displayRealm(realm),
            isPageSecure = page.scheme == "https",
        )
    }

    fun proxyChallengeDetails(
        host: String?,
        realm: String?,
        proxyUrl: String?,
    ): HttpAuthChallengeDetails? {
        val proxyHost = canonicalHost(host) ?: return null
        val scheme = BrowserUriPolicy.parseHttpParts(proxyUrl)?.scheme
        return HttpAuthChallengeDetails(
            host = if (':' in proxyHost) "[$proxyHost]" else IdnDisplayRules.displayHost(proxyHost),
            realm = displayRealm(realm),
            isPageSecure = scheme == "https",
        )
    }

    private fun displayRealm(realm: String?): String? = realm
        ?.trim()
        ?.takeIf(String::isNotEmpty)
        ?.takeIf { value -> value.length <= MAX_REALM_LENGTH }
        ?.takeIf { value -> value.none(::isUnsafeDisplayCharacter) }

    private fun canonicalHost(value: String?): String? {
        val candidate = value
            ?.trim()
            ?.removePrefix("[")
            ?.removeSuffix("]")
            ?.trimEnd('.')
            ?.takeIf(String::isNotEmpty)
            ?.takeIf { host -> host.length <= MAX_HOST_LENGTH }
            ?.takeIf { host -> host.none(::isUnsafeDisplayCharacter) }
            ?: return null
        return runCatching {
            if (':' in candidate) candidate.lowercase(Locale.ROOT)
            else IDN.toASCII(candidate, IDN.USE_STD3_ASCII_RULES or IDN.ALLOW_UNASSIGNED).lowercase(Locale.ROOT)
        }.getOrNull()?.takeIf(String::isNotEmpty)
    }

    private fun isUnsafeDisplayCharacter(character: Char): Boolean =
        character.isISOControl() || when (character.code) {
            in 0x202A..0x202E,
            in 0x2066..0x2069,
            -> true
            else -> false
        }
}
