/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package dev.sk2andy.materialbrowser.autofill

import com.google.common.net.InternetDomainName
import dev.sk2andy.materialbrowser.shared.credentials.VaultLogin
import dev.sk2andy.materialbrowser.shared.credentials.VaultLoginHint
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
    val canonicalKey: String

    /** Canonicalized ASCII HTTPS web host, port, and optional registrable domain (null for IPs/single-label/PSL roots). */
    data class Web(
        val host: String,
        val registrableDomain: String?,
        val port: Int = DEFAULT_HTTPS_PORT,
    ) : AutofillTarget {
        override val displaySite: String
            get() = if (port == DEFAULT_HTTPS_PORT) host else "$host:$port"

        override val canonicalKey: String
            get() = if (port == DEFAULT_HTTPS_PORT) "https://$host" else "https://$host:$port"
    }

    /** Native Android application identified by its package name (`androidapp://<package>`). */
    data class AndroidApp(
        val packageName: String,
        val canonicalOrigin: String,
    ) : AutofillTarget {
        override val displaySite: String get() = packageName
        override val canonicalKey: String get() = canonicalOrigin
    }

    companion object {
        const val DEFAULT_HTTPS_PORT = 443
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
 * Pure, JVM-testable verification rule for which calling Android packages may supply a
 * `webDomain`/`webScheme` in an Autofill `AssistStructure`.
 *
 * Only Vola itself or an explicitly allowlisted browser verified by BOTH package name AND
 * official release APK signing certificate SHA-256 digest is permitted to request HTTPS web
 * credentials; all other callers are rejected so a zero-permission native app cannot spoof
 * `webDomain` to exfiltrate web vault logins.
 */
internal object TrustedAutofillBrowsers {
    private const val SHA256_HEX_LENGTH = 64

    /**
     * Pinned official release browser packages mapped to their lowercase 64-hex-char SHA-256 APK
     * signing certificate digests (no colons).
     */
    internal val TRUSTED_BROWSER_SIGNING_DIGESTS: Map<String, Set<String>> = mapOf(
        "com.android.chrome" to setOf(
            "f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83",
        ),
        "com.chrome.beta" to setOf(
            "da633d34b69e63ae2103b49d53ce052fc5f7f3c53aab94fdc2a208bdfd14249c",
            "3d7a1223019aa39d9ea0e3436ab7c0896bfb4fb679f4de5fe7c23f326c8f994a",
        ),
        "com.chrome.dev" to setOf(
            "9044ee5fee4bbc5e21dd44665431c4eb1f1f71a32716a0bc927bcbb39233cabf",
            "3d7a1223019aa39d9ea0e3436ab7c0896bfb4fb679f4de5fe7c23f326c8f994a",
        ),
        "com.chrome.canary" to setOf(
            "2019dfa1fb23efbf70c5bcd1443c5beab04f3f2ff4366e9ac1e3457639a24cfc",
        ),
        "org.mozilla.firefox" to setOf(
            "a78b62a5165b4494b2fead9e76a280d22d937fee6251aece599446b2ea319b04",
        ),
        "org.mozilla.firefox_beta" to setOf(
            "a78b62a5165b4494b2fead9e76a280d22d937fee6251aece599446b2ea319b04",
        ),
        "org.mozilla.fenix" to setOf(
            "5004779088e7f988d5bc5cc5f8798febf4f8cd084a1b2a46efd4c8ee4aeaf211",
        ),
        "org.mozilla.focus" to setOf(
            "6203a473be36d64ee37f87fa500edbc79eab930610ab9b9fa4ca7d5c1f1b4ffc",
        ),
        "com.brave.browser" to setOf(
            "9c2db70513515fdbfbbc585b3edf3d7123d4dc67c94ffd306361c1d79bbf18ac",
        ),
        "com.brave.browser_beta" to setOf(
            "9c2db70513515fdbfbbc585b3edf3d7123d4dc67c94ffd306361c1d79bbf18ac",
        ),
        "com.brave.browser_nightly" to setOf(
            "9c2db70513515fdbfbbc585b3edf3d7123d4dc67c94ffd306361c1d79bbf18ac",
        ),
        "com.microsoft.emmx" to setOf(
            "01e1999710a82c2749b4d50c445dc85d670b6136089d0a766a73827c82a1eac9",
        ),
        "com.duckduckgo.mobile.android" to setOf(
            "bb7bb31c573c46a1da7fc5c528a6acf432108456feec50810c7f33694eb3d2d4",
        ),
        "com.sec.android.app.sbrowser" to setOf(
            "34df0e7a9f1cf1892e45c056b4973cd81ccf148a4050d11aea4ac5a65f900a42",
        ),
        "com.sec.android.app.sbrowser.beta" to setOf(
            "34df0e7a9f1cf1892e45c056b4973cd81ccf148a4050d11aea4ac5a65f900a42",
        ),
        "com.vivaldi.browser" to setOf(
            "e8a78544655ba8c09817f732768f5689b1662ec4b2bc5a0bc0ec138d33ca3d1e",
        ),
        "com.opera.browser" to setOf(
            "5d6afbf87f652af04647ada0df634cf22370900b164b09d50bd23aa2cb5285b8",
        ),
        "com.opera.mini.native" to setOf(
            "57acbc525f1b2ebd19196cd6f014397cc910fd18841e0ae850febc3e1e593ff2",
        ),
        "app.vanadium.browser" to setOf(
            "c6adb8b83c6d4c17d292afde56fd488a51d316ff8f2c11c5410223bff8a7dbb3",
        ),
        "com.yandex.browser" to setOf(
            "aca405ded8b25cb2e8c6da69425d2b4307d087c1276fc06ad5942731ccc51dba",
        ),
    )

    fun normalizeDigest(raw: String): String? {
        val cleaned = buildString(SHA256_HEX_LENGTH) {
            for (ch in raw) {
                when {
                    ch == ':' || ch.isWhitespace() -> Unit
                    ch in '0'..'9' -> append(ch)
                    ch in 'a'..'f' -> append(ch)
                    ch in 'A'..'F' -> append(ch.lowercaseChar())
                    else -> return null
                }
            }
        }
        return cleaned.takeIf { it.length == SHA256_HEX_LENGTH }
    }

    /**
     * Returns `true` only when [callingPackageName] is either [selfPackageName] (Vola's own
     * package) or an allowlisted trusted browser whose APK signing certificate SHA-256 digest(s)
     * match [allowlist].
     *
     * When [hasMultipleSigners] is `true`, EVERY active signer digest must be in the pinned set so
     * an untrusted co-signer cannot bypass verification. When `false`, [callingSigningDigestsSha256]
     * holds the single signer (or Android's verified v3 signing rotation lineage) and at least one
     * normalized digest must match.
     */
    fun isTrustedWebDomainCaller(
        callingPackageName: String?,
        callingSigningDigestsSha256: Set<String>,
        selfPackageName: String? = null,
        hasMultipleSigners: Boolean = false,
        allowlist: Map<String, Set<String>> = TRUSTED_BROWSER_SIGNING_DIGESTS,
    ): Boolean {
        val pkg = callingPackageName?.trim()?.lowercase(Locale.ROOT)?.takeIf(String::isNotEmpty)
            ?: return false
        val selfPkg = selfPackageName?.trim()?.lowercase(Locale.ROOT)?.takeIf(String::isNotEmpty)
        if (selfPkg != null && pkg == selfPkg) return true
        val expectedDigests = allowlist[pkg]?.mapNotNull(::normalizeDigest)?.toSet()
            ?.takeIf(Set<String>::isNotEmpty)
            ?: return false
        if (callingSigningDigestsSha256.isEmpty()) return false
        val normalizedActual = callingSigningDigestsSha256.mapNotNull(::normalizeDigest)
        if (normalizedActual.isEmpty()) return false
        return if (hasMultipleSigners) {
            normalizedActual.size == callingSigningDigestsSha256.size &&
                normalizedActual.all { it in expectedDigests }
        } else {
            normalizedActual.any { it in expectedDigests }
        }
    }
}

/**
 * Strict credential-matching and fill-gating rules for [VolaAutofillService]:
 * - HTTPS web domains are honored ONLY from Vola itself or an allowlisted trusted browser verified
 *   by both package name and APK signing certificate SHA-256 digest.
 * - HTTPS web domains match only exact host or same registrable domain via the full Public Suffix
 *   List (including private multi-tenant hosting suffixes) and NEVER leak HTTPS credentials to
 *   `http://` or other non-HTTPS schemes.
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

    fun gateDecision(
        transferLockActive: Boolean,
        vaultExists: Boolean,
        vaultUnlocked: Boolean,
        hasCredentialFields: Boolean,
        hasValidTarget: Boolean,
        hasMatchingHints: Boolean = true,
    ): AutofillGateDecision = when {
        transferLockActive || !vaultExists || !hasCredentialFields || !hasValidTarget -> AutofillGateDecision.Ignore
        !vaultUnlocked -> if (hasMatchingHints) AutofillGateDecision.RequireUnlock else AutofillGateDecision.Ignore
        else -> AutofillGateDecision.ReadyToFill
    }

    /**
     * Resolves a parsed autofill form into a strict [AutofillTarget], or `null` when the request
     * uses an untrusted `webDomain` caller, insecure scheme, invalid/wildcard domain, or
     * blocked/self native package.
     */
    fun <ID : Any> resolveTarget(
        form: ParsedAutofillForm<ID>,
        selfPackageName: String? = null,
        callingSigningDigestsSha256: Set<String> = emptySet(),
        hasMultipleSigners: Boolean = false,
        trustedBrowserDigests: Map<String, Set<String>> = TrustedAutofillBrowsers.TRUSTED_BROWSER_SIGNING_DIGESTS,
    ): AutofillTarget? {
        val rawWebDomain = form.webDomain?.trim()?.takeIf(String::isNotEmpty)
        if (rawWebDomain != null) {
            val trustedCaller = TrustedAutofillBrowsers.isTrustedWebDomainCaller(
                callingPackageName = form.packageName,
                callingSigningDigestsSha256 = callingSigningDigestsSha256,
                selfPackageName = selfPackageName,
                hasMultipleSigners = hasMultipleSigners,
                allowlist = trustedBrowserDigests,
            )
            if (!trustedCaller) return null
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

        val (hostOnly, port) = parseHostAndPort(authority) ?: return null
        val asciiHost = canonicalHost(hostOnly) ?: return null
        return AutofillTarget.Web(
            host = asciiHost,
            registrableDomain = registrableDomain(asciiHost),
            port = port,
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
     * Returns logins matching [target] on exact canonical origin (`https://host[:port]` or
     * `androidapp://<package>`), ordered by most recently used, then most recently updated.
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
     * Returns locked-vault login hints matching [target] on exact canonical origin so
     * [VolaAutofillService] only offers "Unlock Vola Passwords" when at least one saved login
     * can actually satisfy the request.
     */
    fun matchingHints(hints: List<VaultLoginHint>, target: AutofillTarget): List<VaultLoginHint> {
        if (hints.isEmpty()) return emptyList()
        return hints.filter { hint ->
            hint.httpRealm == null && matchOriginRank(hint.origin, target) != null
        }
    }

    /**
     * Computes the registrable domain for a canonical lowercase ASCII [host] via Guava's Public
     * Suffix List (including private multi-tenant suffixes), or `null` when the host is an IP
     * address, single-label name, itself a public suffix, or not under any listed public suffix.
     */
    fun registrableDomain(host: String): String? {
        if (!isValidAsciiHost(host) || isIpAddress(host)) return null
        val domain = runCatching { InternetDomainName.from(host) }.getOrNull() ?: return null
        if (domain.isPublicSuffix || !domain.isUnderPublicSuffix) return null
        return domain.topPrivateDomain().toString()
    }

    private fun matchRank(login: VaultLogin, target: AutofillTarget): Int? {
        if (login.httpRealm != null) return null
        if (login.password.isEmpty()) return null
        return matchOriginRank(login.origin, target)
    }

    private fun matchOriginRank(rawOrigin: String, target: AutofillTarget): Int? {
        val origin = rawOrigin.trim()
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
        val (hostOnly, loginPort) = parseHostAndPort(authority) ?: return null
        val loginHost = canonicalHost(hostOnly) ?: return null
        // Match the vault's exact-origin invariant (CredentialVaultRules): another subdomain or
        // another port is a separate site and must never receive credentials silently.
        return if (loginHost == target.host && loginPort == target.port) 0 else null
    }

    private fun matchAndroidAppRank(origin: String, target: AutofillTarget.AndroidApp): Int? {
        if (!origin.startsWith(ANDROID_APP_PREFIX, ignoreCase = true)) return null
        val candidatePackage = origin.substring(ANDROID_APP_PREFIX.length).trim()
        if (!PACKAGE_NAME_REGEX.matches(candidatePackage)) return null
        return if (candidatePackage.lowercase(Locale.ROOT) == target.packageName) 0 else null
    }

    private fun parseHostAndPort(authority: String): Pair<String, Int>? {
        val colonCount = authority.count { it == ':' }
        if (colonCount == 0) return authority to AutofillTarget.DEFAULT_HTTPS_PORT
        if (colonCount > 1) return null
        val host = authority.substringBefore(':')
        val port = authority.substringAfter(':')
        if (port.isEmpty() || port.length > 5 || port.any { it !in '0'..'9' }) return null
        val portNum = port.toIntOrNull() ?: return null
        if (portNum !in 1..65_535) return null
        return host to portNum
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
