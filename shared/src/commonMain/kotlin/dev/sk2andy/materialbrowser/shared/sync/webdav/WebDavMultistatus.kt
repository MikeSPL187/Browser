package dev.sk2andy.materialbrowser.shared.sync.webdav

/** One resource of a `PROPFIND` answer. */
data class WebDavResource(
    /** The last segment of its path, without a trailing `/`. */
    val name: String,
    val etag: String?,
    val isCollection: Boolean,
)

/**
 * Reads the `207 Multi-Status` answer to a `PROPFIND` for the few properties the sync asks for:
 * each response's `href`, `getetag` and whether its `resourcetype` is a collection. Servers pick
 * their own namespace prefixes (`d:`, `D:`, none), so the reader matches local names only. It
 * strips XML comments, unwraps CDATA safely, inspects each `<propstat>` block's `<status>` (accepting
 * HTTP 200 or omitted status and ignoring non-200 propstats such as 404), and extracts the raw
 * last `<href>` segment before UTF-8 percent-decoding. It never resolves entities or a DTD and
 * executes in linear time within [MAX_CHARS] and [MAX_RESOURCES].
 */
object WebDavMultistatus {
    const val MAX_CHARS = 4 * 1024 * 1024
    const val MAX_RESOURCES = 1_000

    /** The properties asked for, as the request body. */
    const val PROPFIND_BODY =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<d:propfind xmlns:d=\"DAV:\"><d:prop><d:resourcetype/><d:getetag/></d:prop></d:propfind>"

    private const val PREFIX = "(?:[A-Za-z_][A-Za-z0-9_.-]{0,32}:)?"
    private val multistatus = Regex("<${PREFIX}multistatus(?:\\s[^<>]*)?/?>")
    private val collection = Regex("<${PREFIX}collection(?:\\s[^<>]*)?/?>")

    /** The resources in [xml]; null when it is not a multistatus answer within the limits. */
    fun parse(xml: String): List<WebDavResource>? {
        if (xml.length > MAX_CHARS || "<!DOCTYPE" in xml || "<!ENTITY" in xml) return null
        val cleaned = stripCommentsAndUnwrapCdata(xml) ?: return null
        if (!multistatus.containsMatchIn(cleaned)) return null
        val resources = ArrayList<WebDavResource>()
        var position = 0
        while (true) {
            val (body, end) = element(cleaned, "response", position) ?: break
            position = end
            if (resources.size == MAX_RESOURCES) return null
            val rawHref = element(body, "href", 0)?.first?.let(::unescape)?.trim() ?: continue
            val rawSegment = rawHref.substringBefore('#').substringBefore('?').trimEnd('/').substringAfterLast('/')
            val decodedName = percentDecodeUtf8(rawSegment) ?: continue
            var etag: String? = null
            var isCollection = false
            var propPos = 0
            while (true) {
                val (propstat, propEnd) = element(body, "propstat", propPos) ?: break
                propPos = propEnd
                val statusText = directPropstatStatus(propstat)
                if (statusText != null && !isOkStatus(statusText)) continue
                val props = extractProps(propstat)
                for (propContent in props) {
                    if (etag == null) {
                        etag = element(propContent, "getetag", 0)?.first?.let(::unescape)?.trim()?.takeIf(String::isNotEmpty)
                    }
                    if (!isCollection && collection.containsMatchIn(propContent)) {
                        isCollection = true
                    }
                }
            }
            resources += WebDavResource(
                name = decodedName,
                etag = etag,
                isCollection = isCollection,
            )
        }
        return resources
    }

    /** Reads `<status>` as a direct child of `<propstat>`, ignoring any `<*:status>` inside `<prop>`. */
    private fun directPropstatStatus(propstat: String): String? {
        val outsideProp = stripElements(propstat, "prop")
        return element(outsideProp, "status", 0)?.first?.let(::unescape)?.trim()
    }

    /** Returns `<prop>` bodies inside [propstat], or `[propstat]` itself if no `<prop>` wrapper exists. */
    private fun extractProps(propstat: String): List<String> {
        val props = ArrayList<String>()
        var pos = 0
        while (true) {
            val (propBody, end) = element(propstat, "prop", pos) ?: break
            props += propBody
            pos = end
        }
        return if (props.isEmpty()) listOf(propstat) else props
    }

    /** Linear-time removal of all [name] elements (including their content) from [text]. */
    private fun stripElements(text: String, name: String): String {
        val first = openTags.getValue(name).find(text, 0) ?: return text
        val out = StringBuilder(text.length)
        var pos = 0
        var openMatch: MatchResult? = first
        while (openMatch != null) {
            out.append(text, pos, openMatch.range.first)
            val matched = element(text, name, openMatch.range.first)
            if (matched == null) {
                out.append(text, openMatch.range.first, text.length)
                return out.toString()
            }
            pos = matched.second
            openMatch = openTags.getValue(name).find(text, pos)
        }
        out.append(text, pos, text.length)
        return out.toString()
    }

    /** Linear-time removal of XML comments and XML-escaped unwrapping of `<![CDATA[...]]>`. */
    private fun stripCommentsAndUnwrapCdata(xml: String): String? {
        val commentStart = xml.indexOf("<!--")
        val cdataStart = xml.indexOf("<![CDATA[")
        if (commentStart < 0 && cdataStart < 0) return xml
        val out = StringBuilder(xml.length)
        var pos = 0
        while (pos < xml.length) {
            val nextComment = xml.indexOf("<!--", pos)
            val nextCdata = xml.indexOf("<![CDATA[", pos)
            val useComment = when {
                nextComment < 0 && nextCdata < 0 -> {
                    out.append(xml, pos, xml.length)
                    break
                }
                nextComment >= 0 && (nextCdata < 0 || nextComment < nextCdata) -> true
                else -> false
            }
            if (useComment) {
                out.append(xml, pos, nextComment)
                val end = xml.indexOf("-->", nextComment + 4)
                if (end < 0) return null
                pos = end + 3
            } else {
                out.append(xml, pos, nextCdata)
                val end = xml.indexOf("]]>", nextCdata + 9)
                if (end < 0) return null
                appendXmlEscaped(out, xml, nextCdata + 9, end)
                pos = end + 3
            }
        }
        return out.toString()
    }

    private fun appendXmlEscaped(out: StringBuilder, source: String, start: Int, end: Int) {
        for (i in start until end) {
            when (val ch = source[i]) {
                '&' -> out.append("&amp;")
                '<' -> out.append("&lt;")
                '>' -> out.append("&gt;")
                else -> out.append(ch)
            }
        }
    }

    /** Accepts HTTP 200 status lines like `HTTP/1.1 200 OK` or `200`. */
    private fun isOkStatus(status: String): Boolean {
        val tokens = status.trim().split(whitespace)
        return when {
            tokens.isEmpty() -> false
            tokens[0].startsWith("HTTP/", ignoreCase = true) -> tokens.size >= 2 && tokens[1] == "200"
            else -> tokens[0] == "200"
        }
    }

    /** Decodes UTF-8 `%XX` escapes in a single path segment; returns null on malformed escapes or control chars. */
    private fun percentDecodeUtf8(segment: String): String? {
        if ('%' !in segment) {
            return if (segment.any { it.isISOControl() }) null else segment
        }
        val out = StringBuilder(segment.length)
        var i = 0
        val byteBuffer = ArrayList<Byte>()
        while (i < segment.length) {
            val ch = segment[i]
            if (ch == '%') {
                if (i + 2 >= segment.length) return null
                val hi = hexDigit(segment[i + 1])
                val lo = hexDigit(segment[i + 2])
                if (hi < 0 || lo < 0) return null
                val b = ((hi shl 4) or lo).toByte()
                byteBuffer.add(b)
                i += 3
            } else {
                if (byteBuffer.isNotEmpty()) {
                    val decoded = decodeUtf8Bytes(byteBuffer) ?: return null
                    out.append(decoded)
                    byteBuffer.clear()
                }
                if (ch.isISOControl()) return null
                out.append(ch)
                i++
            }
        }
        if (byteBuffer.isNotEmpty()) {
            val decoded = decodeUtf8Bytes(byteBuffer) ?: return null
            out.append(decoded)
        }
        return out.toString()
    }

    private fun decodeUtf8Bytes(bytes: List<Byte>): String? {
        val arr = ByteArray(bytes.size) { bytes[it] }
        val decoded = runCatching { arr.decodeToString(throwOnInvalidSequence = true) }.getOrNull() ?: return null
        if (decoded.any { it.isISOControl() }) return null
        return decoded
    }

    private fun hexDigit(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> -1
    }

    /** The content of the first non-self-closing [name] element at or after [from], depth-matched in linear time. */
    private fun element(text: String, name: String, from: Int): Pair<String, Int>? {
        val openRegex = openTags.getValue(name)
        val closeRegex = closeTags.getValue(name)
        val firstOpen = openRegex.find(text, from) ?: return null
        var depth = 1
        var cursor = firstOpen.range.last + 1
        while (depth > 0) {
            val nextClose = closeRegex.find(text, cursor) ?: return null
            val nextOpen = openRegex.find(text, cursor)
            if (nextOpen != null && nextOpen.range.first < nextClose.range.first) {
                depth++
                cursor = nextOpen.range.last + 1
            } else {
                depth--
                if (depth == 0) {
                    return text.substring(firstOpen.range.last + 1, nextClose.range.first) to nextClose.range.last + 1
                }
                cursor = nextClose.range.last + 1
            }
        }
        return null
    }

    private val whitespace = Regex("\\s+")
    private val names = listOf("response", "href", "propstat", "prop", "status", "getetag")
    private val openTags = names.associateWith { Regex("<$PREFIX$it(?:\\s(?:[^<>]*[^<>/])?)?>") }
    private val closeTags = names.associateWith { Regex("</$PREFIX$it\\s*>") }

    private fun unescape(text: String): String = text
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")
}
