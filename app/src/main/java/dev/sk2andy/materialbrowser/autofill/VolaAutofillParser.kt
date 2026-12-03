/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package dev.sk2andy.materialbrowser.autofill

import dev.sk2andy.materialbrowser.shared.credentials.VaultLogin
import java.net.IDN
import java.util.Locale

/**
 * Pure, JVM-testable representation of an Android `AssistStructure.ViewNode`.
 * Keeping this model free of `android.*` dependencies lets every parsing and origin-matching rule
 * run under plain JVM unit tests without Robolectric.
 */
internal data class AutofillNodeSnapshot<ID : Any>(
    val autofillId: ID?,
    val autofillHints: List<String> = emptyList(),
    val htmlTag: String? = null,
    val htmlAttributes: Map<String, String> = emptyMap(),
    val inputType: Int = 0,
    val hint: String? = null,
    val idEntry: String? = null,
    val contentDescription: String? = null,
    val webDomain: String? = null,
    val webScheme: String? = null,
    val isFocused: Boolean = false,
    val children: List<AutofillNodeSnapshot<ID>> = emptyList(),
)

/** Top-level snapshot of an Android `AssistStructure`. */
internal data class AutofillStructureSnapshot<ID : Any>(
    val packageName: String?,
    val windows: List<AutofillNodeSnapshot<ID>>,
)

/** Credential fields and origin context extracted from an autofill structure. */
internal data class ParsedAutofillForm<ID : Any>(
    val usernameIds: List<ID>,
    val passwordIds: List<ID>,
    val webDomain: String?,
    val webScheme: String?,
    val packageName: String?,
) {
    val allFieldIds: List<ID>
        get() = (usernameIds + passwordIds).distinct()

    val hasCredentialsFields: Boolean
        get() = usernameIds.isNotEmpty() || passwordIds.isNotEmpty()
}

/** Validated destination for an autofill fill response. */
internal sealed interface AutofillTarget {
    val displaySite: String

    /** Canonicalized ASCII HTTPS web host and optional registrable domain (null for IPs/single-label/PSL roots). */
    data class Web(
        val host: String,
        val registrableDomain: String?,
    ) : AutofillTarget {
        override val displaySite: String get() = host
    }

    /** Native Android application identified by its package name (`androidapp://<package>`). */
    data class AndroidApp(
        val packageName: String,
        val canonicalOrigin: String,
    ) : AutofillTarget {
        override val displaySite: String get() = packageName
    }
}

/** Pure decision gate for what `VolaAutofillService.onFillRequest` may emit. */
internal sealed interface AutofillGateDecision {
    data object Ignore : AutofillGateDecision
    data object RequireUnlock : AutofillGateDecision
    data object ReadyToFill : AutofillGateDecision
}

/**
 * Parses an [AutofillStructureSnapshot] into username/email and password field IDs while tracking
 * inherited web origins so cross-origin embedded frames can never borrow a parent page's credentials.
 */
internal object VolaAutofillParser {
    // Mirrors of android.text.InputType bit masks kept pure for plain JVM tests.
    internal const val TYPE_MASK_CLASS = 0x0000000f
    internal const val TYPE_MASK_VARIATION = 0x00000ff0
    internal const val TYPE_CLASS_TEXT = 0x00000001
    internal const val TYPE_CLASS_NUMBER = 0x00000002
    internal const val TYPE_TEXT_VARIATION_EMAIL_ADDRESS = 0x00000020
    internal const val TYPE_TEXT_VARIATION_PASSWORD = 0x00000080
    internal const val TYPE_TEXT_VARIATION_VISIBLE_PASSWORD = 0x00000090
    internal const val TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS = 0x000000d0
    internal const val TYPE_TEXT_VARIATION_WEB_PASSWORD = 0x000000e0
    internal const val TYPE_NUMBER_VARIATION_PASSWORD = 0x00000010

    private const val MAX_TRAVERSAL_DEPTH = 64
    private const val MAX_VISITED_NODES = 2_000

    private enum class FieldKind { Username, Password }

    private data class CandidateField<ID : Any>(
        val id: ID,
        val kind: FieldKind,
        val webDomain: String?,
        val webScheme: String?,
        val isFocused: Boolean,
    )

    private val PASSWORD_HINTS = setOf(
        "password",
        "newpassword",
        "new-password",
        "current-password",
        "currentpassword",
    )

    private val USERNAME_HINTS = setOf(
        "username",
        "newusername",
        "new-username",
        "emailaddress",
        "email-address",
        "email",
        "login",
        "account",
    )

    private val NON_CREDENTIAL_HINTS = setOf(
        "creditcardnumber",
        "creditcardexpirationdate",
        "creditcardexpirationmonth",
        "creditcardexpirationyear",
        "creditcardexpirationday",
        "creditcardsecuritycode",
        "postaladdress",
        "postalcode",
        "phone",
        "phonenumber",
        "phonenumbernational",
        "smsotpcode",
        "2faappotpcode",
        "emailotpcode",
        "otp",
        "one-time-code",
        "cc-number",
        "cc-csc",
        "cc-exp",
        "tel",
    )

    private val IGNORED_HTML_INPUT_TYPES = setOf(
        "hidden",
        "submit",
        "button",
        "checkbox",
        "radio",
        "search",
        "tel",
        "number",
        "date",
        "datetime-local",
        "month",
        "week",
        "time",
        "file",
        "image",
        "reset",
        "range",
        "color",
    )

    private val EXCLUDED_KEYWORDS = listOf(
        "search",
        "query",
        "otp",
        "totp",
        "2fa",
        "mfa",
        "captcha",
        "coupon",
        "promo",
        "cvv",
        "cvc",
        "creditcard",
        "credit_card",
        "cardnumber",
        "card_number",
        "verification_code",
        "verificationcode",
        "поиск",
    )

    private val PASSWORD_KEYWORDS = listOf(
        "password",
        "passwd",
        "passcode",
        "pwd",
        "пароль",
    )

    private val USERNAME_KEYWORDS = listOf(
        "username",
        "user_name",
        "userid",
        "user_id",
        "email",
        "e-mail",
        "e_mail",
        "login",
        "signin",
        "sign_in",
        "account",
        "логин",
        "почта",
    )

    fun <ID : Any> parse(structure: AutofillStructureSnapshot<ID>): ParsedAutofillForm<ID> {
        val candidates = ArrayList<CandidateField<ID>>()
        var visited = 0

        fun visit(
            node: AutofillNodeSnapshot<ID>,
            inheritedDomain: String?,
            inheritedScheme: String?,
            depth: Int,
        ) {
            if (depth > MAX_TRAVERSAL_DEPTH || visited >= MAX_VISITED_NODES) return
            visited++

            val ownDomain = node.webDomain?.trim()?.takeIf(String::isNotEmpty)
            val ownScheme = node.webScheme?.trim()?.takeIf(String::isNotEmpty)
            val effectiveDomain = ownDomain ?: inheritedDomain
            // When a child establishes a new webDomain without its own webScheme, do not inherit
            // a parent frame's scheme blindly.
            val effectiveScheme = when {
                ownScheme != null -> ownScheme
                ownDomain != null -> null
                else -> inheritedScheme
            }

            val id = node.autofillId
            if (id != null) {
                classifyField(node)?.let { kind ->
                    candidates += CandidateField(
                        id = id,
                        kind = kind,
                        webDomain = effectiveDomain,
                        webScheme = effectiveScheme,
                        isFocused = node.isFocused,
                    )
                }
            }

            for (child in node.children) {
                if (visited >= MAX_VISITED_NODES) break
                visit(child, effectiveDomain, effectiveScheme, depth + 1)
            }
        }

        for (window in structure.windows) {
            visit(window, inheritedDomain = null, inheritedScheme = null, depth = 0)
        }

        val packageName = structure.packageName?.trim()?.takeIf(String::isNotEmpty)
        if (candidates.isEmpty()) {
            return ParsedAutofillForm(
                usernameIds = emptyList(),
                passwordIds = emptyList(),
                webDomain = null,
                webScheme = null,
                packageName = packageName,
            )
        }

        val distinctWebOrigins = candidates
            .mapNotNull { candidate ->
                candidate.webDomain?.let { domain ->
                    domain.lowercase(Locale.ROOT) to candidate.webScheme?.lowercase(Locale.ROOT)
                }
            }
            .distinct()

        val selected = when {
            distinctWebOrigins.isEmpty() -> candidates
            distinctWebOrigins.size == 1 -> {
                val anyNativeFocused = candidates.any { it.isFocused && it.webDomain == null }
                val anyWebFocused = candidates.any { it.isFocused && it.webDomain != null }
                if (anyNativeFocused && !anyWebFocused) {
                    return ParsedAutofillForm(
                        usernameIds = emptyList(),
                        passwordIds = emptyList(),
                        webDomain = null,
                        webScheme = null,
                        packageName = packageName,
                    )
                }
                candidates.filter { it.webDomain != null }
            }
            else -> {
                val focusedWebOrigins = candidates
                    .filter { it.isFocused && it.webDomain != null }
                    .map { candidate ->
                        candidate.webDomain!!.lowercase(Locale.ROOT) to candidate.webScheme?.lowercase(Locale.ROOT)
                    }
                    .distinct()
                if (focusedWebOrigins.size != 1) {
                    return ParsedAutofillForm(
                        usernameIds = emptyList(),
                        passwordIds = emptyList(),
                        webDomain = null,
                        webScheme = null,
                        packageName = packageName,
                    )
                }
                val (targetDomain, targetScheme) = focusedWebOrigins.first()
                candidates.filter { candidate ->
                    candidate.webDomain?.lowercase(Locale.ROOT) == targetDomain &&
                        candidate.webScheme?.lowercase(Locale.ROOT) == targetScheme
                }
            }
        }

        val selectedWeb = selected.firstOrNull { it.webDomain != null }
        val usernameIds = selected
            .asSequence()
            .filter { it.kind == FieldKind.Username }
            .map(CandidateField<ID>::id)
            .distinct()
            .toList()
        val passwordIds = selected
            .asSequence()
            .filter { it.kind == FieldKind.Password }
            .map(CandidateField<ID>::id)
            .distinct()
            .toList()

        return ParsedAutofillForm(
            usernameIds = usernameIds,
            passwordIds = passwordIds,
            webDomain = selectedWeb?.webDomain,
            webScheme = selectedWeb?.webScheme,
            packageName = packageName,
        )
    }

    private fun <ID : Any> classifyField(node: AutofillNodeSnapshot<ID>): FieldKind? {
        // 1. Explicit Android autofill hints take precedence.
        if (node.autofillHints.isNotEmpty()) {
            val normalizedHints = node.autofillHints
                .map { it.trim().lowercase(Locale.ROOT) }
                .filter(String::isNotEmpty)
            if (normalizedHints.any { it in PASSWORD_HINTS }) return FieldKind.Password
            if (normalizedHints.any { it in USERNAME_HINTS }) return FieldKind.Username
            if (normalizedHints.any { it in NON_CREDENTIAL_HINTS }) return null
        }

        // 2. HTML <input> metadata (WebView / browsers).
        val isHtmlInput = node.htmlTag?.equals("input", ignoreCase = true) == true
        if (isHtmlInput) {
            val attrs = node.htmlAttributes.entries.associate { (k, v) ->
                k.trim().lowercase(Locale.ROOT) to v.trim().lowercase(Locale.ROOT)
            }
            val autocompleteTokens = attrs["autocomplete"]
                ?.split(Regex("\\s+"))
                ?.filter(String::isNotEmpty)
                .orEmpty()
            if (autocompleteTokens.any { it in PASSWORD_HINTS }) return FieldKind.Password
            if (autocompleteTokens.any { it in USERNAME_HINTS }) return FieldKind.Username
            if (autocompleteTokens.any { it in NON_CREDENTIAL_HINTS }) return null

            val htmlType = attrs["type"]
            if (htmlType == "password") return FieldKind.Password
            if (htmlType == "email") return FieldKind.Username
            if (htmlType != null && htmlType in IGNORED_HTML_INPUT_TYPES) return null
        }

        // 3. Android InputType classification.
        val inputClass = node.inputType and TYPE_MASK_CLASS
        val variation = node.inputType and TYPE_MASK_VARIATION
        if (inputClass == TYPE_CLASS_TEXT) {
            when (variation) {
                TYPE_TEXT_VARIATION_PASSWORD,
                TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                TYPE_TEXT_VARIATION_WEB_PASSWORD,
                -> return FieldKind.Password

                TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
                -> return FieldKind.Username
            }
        } else if (inputClass == TYPE_CLASS_NUMBER && variation == TYPE_NUMBER_VARIATION_PASSWORD) {
            return FieldKind.Password
        }

        // 4. Heuristic fallback for editable inputs only (never match static labels/buttons).
        val editable = isHtmlInput || node.inputType != 0
        if (!editable) return null

        val descriptors = buildList {
            node.idEntry?.let(::add)
            node.hint?.let(::add)
            node.contentDescription?.let(::add)
            if (isHtmlInput) {
                node.htmlAttributes.forEach { (key, value) ->
                    val lowerKey = key.trim().lowercase(Locale.ROOT)
                    if (lowerKey == "name" || lowerKey == "id" || lowerKey == "placeholder" || lowerKey == "aria-label") {
                        add(value)
                    }
                }
            }
        }
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter(String::isNotEmpty)

        if (descriptors.isEmpty()) return null
        if (descriptors.any { text -> EXCLUDED_KEYWORDS.any { kw -> containsToken(text, kw) } }) return null
        if (descriptors.any { text -> PASSWORD_KEYWORDS.any { kw -> containsToken(text, kw) } }) return FieldKind.Password
        if (descriptors.any { text -> USERNAME_KEYWORDS.any { kw -> containsToken(text, kw) } }) return FieldKind.Username
        return null
    }

    private fun containsToken(text: String, keyword: String): Boolean {
        val index = text.indexOf(keyword)
        if (index < 0) return false
        val beforeOk = index == 0 || !text[index - 1].isLetterOrDigit()
        val afterIndex = index + keyword.length
        val afterOk = afterIndex >= text.length || !text[afterIndex].isLetterOrDigit()
        if (beforeOk && afterOk) return true
        // Allow camelCase/snake_case identifiers like "loginUsernameField" or "userPassword".
        return keyword.length >= 4 && !text.contains(' ')
    }
}

/**
 * Strict credential-matching and fill-gating rules for [VolaAutofillService]:
 * - HTTPS web domains match only exact host or same registrable domain (respecting multi-label
 *   public suffixes and shared-hosting domains) and NEVER leak HTTPS credentials to `http://` or
 *   other non-HTTPS schemes.
 * - Native Android apps match ONLY explicit `androidapp://<packageName>` origins (exact, never
 *   wildcard, never implicitly matched to unverified `https://` web domains).
 * - Locked vaults NEVER emit plaintext credentials.
 */
internal object AutofillMatchRules {
    private const val HTTPS_PREFIX = "https://"
    private const val ANDROID_APP_PREFIX = "androidapp://"
    private const val MAX_HOST_LENGTH = 253
    private const val MAX_LABEL_LENGTH = 63

    private val PACKAGE_NAME_REGEX =
        Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
    private val IPV4_REGEX =
        Regex("^(\\d{1,3}\\.){3}\\d{1,3}$")

    private val BLOCKED_NATIVE_PACKAGES = setOf(
        "android",
        "com.android.systemui",
        "com.android.settings",
    )

    // Common multi-label public suffixes and multi-tenant hosting suffixes where two sibling
    // subdomains belong to different entities and must never share credentials.
    private val MULTI_LABEL_PUBLIC_SUFFIXES = setOf(
        "co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk", "net.uk",
        "com.au", "net.au", "org.au", "edu.au", "gov.au",
        "co.jp", "ne.jp", "or.jp", "ac.jp", "go.jp",
        "com.br", "net.br", "org.br", "gov.br",
        "com.cn", "net.cn", "org.cn", "gov.cn",
        "co.in", "net.in", "org.in", "gov.in",
        "co.nz", "net.nz", "org.nz",
        "co.kr", "or.kr", "go.kr",
        "co.za", "org.za", "gov.za",
        "co.il", "org.il",
        "com.mx", "org.mx",
        "com.tr", "org.tr",
        "com.tw", "org.tw",
        "com.hk", "org.hk",
        "com.sg", "org.sg",
        "com.ua", "org.ua", "net.ua", "kiev.ua",
        "com.pl", "net.pl", "org.pl",
        "com.ar", "org.ar",
        "com.ru", "net.ru", "org.ru", "msk.ru", "spb.ru",
        "github.io", "gitlab.io", "pages.dev", "web.app",
        "firebaseapp.com", "appspot.com", "herokuapp.com",
        "netlify.app", "vercel.app", "fly.dev", "onrender.com",
        "workers.dev", "cloudfront.net", "amazonaws.com", "azurewebsites.net",
    )

    fun gateDecision(
        transferLockActive: Boolean,
        vaultExists: Boolean,
        vaultUnlocked: Boolean,
        hasCredentialFields: Boolean,
        hasValidTarget: Boolean,
    ): AutofillGateDecision = when {
        transferLockActive || !vaultExists || !hasCredentialFields || !hasValidTarget -> AutofillGateDecision.Ignore
        !vaultUnlocked -> AutofillGateDecision.RequireUnlock
        else -> AutofillGateDecision.ReadyToFill
    }

    /**
     * Resolves a parsed autofill form into a strict [AutofillTarget], or `null` when the request
     * uses an insecure scheme, invalid/wildcard domain, or blocked/self native package.
     */
    fun <ID : Any> resolveTarget(
        form: ParsedAutofillForm<ID>,
        selfPackageName: String? = null,
    ): AutofillTarget? {
        val rawWebDomain = form.webDomain?.trim()?.takeIf(String::isNotEmpty)
        if (rawWebDomain != null) {
            return resolveWebTarget(rawWebDomain, form.webScheme)
        }
        val rawPackage = form.packageName?.trim()?.takeIf(String::isNotEmpty) ?: return null
        return resolveAndroidAppTarget(rawPackage, selfPackageName)
    }

    fun resolveWebTarget(rawDomain: String, rawScheme: String?): AutofillTarget.Web? {
        val scheme = rawScheme?.trim()?.takeIf(String::isNotEmpty)?.lowercase(Locale.ROOT)
        if (scheme != null && scheme != "https") return null

        val trimmed = rawDomain.trim()
        if (trimmed.isEmpty() || '*' in trimmed) return null

        // Require explicit HTTPS from either webScheme or an embedded https:// prefix so frames
        // omitting webScheme (e.g. insecure http:// or cross-frame isolation) fail closed.
        val schemeSeparator = trimmed.indexOf("://")
        val embeddedScheme = if (schemeSeparator >= 0) {
            trimmed.substring(0, schemeSeparator).lowercase(Locale.ROOT)
        } else {
            null
        }
        if (embeddedScheme != null && embeddedScheme != "https") return null
        if ((scheme ?: embeddedScheme) != "https") return null
        val authority = if (schemeSeparator >= 0) trimmed.substring(schemeSeparator + 3) else trimmed

        // Reject paths, queries, fragments, userinfo, or whitespace.
        if (authority.any { it <= ' ' || it == '/' || it == '?' || it == '#' || it == '@' || it == '\\' }) {
            return null
        }

        val hostOnly = stripPort(authority) ?: return null
        val asciiHost = canonicalHost(hostOnly) ?: return null
        return AutofillTarget.Web(
            host = asciiHost,
            registrableDomain = registrableDomain(asciiHost),
        )
    }

    fun resolveAndroidAppTarget(
        rawPackageName: String,
        selfPackageName: String? = null,
    ): AutofillTarget.AndroidApp? {
        val trimmed = rawPackageName.trim()
        if (!PACKAGE_NAME_REGEX.matches(trimmed)) return null
        val normalized = trimmed.lowercase(Locale.ROOT)
        if (normalized in BLOCKED_NATIVE_PACKAGES) return null
        if (selfPackageName != null && normalized == selfPackageName.trim().lowercase(Locale.ROOT)) {
            return null
        }
        return AutofillTarget.AndroidApp(
            packageName = normalized,
            canonicalOrigin = "$ANDROID_APP_PREFIX$normalized",
        )
    }

    /**
     * Returns logins matching [target] ordered with exact matches before registrable-domain
     * matches, then most recently used, then most recently updated.
     */
    fun matchingLogins(logins: List<VaultLogin>, target: AutofillTarget): List<VaultLogin> {
        if (logins.isEmpty()) return emptyList()
        val ranked = logins.mapNotNull { login ->
            val rank = matchRank(login, target) ?: return@mapNotNull null
            rank to login
        }
        return ranked
            .sortedWith(
                compareBy<Pair<Int, VaultLogin>> { it.first }
                    .thenByDescending { it.second.lastUsedAtMillis ?: Long.MIN_VALUE }
                    .thenByDescending { it.second.updatedAtMillis }
                    .thenBy { it.second.username.lowercase(Locale.ROOT) },
            )
            .map(Pair<Int, VaultLogin>::second)
    }

    /**
     * Computes the registrable domain for a canonical lowercase ASCII [host], or `null` when the
     * host is an IP address, single-label name, or itself a public suffix.
     */
    fun registrableDomain(host: String): String? {
        if (!isValidAsciiHost(host) || isIpAddress(host)) return null
        val labels = host.split('.')
        if (labels.size < 2) return null
        if (host in MULTI_LABEL_PUBLIC_SUFFIXES) return null

        if (labels.size >= 3) {
            val lastTwo = "${labels[labels.size - 2]}.${labels[labels.size - 1]}"
            if (lastTwo in MULTI_LABEL_PUBLIC_SUFFIXES) {
                return "${labels[labels.size - 3]}.$lastTwo"
            }
        }
        return "${labels[labels.size - 2]}.${labels[labels.size - 1]}"
    }

    private fun matchRank(login: VaultLogin, target: AutofillTarget): Int? {
        if (login.httpRealm != null) return null
        if (login.password.isEmpty()) return null
        val origin = login.origin.trim()
        if (origin.isEmpty() || '*' in origin) return null

        return when (target) {
            is AutofillTarget.Web -> matchWebRank(origin, target)
            is AutofillTarget.AndroidApp -> matchAndroidAppRank(origin, target)
        }
    }

    private fun matchWebRank(origin: String, target: AutofillTarget.Web): Int? {
        if (!origin.startsWith(HTTPS_PREFIX, ignoreCase = true)) return null
        val authority = origin.substring(HTTPS_PREFIX.length)
        if (authority.any { it <= ' ' || it == '/' || it == '?' || it == '#' || it == '@' || it == '\\' }) {
            return null
        }
        val hostOnly = stripPort(authority) ?: return null
        val loginHost = canonicalHost(hostOnly) ?: return null
        if (loginHost == target.host) return 0

        val targetReg = target.registrableDomain ?: return null
        val loginReg = registrableDomain(loginHost) ?: return null
        return if (loginReg == targetReg) 1 else null
    }

    private fun matchAndroidAppRank(origin: String, target: AutofillTarget.AndroidApp): Int? {
        if (!origin.startsWith(ANDROID_APP_PREFIX, ignoreCase = true)) return null
        val candidatePackage = origin.substring(ANDROID_APP_PREFIX.length).trim()
        if (!PACKAGE_NAME_REGEX.matches(candidatePackage)) return null
        return if (candidatePackage.lowercase(Locale.ROOT) == target.packageName) 0 else null
    }

    private fun stripPort(authority: String): String? {
        val colonCount = authority.count { it == ':' }
        if (colonCount == 0) return authority
        if (colonCount > 1) return null
        val host = authority.substringBefore(':')
        val port = authority.substringAfter(':')
        if (port.isEmpty() || port.length > 5 || port.any { it !in '0'..'9' }) return null
        val portNum = port.toIntOrNull() ?: return null
        if (portNum !in 1..65_535) return null
        return host
    }

    private fun canonicalHost(rawHost: String): String? {
        val trimmed = rawHost.trim().trimEnd('.')
        if (trimmed.isEmpty() || '*' in trimmed) return null
        val ascii = runCatching { IDN.toASCII(trimmed, IDN.USE_STD3_ASCII_RULES) }.getOrNull()
            ?.lowercase(Locale.ROOT)
            ?: return null
        return ascii.takeIf(::isValidAsciiHost)
    }

    private fun isValidAsciiHost(host: String): Boolean {
        if (host.isEmpty() || host.length > MAX_HOST_LENGTH) return false
        return host.split('.').all { label ->
            label.isNotEmpty() &&
                label.length <= MAX_LABEL_LENGTH &&
                !label.startsWith('-') &&
                !label.endsWith('-') &&
                label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }
        }
    }

    private fun isIpAddress(host: String): Boolean {
        if (!IPV4_REGEX.matches(host)) return false
        return host.split('.').all { octet ->
            val value = octet.toIntOrNull()
            value != null && value in 0..255
        }
    }
}
