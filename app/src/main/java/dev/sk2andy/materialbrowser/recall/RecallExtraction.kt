package dev.sk2andy.materialbrowser.recall

import org.json.JSONArray
import org.json.JSONObject

internal object RecallExtractionParser {
    fun parse(
        webViewResult: String?,
        profileId: String,
        expectedUrl: String,
        visitedAt: Long,
    ): RecallDocument? {
        val jsonText = decodeJavascriptString(webViewResult) ?: return null
        return runCatching {
            val root = JSONObject(jsonText)
            if (root.has("error")) return@runCatching null
            val document = RecallRules.sanitizeDocument(
                RecallDocument(
                    profileId = profileId,
                    url = root.optionalString("sourceUrl"),
                    title = root.optionalString("title"),
                    text = root.optionalString("text"),
                    visitedAt = visitedAt,
                ),
            )
            document?.takeIf { it.url == RecallRules.canonicalUrl(expectedUrl) }
        }.getOrNull()
    }

    private fun JSONObject.optionalString(key: String): String =
        if (has(key) && !isNull(key)) optString(key) else ""

    private fun decodeJavascriptString(result: String?): String? {
        val value = result?.takeIf { candidate ->
            candidate != "null" && candidate.length <= MAX_WEBVIEW_RESULT_CHARS
        } ?: return null
        return runCatching { JSONArray("[$value]").getString(0) }.getOrNull()
    }

    private const val MAX_WEBVIEW_RESULT_CHARS = 150_000
}
