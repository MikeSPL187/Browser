package dev.sk2andy.materialbrowser.blocking

import java.net.URI
import java.util.Locale

internal class RequestBlocker(
    hostRules: Sequence<String> = emptySequence(),
    private val indexedHostRules: SortedHostIndex = SortedHostIndex.Empty,
    private val additionalIndexedHostRules: List<SortedHostIndex> = emptyList(),
    blockedHostPairs: Sequence<String> = emptySequence(),
    allowedHostPairs: Sequence<String> = emptySequence(),
    allowedFirstPartyFamilyPairs: Sequence<String> = emptySequence(),
    taggedHostLists: List<Pair<String, Sequence<String>>> = emptyList(),
    private val taggedIndexedHostRules: List<Pair<String, SortedHostIndex>> = emptyList(),
    private val indexedHostRulesSource: String? = null,
    private val blockedHostPairsSource: String? = BlockingRequestSource.UASSETS_PAIRS,
) {
    private val blockedHostSources = buildMap<String, String> {
        fun addRules(lines: Sequence<String>, source: String) {
            lines.map(String::trim)
                .filter { it.isNotEmpty() && !it.startsWith('#') }
                .map { it.lowercase(Locale.ROOT).removePrefix("||").removeSuffix("^").trim('.') }
                .filter { rule -> rule.all { it.isLetterOrDigit() || it == '.' || it == '-' } }
                .forEach { rule -> putIfAbsent(rule, source) }
        }
        taggedHostLists.forEach { (source, lines) -> addRules(lines, source) }
        addRules(hostRules, "")
    }
    private val blockedPageHostsByRequestHost = parseHostPairs(blockedHostPairs)
    private val allowedPageHostsByRequestHost = parseHostPairs(allowedHostPairs)
    private val allowedPageHostPatternsByRequestHost =
        parseHostPatternPairs(allowedFirstPartyFamilyPairs)

    private fun parseHostPairs(lines: Sequence<String>): Map<String, List<String>> = lines
        .map(String::trim)
        .filter { it.isNotEmpty() && !it.startsWith('#') }
        .mapNotNull { line ->
            val fields = line.lowercase(Locale.ROOT).split('\t', limit = 2)
            if (fields.size != 2) return@mapNotNull null
            val requestHost = fields[0].trim('.')
            val pageHost = fields[1].trim('.')
            if (!requestHost.isHostRule() || (pageHost != "*" && !pageHost.isHostRule())) {
                return@mapNotNull null
            }
            requestHost to pageHost
        }
        .groupBy({ it.first }, { it.second })

    private fun parseHostPatternPairs(lines: Sequence<String>): Map<String, List<String>> = lines
        .map(String::trim)
        .filter { it.isNotEmpty() && !it.startsWith('#') }
        .mapNotNull { line ->
            val fields = line.lowercase(Locale.ROOT).split('\t', limit = 2)
            if (fields.size != 2) return@mapNotNull null
            val requestHost = fields[0].trim('.')
            val pageHostPattern = CosmeticHostPattern.canonicalize(fields[1])
                ?: return@mapNotNull null
            if (!requestHost.isHostRule()) return@mapNotNull null
            requestHost to pageHostPattern
        }
        .groupBy({ it.first }, { it.second })

    fun shouldBlock(requestUrl: String, pageUrl: String?): Boolean {
        val request = runCatching { URI(requestUrl) }.getOrNull() ?: return false
        if (request.scheme?.lowercase(Locale.ROOT) !in WEB_SCHEMES) return false
        val requestHost = request.host ?: return false
        val pageHost = pageUrl?.let { url ->
            runCatching { URI(url).host?.lowercase(Locale.ROOT)?.trim('.') }.getOrNull()
        }
        return shouldBlockHosts(requestHost, pageHost)
    }

    fun shouldBlockHosts(
        requestHost: String?,
        pageHost: String?,
        strictBlocking: Boolean = false,
    ): Boolean = decideHosts(requestHost, pageHost, strictBlocking) != null

    fun decideHosts(
        requestHost: String?,
        pageHost: String?,
        strictBlocking: Boolean = false,
    ): String? {
        val normalizedRequestHost = requestHost?.lowercase(Locale.ROOT)?.trim('.')
            ?.takeIf { it.isHostRule() } ?: return null
        val normalizedPageHost = pageHost?.lowercase(Locale.ROOT)?.trim('.')?.takeIf { it.isHostRule() }

        // Keep the current site functional when a list contains its own host. This mirrors the
        // first-party escape used by DuckDuckGo's Android tracker detector:
        // https://github.com/duckduckgo/Android/blob/4472de82e610b12689dcd2fc1b8421439020af62/app/src/main/java/com/duckduckgo/app/trackerdetection/TrackerDetectorImpl.kt
        if (normalizedPageHost != null &&
            isSameHostOrSubdomain(normalizedRequestHost, normalizedPageHost)
        ) return null
        if (!strictBlocking && isAllowedByFilterException(normalizedRequestHost, normalizedPageHost)) return null
        if (!strictBlocking && isAllowedByFirstPartyFamily(normalizedRequestHost, normalizedPageHost)) return null
        if (isBlockedByFilterPair(normalizedRequestHost, normalizedPageHost)) {
            return blockedHostPairsSource ?: ""
        }

        var candidate = normalizedRequestHost
        while (true) {
            blockedHostSources[candidate]?.let { return it }
            if (candidate in indexedHostRules) return indexedHostRulesSource ?: ""
            if (additionalIndexedHostRules.any { index -> candidate in index }) return ""
            for ((source, index) in taggedIndexedHostRules) {
                if (candidate in index) return source
            }
            val dot = candidate.indexOf('.')
            if (dot < 0) return null
            candidate = candidate.substring(dot + 1)
        }
    }

    private fun isSameHostOrSubdomain(first: String, second: String): Boolean =
        first == second || first.endsWith(".$second") || second.endsWith(".$first")

    private fun isAllowedByFilterException(requestHost: String, pageHost: String?): Boolean {
        var candidate = requestHost
        while (true) {
            val allowedPageHosts = allowedPageHostsByRequestHost[candidate]
            if (allowedPageHosts != null && allowedPageHosts.any { allowedPageHost ->
                    allowedPageHost == "*" ||
                        (pageHost != null && pageHost.matchesHostOrSubdomain(allowedPageHost))
                }
            ) return true

            val dot = candidate.indexOf('.')
            if (dot < 0) return false
            candidate = candidate.substring(dot + 1)
        }
    }

    private fun isBlockedByFilterPair(requestHost: String, pageHost: String?): Boolean {
        if (pageHost == null) return false
        var candidate = requestHost
        while (true) {
            val blockedPageHosts = blockedPageHostsByRequestHost[candidate]
            if (blockedPageHosts != null && blockedPageHosts.any { blockedPageHost ->
                    pageHost.matchesHostOrSubdomain(blockedPageHost)
                }
            ) {
                return true
            }

            val dot = candidate.indexOf('.')
            if (dot < 0) return false
            candidate = candidate.substring(dot + 1)
        }
    }

    private fun isAllowedByFirstPartyFamily(
        requestHost: String,
        pageHost: String?,
    ): Boolean {
        if (pageHost == null) return false
        var candidate = requestHost
        while (true) {
            val allowedPatterns = allowedPageHostPatternsByRequestHost[candidate]
            if (allowedPatterns != null && allowedPatterns.any { pattern ->
                    CosmeticHostPattern.matches(pageHost, pattern)
                }
            ) return true

            val dot = candidate.indexOf('.')
            if (dot < 0) return false
            candidate = candidate.substring(dot + 1)
        }
    }

    private fun String.matchesHostOrSubdomain(ruleHost: String): Boolean =
        this == ruleHost || endsWith(".$ruleHost")

    private fun String.isHostRule(): Boolean =
        isNotEmpty() && all { it.isLetterOrDigit() || it == '.' || it == '-' }

    private companion object {
        val WEB_SCHEMES = setOf("http", "https")
    }
}

internal class SortedHostIndex private constructor(
    private val bytes: ByteArray,
    private val offsets: IntArray,
) {
    val size: Int
        get() = if (offsets.isEmpty()) 0 else offsets.size - 1

    operator fun contains(host: String): Boolean {
        var low = 0
        var high = size - 1
        while (low <= high) {
            val middle = (low + high).ushr(1)
            val comparison = compare(host, middle)
            when {
                comparison < 0 -> high = middle - 1
                comparison > 0 -> low = middle + 1
                else -> return true
            }
        }
        return false
    }

    private fun compare(host: String, index: Int): Int {
        val start = offsets[index]
        val length = offsets[index + 1] - start
        val commonLength = minOf(host.length, length)
        for (offset in 0 until commonLength) {
            val difference = host[offset].code - bytes[start + offset].toUByte().toInt()
            if (difference != 0) return difference
        }
        return host.length - length
    }

    companion object {
        val Empty = SortedHostIndex(ByteArray(0), IntArray(0))

        fun from(bytes: ByteArray): SortedHostIndex {
            var count = 0
            var totalBytes = 0
            var prevStart = -1
            var prevEnd = -1
            forEachRuleLine(bytes) { start, end ->
                require(
                    prevStart < 0 || compareLines(bytes, prevStart, prevEnd, start, end) < 0,
                ) { "Host index must be strictly sorted" }
                prevStart = start
                prevEnd = end
                count++
                totalBytes += end - start
            }
            if (count == 0) return Empty
            val packedBytes = ByteArray(totalBytes)
            val offsets = IntArray(count + 1)
            var index = 0
            var writePos = 0
            forEachRuleLine(bytes) { start, end ->
                val length = end - start
                System.arraycopy(bytes, start, packedBytes, writePos, length)
                writePos += length
                offsets[++index] = writePos
            }
            return SortedHostIndex(packedBytes, offsets)
        }

        private fun compareLines(
            bytes: ByteArray,
            firstStart: Int,
            firstEnd: Int,
            secondStart: Int,
            secondEnd: Int,
        ): Int {
            val firstLength = firstEnd - firstStart
            val secondLength = secondEnd - secondStart
            val commonLength = minOf(firstLength, secondLength)
            for (offset in 0 until commonLength) {
                val difference = bytes[firstStart + offset].toUByte().toInt() -
                    bytes[secondStart + offset].toUByte().toInt()
                if (difference != 0) return difference
            }
            return firstLength - secondLength
        }

        private inline fun forEachRuleLine(
            bytes: ByteArray,
            block: (start: Int, end: Int) -> Unit,
        ) {
            var start = 0
            while (start < bytes.size) {
                var end = start
                while (end < bytes.size && bytes[end] != '\n'.code.toByte()) end++
                val contentEnd = if (end > start && bytes[end - 1] == '\r'.code.toByte()) {
                    end - 1
                } else {
                    end
                }
                if (contentEnd > start && bytes[start] != '#'.code.toByte()) {
                    block(start, contentEnd)
                }
                start = end + 1
            }
        }
    }
}
