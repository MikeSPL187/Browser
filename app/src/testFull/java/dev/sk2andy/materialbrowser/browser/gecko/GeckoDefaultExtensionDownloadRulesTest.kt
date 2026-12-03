package dev.sk2andy.materialbrowser.browser.gecko

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GeckoDefaultExtensionDownloadRulesTest {
    @Test
    fun `pinned AMO file URL is accepted`() {
        GeckoDefaultExtensionDownloadRules.requirePinnedAmoUrl(
            "https://addons.mozilla.org/firefox/downloads/file/4637154/cookies-1.1.9.xpi",
        )
    }

    @Test
    fun `redirect policy rejects mutable or foreign URLs`() {
        listOf(
            "http://addons.mozilla.org/firefox/downloads/file/1/addon.xpi",
            "https://example.com/firefox/downloads/file/1/addon.xpi",
            "https://user@addons.mozilla.org/firefox/downloads/file/1/addon.xpi",
            "https://addons.mozilla.org:444/firefox/downloads/file/1/addon.xpi",
            "https://addons.mozilla.org/firefox/downloads/latest/addon.xpi",
            "https://addons.mozilla.org/firefox/downloads/file/1/addon.xpi?next=2",
            "https://addons.mozilla.org/firefox/downloads/file/1/addon.xpi#fragment",
        ).forEach { url ->
            assertThrows(IllegalStateException::class.java) {
                GeckoDefaultExtensionDownloadRules.requirePinnedAmoUrl(url)
            }
        }
    }

    @Test
    fun `download body is copied only when size and hash match`() {
        val body = "signed-xpi".encodeToByteArray()
        val output = ByteArrayOutputStream()

        GeckoDefaultExtensionDownloadRules.copyAndVerify(
            input = ByteArrayInputStream(body),
            output = output,
            expectedSize = body.size.toLong(),
            expectedSha256 = body.sha256(),
        )

        assertArrayEquals(body, output.toByteArray())
    }

    @Test
    fun `download body rejects oversize short and hash mismatch`() {
        val body = "signed-xpi".encodeToByteArray()
        listOf(
            (body.size - 1).toLong() to body.sha256(),
            (body.size + 1).toLong() to body.sha256(),
            body.size.toLong() to "0".repeat(64),
        ).forEach { (size, hash) ->
            assertThrows(IllegalStateException::class.java) {
                GeckoDefaultExtensionDownloadRules.copyAndVerify(
                    input = ByteArrayInputStream(body),
                    output = ByteArrayOutputStream(),
                    expectedSize = size,
                    expectedSha256 = hash,
                )
            }
        }
    }

    private fun ByteArray.sha256(): String =
        MessageDigest.getInstance("SHA-256").digest(this)
            .joinToString(separator = "") { byte -> "%02x".format(byte) }

    @Test
    fun `pinned redirect resolver validates each hop before following`() {
        val current = "https://addons.mozilla.org/firefox/downloads/file/1/addon.xpi"
        assertEquals(
            "https://addons.mozilla.org/firefox/downloads/file/2/addon-2.xpi",
            GeckoDefaultExtensionDownloadRules.resolvePinnedRedirect(
                currentUrl = current,
                location = "/firefox/downloads/file/2/addon-2.xpi",
            ),
        )
        assertThrows(IllegalStateException::class.java) {
            GeckoDefaultExtensionDownloadRules.resolvePinnedRedirect(
                currentUrl = current,
                location = "https://evil.example/firefox/downloads/file/2/addon.xpi",
            )
        }
        assertThrows(IllegalStateException::class.java) {
            GeckoDefaultExtensionDownloadRules.resolvePinnedRedirect(
                currentUrl = current,
                location = null,
            )
        }
        assertTrue(GeckoDefaultExtensionDownloadRules.isRedirectStatus(302))
        assertTrue(GeckoDefaultExtensionDownloadRules.isRedirectStatus(307))
        assertFalse(GeckoDefaultExtensionDownloadRules.isRedirectStatus(200))
    }

    @Test
    fun `matchesPendingInstall accepts exact, blank, and staged local locations while rejecting remote, mismatched, or concurrent user installs`() {
        val bundledUri =
            "resource://android/assets/gecko_default_extensions/i_still_dont_care_about_cookies-1.1.9.xpi"
        assertTrue(
            GeckoDefaultExtensionDownloadRules.matchesPendingInstall(
                expectedId = "uBlock0@raymondhill.net",
                expectedVersion = "1.60.0",
                expectedInstallUri = "file:/data/cache/default-extension-1.xpi",
                actualId = "uBlock0@raymondhill.net",
                actualVersion = "1.60.0",
                actualLocation = "file:///data/cache/default-extension-1.xpi",
                userInstallsInFlight = 0,
            ),
        )
        assertTrue(
            GeckoDefaultExtensionDownloadRules.matchesPendingInstall(
                expectedId = "idcac-pub@guus.ninja",
                expectedVersion = "1.1.9",
                expectedInstallUri = bundledUri,
                actualId = "idcac-pub@guus.ninja",
                actualVersion = "1.1.9",
                actualLocation = "",
                userInstallsInFlight = 0,
            ),
        )
        assertTrue(
            GeckoDefaultExtensionDownloadRules.matchesPendingInstall(
                expectedId = "idcac-pub@guus.ninja",
                expectedVersion = "1.1.9",
                expectedInstallUri = bundledUri,
                actualId = "idcac-pub@guus.ninja",
                actualVersion = "1.1.9",
                actualLocation = null,
                userInstallsInFlight = 0,
            ),
        )
        assertTrue(
            GeckoDefaultExtensionDownloadRules.matchesPendingInstall(
                expectedId = "idcac-pub@guus.ninja",
                expectedVersion = "1.1.9",
                expectedInstallUri = bundledUri,
                actualId = "idcac-pub@guus.ninja",
                actualVersion = "1.1.9",
                actualLocation = "jar:file:///data/user/0/dev.sk2andy.materialbrowser/cache/tmp-1234.xpi!/",
                userInstallsInFlight = 0,
            ),
        )
        assertTrue(
            GeckoDefaultExtensionDownloadRules.matchesPendingInstall(
                expectedId = "idcac-pub@guus.ninja",
                expectedVersion = "1.1.9",
                expectedInstallUri = bundledUri,
                actualId = "idcac-pub@guus.ninja",
                actualVersion = "1.1.9",
                actualLocation = "jar:file:///data/app/~~abc/dev.sk2andy.materialbrowser/base.apk!/assets/gecko_default_extensions/i_still_dont_care_about_cookies-1.1.9.xpi",
                userInstallsInFlight = 0,
            ),
        )
        assertTrue(
            GeckoDefaultExtensionDownloadRules.matchesPendingInstall(
                expectedId = "idcac-pub@guus.ninja",
                expectedVersion = "1.1.9",
                expectedInstallUri = bundledUri,
                actualId = "idcac-pub@guus.ninja",
                actualVersion = "1.1.9",
                actualLocation = bundledUri,
                userInstallsInFlight = 0,
            ),
        )
        assertFalse(
            GeckoDefaultExtensionDownloadRules.matchesPendingInstall(
                expectedId = "uBlock0@raymondhill.net",
                expectedVersion = "1.60.0",
                expectedInstallUri = "file:/data/cache/default-extension-1.xpi",
                actualId = "uBlock0@raymondhill.net",
                actualVersion = "1.60.0",
                actualLocation = "https://addons.mozilla.org/firefox/downloads/file/1/ublock.xpi",
                userInstallsInFlight = 0,
            ),
        )
        assertFalse(
            GeckoDefaultExtensionDownloadRules.matchesPendingInstall(
                expectedId = "idcac-pub@guus.ninja",
                expectedVersion = "1.1.9",
                expectedInstallUri = bundledUri,
                actualId = "idcac-pub@guus.ninja",
                actualVersion = "1.1.9",
                actualLocation = "http://evil.example/idcac.xpi",
                userInstallsInFlight = 0,
            ),
        )
        assertFalse(
            GeckoDefaultExtensionDownloadRules.matchesPendingInstall(
                expectedId = "idcac-pub@guus.ninja",
                expectedVersion = "1.1.9",
                expectedInstallUri = bundledUri,
                actualId = "idcac-pub@guus.ninja",
                actualVersion = "1.1.9",
                actualLocation = "jar:https://evil.example/idcac.xpi!/",
                userInstallsInFlight = 0,
            ),
        )
        assertFalse(
            GeckoDefaultExtensionDownloadRules.matchesPendingInstall(
                expectedId = "idcac-pub@guus.ninja",
                expectedVersion = "1.1.9",
                expectedInstallUri = bundledUri,
                actualId = "idcac-pub@guus.ninja",
                actualVersion = "1.1.9",
                actualLocation = "resource://android/assets/gecko_default_extensions/other.xpi",
                userInstallsInFlight = 0,
            ),
        )
        assertFalse(
            GeckoDefaultExtensionDownloadRules.matchesPendingInstall(
                expectedId = "uBlock0@raymondhill.net",
                expectedVersion = "1.60.0",
                expectedInstallUri = "file:/data/cache/default-extension-1.xpi",
                actualId = "uBlock0@raymondhill.net",
                actualVersion = "1.60.0",
                actualLocation = "file:///sdcard/Download/other.xpi",
                userInstallsInFlight = 0,
            ),
        )
        assertFalse(
            GeckoDefaultExtensionDownloadRules.matchesPendingInstall(
                expectedId = "uBlock0@raymondhill.net",
                expectedVersion = "1.60.0",
                expectedInstallUri = "file:/data/cache/default-extension-1.xpi",
                actualId = "uBlock0@raymondhill.net",
                actualVersion = "1.60.0",
                actualLocation = "",
                userInstallsInFlight = 1,
            ),
        )
        assertFalse(
            GeckoDefaultExtensionDownloadRules.matchesPendingInstall(
                expectedId = "uBlock0@raymondhill.net",
                expectedVersion = "1.60.0",
                expectedInstallUri = "file:/data/cache/default-extension-1.xpi",
                actualId = "uBlock0@raymondhill.net",
                actualVersion = "1.60.0",
                actualLocation = "file:///data/cache/default-extension-1.xpi",
                userInstallsInFlight = 1,
            ),
        )
    }
}
