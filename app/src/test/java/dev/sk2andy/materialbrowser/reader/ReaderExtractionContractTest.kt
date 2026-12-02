package dev.sk2andy.materialbrowser.reader

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderExtractionContractTest {
    @Test
    fun `sanitization keeps semantic blocks and only safe links`() {
        val result = ReaderExtractionContract.sanitize(
            ReaderExtractionPayload(
                title = "  Example\u0000 story  ",
                sourceUrl = "https://news.example/story",
                siteName = "Example News",
                blocks = listOf(
                    ReaderExtractionBlock("heading", "A meaningful heading", 2),
                    ReaderExtractionBlock(
                        "paragraph",
                        "A long readable paragraph with enough useful article text to satisfy the extraction contract and remain pleasant to read.",
                        links = listOf(
                            ReaderExtractionLink("Background", "https://docs.example/context"),
                            ReaderExtractionLink("Attack", "javascript:alert(1)"),
                            ReaderExtractionLink("Credentials", "https://user:secret@docs.example/"),
                        ),
                    ),
                ),
            ),
        ) as ReaderExtractionResult.Success

        assertEquals("Example story", result.document.title)
        assertEquals(ReaderBlockKind.Heading, result.document.blocks.first().kind)
        assertEquals(2, result.document.blocks.first().level)
        assertEquals(
            listOf(ReaderLink("Background", "https://docs.example/context")),
            result.document.blocks.last().links,
        )
    }

    @Test
    fun `a listing keeps its lines and indentation, other blocks fold their spaces`() {
        val result = ReaderExtractionContract.sanitize(
            ReaderExtractionPayload(
                title = "Code",
                sourceUrl = "https://docs.example/code",
                siteName = null,
                blocks = listOf(
                    ReaderExtractionBlock(
                        "paragraph",
                        "A paragraph   that explains the listing below, long enough to count as an article.",
                    ),
                    ReaderExtractionBlock("code", "\nfun main() {\r\n\tprintln(1)   \n\n\n\n}\n"),
                ),
            ),
        ) as ReaderExtractionResult.Success

        assertEquals(
            "A paragraph that explains the listing below, long enough to count as an article.",
            result.document.blocks.first().text,
        )
        assertEquals(ReaderBlockKind.Code, result.document.blocks.last().kind)
        assertEquals("fun main() {\n    println(1)\n\n}", result.document.blocks.last().text)
    }

    @Test
    fun `non-http source and thin content are rejected`() {
        val unsafe = ReaderExtractionContract.sanitize(
            ReaderExtractionPayload("Title", "file:///private/page", null, emptyList()),
        )
        val thin = ReaderExtractionContract.sanitize(
            ReaderExtractionPayload(
                "Title",
                "https://example.com",
                null,
                listOf(ReaderExtractionBlock("paragraph", "Too short")),
            ),
        )

        assertEquals(
            ReaderExtractionResult.Failure(ReaderExtractionFailure.UnsupportedPage),
            unsafe,
        )
        assertEquals(
            ReaderExtractionResult.Failure(ReaderExtractionFailure.EmptyArticle),
            thin,
        )
    }

    @Test
    fun `webview string result decodes to the raw json object the port returns`() {
        val payload = JSONObject()
            .put("title", "Example \"quoted\" story")
            .put("sourceUrl", "https://news.example/story")
            .put("siteName", "Example News")
            .put(
                "blocks",
                JSONArray().put(
                    JSONObject()
                        .put("kind", "paragraph")
                        .put(
                            "text",
                            "A long readable paragraph with enough useful article text " +
                                "to satisfy the extraction contract and stay pleasant.",
                        )
                        .put("level", 0)
                        .put("links", JSONArray()),
                ),
            )
            .toString()
        // evaluateJavascript hands back the script's JSON.stringify result JSON-encoded again.
        val webViewResult = JSONObject.quote(payload)

        val raw = ReaderExtractionParser.decodeJavascriptString(webViewResult)

        assertEquals(payload, raw)
        val success = ReaderExtractionParser.parseJson(raw) as ReaderExtractionResult.Success
        assertEquals("Example \"quoted\" story", success.document.title)
        assertEquals(
            ReaderExtractionResult.Failure(ReaderExtractionFailure.InvalidResponse),
            ReaderExtractionParser.parseJson(webViewResult),
        )
        assertNull(ReaderExtractionParser.decodeJavascriptString(null))
        assertNull(ReaderExtractionParser.decodeJavascriptString("null"))
    }

    @Test
    fun `extraction script clones page and returns plain json without html execution`() {
        val script = ReaderExtractionScript.javascript

        assertTrue(script.contains("cloneNode(true)"))
        assertTrue(script.contains("script,style,noscript"))
        assertTrue(script.contains("JSON.stringify"))
        assertTrue(script.contains("totalChars >= 500000"))
        assertTrue(script.contains("500 - totalLinks"))
        assertTrue(script.contains("hasVisibleContent"))
        assertTrue(script.contains("visibleText"))
        assertTrue(script.contains("gt-nvframe"))
        // Nested blocks are emitted once; DOM behavior is covered by scripts/reader_extraction.test.mjs.
        assertTrue(script.contains("if (!isOwnBlock(node)) return;"))
        assertTrue(script.contains("item.querySelectorAll('ul,ol').forEach(list => list.remove())"))
        assertTrue(script.contains("replace(/[\\u0000-\\u001f\\u007f]+/g"))
        assertTrue(script.contains("replace(/\\s+/g"))
        assertFalse(script.contains("\\\\u0000"))
        assertFalse(script.contains("\\\\s+"))
        assertFalse(script.contains("innerHTML"))
        assertFalse(script.contains("document.write"))
        assertTrue(script.contains("scoreNode"))
        assertTrue(script.contains("extractInline"))
        assertTrue(script.contains("imageCaption"))
        assertTrue(script.contains("byline"))
    }

    @Test
    fun `sanitization preserves structured inline spans, figures, byline and lang while dropping unsafe urls`() {
        val text = "Read bold, italic, code, and safe link or unsafe link in a sufficiently long article paragraph for reader extraction."
        val result = ReaderExtractionContract.sanitize(
            ReaderExtractionPayload(
                title = "Rich Article",
                sourceUrl = "https://news.example/rich",
                siteName = "News",
                byline = "  Ada Lovelace  ",
                lang = "en_US",
                blocks = listOf(
                    ReaderExtractionBlock(
                        kind = "paragraph",
                        text = text,
                        spans = listOf(
                            ReaderExtractionSpan(5, 9, "bold"),
                            ReaderExtractionSpan(11, 17, "italic"),
                            ReaderExtractionSpan(19, 23, "code"),
                            ReaderExtractionSpan(29, 38, "link", "https://docs.example/safe"),
                            ReaderExtractionSpan(42, 53, "link", "javascript:alert(1)"),
                        ),
                    ),
                    ReaderExtractionBlock(
                        kind = "figure",
                        text = "Morning fog",
                        imageUrl = "https://cdn.example/fog.jpg",
                        imageCaption = "Morning fog over the valley",
                    ),
                    ReaderExtractionBlock(
                        kind = "figure",
                        text = "",
                        imageUrl = "javascript:alert(2)",
                        imageCaption = null,
                    ),
                ),
            ),
        ) as ReaderExtractionResult.Success

        assertEquals("Ada Lovelace", result.document.byline)
        assertEquals("en-US", result.document.lang)
        assertEquals(2, result.document.blocks.size)
        assertEquals(
            listOf(
                ReaderInlineSpan(5, 9, ReaderSpanStyle.Bold),
                ReaderInlineSpan(11, 17, ReaderSpanStyle.Italic),
                ReaderInlineSpan(19, 23, ReaderSpanStyle.Code),
                ReaderInlineSpan(29, 38, ReaderSpanStyle.Link, "https://docs.example/safe"),
            ),
            result.document.blocks[0].spans,
        )
        val figure = result.document.blocks[1]
        assertEquals(ReaderBlockKind.Figure, figure.kind)
        assertEquals("https://cdn.example/fog.jpg", figure.imageUrl)
        assertEquals("Morning fog over the valley", figure.imageCaption)
    }
}
