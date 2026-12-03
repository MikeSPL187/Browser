package dev.sk2andy.materialbrowser.browser.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DangerousSiteGuardTest {
    private val guard = DangerousSiteGuard { listOf("https://bank.example.ru/cabinet") }

    @Test
    fun `a lookalike of the user's own site is stopped and remembered for the tab`() {
        assertTrue(guard.intercept("tab", "https://bank-exarnple.ru/login"))
        assertEquals(
            BlockedSite("https://bank-exarnple.ru/login", "bank-exarnple.ru", "bank.example.ru"),
            guard.blocked["tab"],
        )
    }

    @Test
    fun `ordinary sites pass and leave nothing behind`() {
        assertFalse(guard.intercept("tab", "https://en.wikipedia.org/"))
        assertNull(guard.blocked["tab"])
    }

    @Test
    fun `open anyway lets the host through for the session, even a non-ASCII one`() {
        assertTrue(guard.intercept("tab", "https://аpple.com/"))
        assertEquals("https://аpple.com/", guard.allow("tab"))
        assertNull(guard.blocked["tab"])
        assertFalse(guard.intercept("tab", "https://аpple.com/id"))
    }

    @Test
    fun `a safe address after the warning takes the warning away`() {
        assertTrue(guard.intercept("tab", "https://paypa1.com/"))

        assertFalse(guard.intercept("tab", "https://en.wikipedia.org/"))

        assertNull(guard.blocked["tab"])
        assertNull(guard.allow("tab"))
    }

    @Test
    fun `a safe address in another tab leaves this tab's warning`() {
        assertTrue(guard.intercept("tab", "https://paypa1.com/"))

        assertFalse(guard.intercept("other", "https://en.wikipedia.org/"))

        assertEquals("paypa1.com", guard.blocked["tab"]?.host)
    }

    @Test
    fun `back to safety returns to the page the tab still shows`() {
        assertTrue(guard.intercept("tab", "https://paypa1.com/", "https://news.example.org/a"))

        assertEquals(BackToSafety.ShowPage("https://news.example.org/a"), guard.backToSafety("tab"))
        assertNull(guard.blocked["tab"])
    }

    @Test
    fun `back to safety closes a tab opened straight onto the stopped site`() {
        assertTrue(guard.intercept("tab", "https://paypa1.com/"))

        assertEquals(BackToSafety.CloseTab, guard.backToSafety("tab"))
        assertNull(guard.backToSafety("tab"))
    }

    @Test
    fun `neither a blank page nor the stopped site itself counts as safety`() {
        assertTrue(guard.intercept("tab", "https://paypa1.com/login", "about:blank"))
        assertEquals(BackToSafety.CloseTab, guard.backToSafety("tab"))

        assertTrue(guard.intercept("tab", "https://paypa1.com/login", "https://www.paypa1.com/"))
        assertEquals(BackToSafety.CloseTab, guard.backToSafety("tab"))
    }

    @Test
    fun `back to safety forgets the warning but not the danger`() {
        assertTrue(guard.intercept("tab", "https://paypa1.com/"))
        guard.dismiss("tab")
        assertNull(guard.blocked["tab"])
        assertTrue(guard.intercept("tab", "https://paypa1.com/"))
    }

    @Test
    fun `a host on the threat list is stopped with no site to point to`() {
        val listed = DangerousSiteGuard(listedHosts = { host -> host == "www.login-bank.top" }) {
            emptyList()
        }

        assertTrue(listed.intercept("tab", "https://www.login-bank.top/sign-in"))
        assertEquals(
            BlockedSite("https://www.login-bank.top/sign-in", "login-bank.top", imitatedHost = null),
            listed.blocked["tab"],
        )
        assertEquals("https://www.login-bank.top/sign-in", listed.allow("tab"))
        assertFalse(listed.intercept("tab", "https://www.login-bank.top/"))
    }

    @Test
    fun `a lookalike on the threat list still names the real site`() {
        val listed = DangerousSiteGuard(listedHosts = { true }) {
            listOf("https://bank.example.ru/")
        }

        assertTrue(listed.intercept("tab", "https://bank-exarnple.ru/"))
        assertEquals("bank.example.ru", listed.blocked["tab"]?.imitatedHost)
    }

    @Test
    fun `check names the danger without remembering it for any tab`() {
        assertEquals(
            BlockedSite("https://paypa1.com/login", "paypa1.com", "paypal.com"),
            guard.check("https://paypa1.com/login"),
        )
        assertNull(guard.check("https://en.wikipedia.org/"))
        assertTrue(guard.blocked.isEmpty())
    }

    @Test
    fun `check follows open anyway like the tab does`() {
        assertTrue(guard.intercept("tab", "https://paypa1.com/"))
        guard.allow("tab")
        assertNull(guard.check("https://paypa1.com/other"))
    }

    @Test
    fun `catches threat and lookalike hosts even when query has brackets or pipes`() {
        val listed = DangerousSiteGuard(listedHosts = { host -> host == "malware.example" }) {
            emptyList()
        }

        assertEquals(
            BlockedSite("https://paypa1.com/?|", "paypa1.com", "paypal.com"),
            guard.check("https://paypa1.com/?|"),
        )
        assertEquals(
            BlockedSite("https://malware.example/?[1]", "malware.example", imitatedHost = null),
            listed.check("https://malware.example/?[1]"),
        )
        assertEquals("apple.com", guard.check("https://аpple.com/?filter[a]=1|2")?.imitatedHost)
    }

    @Test
    fun `checkDownload and isDangerousDownload catch threat hosts and lookalikes without tab state`() {
        val listed = DangerousSiteGuard(listedHosts = { host -> host == "malware.example" }) {
            listOf("https://bank.example.ru/")
        }

        assertEquals(
            BlockedSite("https://malware.example/payload.apk", "malware.example", imitatedHost = null),
            listed.checkDownload("https://malware.example/payload.apk"),
        )
        assertTrue(listed.isDangerousDownload("https://malware.example/payload.apk"))
        assertTrue(listed.isDangerousDownload("https://bank-exarnple.ru/app.exe"))
        assertNull(listed.checkDownload("https://en.wikipedia.org/file.pdf"))
        assertFalse(listed.isDangerousDownload("https://en.wikipedia.org/file.pdf"))
        assertTrue(listed.blocked.isEmpty())
    }

    @Test
    fun `checkDownload and isDangerousDownload respect allow session bypass`() {
        val listed = DangerousSiteGuard(listedHosts = { host -> host == "malware.example" }) {
            emptyList()
        }

        assertTrue(listed.intercept("tab", "https://malware.example/"))
        assertEquals("https://malware.example/", listed.allow("tab"))
        assertNull(listed.checkDownload("https://malware.example/payload.apk"))
        assertFalse(listed.isDangerousDownload("https://malware.example/payload.apk"))
    }

    @Test
    fun `userinfo with at-sign cannot bypass threat host or lookalike checks`() {
        val listed = DangerousSiteGuard(listedHosts = { host -> host == "malware.example" }) {
            emptyList()
        }

        val spoofedLookalike = guard.check("https://apple.com@paypa1.com/login")
        assertEquals(
            BlockedSite("https://apple.com@paypa1.com/login", "paypa1.com", "paypal.com"),
            spoofedLookalike,
        )
        assertTrue(guard.intercept("tab", "https://apple.com@paypa1.com/login"))

        val spoofedThreat = listed.checkDownload("https://user:pass@malware.example/payload.apk")
        assertEquals(
            BlockedSite("https://user:pass@malware.example/payload.apk", "malware.example", imitatedHost = null),
            spoofedThreat,
        )
        assertTrue(listed.isDangerousDownload("https://user@malware.example/payload.apk"))
        assertNull(listed.check("https://malware.example@en.wikipedia.org/"))
    }
}
