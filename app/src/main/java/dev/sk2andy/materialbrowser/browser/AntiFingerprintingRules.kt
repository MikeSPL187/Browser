package dev.sk2andy.materialbrowser.browser

internal data class UserAgentBrandVersion(
    val brand: String,
    val majorVersion: String,
    val fullVersion: String,
)

internal data class ReducedUserAgentMetadata(
    val brands: List<UserAgentBrandVersion>,
    val fullVersion: String,
    val platform: String,
    val platformVersion: String,
    val model: String,
    val architecture: String,
    val bitness: Int,
    val wow64: Boolean,
    val mobile: Boolean,
    val formFactor: String,
)

internal object AntiFingerprintingRules {
    private val androidIdentityPattern = Regex(
        """Linux;\s*Android\s+[^)]*""",
        RegexOption.IGNORE_CASE,
    )
    private val chromeVersionPattern = Regex(
        """Chrome/(\d+)\.\d+\.\d+\.\d+""",
        RegexOption.IGNORE_CASE,
    )
    private val chromeMajorPattern = Regex(
        """Chrome/(\d+)""",
        RegexOption.IGNORE_CASE,
    )
    private const val ANDROID_WEBVIEW_BRAND = "Android WebView"
    private const val CHROMIUM_BRAND = "Chromium"
    private const val BITNESS_DEFAULT = 0
    private const val BITNESS_DESKTOP_64 = 64
    private const val FORM_FACTOR_MOBILE = "Mobile"
    private const val FORM_FACTOR_DESKTOP = "Desktop"

    fun reduceUserAgent(userAgent: String): String = FederatedLoginRules.compatibleUserAgent(
        userAgent,
    )
        .replace(androidIdentityPattern, "Linux; Android 10; K")
        .replace(chromeVersionPattern, "Chrome/$1.0.0.0")

    fun extractChromeMajorVersion(userAgent: String): String? =
        chromeMajorPattern.find(userAgent)?.groupValues?.getOrNull(1)

    /** Removes `"Android WebView"` from Sec-CH-UA brands while keeping neutral Chromium hints. */
    fun sanitizeBrandVersions(
        brands: List<UserAgentBrandVersion>,
        fallbackMajorVersion: String?,
    ): List<UserAgentBrandVersion> {
        val filtered = brands.filterNot {
            it.brand.equals(ANDROID_WEBVIEW_BRAND, ignoreCase = true)
        }
        val major = fallbackMajorVersion?.takeIf(String::isNotBlank)
            ?: filtered.firstOrNull { it.brand.equals(CHROMIUM_BRAND, ignoreCase = true) }
                ?.majorVersion
                ?.takeIf(String::isNotBlank)
        val reduced = filtered.map { entry ->
            val reducedMajor = entry.majorVersion.ifBlank { major.orEmpty() }
            val reducedFull = if (reducedMajor.isNotBlank()) "$reducedMajor.0.0.0" else entry.fullVersion
            entry.copy(majorVersion = reducedMajor, fullVersion = reducedFull)
        }
        if (reduced.any { it.brand.equals(CHROMIUM_BRAND, ignoreCase = true) }) return reduced
        if (major.isNullOrBlank()) return reduced
        return reduced + UserAgentBrandVersion(
            brand = CHROMIUM_BRAND,
            majorVersion = major,
            fullVersion = "$major.0.0.0",
        )
    }

    /** Produces privacy-reduced Client Hints metadata matching the reduced mobile or desktop UA. */
    fun reducedUserAgentMetadata(
        brands: List<UserAgentBrandVersion>,
        userAgent: String,
        desktop: Boolean,
    ): ReducedUserAgentMetadata {
        val fallbackMajor = extractChromeMajorVersion(userAgent)
        val sanitizedBrands = sanitizeBrandVersions(brands, fallbackMajor)
        val resolvedMajor = fallbackMajor?.takeIf(String::isNotBlank)
            ?: sanitizedBrands.firstOrNull { it.brand.equals(CHROMIUM_BRAND, ignoreCase = true) }
                ?.majorVersion
                ?.takeIf(String::isNotBlank)
        return ReducedUserAgentMetadata(
            brands = sanitizedBrands,
            fullVersion = resolvedMajor?.let { "$it.0.0.0" }.orEmpty(),
            platform = if (desktop) "Linux" else "Android",
            platformVersion = if (desktop) "" else "10.0.0",
            model = "",
            architecture = if (desktop) "x86" else "",
            bitness = if (desktop) BITNESS_DESKTOP_64 else BITNESS_DEFAULT,
            wow64 = false,
            mobile = !desktop,
            formFactor = if (desktop) FORM_FACTOR_DESKTOP else FORM_FACTOR_MOBILE,
        )
    }
}
