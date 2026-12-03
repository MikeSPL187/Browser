package dev.sk2andy.materialbrowser.browser.gecko

import dev.sk2andy.materialbrowser.browser.HttpsOnlyMode
import java.nio.charset.StandardCharsets
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mozilla.geckoview.GeckoRuntimeSettings

class GeckoHttpsOnlyErrorPageTest {
    private val strings = GeckoHttpsOnlyErrorPage.Strings(
        languageTag = "en",
        title = "Secure site not available",
        body = "Vola could not reach ${GeckoHttpsOnlyErrorPage.HOST_MARKER} over HTTPS.",
        advice = "Others can read what you send.",
        continueLabel = "Continue to HTTP site",
        backLabel = "Go back",
    )

    @Test
    fun `modes map to GeckoView HTTPS-only levels`() {
        assertEquals(
            GeckoRuntimeSettings.HTTPS_ONLY,
            GeckoHttpsOnlyRules.allowInsecureConnections(HttpsOnlyMode.Always),
        )
        assertEquals(
            GeckoRuntimeSettings.HTTPS_ONLY_PRIVATE,
            GeckoHttpsOnlyRules.allowInsecureConnections(HttpsOnlyMode.PrivateTabs),
        )
        assertEquals(
            GeckoRuntimeSettings.ALLOW_ALL,
            GeckoHttpsOnlyRules.allowInsecureConnections(HttpsOnlyMode.Off),
        )
    }

    @Test
    fun `host and strings cannot inject markup`() {
        val html = GeckoHttpsOnlyErrorPage.htmlV5(
            strings.copy(title = "<b>\"title\"</b>"),
            host = "evil.example\"><script>alert(1)</script>",
        )

        assertFalse(html.contains("<script>alert(1)</script>"))
        // The page has a <b> of its own (the card's heading); the title's must not get through.
        assertFalse(html.contains("<b>\"title\"</b>"))
        assertTrue(html.contains("evil.example&quot;&gt;&lt;script&gt;alert(1)&lt;/script&gt;"))
        assertTrue(html.contains("&lt;b&gt;&quot;title&quot;&lt;/b&gt;"))
    }

    @Test
    fun `the v5 page names the site in the exception and keeps both actions`() {
        val html = GeckoHttpsOnlyErrorPage.htmlV5(
            strings.copy(
                adviceTitle = "Fine to read",
                exceptionNote = "Only for ${GeckoHttpsOnlyErrorPage.HOST_MARKER}.",
            ),
            host = "old-forum.example",
        )

        assertTrue(html.contains("<p class=\"note\">Only for <strong>old-forum.example</strong>.</p>"))
        assertTrue(html.contains("<b>Fine to read</b>"))
        assertTrue(html.contains("id=\"back\" class=\"primary\">Go back</button>"))
        assertTrue(html.contains("id=\"continue\" class=\"plate\">Continue to HTTP site</button>"))
        assertTrue(html.contains("document.reloadWithHttpsOnlyException()"))
        assertFalse(html.contains("back.hidden = true"))
        assertTrue(html.contains("window.close()"))
        assertFalse(html.contains("<script>alert"))
    }

    @Test
    fun `the v5 page takes the v5 roles in both themes`() {
        val (light, dark) = GeckoHttpsOnlyErrorPage.defaultPalettesV5
        val html = GeckoHttpsOnlyErrorPage.htmlV5(strings, host = "a.b")

        assertEquals("#F4F4F6FF", light.background)
        assertEquals("#1C1C1EFF", dark.background)
        assertTrue(html.contains(":root { --bg: #F4F4F6FF;"))
        assertTrue(html.contains("@media (prefers-color-scheme: dark) { :root { --bg: #1C1C1EFF;"))
    }

    @Test
    fun `escape covers every HTML special character`() {
        assertEquals("&amp;&lt;&gt;&quot;&#39;", GeckoHttpsOnlyErrorPage.escape("&<>\"'"))
    }

    @Test
    fun `display host comes from the failed URI`() {
        assertEquals("example.com", GeckoHttpsOnlyErrorPage.displayHost("http://example.com/a?b"))
        assertEquals(
            "xn--e1afmkfd.xn--p1ai",
            GeckoHttpsOnlyErrorPage.displayHost("http://xn--e1afmkfd.xn--p1ai/"),
        )
        assertEquals("not a uri", GeckoHttpsOnlyErrorPage.displayHost("not a uri"))
        assertEquals("", GeckoHttpsOnlyErrorPage.displayHost(null))
        assertTrue(GeckoHttpsOnlyErrorPage.displayHost("http://аррӏе.com/login").startsWith("xn--"))
        assertEquals("evil.com", GeckoHttpsOnlyErrorPage.displayHost("https://google.com@evil.com/login"))
    }

    @Test
    fun `data URI carries the page as UTF-8`() {
        val html = GeckoHttpsOnlyErrorPage.htmlV5(strings.copy(title = "Защищённая версия"), "a.b")
        val uri = GeckoHttpsOnlyErrorPage.dataUri(html)
        val prefix = "data:text/html;charset=utf-8;base64,"

        assertTrue(uri.startsWith(prefix))
        assertEquals(
            html,
            String(Base64.getDecoder().decode(uri.removePrefix(prefix)), StandardCharsets.UTF_8),
        )
    }

    @Test
    fun `v5 HTML sets dir attribute from locale language tag`() {
        assertEquals("ltr", GeckoHttpsOnlyErrorPage.htmlDirection("en-US"))
        assertEquals("ltr", GeckoHttpsOnlyErrorPage.htmlDirection("ru"))
        assertEquals("rtl", GeckoHttpsOnlyErrorPage.htmlDirection("ar"))
        assertEquals("rtl", GeckoHttpsOnlyErrorPage.htmlDirection("he-IL"))
        assertEquals("rtl", GeckoHttpsOnlyErrorPage.htmlDirection("fa-IR"))
        assertEquals("rtl", GeckoHttpsOnlyErrorPage.htmlDirection("ku-Arab"))

        val rtlHtml = GeckoHttpsOnlyErrorPage.htmlV5(strings.copy(languageTag = "he"), host = "a.b")
        val ltrHtml = GeckoHttpsOnlyErrorPage.htmlV5(strings.copy(languageTag = "en"), host = "a.b")
        assertTrue(rtlHtml.contains("<html lang=\"he\" dir=\"rtl\">"))
        assertTrue(ltrHtml.contains("<html lang=\"en\" dir=\"ltr\">"))
    }
}
