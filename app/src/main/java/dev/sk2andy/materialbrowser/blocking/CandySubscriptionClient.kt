package dev.sk2andy.materialbrowser.blocking

import java.io.ByteArrayOutputStream
import okhttp3.Call
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request

sealed interface CandySubscriptionResult {
    data class Preview(val sourceUrl: String, val preview: CandyRulePreview) : CandySubscriptionResult
    data class Error(val reason: String) : CandySubscriptionResult
}

object CandySubscriptionClient {
    private val defaultClient: OkHttpClient by lazy { newHttpClient() }

    internal fun newHttpClient(dns: Dns = SsrfSafeDns()): OkHttpClient = SsrfSafeOkHttp.newClient(
        connectTimeoutMs = CandySubscriptionRules.CONNECT_TIMEOUT_MS.toLong(),
        readTimeoutMs = CandySubscriptionRules.READ_TIMEOUT_MS.toLong(),
        dns = dns,
    )

    fun fetch(sourceUrl: String): CandySubscriptionResult = fetch(sourceUrl, defaultClient)

    internal fun fetch(sourceUrl: String, callFactory: Call.Factory): CandySubscriptionResult {
        if (!CandyRuleValidator.isSafeHttpsUrl(sourceUrl)) {
            return CandySubscriptionResult.Error("https-required")
        }
        val request = runCatching {
            Request.Builder()
                .url(sourceUrl)
                .header("Accept", "text/plain")
                .header("User-Agent", "Vola-FilterStudio/1")
                .build()
        }.getOrElse { return CandySubscriptionResult.Error("invalid-url") }
        return try {
            callFactory.newCall(request).execute().use { response ->
                val code = response.code
                if (code !in 200..299) return CandySubscriptionResult.Error("http-$code")
                val body = response.body
                val contentLength = body.contentLength()
                if (contentLength > CandySubscriptionRules.MAX_BYTES) {
                    return CandySubscriptionResult.Error("size-limit")
                }
                val text = body.byteStream().use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8 * 1_024)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > CandySubscriptionRules.MAX_BYTES) {
                            return CandySubscriptionResult.Error("size-limit")
                        }
                        output.write(buffer, 0, count)
                    }
                    output.toString(Charsets.UTF_8.name())
                }
                CandySubscriptionResult.Preview(
                    sourceUrl,
                    CandySubscriptionRules.validatePreview(sourceUrl, text),
                )
            }
        } catch (error: Exception) {
            val blocked = generateSequence<Throwable>(error) { it.cause }.any { it is SsrfBlockedException }
            CandySubscriptionResult.Error(if (blocked) "blocked-address" else "network")
        }
    }
}
