package dev.sk2andy.materialbrowser.browser.safety

import java.net.IDN
import org.junit.Assert.assertEquals
import org.junit.Test

class IdnDisplayRulesTest {
    private fun ascii(host: String) = IDN.toASCII(host, IDN.ALLOW_UNASSIGNED).lowercase()

    @Test
    fun `plain names stay as they are`() {
        assertEquals("example.com", IdnDisplayRules.displayHost("example.com"))
        assertEquals("[::1]", IdnDisplayRules.displayHost("[::1]"))
        assertEquals("", IdnDisplayRules.displayHost(""))
    }

    @Test
    fun `a name in one script reads in its letters, whichever spelling the engine gives`() {
        assertEquals("пример.рф", IdnDisplayRules.displayHost(ascii("пример.рф")))
        assertEquals("пример.рф", IdnDisplayRules.displayHost("пример.рф"))
        assertEquals("münchen.de", IdnDisplayRules.displayHost(ascii("münchen.de")))
        assertEquals("例え.jp", IdnDisplayRules.displayHost(ascii("例え.jp")))
        assertEquals("яндекс.рф", IdnDisplayRules.displayHost("яндекс.рф"))
    }

    @Test
    fun `a Cyrillic name made of Latin look-alikes stays in punycode under a Latin domain`() {
        val apple = "аррӏе.com"
        assertEquals(ascii(apple), IdnDisplayRules.displayHost(apple))
        assertEquals(ascii(apple), IdnDisplayRules.displayHost(ascii(apple)))
        assertEquals(ascii("сосо.com"), IdnDisplayRules.displayHost("сосо.com"))
    }

    @Test
    fun `the same letters under a Cyrillic domain are an ordinary Russian name`() {
        assertEquals("сосо.рф", IdnDisplayRules.displayHost("сосо.рф"))
    }

    @Test
    fun `scripts mixed in one label stay in punycode`() {
        val mixed = "pаypal.com" // Cyrillic а
        assertEquals(ascii(mixed), IdnDisplayRules.displayHost(mixed))
        assertEquals(ascii("gοοgle.com"), IdnDisplayRules.displayHost("gοοgle.com")) // Greek ο
    }

    @Test
    fun `labels in different scripts are each judged alone`() {
        assertEquals("почта.example.com", IdnDisplayRules.displayHost("почта.example.com"))
    }

    @Test
    fun `symbols that look like separators stay in punycode`() {
        val slash = "example.com⁄login.evil.com" // fraction slash
        assertEquals(ascii(slash), IdnDisplayRules.displayHost(slash))
    }

    @Test
    fun `a broken punycode label is shown as given`() {
        assertEquals("xn--zz.com", IdnDisplayRules.displayHost("xn--zz.com"))
    }

    @Test
    fun `combining marks, invisible Mn marks, and uppercase Unicode cannot bypass punycode fallback`() {
        // Combining diacritics on Cyrillic Latin look-alikes under a Latin TLD must stay punycode.
        val dottedSos = "со\u0307с.com"
        assertEquals(ascii(dottedSos), IdnDisplayRules.displayHost(dottedSos))
        val acuteApple = "а\u0301ррӏе.com"
        assertEquals(ascii(acuteApple), IdnDisplayRules.displayHost(acuteApple))
        val dottedI = "і\u0307.com"
        assertEquals(ascii(dottedI), IdnDisplayRules.displayHost(dottedI))

        // Invisible Mn marks (CGJ U+034F, Variation Selector U+FE00) must never render as raw Unicode.
        val cgjApple = "аррӏе\u034f.com"
        assertEquals(ascii(cgjApple), IdnDisplayRules.displayHost(cgjApple))
        val vsCyrillic = "пример\ufe00.рф"
        assertEquals(ascii(vsCyrillic), IdnDisplayRules.displayHost(vsCyrillic))

        // Raw uppercase Cyrillic look-alikes under .com must also fall back to punycode.
        val upperApple = "АРРӏЕ.com"
        assertEquals(ascii(upperApple), IdnDisplayRules.displayHost(upperApple))
        val upperSoso = "СОСО.com"
        assertEquals(ascii(upperSoso), IdnDisplayRules.displayHost(upperSoso))

        // Unattached leading combining mark and stacked combining marks are rejected.
        val leadingMark = "\u0301пример.рф"
        assertEquals(ascii(leadingMark), IdnDisplayRules.displayHost(leadingMark))
        val stackedMarks = "п\u0301\u0302\u0303ример.рф"
        assertEquals(ascii(stackedMarks), IdnDisplayRules.displayHost(stackedMarks))

        // Legitimate decomposed Cyrillic (ё, й) under a Cyrillic TLD remains readable.
        assertEquals("е\u0308ж.рф", IdnDisplayRules.displayHost("е\u0308ж.рф"))
        assertEquals("мои\u0306.рф", IdnDisplayRules.displayHost("мои\u0306.рф"))
    }
}
