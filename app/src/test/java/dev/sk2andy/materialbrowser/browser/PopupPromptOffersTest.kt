package dev.sk2andy.materialbrowser.browser

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import dev.sk2andy.materialbrowser.blocking.AdvancedFilterRules
import dev.sk2andy.materialbrowser.blocking.PopupListFilter
import dev.sk2andy.materialbrowser.browser.actions.BrowserContentTargetListener
import dev.sk2andy.materialbrowser.browser.engine.AndroidBrowserEngineSessionPort
import dev.sk2andy.materialbrowser.browser.engine.BrowserEnginePreviewCapture
import dev.sk2andy.materialbrowser.browser.engine.GeckoFindResult
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaCommand
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaSessionStateListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoNavigationRequestListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyPolicy
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PopupPromptOffersTest {
    @Test
    fun `policy handles null blank about_blank and non-http targets without invoking filter`() {
        var filterInvocations = 0
        val filter: (String, String) -> PopupFilterDecision = { _, _ ->
            filterInvocations++
            PopupFilterDecision.Block
        }

        listOf(null, "", "   ", "about:blank", "ABOUT:BLANK", "data:text/html,hi").forEach { uri ->
            val decision = PopupPromptPolicyRules.decide(
                targetUri = uri,
                openerUrl = "https://bank.example/login",
                alwaysBlockPopups = false,
                blockerEnabled = true,
                sitePaused = false,
                filterDecision = filter,
            )
            assertEquals(PopupPromptPolicyDecision.Offer(targetHost = null), decision)
        }
        assertEquals(0, filterInvocations)
    }

    @Test
    fun `policy delegates http targets to PopupListFilter and honors alwaysBlock and sitePaused`() {
        val compiledPopupRules = buildString {
            appendLine(AdvancedFilterRules.HEADER)
            appendLine("# Rules: 1")
            appendLine("B\tP\tads-popup.example\tKg\t-\t-\t*\t-")
        }
        val listFilter = PopupListFilter(
            loadWaitMillis = 30_000,
            loadExemptSites = { "pay.bank.example" },
            load = { compiledPopupRules },
        )

        assertEquals(
            PopupPromptPolicyDecision.AutoDeny,
            PopupPromptPolicyRules.decide(
                targetUri = "https://ads-popup.example/offer",
                openerUrl = "https://news.example/",
                alwaysBlockPopups = false,
                blockerEnabled = true,
                sitePaused = false,
                filterDecision = listFilter::decidePopup,
            ),
        )
        assertEquals(
            PopupPromptPolicyDecision.Offer(targetHost = "ads-popup.example"),
            PopupPromptPolicyRules.decide(
                targetUri = "https://ads-popup.example/offer",
                openerUrl = "https://news.example/",
                alwaysBlockPopups = false,
                blockerEnabled = true,
                sitePaused = true,
                filterDecision = listFilter::decidePopup,
            ),
        )
        assertEquals(
            PopupPromptPolicyDecision.Offer(targetHost = "pay.bank.example"),
            PopupPromptPolicyRules.decide(
                targetUri = "https://pay.bank.example/3ds",
                openerUrl = "https://shop.example/checkout",
                alwaysBlockPopups = false,
                blockerEnabled = true,
                sitePaused = false,
                filterDecision = listFilter::decidePopup,
            ),
        )
        assertEquals(
            PopupPromptPolicyDecision.AutoDeny,
            PopupPromptPolicyRules.decide(
                targetUri = null,
                openerUrl = "https://shop.example/",
                alwaysBlockPopups = true,
                blockerEnabled = false,
                sitePaused = true,
                filterDecision = listFilter::decidePopup,
            ),
        )
    }

    @Test
    fun `dedicated offer slot allows confirms dismisses on tab switch and clears cleanly`() {
        val sessionA = FakeSessionPort("tab-a")
        val sessionB = FakeSessionPort("tab-b")
        val currentContexts = mutableMapOf(
            "tab-a" to (sessionA to 1),
            "tab-b" to (sessionB to 1),
        )
        val offers = PopupPromptOffers(
            contextFor = { tabId, session, generation ->
                val active = currentContexts[tabId]
                if (active != null && active.first === session && active.second == generation) {
                    PopupPromptContext(
                        openerUrl = "https://login.example/",
                        alwaysBlockPopups = false,
                        blockerEnabled = true,
                        sitePaused = false,
                    )
                } else {
                    null
                }
            },
            filterDecision = { _, _ -> PopupFilterDecision.NoMatch },
        )

        val firstResponse = RecordingPromptResponse()
        offers.onPrompt(
            tabId = "tab-a",
            session = sessionA,
            navigationGeneration = 1,
            request = popupRequest("https://oauth.example/auth", firstResponse),
        )

        val firstOffer = offers.offer
        assertNotNull(firstOffer)
        assertEquals("tab-a", firstOffer?.tabId)
        assertEquals("oauth.example", firstOffer?.targetHost)

        // Tab switch dismisses tab-a's offer and does not dismiss tab-b if none is active.
        offers.dismissFor("tab-b")
        assertNotNull(offers.offer)
        offers.dismissFor("tab-a")
        assertNull(offers.offer)
        assertTrue(firstResponse.dismissed)

        // Allowing a current offer confirms it.
        val secondResponse = RecordingPromptResponse()
        offers.onPrompt(
            tabId = "tab-b",
            session = sessionB,
            navigationGeneration = 1,
            request = popupRequest("https://bank.example/3ds", secondResponse),
        )
        val secondOffer = requireNotNull(offers.offer)
        offers.allow(secondOffer.token)
        assertNull(offers.offer)
        assertTrue(secondResponse.confirmed)

        // Stale navigation generation at allow time denies instead of confirming.
        val staleResponse = RecordingPromptResponse()
        offers.onPrompt(
            tabId = "tab-a",
            session = sessionA,
            navigationGeneration = 1,
            request = popupRequest("about:blank", staleResponse),
        )
        val staleOffer = requireNotNull(offers.offer)
        assertNull(staleOffer.targetHost)
        currentContexts["tab-a"] = sessionA to 2
        offers.allow(staleOffer.token)
        assertTrue(staleResponse.dismissed)
        assertEquals(false, staleResponse.confirmed)

        // clear() dismisses any active pending popup offer.
        val clearedResponse = RecordingPromptResponse()
        offers.onPrompt(
            tabId = "tab-a",
            session = sessionA,
            navigationGeneration = 2,
            request = popupRequest("https://oauth.example/v2", clearedResponse),
        )
        assertNotNull(offers.offer)
        offers.clear()
        assertNull(offers.offer)
        assertTrue(clearedResponse.dismissed)
    }

    private fun popupRequest(
        targetUri: String?,
        response: BrowserEngineWebPromptResponse,
    ) = BrowserEngineWebPromptRequest(
        kind = BrowserWebPromptKind.Popup,
        title = null,
        message = null,
        defaultValue = null,
        shareUri = targetUri,
        response = response,
    )

    private class RecordingPromptResponse : BrowserEngineWebPromptResponse {
        var confirmed = false
        var dismissed = false

        override fun confirm(value: String?) {
            confirmed = true
        }

        override fun dismiss() {
            dismissed = true
        }
    }

    private class FakeSessionPort(override val tabId: String) : AndroidBrowserEngineSessionPort {
        override fun execute(command: BrowserEngineCommand) = Unit
        override fun setActive(active: Boolean) = Unit
        override fun setMediaStateListener(listener: GeckoMediaSessionStateListener?) = Unit
        override fun setScrollListener(listener: BrowserEngineScrollListener?) = Unit
        override fun setContentTargetListener(listener: BrowserContentTargetListener?) = Unit
        override fun setNavigationRequestListener(listener: GeckoNavigationRequestListener?) = Unit
        override fun setVideoAutoplayBlocked(blocked: Boolean) = Unit
        override fun setAudioMuted(muted: Boolean) = Unit
        override fun executeMediaCommand(command: GeckoMediaCommand) = Unit
        override fun seekMedia(positionMillis: Long) = Unit
        override fun goToHistoryIndex(index: Int) = Unit
        override fun historyUrlAtOffset(offset: Int): String? = null
        override fun extractPageForReader(onComplete: (String?) -> Unit) = onComplete(null)
        override fun updatePrivacyPolicy(
            policy: GeckoPrivacyPolicy,
            reloadOnCookiePermissionChange: Boolean,
            onReady: () -> Unit,
        ) = onReady()
        override fun createView(context: Context): View = throw UnsupportedOperationException()
        override fun awaitContentPresented(listener: () -> Unit) = Unit
        override fun releaseView(view: View) = Unit
        override fun capturePreview(
            targetWidthPx: Int,
            visibleViewHeightPx: Int,
            maximumTargetHeightPx: Int,
            onComplete: (Bitmap?) -> Unit,
        ): BrowserEnginePreviewCapture? = null
        override fun printPage(): Boolean = false
        override fun setDesktopMode(enabled: Boolean) = Unit
        override fun findInPage(query: String, forward: Boolean, onComplete: (GeckoFindResult?) -> Unit) =
            onComplete(null)
        override fun clearFindInPage() = Unit
    }
}
