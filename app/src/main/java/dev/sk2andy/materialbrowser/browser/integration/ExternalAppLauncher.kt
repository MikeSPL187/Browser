package dev.sk2andy.materialbrowser.browser.integration

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import java.util.Locale

sealed interface ExternalLaunchResult {
    data object Launched : ExternalLaunchResult
    data object AppChooserShown : ExternalLaunchResult
    data class OpenInBrowser(val url: String) : ExternalLaunchResult
    data object Unsupported : ExternalLaunchResult
}

data class PreparedWebAppLaunch(
    val url: String,
    val matchingPackages: List<String>,
    val hasDefaultHandler: Boolean,
)

class ExternalAppLauncher(
    private val context: Context,
    private val findExternalWebPackages: (Intent) -> List<String> = { target ->
        val lookupFlags = PackageManager.MATCH_ALL or
            PackageManager.MATCH_DEFAULT_ONLY or
            PackageManager.GET_RESOLVED_FILTER
        val genericWebIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.invalid/"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        val browserPackages = runCatching {
            context.packageManager.queryIntentActivities(genericWebIntent, lookupFlags)
        }.getOrDefault(emptyList()).mapNotNull { it.activityInfo?.packageName }.toSet()
        val queryIntent = Intent(Intent.ACTION_VIEW, target.data)
            .addCategory(Intent.CATEGORY_BROWSABLE)
        runCatching {
            context.packageManager.queryIntentActivities(queryIntent, lookupFlags)
        }.getOrDefault(emptyList())
            .filter { resolved ->
                val packageName = resolved.activityInfo?.packageName
                packageName != null &&
                    packageName != context.packageName &&
                    packageName != ANDROID_FRAMEWORK_PACKAGE &&
                    packageName !in browserPackages &&
                    resolved.filter?.countDataAuthorities()?.let { it > 0 } == true
            }
            .mapNotNull { it.activityInfo?.packageName }
            .distinct()
            .sorted()
    },
    private val canResolveExternalActivity: (Intent) -> Boolean = { target ->
        val resolved = context.packageManager.resolveActivity(
            target,
            PackageManager.MATCH_DEFAULT_ONLY or PackageManager.GET_RESOLVED_FILTER,
        )
        val resolvedPackage = resolved?.activityInfo?.packageName
        resolvedPackage != null &&
            resolvedPackage != context.packageName &&
            resolvedPackage != ANDROID_FRAMEWORK_PACKAGE &&
            (target.`package` != null || resolved.filter?.countDataAuthorities()?.let { it > 0 } == true)
    },
) {
    internal fun webTargetUrl(uri: Uri): String? {
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme == "http" || scheme == "https") {
            return BrowserUriPolicy.normalizeHttpUrl(uri.toString())
        }
        if (scheme != "intent") return null
        val parsed = parseIntentUri(uri) ?: return null
        return BrowserUriPolicy.normalizeHttpUrl(parsed.dataString)
    }

    /**
     * Extracts a human-readable destination for confirmation prompts so non-web `intent://`
     * links show their actual target scheme or package rather than the literal `"intent"`.
     */
    internal fun promptDestination(
        requestUrl: String,
        webTargetUrl: String? = runCatching { Uri.parse(requestUrl) }.getOrNull()?.let(::webTargetUrl),
    ): String {
        val webHost = BrowserUriPolicy.displayHttpHost(webTargetUrl)
        if (webHost.isNotBlank()) return webHost
        val uri = runCatching { Uri.parse(requestUrl) }.getOrNull() ?: return ""
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return ""
        if (scheme != "intent") {
            return scheme.takeIf(BrowserUriPolicy::canOpenExternally).orEmpty()
        }
        val parsed = parseIntentUri(uri)
        return ExternalAppPromptRules.intentDestination(
            parsedScheme = parsed?.data?.scheme,
            parsedDataString = parsed?.dataString,
            parsedPackage = parsed?.`package`,
            fallbackUrl = parsed?.getStringExtra("browser_fallback_url"),
            ownPackageName = context.packageName,
        )
    }

    fun openWebUrlExternally(url: String): ExternalLaunchResult {
        val normalized = BrowserUriPolicy.normalizeHttpUrl(url)
            ?: return ExternalLaunchResult.Unsupported
        return launchDirect(webIntent(normalized), fallbackUrl = null)
    }

    fun openWebUrlInChosenApp(url: String): ExternalLaunchResult {
        val prepared = prepareWebUrlInChosenApp(url) ?: return ExternalLaunchResult.Unsupported
        return openWebUrlInChosenApp(prepared)
    }

    fun prepareWebUrlInChosenApp(url: String): PreparedWebAppLaunch? {
        val normalized = BrowserUriPolicy.normalizeHttpUrl(url)
            ?: return null
        val target = webIntent(normalized)
        val hasDefaultHandler = GooglePlayAppLinkRules.shouldOpenInPlayStore(normalized) ||
            canResolveExternalActivity(target)
        return PreparedWebAppLaunch(
            url = normalized,
            matchingPackages = if (hasDefaultHandler) emptyList() else findExternalWebPackages(target),
            hasDefaultHandler = hasDefaultHandler,
        )
    }

    fun openWebUrlInChosenApp(prepared: PreparedWebAppLaunch): ExternalLaunchResult {
        val target = webIntent(prepared.url)
        if (prepared.hasDefaultHandler) {
            return launchDirect(target, fallbackUrl = null)
        }
        val packages = prepared.matchingPackages
        if (packages.isEmpty()) return launchDirect(target, fallbackUrl = null)
        val appIntents = packages.map { packageName ->
            Intent(Intent.ACTION_VIEW, Uri.parse(prepared.url))
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .setPackage(packageName)
                .addFlags(Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER)
        }
        val chosenIntent = if (appIntents.size == 1) {
            appIntents.single()
        } else {
            Intent.createChooser(appIntents.first(), null).apply {
                putExtra(Intent.EXTRA_ALTERNATE_INTENTS, appIntents.drop(1).toTypedArray())
            }
        }
        val result = launchDirect(chosenIntent, fallbackUrl = null)
        return if (result == ExternalLaunchResult.Launched && appIntents.size > 1) {
            ExternalLaunchResult.AppChooserShown
        } else {
            result
        }
    }

    /**
     * Whether Android itself would open [url] in an app: a verified app link, the handler the person
     * chose as default, or Google Play. An app that only claims the domain does not count; the link
     * stays in the browser, as on Android 12+ and in Chrome. «Open in app» still offers it.
     */
    fun canOpenWebUrlExternally(url: String): Boolean {
        val normalized = BrowserUriPolicy.normalizeHttpUrl(url) ?: return false
        return GooglePlayAppLinkRules.shouldOpenInPlayStore(normalized) ||
            canResolveExternalActivity(webIntent(normalized))
    }

    fun open(
        uri: Uri,
        browserFallbackUrl: String? = null,
    ): ExternalLaunchResult {
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return fallback(browserFallbackUrl)
        if (scheme == "http" || scheme == "https") {
            return BrowserUriPolicy.normalizeHttpUrl(uri.toString())
                ?.let(ExternalLaunchResult::OpenInBrowser)
                ?: ExternalLaunchResult.Unsupported
        }
        if (scheme == "intent") return openIntentUri(uri)
        if (!BrowserUriPolicy.canOpenExternally(scheme)) return fallback(browserFallbackUrl)

        val action = when (scheme) {
            "tel" -> Intent.ACTION_DIAL
            "mailto", "sms", "smsto" -> Intent.ACTION_SENDTO
            else -> Intent.ACTION_VIEW
        }
        val target = Intent(action, uri).addCategory(Intent.CATEGORY_BROWSABLE)
        return launchDirect(target, browserFallbackUrl)
    }

    private fun openIntentUri(uri: Uri): ExternalLaunchResult {
        val parsed = parseIntentUri(uri) ?: return ExternalLaunchResult.Unsupported
        val fallbackUrl = parsed.getStringExtra("browser_fallback_url")
        val data = parsed.data ?: return fallback(fallbackUrl)
        val scheme = data.scheme?.lowercase(Locale.ROOT)
        val isWebLink = scheme == "http" || scheme == "https"
        if (isWebLink) {
            if (BrowserUriPolicy.normalizeHttpUrl(data.toString()) == null) return fallback(fallbackUrl)
        } else if (!BrowserUriPolicy.canOpenExternally(scheme)) {
            return fallback(fallbackUrl)
        }
        if (parsed.`package` == context.packageName) return fallback(fallbackUrl)

        val safeIntent = Intent(Intent.ACTION_VIEW, data)
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .apply { parsed.`package`?.let(::setPackage) }
        if (isWebLink) {
            safeIntent.addFlags(
                Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER or Intent.FLAG_ACTIVITY_REQUIRE_DEFAULT,
            )
        }
        return launchDirect(safeIntent, fallbackUrl)
    }

    private fun launchDirect(target: Intent, fallbackUrl: String?): ExternalLaunchResult {
        target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(target)
            ExternalLaunchResult.Launched
        } catch (_: ActivityNotFoundException) {
            fallback(fallbackUrl)
        } catch (_: SecurityException) {
            fallback(fallbackUrl)
        }
    }

    private fun webIntent(normalizedUrl: String): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse(normalizedUrl))
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .apply {
                if (GooglePlayAppLinkRules.shouldOpenInPlayStore(normalizedUrl)) {
                    setPackage(GOOGLE_PLAY_PACKAGE)
                } else {
                    addFlags(
                        Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER or
                            Intent.FLAG_ACTIVITY_REQUIRE_DEFAULT,
                    )
                }
            }

    private fun fallback(url: String?): ExternalLaunchResult =
        BrowserUriPolicy.normalizeHttpUrl(url)
            ?.let(ExternalLaunchResult::OpenInBrowser)
            ?: ExternalLaunchResult.Unsupported

    private fun parseIntentUri(uri: Uri): Intent? = runCatching {
        Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME)
    }.getOrNull()

    private companion object {
        const val ANDROID_FRAMEWORK_PACKAGE = "android"
        const val GOOGLE_PLAY_PACKAGE = "com.android.vending"
    }
}

internal object ExternalAppPromptRules {
    private const val MAX_SCHEME_LENGTH = 32

    private fun isAsciiScheme(value: String): Boolean =
        value.isNotEmpty() &&
            value.length <= MAX_SCHEME_LENGTH &&
            value.first() in 'a'..'z' &&
            value.all { it in 'a'..'z' || it in '0'..'9' || it == '+' || it == '.' || it == '-' }

    fun intentDestination(
        parsedScheme: String?,
        parsedDataString: String?,
        parsedPackage: String?,
        fallbackUrl: String?,
        ownPackageName: String,
    ): String {
        val dataHost = BrowserUriPolicy.displayHttpHost(parsedDataString)
        if (dataHost.isNotBlank()) return dataHost
        val safeScheme = parsedScheme
            ?.trim()
            ?.lowercase(Locale.ROOT)
            ?.takeIf { scheme ->
                isAsciiScheme(scheme) && BrowserUriPolicy.canOpenExternally(scheme)
            }
        if (!safeScheme.isNullOrBlank()) return safeScheme
        val safePackage = parsedPackage
            ?.trim()
            ?.takeIf { pkg ->
                pkg.isNotEmpty() &&
                    pkg != ownPackageName &&
                    pkg.none { it.isISOControl() || it.isWhitespace() || it.category == CharCategory.FORMAT }
            }
        if (!safePackage.isNullOrBlank()) return safePackage
        return BrowserUriPolicy.displayHttpHost(fallbackUrl)
    }
}
