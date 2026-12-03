package dev.sk2andy.materialbrowser.browser.systemwebview

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Structural security and isolation contracts for [SystemWebViewBrowserEngineAdapter]. */
class SystemWebViewAdapterContractTest {
    private val adapterSource by lazy {
        source("app/src/main/java/dev/sk2andy/materialbrowser/browser/systemwebview/SystemWebViewBrowserEngineAdapter.kt")
    }

    @Test
    fun `top inset bridge never exposes a page-world JavascriptInterface or re-evals installScript on updates`() {
        assertFalse(adapterSource.contains("@JavascriptInterface"))
        assertFalse(adapterSource.contains("addJavascriptInterface("))
        assertFalse(adapterSource.contains("JavascriptInterface"))
        assertTrue(adapterSource.contains("WebViewCompat.addWebMessageListener("))
        assertTrue(adapterSource.contains("SystemWebViewTopInsetBridge.NAME"))
        assertTrue(adapterSource.contains("SystemWebViewTopInsetBridge.WORLD_NAME"))
        assertTrue(adapterSource.contains("scrollableDocumentEnabled = topInsetBridgeEnabled &&"))

        val updatePolicyBody = adapterSource.substringAfter("fun updatePolicy(")
            .substringBefore("override fun updateInsets(")
        val updateInsetsBody = adapterSource.substringAfter("override fun updateInsets(")
            .substringBefore("private fun applyCurrentLayout(")
        assertFalse(updatePolicyBody.contains("WebContentTopInsetScript.installScript"))
        assertFalse(updateInsetsBody.contains("WebContentTopInsetScript.installScript"))

        val onPageCommitVisibleTopInsetBody = adapterSource.substringAfter("fun onPageCommitVisibleTopInset()")
            .substringBefore("private fun handleTopInsetMessage(")
        assertTrue(onPageCommitVisibleTopInsetBody.contains("topInsetWorld == null"))
    }

    @Test
    fun `webRtc policy never disables JavaScript on document-start failure`() {
        val installWebRtcBody = adapterSource.substringAfter("private fun installWebRtcPolicy()")
            .substringBefore("private fun installDesktopViewportPolicy()")
        assertTrue(installWebRtcBody.contains("webView.settings.javaScriptEnabled = true"))
        assertFalse(installWebRtcBody.contains("javaScriptEnabled = webRtcScriptHandler"))
        assertFalse(installWebRtcBody.contains("javaScriptEnabled = false"))
    }

    @Test
    fun `shouldInterceptRequest uses atomic mainFrameUrlSnapshot instead of UI currentPageUrl`() {
        val interceptBody = adapterSource.substringAfter("override fun shouldInterceptRequest(")
            .substringBefore("override fun onPageStarted(")
        assertTrue(interceptBody.contains("mainFrameUrlSnapshot.get()"))
        assertTrue(interceptBody.contains("SystemWebViewRequestContextRules.resolvePageUrl("))
        assertFalse(interceptBody.contains("currentPageUrl"))
    }

    @Test
    fun `private mode enables LOAD_NO_CACHE, guards profile clearing, and rotates generation on delete failure`() {
        val configureWebViewBody = adapterSource.substringAfter("private fun configureWebView(")
            .substringBefore("private fun dispatchDownloadResponse(")
        assertTrue(configureWebViewBody.contains("WebSettings.LOAD_NO_CACHE"))

        val onCreateWindowBody = adapterSource.substringAfter("override fun onCreateWindow(")
            .substringBefore("override fun onShowFileChooser(")
        assertTrue(onCreateWindowBody.contains("popup.settings.cacheMode = WebSettings.LOAD_NO_CACHE"))

        val clearPrivateBody = adapterSource.substringAfter("fun clearPrivateProfileStorageAndCache()")
            .substringBefore("private fun close(")
        assertTrue(clearPrivateBody.contains("!multiProfileSupported || assignedProfileName == null"))

        val closeBody = adapterSource.substringAfter("private fun close(publishClosedEvent: Boolean = true)")
            .substringBefore("private fun configureWebView(")
        assertTrue(closeBody.contains("isPrivate && multiProfileSupported && assignedProfileName != null"))

        val onPrivateSessionClosedBody = adapterSource.substringAfter("private fun onPrivateSessionClosed(")
            .substringBefore("private fun registerActivePrivateProfile(")
        assertTrue(onPrivateSessionClosedBody.contains("if (!deleted || stillPresent)"))
        assertTrue(onPrivateSessionClosedBody.contains("privateGeneration = WebViewProfileRules.newPrivateGeneration()"))
    }

    @Test
    fun `safe browsing hit navigates backToSafety without proceed and suppresses rollback navigation`() {
        val safeBrowsingBody = adapterSource.substringAfter("override fun onSafeBrowsingHit(")
            .substringBefore("override fun onReceivedSslError(")
        assertTrue(safeBrowsingBody.contains("callback.backToSafety(false)"))
        assertFalse(safeBrowsingBody.contains(".proceed("))
        assertTrue(safeBrowsingBody.contains("BrowserEngineFailureKind.DangerousSite"))
        assertTrue(safeBrowsingBody.contains("suppressSafeBrowsingRollbackNavigation = true"))

        val onPageStartedBody = adapterSource.substringAfter("override fun onPageStarted(")
            .substringBefore("override fun onPageCommitVisible(")
        val onPageCommitVisibleBody = adapterSource.substringAfter("override fun onPageCommitVisible(")
            .substringBefore("override fun onPageFinished(")
        val onPageFinishedBody = adapterSource.substringAfter("override fun onPageFinished(")
            .substringBefore("override fun onReceivedError(")

        for (body in listOf(onPageStartedBody, onPageCommitVisibleBody, onPageFinishedBody)) {
            assertTrue(body.contains("if (suppressSafeBrowsingRollbackNavigation) {"))
            val suppressionBlock = body.substringAfter("if (suppressSafeBrowsingRollbackNavigation) {")
                .substringBefore("return")
            assertTrue(suppressionBlock.contains("if (url != lastSafeBrowsingBlockedUrl)"))
            assertTrue(suppressionBlock.contains("currentPageUrl = url"))
            assertTrue(suppressionBlock.contains("mainFrameUrlSnapshot.set("))
            assertFalse(suppressionBlock.contains("publish("))
        }

        val finishedSuppressionBlock = onPageFinishedBody
            .substringAfter("if (suppressSafeBrowsingRollbackNavigation) {")
            .substringBefore("return")
        assertTrue(finishedSuppressionBlock.contains("suppressSafeBrowsingRollbackNavigation = false"))
    }

    @Test
    fun `adapter drops GOOGLE_PAY_SUPPORTED UA suffix and DownloadManager int truncation`() {
        assertFalse(adapterSource.contains("GOOGLE_PAY_SUPPORTED"))
        assertFalse(adapterSource.contains("DownloadManager"))
        assertFalse(adapterSource.contains("id.toInt()"))
        assertTrue(adapterSource.contains("SystemWebViewPrivateDownloadTransfer("))
        assertTrue(adapterSource.contains("forgetRetriesOnClose = false"))
    }

    @Test
    fun `evicted WebView teardown guards destroyed access and replays scrollbar and insets`() {
        val teardownBody = adapterSource.substringAfter("private fun teardownWebView(")
            .substringBefore("private fun cancelPendingEvictionRecovery(")
        assertTrue(teardownBody.contains("if (target === webView && webViewDestroyed) return"))
        assertTrue(teardownBody.contains("if (target === webView) webViewDestroyed = true"))
        assertTrue(teardownBody.contains("runCatching { toppingRuntime.remove(target) }"))
        assertTrue(teardownBody.contains("runCatching { target.removeTopInsetBridge() }"))

        val initBody = adapterSource.substringAfter("private fun initializeWebView()")
            .substringBefore("override fun execute(")
        assertTrue(initBody.contains("webView.isVerticalScrollBarEnabled = nativeVerticalScrollBarEnabled"))

        val containerBody = adapterSource.substringAfter("private class SystemWebViewContainer(")
            .substringBefore("private fun WindowInsetsCompat.withSafeAreaOverride(")
        assertTrue(containerBody.contains("currentHost()?.updateInsets(layout, windowInsets)"))
    }

    private fun source(relativePath: String): String {
        val file = repositoryRoot.resolve(relativePath)
        assertTrue("Missing source file: $relativePath", file.isFile)
        return file.readText()
    }

    private val repositoryRoot: File by lazy {
        val workingDirectory = requireNotNull(System.getProperty("user.dir"))
        generateSequence(File(workingDirectory).absoluteFile, File::getParentFile)
            .firstOrNull { candidate -> candidate.resolve("app/build.gradle.kts").isFile }
            ?: error("Could not locate repository root")
    }
}
