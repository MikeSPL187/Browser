package dev.sk2andy.materialbrowser.browser

import android.os.SystemClock
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WebRtcBlockerScriptInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val webView = AtomicReference<WebView>()

    @After
    fun tearDown() {
        webView.getAndSet(null)?.let { view ->
            instrumentation.runOnMainSync { view.destroy() }
        }
    }

    @Test
    fun blocksPeerConnectionsBeforePageScriptsInTopPageAndFrame() {
        assumeTrue(WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
        val pageLoaded = CountDownLatch(1)
        val createdView = AtomicReference<WebView>()
        instrumentation.runOnMainSync {
            val created = WebView(instrumentation.targetContext).apply {
                settings.javaScriptEnabled = true
                WebViewCompat.addDocumentStartJavaScript(
                    this,
                    WebRtcBlockerScript.installScript,
                    setOf("*"),
                )
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) {
                        pageLoaded.countDown()
                    }
                }
                loadDataWithBaseURL(
                    "https://webrtc.test/",
                    """
                        <html><body>
                          <script>
                            const tryCtor = (name) => {
                              try { new window[name](); return "allowed"; }
                              catch (error) { return error.name; }
                            };
                            window.topResult = tryCtor("RTCPeerConnection");
                            window.dataChannelResult = tryCtor("RTCDataChannel");
                            window.sessionDescResult = tryCtor("RTCSessionDescription");
                            window.iceCandidateResult = tryCtor("RTCIceCandidate");
                            window.RTCPeerConnection = function() {};
                            window.overwriteResult = tryCtor("RTCPeerConnection");
                          </script>
                          <iframe></iframe>
                          <div id="range-host"></div>
                          <div id="shadow-host"></div>
                        </body></html>
                    """.trimIndent(),
                    "text/html",
                    "utf-8",
                    null,
                )
            }
            createdView.set(created)
            webView.set(created)
        }
        assertTrue(pageLoaded.await(RESULT_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        val view = requireNotNull(createdView.get())

        assertEquals("NotAllowedError", evaluate(view, "window.topResult"))
        assertEquals("NotAllowedError", evaluate(view, "window.dataChannelResult"))
        assertEquals("NotAllowedError", evaluate(view, "window.sessionDescResult"))
        assertEquals("NotAllowedError", evaluate(view, "window.iceCandidateResult"))
        assertEquals("NotAllowedError", evaluate(view, "window.overwriteResult"))
        // Verify parser-inserted about:blank <iframe> directly via window[0] without touching contentWindow.
        assertEquals(
            "NotAllowedError",
            awaitJavaScriptValue(
                view,
                """
                    (() => {
                      if (!window[0]) return null;
                      try { new window[0].RTCPeerConnection(); return "allowed"; }
                      catch (error) { return error.name; }
                    })()
                """.trimIndent(),
            ),
        )
        // Verify Range.prototype.insertNode iframe insertion via window.frames without touching contentWindow.
        assertEquals(
            "NotAllowedError",
            awaitJavaScriptValue(
                view,
                """
                    (() => {
                      const host = document.getElementById('range-host');
                      const range = document.createRange();
                      range.selectNodeContents(host);
                      range.insertNode(document.createElement('iframe'));
                      const childWin = window[window.length - 1];
                      if (!childWin) return null;
                      try { new childWin.RTCPeerConnection(); return "allowed"; }
                      catch (error) { return error.name; }
                    })()
                """.trimIndent(),
            ),
        )
        // Verify ShadowRoot.prototype.innerHTML iframe insertion via window.frames without touching contentWindow.
        assertEquals(
            "NotAllowedError",
            awaitJavaScriptValue(
                view,
                """
                    (() => {
                      const host = document.getElementById('shadow-host');
                      const shadow = host.attachShadow({ mode: 'open' });
                      shadow.innerHTML = '<iframe></iframe>';
                      const childWin = window[window.length - 1];
                      if (!childWin) return null;
                      try { new childWin.RTCPeerConnection(); return "allowed"; }
                      catch (error) { return error.name; }
                    })()
                """.trimIndent(),
            ),
        )
    }

    private fun awaitJavaScriptValue(view: WebView, script: String): String? {
        val deadline = SystemClock.uptimeMillis() + RESULT_TIMEOUT_SECONDS * 1_000
        while (SystemClock.uptimeMillis() < deadline) {
            val value = evaluate(view, script)
            if (value != null && value != "null") return value
            SystemClock.sleep(POLL_INTERVAL_MILLIS)
        }
        return null
    }

    private fun evaluate(view: WebView, script: String): String? {
        val result = AtomicReference<String?>()
        val latch = CountDownLatch(1)
        instrumentation.runOnMainSync {
            view.evaluateJavascript(script) { value ->
                result.set(value?.removeSurrounding("\""))
                latch.countDown()
            }
        }
        assertTrue(latch.await(RESULT_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        return result.get()
    }

    private companion object {
        const val RESULT_TIMEOUT_SECONDS = 5L
        const val POLL_INTERVAL_MILLIS = 25L
    }
}
