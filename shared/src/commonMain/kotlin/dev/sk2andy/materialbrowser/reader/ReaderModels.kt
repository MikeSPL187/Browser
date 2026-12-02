package dev.sk2andy.materialbrowser.reader

import dev.sk2andy.materialbrowser.shared.browser.BrowserUrlRules

enum class ReaderBlockKind { Heading, Paragraph, Quote, ListItem, Code, Figure }

enum class ReaderSpanStyle { Bold, Italic, Code, Link }

data class ReaderInlineSpan(
    val start: Int,
    val end: Int,
    val style: ReaderSpanStyle,
    val url: String? = null,
)

data class ReaderLink(
    val label: String,
    val url: String,
)

data class ReaderBlock(
    val kind: ReaderBlockKind,
    val text: String,
    val level: Int = 0,
    val links: List<ReaderLink> = emptyList(),
    val spans: List<ReaderInlineSpan> = emptyList(),
    val imageUrl: String? = null,
    val imageCaption: String? = null,
)

data class ReaderDocument(
    val title: String,
    val sourceUrl: String,
    val siteName: String,
    val blocks: List<ReaderBlock>,
    val byline: String? = null,
    val lang: String? = null,
) {
    val speechText: String
        get() = buildString {
            append(title)
            blocks.forEach { block ->
                val spoken = block.text.ifBlank { block.imageCaption.orEmpty() }
                if (spoken.isNotBlank()) {
                    append("\n\n")
                    append(spoken)
                }
            }
        }
}

data class ReaderExtractionPayload(
    val title: String?,
    val sourceUrl: String?,
    val siteName: String?,
    val blocks: List<ReaderExtractionBlock>,
    val byline: String? = null,
    val lang: String? = null,
)

data class ReaderExtractionSpan(
    val start: Int,
    val end: Int,
    val style: String?,
    val url: String? = null,
)

data class ReaderExtractionBlock(
    val kind: String?,
    val text: String?,
    val level: Int = 0,
    val links: List<ReaderExtractionLink> = emptyList(),
    val spans: List<ReaderExtractionSpan> = emptyList(),
    val imageUrl: String? = null,
    val imageCaption: String? = null,
)

data class ReaderExtractionLink(
    val label: String?,
    val url: String?,
)

sealed interface ReaderExtractionResult {
    data class Success(val document: ReaderDocument) : ReaderExtractionResult
    data class Failure(val reason: ReaderExtractionFailure) : ReaderExtractionResult
}

enum class ReaderExtractionFailure { UnsupportedPage, EmptyArticle, InvalidResponse }

object ReaderExtractionContract {
    const val MAX_BLOCKS = 600
    const val MAX_BLOCK_CHARS = 12_000
    const val MAX_TOTAL_CHARS = 500_000
    private const val MAX_TITLE_CHARS = 500
    private const val MAX_BYLINE_CHARS = 200
    private const val MAX_LANG_CHARS = 35
    private const val MAX_CAPTION_CHARS = 600
    private const val MAX_LINKS_PER_BLOCK = 40
    private const val MAX_SPANS_PER_BLOCK = 200
    private const val MAX_TOTAL_LINKS = 500
    private val LANG_TAG_REGEX = Regex("^[A-Za-z]{2,8}(?:-[A-Za-z0-9]{1,8})*$")

    fun sanitize(payload: ReaderExtractionPayload): ReaderExtractionResult {
        val sourceUrl = safeHttpUrl(payload.sourceUrl)
            ?: return ReaderExtractionResult.Failure(ReaderExtractionFailure.UnsupportedPage)
        var remainingChars = MAX_TOTAL_CHARS
        var remainingLinks = MAX_TOTAL_LINKS
        val blocks = buildList {
            payload.blocks.take(MAX_BLOCKS).forEach { raw ->
                if (remainingChars <= 0) return@forEach
                val kind = when (raw.kind?.lowercase()) {
                    "heading" -> ReaderBlockKind.Heading
                    "quote" -> ReaderBlockKind.Quote
                    "listitem" -> ReaderBlockKind.ListItem
                    "code" -> ReaderBlockKind.Code
                    "figure" -> ReaderBlockKind.Figure
                    else -> ReaderBlockKind.Paragraph
                }
                val maxChars = minOf(MAX_BLOCK_CHARS, remainingChars)
                val text = if (kind == ReaderBlockKind.Code) normalizeCode(raw.text, maxChars) else normalize(raw.text, maxChars)
                val imageUrl = safeHttpUrl(raw.imageUrl)
                val imageCaption = normalize(raw.imageCaption, minOf(MAX_CAPTION_CHARS, maxChars)).ifEmpty { null }
                if (kind == ReaderBlockKind.Figure) {
                    if (imageUrl == null && text.isEmpty() && imageCaption == null) return@forEach
                } else if (text.isEmpty()) {
                    return@forEach
                }
                val links = raw.links.take(minOf(MAX_LINKS_PER_BLOCK, remainingLinks)).mapNotNull { link ->
                    val url = safeHttpUrl(link.url) ?: return@mapNotNull null
                    val label = normalize(link.label, 300).ifEmpty { url }
                    ReaderLink(label = label, url = url)
                }.distinctBy(ReaderLink::url)
                remainingLinks -= links.size
                val spans = if (kind == ReaderBlockKind.Code || text.isEmpty()) {
                    emptyList()
                } else {
                    raw.spans.take(MAX_SPANS_PER_BLOCK).mapNotNull { span ->
                        sanitizeSpan(span, text.length)
                    }
                }
                add(
                    ReaderBlock(
                        kind = kind,
                        text = text,
                        level = if (kind == ReaderBlockKind.Heading) raw.level.coerceIn(1, 6) else 0,
                        links = links,
                        spans = spans,
                        imageUrl = imageUrl,
                        imageCaption = imageCaption,
                    ),
                )
                remainingChars -= maxOf(text.length, imageCaption?.length ?: 0)
            }
        }
        val readableChars = blocks.sumOf { block ->
            block.text.length + if (block.text.isEmpty()) (block.imageCaption?.length ?: 0) else 0
        }
        if (blocks.isEmpty() || readableChars < 80) {
            return ReaderExtractionResult.Failure(ReaderExtractionFailure.EmptyArticle)
        }
        val host = sourceUrl
            .substringAfter("://")
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .let { authority ->
                if (authority.startsWith('[')) {
                    authority.substringBefore(']').plus(']')
                } else {
                    authority.substringBefore(':')
                }
            }
            .removePrefix("www.")
        val byline = normalize(payload.byline, MAX_BYLINE_CHARS).ifEmpty { null }
        val lang = sanitizeLang(payload.lang)
        return ReaderExtractionResult.Success(
            ReaderDocument(
                title = normalize(payload.title, MAX_TITLE_CHARS).ifEmpty {
                    blocks.firstOrNull { it.kind == ReaderBlockKind.Heading }?.text
                        ?: host
                },
                sourceUrl = sourceUrl,
                siteName = normalize(payload.siteName, 200).ifEmpty { host },
                blocks = blocks,
                byline = byline,
                lang = lang,
            ),
        )
    }

    fun sanitizeLang(value: String?): String? {
        val candidate = value?.trim()?.replace('_', '-')?.take(MAX_LANG_CHARS) ?: return null
        return candidate.takeIf { LANG_TAG_REGEX.matches(it) }
    }

    private fun sanitizeSpan(span: ReaderExtractionSpan, textLength: Int): ReaderInlineSpan? {
        val style = when (span.style?.lowercase()) {
            "strong", "bold" -> ReaderSpanStyle.Bold
            "em", "italic" -> ReaderSpanStyle.Italic
            "code" -> ReaderSpanStyle.Code
            "link", "a" -> ReaderSpanStyle.Link
            else -> return null
        }
        val start = span.start.coerceIn(0, textLength)
        val end = span.end.coerceIn(0, textLength)
        if (start >= end) return null
        val url = if (style == ReaderSpanStyle.Link) safeHttpUrl(span.url) ?: return null else null
        return ReaderInlineSpan(start = start, end = end, style = style, url = url)
    }

    fun safeHttpUrl(value: String?): String? {
        val candidate = value?.trim()?.takeIf { it.length <= 2_048 } ?: return null
        return candidate.takeIf { BrowserUrlRules.normalizeHttpUrl(candidate) != null }
    }

    /** A listing keeps its lines and indentation: only control characters, tabs and trailing spaces change. */
    private fun normalizeCode(value: String?, maxChars: Int): String = value.orEmpty()
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .replace("\t", "    ")
        .replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]"), " ")
        .replace(Regex("[ \\f]+\n"), "\n")
        .replace(Regex("\n{3,}"), "\n\n")
        .trim('\n')
        .trimEnd()
        .take(maxChars)
        .trimEnd()

    private fun normalize(value: String?, maxChars: Int): String = value.orEmpty()
        .replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]"), " ")
        .replace(Regex("[ \\t\\x0B\\f\\r]+"), " ")
        .replace(Regex(" *\\n+ *"), "\n")
        .trim()
        .take(maxChars)
        .trim()
}
