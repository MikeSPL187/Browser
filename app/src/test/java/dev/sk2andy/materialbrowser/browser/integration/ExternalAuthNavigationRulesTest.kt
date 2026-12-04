/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.sk2andy.materialbrowser.browser.integration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalAuthNavigationRulesTest {
    @Test
    fun `exempts returns from major auth providers to app-backed domains`() {
        val returnUrls = listOf(
            "https://accounts.google.com/v3/signin/challenge" to "https://m.youtube.com/",
            "https://accounts.google.com/InteractiveLogin" to "https://mail.google.com/mail/u/0/",
            "https://accounts.google.com/ServiceLogin" to "https://drive.google.com/drive/my-drive",
            "https://accounts.google.com/CheckCookie" to "https://docs.google.com/document/u/0/",
            "https://login.microsoftonline.com/common/oauth2/v2.0/authorize" to "https://teams.microsoft.com/",
            "https://appleid.apple.com/auth/authorize" to "https://music.apple.com/",
            "https://github.com/login/oauth/authorize" to "https://reddit.com/",
        )

        returnUrls.forEach { (current, target) ->
            assertFalse(
                "Return redirect $current -> $target must stay in browser",
                ExternalNavigationPolicy.shouldAttemptExternalLaunch(
                    scheme = "https",
                    isForMainFrame = true,
                    hasGesture = false,
                    isRedirect = true,
                    hasUserNavigationGrant = true,
                    currentPageUrl = current,
                    targetUrl = target,
                ),
            )
            assertFalse(
                "User-tapped continuation $current -> $target must stay in browser",
                ExternalNavigationPolicy.shouldAttemptExternalLaunch(
                    scheme = "https",
                    isForMainFrame = true,
                    hasGesture = true,
                    isRedirect = false,
                    currentPageUrl = current,
                    targetUrl = target,
                ),
            )
        }
    }

    @Test
    fun `exempts OAuth and sign-in callback paths and query parameters`() {
        val oauthTargets = listOf(
            "https://m.youtube.com/signin?next=%2F",
            "https://accounts.youtube.com/SetSID?ssdc=1&continue=https%3A%2F%2Fm.youtube.com",
            "https://example.com/auth/callback?code=abc123&state=xyz",
            "https://github.com/login/oauth/callback?code=secret",
            "https://reddit.com/oauth?state=1&code=2",
            "https://app.example/complete?id_token=jwt.payload.sig",
            "https://m.youtube.com/?action_handle_signin=true",
        )

        oauthTargets.forEach { target ->
            assertFalse(
                "OAuth callback $target must stay in browser",
                ExternalNavigationPolicy.shouldAttemptExternalLaunch(
                    scheme = "https",
                    isForMainFrame = true,
                    hasGesture = false,
                    isRedirect = true,
                    hasUserNavigationGrant = true,
                    currentPageUrl = "https://sso.partner.example/step",
                    targetUrl = target,
                ),
            )
        }
    }

    @Test
    fun `exempts navigation inside popups, auth tabs, and returns to previously visited domains`() {
        assertFalse(
            ExternalNavigationPolicy.shouldAttemptExternalLaunch(
                scheme = "https",
                isForMainFrame = true,
                hasGesture = true,
                isRedirect = false,
                currentPageUrl = "https://idp.partner.example/approve",
                targetUrl = "https://www.reddit.com/home",
                isPopupOrAuthTab = true,
            ),
        )
        assertFalse(
            ExternalNavigationPolicy.shouldAttemptExternalLaunch(
                scheme = "https",
                isForMainFrame = true,
                hasGesture = false,
                isRedirect = true,
                hasUserNavigationGrant = true,
                currentPageUrl = "https://idp.partner.example/approve",
                targetUrl = "https://www.reddit.com/home",
                visitedDomains = setOf("reddit.com"),
            ),
        )
        assertFalse(
            ExternalNavigationPolicy.shouldAttemptExternalLaunch(
                scheme = "https",
                isForMainFrame = true,
                hasGesture = false,
                isRedirect = true,
                hasUserNavigationGrant = true,
                currentPageUrl = "https://idp.partner.example/approve",
                targetUrl = "https://open.spotify.com/collection",
                openerUrl = "https://open.spotify.com/",
            ),
        )
    }

    @Test
    fun `keeps regular first-hop app links eligible outside auth flows`() {
        assertTrue(
            ExternalNavigationPolicy.shouldAttemptExternalLaunch(
                scheme = "https",
                isForMainFrame = true,
                hasGesture = true,
                isRedirect = false,
                currentPageUrl = "https://www.google.com/search?q=youtube",
                targetUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                visitedDomains = setOf("google.com"),
            ),
        )
        assertTrue(
            ExternalNavigationPolicy.shouldAttemptExternalLaunch(
                scheme = "https",
                isForMainFrame = true,
                hasGesture = true,
                isRedirect = false,
                currentPageUrl = "https://news.example/article",
                targetUrl = "https://play.google.com/store/apps/details?id=com.example.app",
                visitedDomains = setOf("news.example"),
            ),
        )
    }

    @Test
    fun `tab auth flow coordinator tracks popups, visited domains, and resets after auth completes`() {
        val tracker = TabAuthFlowCoordinator()
        tracker.markScriptOpenedPopup("popup-1")
        assertTrue(tracker.isScriptOpenedPopup("popup-1"))
        assertTrue(tracker.isPopupOrAuthTab("popup-1"))

        tracker.onCommittedNavigation("tab-1", "https://www.reddit.com/login")
        tracker.onNavigationRequest(
            tabId = "tab-1",
            currentPageUrl = "https://www.reddit.com/login",
            targetUrl = "https://accounts.google.com/o/oauth2/v2/auth",
            isRedirect = false,
            hasUserGesture = true,
        )
        assertTrue(tracker.isPopupOrAuthTab("tab-1"))
        tracker.onCommittedNavigation("tab-1", "https://www.reddit.com/")
        assertEquals(setOf("reddit.com"), tracker.visitedDomainsFor("tab-1"))

        // Later manual navigation to an unrelated site exits active auth chain.
        tracker.onNavigationRequest(
            tabId = "tab-1",
            currentPageUrl = "https://news.example/story",
            targetUrl = "https://play.google.com/store/apps/details?id=org.test",
            isRedirect = false,
            hasUserGesture = true,
        )
        assertFalse(tracker.isPopupOrAuthTab("tab-1"))

        tracker.forgetTab("popup-1")
        assertFalse(tracker.isScriptOpenedPopup("popup-1"))
    }
}
