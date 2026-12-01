package dev.sk2andy.materialbrowser.blocking

import dev.sk2andy.materialbrowser.browser.integration.BrowserUriPolicy
import java.util.Locale

/**
 * The bank, payment and government sites Vola's own blocker leaves alone
 * (`financial_sites.txt`, read by the extension and System WebView as well): one domain per line,
 * covering its subdomains.
 */
internal class ExemptSites private constructor(private val sites: Set<String>) {
    fun containsHost(host: String?): Boolean {
        var candidate = CandyHostCanonicalizer.canonicalHost(host ?: return false) ?: return false
        while (true) {
            if (candidate in sites) return true
            val dot = candidate.indexOf('.')
            if (dot < 0) return false
            candidate = candidate.substring(dot + 1)
        }
    }

    fun containsUrl(url: String?): Boolean {
        val parts = BrowserUriPolicy.parseHttpParts(url ?: return false) ?: return false
        return containsHost(parts.asciiHost)
    }

    companion object {
        val None = ExemptSites(emptySet())

        fun parse(text: String): ExemptSites = ExemptSites(
            text.lineSequence()
                .map { line -> line.trim().lowercase(Locale.ROOT) }
                .filter { line -> line.isNotEmpty() && !line.startsWith("#") }
                .toSet(),
        )
    }
}
