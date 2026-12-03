package dev.sk2andy.materialbrowser.browser

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.view.MotionEvent
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.sk2andy.materialbrowser.data.BrowserSessionStore
import dev.sk2andy.materialbrowser.data.DownloadRepository
import dev.sk2andy.materialbrowser.data.DownloadRuntimeRegistry
import dev.sk2andy.materialbrowser.data.DownloadStatus
import dev.sk2andy.materialbrowser.dismissNotRespondingDialogForTests
import dev.sk2andy.materialbrowser.grantNotificationPermissionForTests
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BrowserControllerApkDownloadInstrumentedTest {
    @get:Rule
    val activityRule = ActivityScenarioRule(ComponentActivity::class.java)

    private var controller: BrowserController? = null
    private val trackedFileNames = mutableSetOf<String>()

    @After
    fun tearDown() {
        activityRule.scenario.onActivity { activity ->
            controller?.destroy()
            controller = null
            val matchingIds = DownloadRuntimeRegistry.snapshot()
                .filter { it.name in trackedFileNames }
                .map { it.id }
            if (matchingIds.isNotEmpty()) {
                DownloadRuntimeRegistry.clear(matchingIds)
            }
            trackedFileNames.forEach { fileName ->
                activity.contentResolver.delete(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    "${MediaStore.Downloads.DISPLAY_NAME} = ?",
                    arrayOf(fileName),
                )
            }
            trackedFileNames.clear()
            activity.getSharedPreferences(
                BrowserSessionStore.PREFERENCES_NAME,
                Context.MODE_PRIVATE,
            ).edit().clear().commit()
        }
    }

    @Before
    fun setUp() {
        // A started download asks Android for notifications; its dialog would take the tap.
        grantNotificationPermissionForTests()
    }

    @Test
    fun externalPreviewRoutesTappedApkBeforeWebViewNavigation() {
        LocalDownloadServer().use { server ->
            trackedFileNames += server.fileName

            activityRule.scenario.onActivity { activity ->
                activity.getSharedPreferences(
                    BrowserSessionStore.PREFERENCES_NAME,
                    Context.MODE_PRIVATE,
                ).edit().clear().commit()
                SystemWebViewLegacyTestAccess.selectEngine(activity)
                val browserController = BrowserController(activity).also { controller = it }
                assertTrue(browserController.openExternalLinkPreview(server.startUrl))
                val preview = requireNotNull(browserController.externalLinkPreviewState)
                assertTrue(browserController.prepareExternalLinkPreview(preview.sessionId))
                val previewWebView = requireNotNull(
                    browserController.externalLinkPreviewWebViewForTesting(),
                )

                val handled = previewWebView.webViewClient.shouldOverrideUrlLoading(
                    previewWebView,
                    TestWebResourceRequest(
                        url = server.directApkUrl,
                        hasGesture = true,
                    ),
                )

                assertTrue(handled)
            }
            saveHeldApk()

            val rows = awaitMediaStoreRows(server.fileName)
            assertEquals(1, rows.size)
            assertEquals(server.fileName, rows.single().displayName)
            assertEquals(ANDROID_PACKAGE_MIME_TYPE, rows.single().mimeType)
            assertRepositoryContainsCompletedDownload(server.fileName)
            awaitPreviewDismissed()
        }
    }

    @Test
    fun externalPreviewKeepsDownloadAuthorizationAcrossRedirect() {
        LocalDownloadServer().use { server ->
            trackedFileNames += server.fileName

            activityRule.scenario.onActivity { activity ->
                activity.getSharedPreferences(
                    BrowserSessionStore.PREFERENCES_NAME,
                    Context.MODE_PRIVATE,
                ).edit().clear().commit()
                SystemWebViewLegacyTestAccess.selectEngine(activity)
                val browserController = BrowserController(activity).also { controller = it }
                assertTrue(browserController.openExternalLinkPreview(server.startUrl))
                val preview = requireNotNull(browserController.externalLinkPreviewState)
                assertTrue(browserController.prepareExternalLinkPreview(preview.sessionId))
                val previewWebView = requireNotNull(
                    browserController.externalLinkPreviewWebViewForTesting(),
                )
                val client = previewWebView.webViewClient

                assertFalse(
                    client.shouldOverrideUrlLoading(
                        previewWebView,
                        TestWebResourceRequest(
                            url = server.redirectUrl,
                            hasGesture = true,
                        ),
                    ),
                )
                assertTrue(
                    client.shouldOverrideUrlLoading(
                        previewWebView,
                        TestWebResourceRequest(
                            url = server.directApkUrl,
                            hasGesture = false,
                            isRedirect = true,
                        ),
                    ),
                )
            }
            saveHeldApk()

            val rows = awaitMediaStoreRows(server.fileName)
            assertEquals(1, rows.size)
            assertEquals(ANDROID_PACKAGE_MIME_TYPE, rows.single().mimeType)
            assertRepositoryContainsCompletedDownload(server.fileName)
            awaitPreviewDismissed()
        }
    }

    @Test
    fun realPreviewTapRoutesRedirectedServerDeclaredApkDownload() {
        LocalDownloadServer().use { server ->
            trackedFileNames += server.fileName
            lateinit var previewWebView: WebView
            activityRule.scenario.onActivity { activity ->
                activity.getSharedPreferences(
                    BrowserSessionStore.PREFERENCES_NAME,
                    Context.MODE_PRIVATE,
                ).edit().clear().commit()
                val container = FrameLayout(activity)
                activity.setContentView(container)
                SystemWebViewLegacyTestAccess.selectEngine(activity)
                val browserController = BrowserController(activity).also { controller = it }
                browserController.onStart()
                browserController.onResume()
                assertTrue(browserController.openExternalLinkPreview(server.startUrl))
                val preview = requireNotNull(browserController.externalLinkPreviewState)
                assertTrue(browserController.prepareExternalLinkPreview(preview.sessionId))
                previewWebView = requireNotNull(
                    browserController.externalLinkPreviewWebViewForTesting(),
                )
                browserController.attachExternalLinkPreview(container)
            }
            awaitPreviewLoaded(server.startUrl)

            tapDownloadLink(previewWebView)
            saveHeldApk()

            val rows = awaitMediaStoreRows(server.fileName)
            assertEquals(1, rows.size)
            assertEquals(server.fileName, rows.single().displayName)
            assertEquals(ANDROID_PACKAGE_MIME_TYPE, rows.single().mimeType)
            assertRepositoryContainsCompletedDownload(server.fileName)
            awaitPreviewDismissed()
        }
    }

    @Test
    fun staleRegularWebViewCannotRouteApkDownload() {
        LocalDownloadServer().use { server ->
            trackedFileNames += server.fileName

            activityRule.scenario.onActivity { activity ->
                activity.getSharedPreferences(
                    BrowserSessionStore.PREFERENCES_NAME,
                    Context.MODE_PRIVATE,
                ).edit().clear().commit()
                SystemWebViewLegacyTestAccess.selectEngine(activity)
                val browserController = BrowserController(activity).also { controller = it }
                val staleTabId = browserController.selectedTabId
                val staleWebView = browserController.selectedWebViewForTesting()
                val staleClient = staleWebView.webViewClient
                browserController.createTab()
                browserController.closeTab(staleTabId)

                assertTrue(
                    staleClient.shouldOverrideUrlLoading(
                        staleWebView,
                        TestWebResourceRequest(
                            url = server.directApkUrl,
                            hasGesture = true,
                        ),
                    ),
                )
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()

            assertTrue(mediaStoreRows(server.fileName).isEmpty())
            assertTrue(DownloadRuntimeRegistry.snapshot().none { it.name == server.fileName })
            assertEquals(0, server.requestPaths.count { it == "/${server.fileName}" })
        }
    }

    /** An APK waits for the safety sheet (DownloadSafetyGate) before any transfer starts. */
    private fun saveHeldApk() {
        val deadline = SystemClock.uptimeMillis() + TIMEOUT_MILLIS
        while (SystemClock.uptimeMillis() < deadline) {
            var saved = false
            activityRule.scenario.onActivity {
                val gate = requireNotNull(controller).downloadSafety
                val held = gate.pending ?: return@onActivity
                assertTrue(held.fileName.endsWith(".apk", ignoreCase = true))
                assertTrue(held.findings.isNotEmpty())
                gate.save()
                saved = true
            }
            if (saved) return
            SystemClock.sleep(POLL_INTERVAL_MILLIS)
        }
        throw AssertionError("The APK was not held for the safety sheet")
    }

    private fun awaitPreviewLoaded(expectedUrl: String) {
        val deadline = SystemClock.uptimeMillis() + TIMEOUT_MILLIS
        while (SystemClock.uptimeMillis() < deadline) {
            var loaded = false
            activityRule.scenario.onActivity {
                val state = controller?.externalLinkPreviewState
                loaded = state?.currentUrl == expectedUrl && !state.isLoading
            }
            if (loaded) return
            SystemClock.sleep(POLL_INTERVAL_MILLIS)
        }
        throw AssertionError("External preview did not load $expectedUrl")
    }

    /**
     * Taps the middle of the fixture's link. A fixed pixel offset from a view at the top of the
     * screen could land in the status bar, which belongs to SystemUI, and the injection fails there.
     */
    private fun tapDownloadLink(webView: WebView) {
        val location = IntArray(2)
        var linkCenterPx = 0f
        val deadline = SystemClock.uptimeMillis() + TIMEOUT_MILLIS
        while (SystemClock.uptimeMillis() < deadline && linkCenterPx == 0f) {
            activityRule.scenario.onActivity {
                if (webView.isLaidOut && webView.width > 0) {
                    webView.getLocationOnScreen(location)
                    linkCenterPx = LINK_CENTER_DP * webView.resources.displayMetrics.density
                }
            }
            if (linkCenterPx == 0f) SystemClock.sleep(POLL_INTERVAL_MILLIS)
        }
        check(linkCenterPx > 0f) { "Preview WebView was never laid out" }
        dismissNotRespondingDialogForTests()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val downTime = SystemClock.uptimeMillis()
        listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEach { action ->
            MotionEvent.obtain(
                downTime,
                SystemClock.uptimeMillis(),
                action,
                location[0] + linkCenterPx,
                location[1] + linkCenterPx,
                0,
            ).let { event ->
                instrumentation.sendPointerSync(event)
                event.recycle()
            }
        }
        instrumentation.waitForIdleSync()
    }

    private fun awaitMediaStoreRows(fileName: String): List<MediaStoreRow> {
        val deadline = SystemClock.uptimeMillis() + TIMEOUT_MILLIS
        while (SystemClock.uptimeMillis() < deadline) {
            val rows = mediaStoreRows(fileName)
            if (rows.isNotEmpty() && DownloadRuntimeRegistry.snapshot().none { it.name == fileName }) {
                return rows
            }
            SystemClock.sleep(POLL_INTERVAL_MILLIS)
        }
        throw AssertionError("MediaStore.Downloads did not receive committed $fileName")
    }

    private fun assertRepositoryContainsCompletedDownload(fileName: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = DownloadRepository(context).snapshot().firstOrNull { it.name == fileName }
        assertTrue("DownloadRepository missing $fileName", entry != null)
        assertTrue("Expected negative 64-bit encoded MediaStore ID, got ${entry!!.id}", entry.id < 0L)
        assertEquals(DownloadStatus.Successful, entry.status)
        assertEquals(ANDROID_PACKAGE_MIME_TYPE, entry.mime)
    }

    private fun awaitPreviewDismissed() {
        val deadline = SystemClock.uptimeMillis() + TIMEOUT_MILLIS
        while (SystemClock.uptimeMillis() < deadline) {
            var dismissed = false
            activityRule.scenario.onActivity {
                dismissed = controller?.externalLinkPreviewState == null
            }
            if (dismissed) return
            SystemClock.sleep(POLL_INTERVAL_MILLIS)
        }
        throw AssertionError("External preview was not dismissed")
    }

    private fun mediaStoreRows(fileName: String): List<MediaStoreRow> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return context.contentResolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            arrayOf(
                MediaStore.Downloads._ID,
                MediaStore.Downloads.MIME_TYPE,
                MediaStore.Downloads.DISPLAY_NAME,
            ),
            "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.IS_PENDING} = 0",
            arrayOf(fileName),
            null,
        )?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID)
            val mimeColumn = cursor.getColumnIndexOrThrow(MediaStore.Downloads.MIME_TYPE)
            val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        MediaStoreRow(
                            id = cursor.getLong(idColumn),
                            mimeType = cursor.getString(mimeColumn).orEmpty(),
                            displayName = cursor.getString(nameColumn).orEmpty(),
                        ),
                    )
                }
            }
        }.orEmpty()
    }

    private data class MediaStoreRow(
        val id: Long,
        val mimeType: String,
        val displayName: String,
    )

    private class TestWebResourceRequest(
        url: String,
        private val hasGesture: Boolean,
        private val isRedirect: Boolean = false,
    ) : WebResourceRequest {
        private val uri = Uri.parse(url)

        override fun getUrl(): Uri = uri

        override fun isForMainFrame(): Boolean = true

        override fun isRedirect(): Boolean = isRedirect

        override fun hasGesture(): Boolean = hasGesture

        override fun getMethod(): String = "GET"

        override fun getRequestHeaders(): Map<String, String> = emptyMap()
    }

    private companion object {
        const val TIMEOUT_MILLIS = 10_000L
        const val POLL_INTERVAL_MILLIS = 50L
        /** The fixture link is a 200 dp block after the body's 8 dp margin. */
        const val LINK_CENTER_DP = 108f
        const val ANDROID_PACKAGE_MIME_TYPE = "application/vnd.android.package-archive"
    }

    private class LocalDownloadServer : Closeable {
        private val serverSocket = ServerSocket(
            0,
            8,
            InetAddress.getByName("127.0.0.1"),
        )
        private val serverThread = Thread({ serve() }, "candy-apk-download-test-server").apply {
            isDaemon = true
            start()
        }

        private val baseUrl = "http://127.0.0.1:${serverSocket.localPort}"
        val fileName = "Candy-${serverSocket.localPort}-${System.nanoTime()}.apk"
        val startUrl = "$baseUrl/start.html"
        val redirectUrl = "$baseUrl/redirect"
        val downloadUrl = "$baseUrl/artifact"
        val directApkUrl = "$baseUrl/$fileName"
        val requestPaths: MutableList<String> = CopyOnWriteArrayList()

        private fun serve() {
            while (!serverSocket.isClosed) {
                val socket = runCatching { serverSocket.accept() }.getOrNull() ?: return
                Thread({ respond(socket) }, "candy-apk-download-connection").apply {
                    isDaemon = true
                    start()
                }
            }
        }

        private fun respond(socket: Socket) {
            socket.use { connection ->
                connection.soTimeout = 2_000
                runCatching {
                    val input = connection.getInputStream()
                    val requestBytes = ByteArrayOutputStream()
                    var matchedHeaderBytes = 0
                    while (matchedHeaderBytes < HTTP_HEADER_END.size) {
                        val next = input.read()
                        if (next < 0) break
                        requestBytes.write(next)
                        matchedHeaderBytes = if (
                            next == HTTP_HEADER_END[matchedHeaderBytes].toInt()
                        ) {
                            matchedHeaderBytes + 1
                        } else {
                            0
                        }
                    }
                    val requestPath = requestBytes.toString(Charsets.US_ASCII.name())
                        .lineSequence()
                        .firstOrNull()
                        ?.split(' ')
                        ?.getOrNull(1)
                    requestPath?.let(requestPaths::add)
                    connection.getOutputStream().use { output ->
                        when (requestPath) {
                            "/start.html" -> {
                                val body = (
                                    "<!doctype html><html><body>" +
                                        "<a href=\"$redirectUrl\" " +
                                        "style=\"display:block;width:200px;height:200px\">" +
                                        "Download</a></body></html>"
                                    ).toByteArray(Charsets.UTF_8)
                                output.write(
                                    (
                                        "HTTP/1.1 200 OK\r\n" +
                                            "Content-Type: text/html; charset=utf-8\r\n" +
                                            "Content-Length: ${body.size}\r\n" +
                                            "Cache-Control: no-store\r\n" +
                                            "Connection: close\r\n\r\n"
                                        ).toByteArray(Charsets.US_ASCII),
                                )
                                output.write(body)
                            }
                            "/redirect" -> output.write(
                                (
                                    "HTTP/1.1 302 Found\r\n" +
                                        "Location: $downloadUrl\r\n" +
                                        "Content-Length: 0\r\n" +
                                        "Cache-Control: no-store\r\n" +
                                        "Connection: close\r\n\r\n"
                                    ).toByteArray(Charsets.US_ASCII),
                            )
                            "/artifact", "/$fileName" -> {
                                val body = "not-a-real-apk".toByteArray(Charsets.UTF_8)
                                output.write(
                                    (
                                        "HTTP/1.1 200 OK\r\n" +
                                            "Content-Type: application/octet-stream\r\n" +
                                            "Content-Disposition: attachment; " +
                                            "filename=\"$fileName\"\r\n" +
                                            "Content-Length: ${body.size}\r\n" +
                                            "Cache-Control: no-store\r\n" +
                                            "Connection: close\r\n\r\n"
                                        ).toByteArray(Charsets.US_ASCII),
                                )
                                output.write(body)
                            }
                            else -> output.write(
                                (
                                    "HTTP/1.1 404 Not Found\r\n" +
                                        "Content-Length: 0\r\n" +
                                        "Connection: close\r\n\r\n"
                                    ).toByteArray(Charsets.US_ASCII),
                            )
                        }
                        output.flush()
                    }
                }
            }
        }

        override fun close() {
            serverSocket.close()
            serverThread.join(2_000L)
        }

        private companion object {
            val HTTP_HEADER_END = byteArrayOf(13, 10, 13, 10)
        }
    }
}
