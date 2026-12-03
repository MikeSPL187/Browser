package dev.sk2andy.materialbrowser.browser.credentials

import androidx.annotation.WorkerThread
import dev.sk2andy.materialbrowser.blocking.CandyRuleValidator
import dev.sk2andy.materialbrowser.blocking.SsrfSafeDns
import dev.sk2andy.materialbrowser.blocking.SsrfSafeOkHttp
import dev.sk2andy.materialbrowser.shared.credentials.PasswordHealthRules
import java.io.IOException
import okhttp3.Call
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Where «Change password on the site» opens. Few sites serve `/.well-known/change-password`, so it
 * is asked first, as Chrome and Safari do, and a site without it opens at its start page instead
 * of a 404. Two SSRF-guarded HTTPS requests to the site itself, without cookies; nothing about the
 * login is sent.
 */
internal object ChangePasswordPage {
    private const val CONNECT_TIMEOUT_MILLIS = 5_000L
    private const val READ_TIMEOUT_MILLIS = 5_000L
    private const val CALL_TIMEOUT_MILLIS = 10_000L
    private const val MAX_REDIRECTS = 5
    private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)

    private val defaultClient: OkHttpClient by lazy { newHttpClient() }

    private data class ProbeResult(
        val code: Int,
        val location: String?,
    )

    internal fun newHttpClient(dns: Dns = SsrfSafeDns()): OkHttpClient = SsrfSafeOkHttp.newClient(
        connectTimeoutMs = CONNECT_TIMEOUT_MILLIS,
        readTimeoutMs = READ_TIMEOUT_MILLIS,
        callTimeoutMs = CALL_TIMEOUT_MILLIS,
        dns = dns,
    )

    @WorkerThread
    fun resolve(origin: String): String = resolve(origin, defaultClient)

    @WorkerThread
    internal fun resolve(origin: String, callFactory: Call.Factory): String {
        val canonicalOrigin = CredentialPromptRules.canonicalHttpsOrigin(origin)
            ?: return PasswordHealthRules.changePasswordTarget(
                origin = origin,
                changePasswordStatus = null,
                missingPageStatus = null,
            )
        return PasswordHealthRules.changePasswordTarget(
            origin = canonicalOrigin,
            changePasswordStatus = status(PasswordHealthRules.changePasswordUrl(canonicalOrigin), callFactory),
            missingPageStatus = status(PasswordHealthRules.missingPageUrl(canonicalOrigin), callFactory),
        )
    }

    /** The status after bounded, SSRF-checked HTTPS redirects; null when unreachable or unsafe. */
    internal fun status(url: String, callFactory: Call.Factory = defaultClient): Int? {
        var currentUrl = url
        var hops = 0
        while (true) {
            if (!CandyRuleValidator.isSafeHttpsUrl(currentUrl)) return null
            var probe = probeOnce(currentUrl, method = "HEAD", callFactory = callFactory) ?: return null
            if (probe.code == 405 || probe.code == 501) {
                probe = probeOnce(currentUrl, method = "GET", callFactory = callFactory) ?: return null
            }
            val location = probe.location
            if (probe.code in REDIRECT_STATUSES && location != null) {
                if (hops >= MAX_REDIRECTS) return null
                val resolved = currentUrl.toHttpUrlOrNull()?.resolve(location)?.toString()
                    ?: return null
                currentUrl = resolved.substringBefore('#')
                hops++
                continue
            }
            return probe.code
        }
    }

    private fun probeOnce(url: String, method: String, callFactory: Call.Factory): ProbeResult? {
        val request = runCatching {
            Request.Builder()
                .url(url)
                .method(method, null)
                .header("User-Agent", "Vola-Browser")
                .build()
        }.getOrNull() ?: return null
        return try {
            callFactory.newCall(request).execute().use { response ->
                ProbeResult(
                    code = response.code,
                    location = response.header("Location"),
                )
            }
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
