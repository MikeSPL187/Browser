/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.sk2andy.materialbrowser.browser.integration

import dev.sk2andy.materialbrowser.blocking.PrivacyRequestSanitizer
import dev.sk2andy.materialbrowser.browser.SiteDomainRules
import java.net.URI
import java.util.Locale

/**
 * Pure, engine-neutral rules identifying OAuth / federated sign-in flows, post-login return
 * redirects, and compatibility challenge hosts so automatic external app launching never hijacks
 * browser authentication before session cookies commit.
 */
internal object ExternalAuthNavigationRules {
    private val authProviderHosts = setOf(
        "accounts.google.com",
        "accounts.youtube.com",
        "myaccount.google.com",
        "id.google.com",
        "login.microsoftonline.com",
        "login.live.com",
        "account.live.com",
        "login.windows.net",
        "aadcdn.msauth.net",
        "appleid.apple.com",
        "idmsa.apple.com",
        "oauth.reddit.com",
        "accounts.firefox.com",
        "auth.mozilla.com",
        "login.yahoo.com",
        "account.xiaomi.com",
        "account.samsung.com",
    )

    private val authProviderDomainSuffixes = listOf(
        ".auth0.com",
        ".okta.com",
        ".oktapreview.com",
        ".onelogin.com",
        ".duosecurity.com",
        ".b2clogin.com",
        ".cognito.amazonaws.com",
    )

    private val authPathHostPrefixes: Map<String, List<String>> = mapOf(
        "github.com" to listOf("/login/oauth", "/sessions", "/login"),
        "discord.com" to listOf("/oauth2"),
        "facebook.com" to listOf("/login", "/dialog/oauth"),
        "m.facebook.com" to listOf("/login", "/dialog/oauth"),
        "www.facebook.com" to listOf("/login", "/dialog/oauth"),
        "twitter.com" to listOf("/i/oauth", "/oauth"),
        "x.com" to listOf("/i/oauth", "/oauth"),
        "api.twitter.com" to listOf("/oauth"),
    )

    internal val authAndCaptchaCompatHosts: Set<String> = setOf(
        "accounts.google.com",
        "accounts.youtube.com",
        "id.google.com",
        "id.l.google.com",
        "challenges.cloudflare.com",
        "www.recaptcha.net",
        "recaptcha.net",
        "hcaptcha.com",
        "newassets.hcaptcha.com",
        "assets.hcaptcha.com",
        "appleid.apple.com",
        "idmsa.apple.com",
        "login.microsoftonline.com",
        "login.live.com",
    )

    private val oauthPathPrefixes = listOf(
        "/signin",
        "/sign-in",
        "/oauth",
        "/oauth2",
        "/callback",
        "/setsid",
        "/servicelogin",
        "/checkcookie",
        "/gsi/",
        "/o/oauth2/",
        "/v3/signin",
        "/auth/callback",
        "/login/oauth",
        "/login/callback",
        "/sso/",
        "/saml/",
        "/oidc/",
        "/acs",
    )

    private val oauthPathSegments = setOf(
        "signin",
        "sign-in",
        "oauth",
        "oauth2",
        "callback",
        "setsid",
        "servicelogin",
        "checkcookie",
    )

    private val strongOAuthQueryKeys = setOf(
        "id_token",
        "access_token",
        "session_state",
        "oauth_token",
        "oauth_verifier",
        "action_handle_signin",
        "setsid",
        "samlresponse",
        "relaystate",
        "code_challenge",
        "response_type",
        "redirect_uri",
        "client_id",
    )

    private val supportingCodeQueryKeys = setOf(
        "state",
        "scope",
        "authuser",
        "iss",
        "hd",
        "prompt",
        "session_state",
    )

    fun isAuthProviderUrl(url: String?): Boolean {
        val uri = webUri(url) ?: return false
        val host = normalizedHost(uri) ?: return false
        if (host in authProviderHosts || isGoogleAccountsRegionalHost(host)) return true
        if (authProviderDomainSuffixes.any { suffix ->
                host.endsWith(suffix) && host.length > suffix.length
            }
        ) {
            return true
        }
        val path = uri.path?.lowercase(Locale.ROOT).orEmpty()
        val prefixes = authPathHostPrefixes[host] ?: return false
        return prefixes.any(path::startsWith)
    }

    fun isAuthOrCaptchaCompatHost(hostOrUrl: String?): Boolean {
        val raw = hostOrUrl?.trim()?.takeIf(String::isNotEmpty) ?: return false
        val host = if ("://" in raw) {
            PrivacyRequestSanitizer.webHost(raw)
        } else {
            PrivacyRequestSanitizer.normalizeHost(raw)
        } ?: return false
        return host in authAndCaptchaCompatHosts || isGoogleAccountsRegionalHost(host)
    }

    fun isOAuthOrSignInPath(path: String?): Boolean {
        val lower = path?.lowercase(Locale.ROOT)?.takeIf(String::isNotEmpty) ?: return false
        if (oauthPathPrefixes.any(lower::startsWith)) return true
        val segments = lower.split('/')
        return segments.any { segment -> segment in oauthPathSegments }
    }

    fun hasOAuthOrSignInParams(
        url: String?,
        isRedirect: Boolean = false,
        inAuthContext: Boolean = false,
    ): Boolean {
        val uri = webUri(url) ?: return false
        val keys = queryAndFragmentKeys(uri)
        if (keys.isEmpty()) return false
        if (keys.any { it in strongOAuthQueryKeys }) return true
        val hasCode = "code" in keys
        if (!hasCode) return false
        return isRedirect ||
            inAuthContext ||
            isOAuthOrSignInPath(uri.path) ||
            keys.any { it in supportingCodeQueryKeys }
    }

    /**
     * Returns true when [url] is an auth provider or active OAuth/sign-in callback URL whose
     * in-flight navigation must not be re-requested/reloaded automatically.
     */
    fun isOAuthCallbackOrAuthUrl(url: String?): Boolean {
        val uri = webUri(url) ?: return false
        if (isAuthProviderUrl(url)) return true
        if (isOAuthOrSignInPath(uri.path)) return true
        return hasOAuthOrSignInParams(url, isRedirect = false, inAuthContext = true)
    }

    fun shouldKeepHttpNavigationInBrowser(
        currentPageUrl: String?,
        targetUrl: String?,
        isRedirect: Boolean,
        isPopupOrAuthTab: Boolean = false,
        visitedDomains: Set<String> = emptySet(),
        openerUrl: String? = null,
    ): Boolean {
        val target = webUri(targetUrl) ?: return false
        val targetHost = normalizedHost(target) ?: return false
        val currentIsAuth = isAuthProviderUrl(currentPageUrl)
        val targetIsAuth = isAuthProviderUrl(targetUrl)
        if (isPopupOrAuthTab || currentIsAuth || targetIsAuth) return true

        val inAuthContext = hasOAuthOrSignInParams(
            url = currentPageUrl,
            isRedirect = false,
            inAuthContext = false,
        ) || isOAuthOrSignInPath(webUri(currentPageUrl)?.path)

        if (isOAuthOrSignInPath(target.path)) return true
        if (hasOAuthOrSignInParams(targetUrl, isRedirect = isRedirect, inAuthContext = inAuthContext)) {
            return true
        }

        val targetDomain = SiteDomainRules.domainForUrl(targetUrl) ?: targetHost
        if (targetDomain in visitedDomains) return true
        val openerDomain = openerUrl?.let(SiteDomainRules::domainForUrl)
        if (openerDomain != null && openerDomain == targetDomain) return true
        return false
    }

    private fun isGoogleAccountsRegionalHost(host: String): Boolean {
        if (!host.startsWith("accounts.google.")) return false
        val suffix = host.removePrefix("accounts.google.")
        return suffix.length in 2..6 && suffix.all { ch -> ch in 'a'..'z' || ch == '.' }
    }

    private fun webUri(rawUrl: String?): URI? = rawUrl
        ?.trim()
        ?.takeIf(String::isNotEmpty)
        ?.let { runCatching { URI(it) }.getOrNull() }
        ?.takeIf { uri ->
            val scheme = uri.scheme?.lowercase(Locale.ROOT)
            scheme == "http" || scheme == "https"
        }

    private fun normalizedHost(uri: URI): String? =
        uri.host?.trim()?.trimEnd('.')?.lowercase(Locale.ROOT)?.takeIf(String::isNotEmpty)

    private fun queryAndFragmentKeys(uri: URI): Set<String> {
        val parts = listOfNotNull(uri.rawQuery, uri.rawFragment)
        if (parts.isEmpty()) return emptySet()
        return buildSet {
            parts.forEach { raw ->
                raw.split('&', ';').forEach { pair ->
                    val key = pair.substringBefore('=').trim().lowercase(Locale.ROOT)
                    if (key.isNotEmpty()) add(key)
                }
            }
        }
    }
}

/**
 * Tracks per-tab script-opened popups, visited domains, and in-progress auth chains outside
 * `BrowserController` so return redirects keep cookies inside the browser and `window.close()`
 * only closes script-opened popups.
 */
internal class TabAuthFlowCoordinator {
    private val visitedDomainsByTab = mutableMapOf<String, LinkedHashSet<String>>()
    private val authFlowTabIds = mutableSetOf<String>()
    private val scriptOpenedPopupTabIds = mutableSetOf<String>()

    fun markScriptOpenedPopup(tabId: String) {
        scriptOpenedPopupTabIds += tabId
    }

    fun isScriptOpenedPopup(tabId: String): Boolean = tabId in scriptOpenedPopupTabIds

    fun onNavigationRequest(
        tabId: String,
        currentPageUrl: String?,
        targetUrl: String?,
        isRedirect: Boolean,
        hasUserGesture: Boolean,
    ) {
        if (
            ExternalAuthNavigationRules.isAuthProviderUrl(targetUrl) ||
            ExternalAuthNavigationRules.isAuthProviderUrl(currentPageUrl)
        ) {
            authFlowTabIds += tabId
        } else if (hasUserGesture && !isRedirect && tabId !in scriptOpenedPopupTabIds) {
            authFlowTabIds.remove(tabId)
        }
    }

    fun onCommittedNavigation(tabId: String, url: String?) {
        val domain = SiteDomainRules.domainForUrl(url)
        if (domain != null) {
            visitedDomainsByTab.getOrPut(tabId) { linkedSetOf() } += domain
        }
        if (ExternalAuthNavigationRules.isAuthProviderUrl(url)) {
            authFlowTabIds += tabId
        }
    }

    fun isPopupOrAuthTab(tabId: String): Boolean =
        tabId in scriptOpenedPopupTabIds || tabId in authFlowTabIds

    fun recordAndShouldAttemptExternalLaunch(
        tabId: String,
        scheme: String?,
        hasGesture: Boolean,
        isRedirect: Boolean,
        hasUserNavigationGrant: Boolean,
        currentPageUrl: String?,
        targetUrl: String?,
        historyUrl: String? = null,
        openerUrl: String? = null,
    ): Boolean {
        onNavigationRequest(tabId, currentPageUrl, targetUrl, isRedirect, hasGesture)
        return ExternalNavigationPolicy.shouldAttemptExternalLaunch(
            scheme = scheme,
            isForMainFrame = true,
            hasGesture = hasGesture,
            isRedirect = isRedirect,
            hasUserNavigationGrant = hasUserNavigationGrant,
            currentPageUrl = currentPageUrl,
            targetUrl = targetUrl,
            isPopupOrAuthTab = isPopupOrAuthTab(tabId),
            visitedDomains = visitedDomainsFor(tabId, historyUrl = historyUrl, openerUrl = openerUrl),
            openerUrl = openerUrl,
        )
    }

    fun visitedDomainsFor(
        tabId: String,
        historyUrl: String? = null,
        openerUrl: String? = null,
    ): Set<String> = buildSet {
        visitedDomainsByTab[tabId]?.let(::addAll)
        historyUrl?.let(SiteDomainRules::domainForUrl)?.let(::add)
        openerUrl?.let(SiteDomainRules::domainForUrl)?.let(::add)
    }

    fun forgetTab(tabId: String) {
        visitedDomainsByTab.remove(tabId)
        authFlowTabIds.remove(tabId)
        scriptOpenedPopupTabIds.remove(tabId)
    }

    fun clear() {
        visitedDomainsByTab.clear()
        authFlowTabIds.clear()
        scriptOpenedPopupTabIds.clear()
    }
}
