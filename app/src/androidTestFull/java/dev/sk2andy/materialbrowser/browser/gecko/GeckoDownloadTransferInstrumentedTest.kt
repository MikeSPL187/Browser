package dev.sk2andy.materialbrowser.browser.gecko

import android.content.Context
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.sk2andy.materialbrowser.data.DownloadRetry
import dev.sk2andy.materialbrowser.data.DownloadRetryUnavailable
import dev.sk2andy.materialbrowser.data.DownloadRuntimeRegistry
import dev.sk2andy.materialbrowser.data.DownloadStatus
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoWebExecutor
import org.mozilla.geckoview.WebRequest
import org.mozilla.geckoview.WebResponse
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadCancellation
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadFailure
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadMetadataDecision
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadRetryRules
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadStreamEntry
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadStreamSink
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadTransferListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadTransferMetadata
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadTransferStart
import dev.sk2andy.materialbrowser.browser.engine.MediaStoreDownloadStreamSink
import dev.sk2andy.materialbrowser.browser.engine.ResumableGeckoDownloadStreamEntry

@RunWith(AndroidJUnit4::class)
class GeckoDownloadTransferInstrumentedTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val savedNames = linkedSetOf<String>()

    @After
    fun cleanDownloadedFixture() {
        savedNames.forEach { name ->
            context.contentResolver.delete(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                "${MediaStore.Downloads.DISPLAY_NAME} = ?",
                arrayOf(name),
            )
        }
    }

    @Test
    fun streamsOriginalAuthenticatedStyleRequestIntoMediaStore() {
        val requestBody = "fixture-body".encodeToByteArray()
        val responseBody = "download-result".encodeToByteArray()
        val observedRequest = AtomicReference<String>()
        val server = ServerSocket(0)
        val serverFinished = CountDownLatch(1)
        val managerRef = AtomicReference<GeckoDownloadTransferManager>()
        try {
            Thread {
                server.use { socket ->
                    socket.accept().use { client ->
                        val input = client.getInputStream().bufferedReader()
                        val requestLine = input.readLine()
                        val headers = linkedMapOf<String, String>()
                        while (true) {
                            val line = input.readLine()
                            if (line.isNullOrEmpty()) break
                            val separator = line.indexOf(':')
                            if (separator > 0) {
                                headers[line.substring(0, separator).lowercase()] =
                                    line.substring(separator + 1).trim()
                            }
                        }
                        val length = headers["content-length"]?.toIntOrNull() ?: 0
                        val body = CharArray(length)
                        var offset = 0
                        while (offset < length) {
                            val count = input.read(body, offset, length - offset)
                            if (count < 0) break
                            offset += count
                        }
                        observedRequest.set(
                            listOf(requestLine, headers["x-candy-test"], body.concatToString()).joinToString("|"),
                        )
                        val output = client.getOutputStream()
                        output.write(
                            (
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: application/octet-stream\r\n" +
                                    "Content-Disposition: attachment; filename=\"candy-gecko-fixture.bin\"\r\n" +
                                    "Content-Length: ${responseBody.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).encodeToByteArray(),
                        )
                        output.write(responseBody)
                        output.flush()
                    }
                }
                serverFinished.countDown()
            }.start()

            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                managerRef.set(GeckoDownloadTransferManager(context, testExecutor()))
            }
            val manager = checkNotNull(managerRef.get())
            val completed = CountDownLatch(1)
            val failure = AtomicReference<GeckoDownloadFailure?>()
            val started = AtomicReference<GeckoDownloadTransferStart?>()
            val directBody = ByteBuffer.allocateDirect(requestBody.size).apply {
                put(requestBody)
                flip()
            }
            val request = WebRequest.Builder("http://127.0.0.1:${server.localPort}/download")
                .method("POST")
                .header("X-Candy-Test", "preserved")
                .body(directBody)
                .cacheMode(WebRequest.CACHE_MODE_NO_STORE)
                .beConservative(true)
                .build()

            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                manager.start(
                    GeckoDownloadTransferRequest(
                        owner = GeckoDownloadOwner("test-profile", isPrivate = true, sessionKey = this),
                        request = request,
                        fetchFlags = GeckoWebExecutor.FETCH_FLAGS_NO_REDIRECTS,
                    ),
                    object : GeckoDownloadTransferListener {
                    override fun onStarted(start: GeckoDownloadTransferStart) {
                        started.set(start)
                        savedNames += start.fileName
                    }

                    override fun onComplete(bytesReceived: Long) {
                        assertEquals(responseBody.size.toLong(), bytesReceived)
                        completed.countDown()
                    }

                    override fun onFailed(reason: GeckoDownloadFailure) {
                        failure.set(reason)
                        completed.countDown()
                    }
                    },
                )
            }

            assertTrue("server did not finish", serverFinished.await(20, TimeUnit.SECONDS))
            assertTrue("download did not finish", completed.await(20, TimeUnit.SECONDS))
            assertNull(failure.get())
            assertNotNull(started.get())
            assertEquals("POST /download HTTP/1.1|preserved|fixture-body", observedRequest.get())
            assertArrayEquals(responseBody, storedDownload("candy-gecko-fixture.bin"))

            val externalBody = "original-gecko-response".encodeToByteArray()
            val externalCompleted = CountDownLatch(1)
            val externalFailure = AtomicReference<GeckoDownloadFailure?>()
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                manager.startResponse(
                    owner = GeckoDownloadOwner("test-profile", isPrivate = true, sessionKey = this),
                    response = WebResponse.Builder("blob:https://example.com/candy-download")
                        .statusCode(0)
                        .header("Content-Type", "application/octet-stream")
                        .header(
                            "Content-Disposition",
                            "attachment; filename=\"candy-original-response.bin\"",
                        )
                        .header("Content-Length", externalBody.size.toString())
                        .body(ByteArrayInputStream(externalBody))
                        .build(),
                    referrer = "https://example.com/private-form",
                    listener = object : GeckoDownloadTransferListener {
                        override fun onStarted(start: GeckoDownloadTransferStart) {
                            savedNames += start.fileName
                        }

                        override fun onComplete(bytesReceived: Long) {
                            assertEquals(externalBody.size.toLong(), bytesReceived)
                            externalCompleted.countDown()
                        }

                        override fun onFailed(reason: GeckoDownloadFailure) {
                            externalFailure.set(reason)
                            externalCompleted.countDown()
                        }
                    },
                )
            }
            assertTrue("external response did not finish", externalCompleted.await(20, TimeUnit.SECONDS))
            assertNull(externalFailure.get())
            assertArrayEquals(
                externalBody,
                storedDownload("candy-original-response.bin"),
            )
        } finally {
            runCatching(server::close)
            managerRef.get()?.close()
        }
    }

    @Test
    fun commitOwnsTerminalStateWhenCancelRacesWithPublication() {
        val commitEntered = CountDownLatch(1)
        val allowCommit = CountDownLatch(1)
        val cancelStarted = CountDownLatch(1)
        val cancelReturned = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val committed = AtomicBoolean(false)
        val aborted = AtomicBoolean(false)
        val failure = AtomicReference<GeckoDownloadFailure?>()
        val entry = object : GeckoDownloadStreamEntry {
            override val uri = android.net.Uri.parse("content://media/external/downloads/42")
            override val output = ByteArrayOutputStream()

            override fun commit() {
                commitEntered.countDown()
                check(allowCommit.await(10, TimeUnit.SECONDS))
                committed.set(true)
            }

            override fun abort() {
                aborted.set(true)
            }

            override fun close() = abort()
        }
        val managerRef = AtomicReference<GeckoDownloadTransferManager>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            managerRef.set(
                GeckoDownloadTransferManager(
                    context = context,
                    executor = testExecutor(),
                    sink = object : GeckoDownloadStreamSink {
                        override fun open(
                            fileName: String,
                            mimeType: String,
                        ): GeckoDownloadStreamEntry = entry
                    },
                ),
            )
        }
        val manager = checkNotNull(managerRef.get())
        try {
            val cancellation = checkNotNull(
                manager.startResponse(
                    owner = GeckoDownloadOwner("test-profile", isPrivate = false, sessionKey = this),
                    response = WebResponse.Builder("https://example.com/race.bin")
                        .statusCode(200)
                        .header("Content-Type", "application/octet-stream")
                        .header("Content-Length", "4")
                        .body(ByteArrayInputStream("race".encodeToByteArray()))
                        .build(),
                    referrer = null,
                    listener = object : GeckoDownloadTransferListener {
                        override fun onStarted(start: GeckoDownloadTransferStart) = Unit

                        override fun onComplete(bytesReceived: Long) {
                            completed.countDown()
                        }

                        override fun onFailed(reason: GeckoDownloadFailure) {
                            failure.set(reason)
                            completed.countDown()
                        }
                    },
                ),
            )
            assertTrue("commit did not start", commitEntered.await(10, TimeUnit.SECONDS))

            val cancelThread = Thread {
                cancelStarted.countDown()
                cancellation.cancel()
                cancelReturned.countDown()
            }.apply { start() }
            assertTrue("cancel did not start", cancelStarted.await(10, TimeUnit.SECONDS))
            val blockDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (cancelThread.state != Thread.State.BLOCKED && System.nanoTime() < blockDeadline) {
                Thread.yield()
            }
            assertEquals(Thread.State.BLOCKED, cancelThread.state)
            assertFalse("cancel returned before commit finished", cancelReturned.await(10, TimeUnit.MILLISECONDS))
            allowCommit.countDown()

            assertTrue("download did not finish", completed.await(10, TimeUnit.SECONDS))
            assertTrue("cancel did not return", cancelReturned.await(10, TimeUnit.SECONDS))
            assertTrue(committed.get())
            assertFalse(aborted.get())
            assertNull(failure.get())
        } finally {
            allowCommit.countDown()
            manager.close()
        }
    }

    @Test
    fun finalMetadataWaitsForAnAnswerBeforeAnythingIsWritten() {
        val openedTypes = mutableListOf<String>()
        val bodyClosed = AtomicBoolean(false)
        val events = mutableListOf<String>()
        val metadataRef = AtomicReference<GeckoDownloadTransferMetadata>()
        val decisions = mutableListOf<GeckoDownloadMetadataDecision>()
        val managerRef = AtomicReference<GeckoDownloadTransferManager>()
        fun response(name: String) = WebResponse.Builder("https://files.example/get?id=20")
            .statusCode(200)
            .header("Content-Type", "application/octet-stream")
            .header("Content-Disposition", "attachment; filename=\"$name\"")
            .body(
                object : ByteArrayInputStream("apk".encodeToByteArray()) {
                    override fun close() {
                        bodyClosed.set(true)
                        super.close()
                    }
                },
            )
            .build()
        val listener = object : GeckoDownloadTransferListener {
            override fun onMetadata(
                metadata: GeckoDownloadTransferMetadata,
                decision: GeckoDownloadMetadataDecision,
            ) {
                metadataRef.set(metadata)
                decisions += decision
            }

            override fun onStarted(start: GeckoDownloadTransferStart) {
                events += "started:${start.mimeType}"
            }

            override fun onFailed(reason: GeckoDownloadFailure) {
                events += "failed:$reason"
            }
        }
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val manager = GeckoDownloadTransferManager(
                context = context,
                executor = testExecutor(),
                sink = object : GeckoDownloadStreamSink {
                    override fun open(fileName: String, mimeType: String): GeckoDownloadStreamEntry {
                        openedTypes += mimeType
                        return object : GeckoDownloadStreamEntry {
                            override val uri = android.net.Uri.parse("content://media/external/downloads/48")
                            override val output = ByteArrayOutputStream()
                            override fun commit() = Unit
                            override fun abort() = Unit
                            override fun close() = Unit
                        }
                    }
                },
            )
            managerRef.set(manager)
            val owner = GeckoDownloadOwner("test-profile", isPrivate = true, sessionKey = this)
            manager.startResponse(owner, response("invoice.pdf.apk"), referrer = null, listener = listener)
        }
        val manager = requireNotNull(managerRef.get())
        try {
            assertEquals(
                GeckoDownloadTransferMetadata(
                    fileName = "invoice.pdf.apk",
                    mimeType = "application/vnd.android.package-archive",
                    sourceUrl = "https://files.example/get?id=20",
                ),
                metadataRef.get(),
            )
            assertTrue(openedTypes.isEmpty())
            assertFalse(bodyClosed.get())
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                decisions.single().abort()
                decisions.single().proceed()
            }
            assertTrue(bodyClosed.get())
            assertTrue(openedTypes.isEmpty())
            assertTrue(events.isEmpty())

            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                val owner = GeckoDownloadOwner("test-profile", isPrivate = true, sessionKey = this)
                manager.startResponse(owner, response("App.apk"), referrer = null, listener = listener)
                decisions.last().proceed()
                decisions.last().proceed()
            }
            assertEquals(listOf("application/vnd.android.package-archive"), openedTypes)
            assertEquals(listOf("started:application/vnd.android.package-archive"), events)
        } finally {
            manager.close()
        }
    }

    @Test
    fun pausesWithSocketCloseThenResumesWithRangeAndIfRange206() {
        val body = ByteArray(48 * 1024) { index -> (index % 251).toByte() }
        val firstChunkSize = 16 * 1024
        val server = SequentialFixtureServer(
            listOf(
                { _, output, release ->
                    output.write(
                        (
                            "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: application/octet-stream\r\n" +
                                "Content-Disposition: attachment; filename=\"candy-range-206.bin\"\r\n" +
                                "Content-Length: ${body.size}\r\n" +
                                "ETag: \"etag-206-v1\"\r\n" +
                                "Accept-Ranges: bytes\r\n" +
                                "Connection: close\r\n\r\n"
                            ).encodeToByteArray(),
                    )
                    output.write(body, 0, firstChunkSize)
                    output.flush()
                    release.await(20, TimeUnit.SECONDS)
                },
                { request, output, _ ->
                    val offset = request.headers["range"]
                        ?.removePrefix("bytes=")
                        ?.removeSuffix("-")
                        ?.toIntOrNull()
                        ?: error("Missing Range header: ${request.headers}")
                    val remaining = body.size - offset
                    output.write(
                        (
                            "HTTP/1.1 206 Partial Content\r\n" +
                                "Content-Type: application/octet-stream\r\n" +
                                "Content-Range: bytes $offset-${body.size - 1}/${body.size}\r\n" +
                                "Content-Length: $remaining\r\n" +
                                "ETag: \"etag-206-v1\"\r\n" +
                                "Connection: close\r\n\r\n"
                            ).encodeToByteArray(),
                    )
                    output.write(body, offset, remaining)
                    output.flush()
                },
            ),
        )
        val manager = createManager()
        val firstChunkWritten = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val failure = AtomicReference<GeckoDownloadFailure?>()
        val transferId = AtomicReference<Int>()
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                manager.start(
                    GeckoDownloadTransferRequest(
                        owner = GeckoDownloadOwner("test-profile", isPrivate = false, sessionKey = this),
                        request = WebRequest.Builder("http://127.0.0.1:${server.port}/range-206")
                            .method("GET")
                            .build(),
                        fetchFlags = GeckoWebExecutor.FETCH_FLAGS_NONE,
                        retryable = true,
                    ),
                    object : GeckoDownloadTransferListener {
                        override fun onStarted(start: GeckoDownloadTransferStart) {
                            transferId.set(start.id)
                            savedNames += start.fileName
                        }

                        override fun onProgress(bytesReceived: Long, totalBytes: Long) {
                            if (bytesReceived > 0L) firstChunkWritten.countDown()
                        }

                        override fun onComplete(bytesReceived: Long) {
                            completed.countDown()
                        }

                        override fun onFailed(reason: GeckoDownloadFailure) {
                            failure.set(reason)
                            completed.countDown()
                        }
                    },
                )
            }
            assertTrue("initial chunk did not write", firstChunkWritten.await(20, TimeUnit.SECONDS))
            val entryId = checkNotNull(DownloadRuntimeRegistry.entryForTransfer(transferId.get())).id
            assertTrue(DownloadRuntimeRegistry.togglePause(entryId))
            assertTrue(
                "transfer did not pause",
                waitFor { DownloadRuntimeRegistry.entryForTransfer(transferId.get())?.status == DownloadStatus.Paused },
            )
            server.releaseFirst()
            assertTrue(DownloadRuntimeRegistry.togglePause(entryId))
            assertTrue("resumed 206 transfer did not complete", completed.await(20, TimeUnit.SECONDS))
            assertNull(failure.get())
            assertArrayEquals(body, storedDownload("candy-range-206.bin"))
            assertEquals(2, server.requests.size)
            assertEquals("\"etag-206-v1\"", server.requests[1].headers["if-range"])
            assertTrue(server.requests[1].headers["range"]?.startsWith("bytes=") == true)
        } finally {
            transferId.get()?.let(DownloadRuntimeRegistry::completed)
            manager.close()
            server.close()
        }
    }

    @Test
    fun resumesWith200OkFallbackOverwritesTruncatedFile() {
        val initialBody = ByteArray(24 * 1024) { index -> (index % 251).toByte() }
        val replacementBody = "fresh-200-ok-replacement-payload".encodeToByteArray()
        val server = SequentialFixtureServer(
            listOf(
                { _, output, release ->
                    output.write(
                        (
                            "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: application/octet-stream\r\n" +
                                "Content-Disposition: attachment; filename=\"candy-range-200-fallback.bin\"\r\n" +
                                "Content-Length: ${initialBody.size}\r\n" +
                                "ETag: \"fallback-v1\"\r\n" +
                                "Accept-Ranges: bytes\r\n" +
                                "Connection: close\r\n\r\n"
                            ).encodeToByteArray(),
                    )
                    output.write(initialBody, 0, 16 * 1024)
                    output.flush()
                    release.await(20, TimeUnit.SECONDS)
                },
                { _, output, _ ->
                    output.write(
                        (
                            "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: application/octet-stream\r\n" +
                                "Content-Disposition: attachment; filename=\"candy-range-200-fallback.bin\"\r\n" +
                                "Content-Length: ${replacementBody.size}\r\n" +
                                "ETag: \"fallback-v2\"\r\n" +
                                "Connection: close\r\n\r\n"
                            ).encodeToByteArray(),
                    )
                    output.write(replacementBody)
                    output.flush()
                },
            ),
        )
        val manager = createManager()
        val firstChunkWritten = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val failure = AtomicReference<GeckoDownloadFailure?>()
        val transferId = AtomicReference<Int>()
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                manager.start(
                    GeckoDownloadTransferRequest(
                        owner = GeckoDownloadOwner("test-profile", isPrivate = false, sessionKey = this),
                        request = WebRequest.Builder("http://127.0.0.1:${server.port}/range-200")
                            .method("GET")
                            .build(),
                        fetchFlags = GeckoWebExecutor.FETCH_FLAGS_NONE,
                    ),
                    object : GeckoDownloadTransferListener {
                        override fun onStarted(start: GeckoDownloadTransferStart) {
                            transferId.set(start.id)
                            savedNames += start.fileName
                        }

                        override fun onProgress(bytesReceived: Long, totalBytes: Long) {
                            if (bytesReceived > 0L) firstChunkWritten.countDown()
                        }

                        override fun onComplete(bytesReceived: Long) {
                            completed.countDown()
                        }

                        override fun onFailed(reason: GeckoDownloadFailure) {
                            failure.set(reason)
                            completed.countDown()
                        }
                    },
                )
            }
            assertTrue("initial chunk did not write", firstChunkWritten.await(20, TimeUnit.SECONDS))
            val entryId = checkNotNull(DownloadRuntimeRegistry.entryForTransfer(transferId.get())).id
            assertTrue(DownloadRuntimeRegistry.togglePause(entryId))
            assertTrue(
                "transfer did not pause",
                waitFor { DownloadRuntimeRegistry.entryForTransfer(transferId.get())?.status == DownloadStatus.Paused },
            )
            server.releaseFirst()
            assertTrue(DownloadRuntimeRegistry.togglePause(entryId))
            assertTrue("200 fallback transfer did not complete", completed.await(20, TimeUnit.SECONDS))
            assertNull(failure.get())
            assertArrayEquals(replacementBody, storedDownload("candy-range-200-fallback.bin"))
        } finally {
            transferId.get()?.let(DownloadRuntimeRegistry::completed)
            manager.close()
            server.close()
        }
    }

    @Test
    fun resumesWith416CompleteAlreadyCommitsPartialFile() {
        val body = ByteArray(4096) { index -> ((index * 7) % 251).toByte() }
        val server = SequentialFixtureServer(
            listOf(
                { _, output, release ->
                    output.write(
                        (
                            "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: application/octet-stream\r\n" +
                                "Content-Disposition: attachment; filename=\"candy-range-416-complete.bin\"\r\n" +
                                "ETag: \"complete-v1\"\r\n" +
                                "Accept-Ranges: bytes\r\n\r\n"
                            ).encodeToByteArray(),
                    )
                    output.write(body)
                    output.flush()
                    release.await(20, TimeUnit.SECONDS)
                },
                { request, output, _ ->
                    val offset = request.headers["range"]
                        ?.removePrefix("bytes=")
                        ?.removeSuffix("-")
                        ?.toLongOrNull()
                        ?: error("Missing Range header: ${request.headers}")
                    output.write(
                        (
                            "HTTP/1.1 416 Range Not Satisfiable\r\n" +
                                "Content-Type: application/octet-stream\r\n" +
                                "Content-Range: bytes */$offset\r\n" +
                                "Content-Length: 0\r\n" +
                                "Connection: close\r\n\r\n"
                            ).encodeToByteArray(),
                    )
                    output.flush()
                },
            ),
        )
        val manager = createManager()
        val wroteBytes = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val completedBytes = AtomicReference<Long>()
        val failure = AtomicReference<GeckoDownloadFailure?>()
        val transferId = AtomicReference<Int>()
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                manager.start(
                    GeckoDownloadTransferRequest(
                        owner = GeckoDownloadOwner("test-profile", isPrivate = false, sessionKey = this),
                        request = WebRequest.Builder("http://127.0.0.1:${server.port}/range-416")
                            .method("GET")
                            .build(),
                        fetchFlags = GeckoWebExecutor.FETCH_FLAGS_NONE,
                    ),
                    object : GeckoDownloadTransferListener {
                        override fun onStarted(start: GeckoDownloadTransferStart) {
                            transferId.set(start.id)
                            savedNames += start.fileName
                        }

                        override fun onProgress(bytesReceived: Long, totalBytes: Long) {
                            if (bytesReceived > 0L) wroteBytes.countDown()
                        }

                        override fun onComplete(bytesReceived: Long) {
                            completedBytes.set(bytesReceived)
                            completed.countDown()
                        }

                        override fun onFailed(reason: GeckoDownloadFailure) {
                            failure.set(reason)
                            completed.countDown()
                        }
                    },
                )
            }
            assertTrue("initial bytes did not write", wroteBytes.await(20, TimeUnit.SECONDS))
            Thread.sleep(350)
            val entryId = checkNotNull(DownloadRuntimeRegistry.entryForTransfer(transferId.get())).id
            assertTrue(DownloadRuntimeRegistry.togglePause(entryId))
            assertTrue(
                "transfer did not pause",
                waitFor { DownloadRuntimeRegistry.entryForTransfer(transferId.get())?.status == DownloadStatus.Paused },
            )
            server.releaseFirst()
            assertTrue(DownloadRuntimeRegistry.togglePause(entryId))
            assertTrue("416 commit did not complete", completed.await(20, TimeUnit.SECONDS))
            assertNull(failure.get())
            val expectedCount = requireNotNull(completedBytes.get()).toInt()
            assertTrue(expectedCount > 0)
            assertArrayEquals(
                body.copyOfRange(0, expectedCount),
                storedDownload("candy-range-416-complete.bin"),
            )
        } finally {
            transferId.get()?.let(DownloadRuntimeRegistry::completed)
            manager.close()
            server.close()
        }
    }

    @Test
    fun recoverableDisconnectRetainsPartialAndRetriesWithRange() {
        val body = ByteArray(32 * 1024) { index -> (index % 251).toByte() }
        val firstChunkSize = 8 * 1024
        val server = SequentialFixtureServer(
            listOf(
                { _, output, _ ->
                    output.write(
                        (
                            "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: application/octet-stream\r\n" +
                                "Content-Disposition: attachment; filename=\"candy-disconnect-retry.bin\"\r\n" +
                                "Content-Length: ${body.size}\r\n" +
                                "ETag: \"disconnect-v1\"\r\n" +
                                "Accept-Ranges: bytes\r\n" +
                                "Connection: close\r\n\r\n"
                            ).encodeToByteArray(),
                    )
                    output.write(body, 0, firstChunkSize)
                    output.flush()
                    // Close early without sending remaining bytes to trigger premature EOF retention.
                },
                { request, output, _ ->
                    val offset = request.headers["range"]
                        ?.removePrefix("bytes=")
                        ?.removeSuffix("-")
                        ?.toIntOrNull()
                        ?: error("Missing Range header: ${request.headers}")
                    val remaining = body.size - offset
                    output.write(
                        (
                            "HTTP/1.1 206 Partial Content\r\n" +
                                "Content-Type: application/octet-stream\r\n" +
                                "Content-Range: bytes $offset-${body.size - 1}/${body.size}\r\n" +
                                "Content-Length: $remaining\r\n" +
                                "ETag: \"disconnect-v1\"\r\n" +
                                "Connection: close\r\n\r\n"
                            ).encodeToByteArray(),
                    )
                    output.write(body, offset, remaining)
                    output.flush()
                },
            ),
        )
        val manager = createManager()
        val failed = CountDownLatch(1)
        val failure = AtomicReference<GeckoDownloadFailure?>()
        val firstId = AtomicReference<Int>()
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                manager.start(
                    GeckoDownloadTransferRequest(
                        owner = GeckoDownloadOwner("test-profile", isPrivate = false, sessionKey = this),
                        request = WebRequest.Builder("http://127.0.0.1:${server.port}/disconnect-retry")
                            .method("GET")
                            .build(),
                        fetchFlags = GeckoWebExecutor.FETCH_FLAGS_NONE,
                        retryable = true,
                    ),
                    object : GeckoDownloadTransferListener {
                        override fun onStarted(start: GeckoDownloadTransferStart) {
                            firstId.set(start.id)
                            savedNames += start.fileName
                        }

                        override fun onFailed(reason: GeckoDownloadFailure) {
                            failure.set(reason)
                            failed.countDown()
                        }
                    },
                )
            }
            assertTrue("disconnect failure missing", failed.await(20, TimeUnit.SECONDS))
            assertEquals(GeckoDownloadFailure.Network, failure.get())
            val failedRow = checkNotNull(DownloadRuntimeRegistry.entryForTransfer(firstId.get()))
            assertEquals(DownloadStatus.Failed, failedRow.status)
            assertEquals(DownloadRetry.Available, failedRow.retry)

            assertTrue(DownloadRuntimeRegistry.retry(failedRow.id))
            assertTrue(
                "resumed retry did not save full file",
                waitFor { storedDownload("candy-disconnect-retry.bin")?.contentEquals(body) == true },
            )
            assertTrue("old row stayed", waitFor { DownloadRuntimeRegistry.entryForTransfer(firstId.get()) == null })
            assertEquals(2, server.requests.size)
            assertEquals("bytes=$firstChunkSize-", server.requests[1].headers["range"])
            assertEquals("\"disconnect-v1\"", server.requests[1].headers["if-range"])
        } finally {
            firstId.get()?.let(DownloadRuntimeRegistry::completed)
            manager.close()
            server.close()
        }
    }

    @Test
    fun cancelOwnerRetainsNonPrivateAndCancelsPrivateTransfers() {
        val manager = createManager()
        val publicOwnerKey = Any()
        val privateOwnerKey = Any()
        val publicRelease = CountDownLatch(1)
        val privateRelease = CountDownLatch(1)
        val publicStarted = CountDownLatch(1)
        val privateStarted = CountDownLatch(1)
        val publicCompleted = CountDownLatch(1)
        val privateFailed = CountDownLatch(1)
        val publicId = AtomicReference<Int>()
        val privateId = AtomicReference<Int>()
        val publicFailure = AtomicReference<GeckoDownloadFailure?>()
        val privateFailure = AtomicReference<GeckoDownloadFailure?>()
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                manager.startResponse(
                    owner = GeckoDownloadOwner("default", isPrivate = false, sessionKey = publicOwnerKey),
                    response = WebResponse.Builder("https://example.com/public-owner.bin")
                        .statusCode(200)
                        .header("Content-Type", "application/octet-stream")
                        .header("Content-Disposition", "attachment; filename=\"candy-owner-public.bin\"")
                        .body(BlockingInputStream(publicRelease))
                        .build(),
                    referrer = "https://example.com/public",
                    listener = object : GeckoDownloadTransferListener {
                        override fun onStarted(start: GeckoDownloadTransferStart) {
                            publicId.set(start.id)
                            savedNames += start.fileName
                            publicStarted.countDown()
                        }

                        override fun onComplete(bytesReceived: Long) {
                            publicCompleted.countDown()
                        }

                        override fun onFailed(reason: GeckoDownloadFailure) {
                            publicFailure.set(reason)
                            publicCompleted.countDown()
                        }
                    },
                )
                manager.startResponse(
                    owner = GeckoDownloadOwner("default", isPrivate = true, sessionKey = privateOwnerKey),
                    response = WebResponse.Builder("https://example.com/private-owner.bin")
                        .statusCode(200)
                        .header("Content-Type", "application/octet-stream")
                        .header("Content-Disposition", "attachment; filename=\"candy-owner-private.bin\"")
                        .body(BlockingInputStream(privateRelease))
                        .build(),
                    referrer = "https://example.com/private",
                    listener = object : GeckoDownloadTransferListener {
                        override fun onStarted(start: GeckoDownloadTransferStart) {
                            privateId.set(start.id)
                            savedNames += start.fileName
                            privateStarted.countDown()
                        }

                        override fun onFailed(reason: GeckoDownloadFailure) {
                            privateFailure.set(reason)
                            privateFailed.countDown()
                        }
                    },
                )
            }
            assertTrue("public transfer did not start", publicStarted.await(10, TimeUnit.SECONDS))
            assertTrue("private transfer did not start", privateStarted.await(10, TimeUnit.SECONDS))

            manager.cancelOwner(publicOwnerKey)
            assertEquals(
                DownloadStatus.Running,
                DownloadRuntimeRegistry.entryForTransfer(publicId.get())?.status,
            )

            manager.cancelOwner(privateOwnerKey)
            privateRelease.countDown()
            assertTrue("private transfer was not cancelled", privateFailed.await(10, TimeUnit.SECONDS))
            assertEquals(GeckoDownloadFailure.Cancelled, privateFailure.get())
            assertNull(storedDownload("candy-owner-private.bin"))
            val privateEntry = checkNotNull(DownloadRuntimeRegistry.entryForTransfer(privateId.get()))
            assertEquals(GeckoDownloadRetryRules.privateClosed, privateEntry.retry)
            assertFalse(DownloadRuntimeRegistry.retry(privateEntry.id))

            publicRelease.countDown()
            assertTrue("public transfer did not complete", publicCompleted.await(10, TimeUnit.SECONDS))
            assertNull(publicFailure.get())
            assertNotNull(storedDownload("candy-owner-public.bin"))
        } finally {
            publicRelease.countDown()
            privateRelease.countDown()
            publicId.get()?.let(DownloadRuntimeRegistry::completed)
            privateId.get()?.let(DownloadRuntimeRegistry::completed)
            manager.close()
        }
    }

    @Test
    fun cancelOwnerDuringPendingPrivateRetryTransitionsRowToFailedAndAbortsPartial() {
        val body = ByteArray(32 * 1024) { index -> (index % 251).toByte() }
        val firstChunkSize = 8 * 1024
        val secondFetchPending = CountDownLatch(1)
        val releaseSecond = CountDownLatch(1)
        val server = SequentialFixtureServer(
            listOf(
                { _, output, _ ->
                    output.write(
                        (
                            "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: application/octet-stream\r\n" +
                                "Content-Disposition: attachment; filename=\"candy-private-pending-retry.bin\"\r\n" +
                                "Content-Length: ${body.size}\r\n" +
                                "ETag: \"priv-pending-v1\"\r\n" +
                                "Accept-Ranges: bytes\r\n" +
                                "Connection: close\r\n\r\n"
                            ).encodeToByteArray(),
                    )
                    output.write(body, 0, firstChunkSize)
                    output.flush()
                },
                { _, _, _ ->
                    secondFetchPending.countDown()
                    releaseSecond.await(20, TimeUnit.SECONDS)
                },
            ),
        )
        val entryAborted = AtomicBoolean(false)
        val mediaSink = MediaStoreDownloadStreamSink(context)
        val spyingSink = object : GeckoDownloadStreamSink {
            override fun open(fileName: String, mimeType: String): GeckoDownloadStreamEntry {
                val delegate = mediaSink.open(fileName, mimeType) as ResumableGeckoDownloadStreamEntry
                return object : ResumableGeckoDownloadStreamEntry {
                    override val uri = delegate.uri
                    override val output get() = delegate.output
                    override fun pauseStream() = delegate.pauseStream()
                    override fun reopenForAppend() = delegate.reopenForAppend()
                    override fun reopenForOverwrite() = delegate.reopenForOverwrite()
                    override fun commit() = delegate.commit()
                    override fun abort() {
                        entryAborted.set(true)
                        delegate.abort()
                    }
                    override fun close() = abort()
                }
            }
        }
        val managerRef = AtomicReference<GeckoDownloadTransferManager>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            managerRef.set(GeckoDownloadTransferManager(context, testExecutor(), sink = spyingSink))
        }
        val manager = checkNotNull(managerRef.get())
        val privateOwnerKey = Any()
        val failed = CountDownLatch(1)
        val firstId = AtomicReference<Int>()
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                manager.start(
                    GeckoDownloadTransferRequest(
                        owner = GeckoDownloadOwner("default", isPrivate = true, sessionKey = privateOwnerKey),
                        request = WebRequest.Builder("http://127.0.0.1:${server.port}/private-pending-retry")
                            .method("GET")
                            .build(),
                        fetchFlags = GeckoWebExecutor.FETCH_FLAGS_NONE,
                        retryable = true,
                    ),
                    object : GeckoDownloadTransferListener {
                        override fun onStarted(start: GeckoDownloadTransferStart) {
                            firstId.set(start.id)
                            savedNames += start.fileName
                        }

                        override fun onFailed(reason: GeckoDownloadFailure) {
                            failed.countDown()
                        }
                    },
                )
            }
            assertTrue("initial disconnect did not fail", failed.await(20, TimeUnit.SECONDS))
            val failedRow = checkNotNull(DownloadRuntimeRegistry.entryForTransfer(firstId.get()))
            assertEquals(DownloadStatus.Failed, failedRow.status)
            assertEquals(DownloadRetry.Available, failedRow.retry)

            assertTrue(DownloadRuntimeRegistry.retry(failedRow.id))
            assertTrue("retry fetch did not reach server", secondFetchPending.await(10, TimeUnit.SECONDS))
            assertEquals(
                DownloadStatus.Pending,
                DownloadRuntimeRegistry.entryForTransfer(firstId.get())?.status,
            )

            manager.cancelOwner(privateOwnerKey)

            assertTrue("partial entry was not aborted", waitFor { entryAborted.get() })
            val afterCancel = checkNotNull(DownloadRuntimeRegistry.entryForTransfer(firstId.get()))
            assertEquals(DownloadStatus.Failed, afterCancel.status)
            assertEquals(GeckoDownloadRetryRules.privateClosed, afterCancel.retry)
            assertEquals(0, DownloadRuntimeRegistry.activeRunningTransferCount())
            assertNull(storedDownload("candy-private-pending-retry.bin"))
        } finally {
            releaseSecond.countDown()
            firstId.get()?.let(DownloadRuntimeRegistry::completed)
            manager.close()
            server.close()
        }
    }

    @Test
    fun resumes206CleanlyWhenContentTypeOmittedOnExtensionlessUrl() {
        val body = ByteArray(48 * 1024) { index -> (index % 251).toByte() }
        val firstChunkSize = 16 * 1024
        val server = SequentialFixtureServer(
            listOf(
                { _, output, release ->
                    output.write(
                        (
                            "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: application/pdf\r\n" +
                                "Content-Disposition: attachment; filename=\"extensionless-report.pdf\"\r\n" +
                                "Content-Length: ${body.size}\r\n" +
                                "ETag: \"extless-v1\"\r\n" +
                                "Accept-Ranges: bytes\r\n" +
                                "Connection: close\r\n\r\n"
                            ).encodeToByteArray(),
                    )
                    output.write(body, 0, firstChunkSize)
                    output.flush()
                    release.await(20, TimeUnit.SECONDS)
                },
                { request, output, _ ->
                    val offset = request.headers["range"]
                        ?.removePrefix("bytes=")
                        ?.removeSuffix("-")
                        ?.toIntOrNull()
                        ?: error("Missing Range header: ${request.headers}")
                    val remaining = body.size - offset
                    // Deliberately omit Content-Type and Content-Disposition on 206 extensionless response.
                    output.write(
                        (
                            "HTTP/1.1 206 Partial Content\r\n" +
                                "Content-Range: bytes $offset-${body.size - 1}/${body.size}\r\n" +
                                "Content-Length: $remaining\r\n" +
                                "ETag: \"extless-v1\"\r\n" +
                                "Connection: close\r\n\r\n"
                            ).encodeToByteArray(),
                    )
                    output.write(body, offset, remaining)
                    output.flush()
                },
            ),
        )
        val manager = createManager()
        val firstChunkWritten = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val failure = AtomicReference<GeckoDownloadFailure?>()
        val transferId = AtomicReference<Int>()
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                manager.start(
                    GeckoDownloadTransferRequest(
                        owner = GeckoDownloadOwner("test-profile", isPrivate = false, sessionKey = this),
                        request = WebRequest.Builder("http://127.0.0.1:${server.port}/download")
                            .method("GET")
                            .build(),
                        fetchFlags = GeckoWebExecutor.FETCH_FLAGS_NONE,
                    ),
                    object : GeckoDownloadTransferListener {
                        override fun onStarted(start: GeckoDownloadTransferStart) {
                            transferId.set(start.id)
                            savedNames += start.fileName
                        }

                        override fun onProgress(bytesReceived: Long, totalBytes: Long) {
                            if (bytesReceived > 0L) firstChunkWritten.countDown()
                        }

                        override fun onComplete(bytesReceived: Long) {
                            completed.countDown()
                        }

                        override fun onFailed(reason: GeckoDownloadFailure) {
                            failure.set(reason)
                            completed.countDown()
                        }
                    },
                )
            }
            assertTrue("initial chunk did not write", firstChunkWritten.await(20, TimeUnit.SECONDS))
            val entryId = checkNotNull(DownloadRuntimeRegistry.entryForTransfer(transferId.get())).id
            assertTrue(DownloadRuntimeRegistry.togglePause(entryId))
            assertTrue(
                "transfer did not pause",
                waitFor { DownloadRuntimeRegistry.entryForTransfer(transferId.get())?.status == DownloadStatus.Paused },
            )
            server.releaseFirst()
            assertTrue(DownloadRuntimeRegistry.togglePause(entryId))
            assertTrue("extensionless 206 resume did not complete", completed.await(20, TimeUnit.SECONDS))
            assertNull(failure.get())
            assertArrayEquals(body, storedDownload("extensionless-report.pdf"))
        } finally {
            transferId.get()?.let(DownloadRuntimeRegistry::completed)
            manager.close()
            server.close()
        }
    }

    @Test
    fun cancelsPausedResponseAndDeletesIncompleteSink() {
        val failed = CountDownLatch(1)
        val aborted = AtomicBoolean(false)
        val failure = AtomicReference<GeckoDownloadFailure>()
        val entry = object : GeckoDownloadStreamEntry {
            override val uri = android.net.Uri.parse("content://media/external/downloads/46")
            override val output = ByteArrayOutputStream()
            override fun commit() = error("Cancelled transfer must not commit")
            override fun abort() {
                aborted.set(true)
            }
            override fun close() = abort()
        }
        val managerRef = AtomicReference<GeckoDownloadTransferManager>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val manager = GeckoDownloadTransferManager(
                context = context,
                executor = testExecutor(),
                sink = object : GeckoDownloadStreamSink {
                    override fun open(fileName: String, mimeType: String): GeckoDownloadStreamEntry = entry
                },
            )
            managerRef.set(manager)
            manager.startResponse(
                owner = GeckoDownloadOwner("test-profile", isPrivate = false, sessionKey = this),
                response = WebResponse.Builder("https://example.com/cancel-paused.bin")
                    .statusCode(200)
                    .header("Content-Type", "application/octet-stream")
                    .body(ByteArrayInputStream("cancel".encodeToByteArray()))
                    .build(),
                referrer = null,
                listener = object : GeckoDownloadTransferListener {
                    override fun onStarted(start: GeckoDownloadTransferStart) {
                        assertTrue(DownloadRuntimeRegistry.togglePause(-47L))
                    }

                    override fun onFailed(reason: GeckoDownloadFailure) {
                        failure.set(reason)
                        failed.countDown()
                    }
                },
            )
        }
        val manager = requireNotNull(managerRef.get())
        try {
            assertTrue(DownloadRuntimeRegistry.cancel(-47L))
            assertTrue("cancel callback missing", failed.await(10, TimeUnit.SECONDS))
            assertEquals(GeckoDownloadFailure.Cancelled, failure.get())
            assertTrue(aborted.get())
            assertFalse(DownloadRuntimeRegistry.togglePause(-47L))
            val cancelled = DownloadRuntimeRegistry.snapshot().single { it.id == -47L }
            assertEquals(DownloadStatus.Cancelled, cancelled.status)
            DownloadRuntimeRegistry.clear(listOf(cancelled.id))
        } finally {
            manager.close()
        }
    }

    @Test
    fun cancelDuringSinkOpenAbortsLateEntryWithoutStartingRuntimeProgress() {
        val openEntered = CountDownLatch(1)
        val allowOpen = CountDownLatch(1)
        val aborted = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val failure = AtomicReference<GeckoDownloadFailure?>()
        val entry = object : GeckoDownloadStreamEntry {
            override val uri = android.net.Uri.parse("content://media/external/downloads/43")
            override val output = ByteArrayOutputStream()

            override fun commit() = Unit

            override fun abort() {
                aborted.countDown()
            }

            override fun close() = abort()
        }
        val server = ServerSocket(0)
        val managerRef = AtomicReference<GeckoDownloadTransferManager>()
        try {
            Thread {
                server.use { socket ->
                    socket.accept().use { client ->
                        val input = client.getInputStream().bufferedReader()
                        while (true) {
                            if (input.readLine().isNullOrEmpty()) break
                        }
                        client.getOutputStream().use { output ->
                            output.write(
                                (
                                    "HTTP/1.1 200 OK\r\n" +
                                        "Content-Type: application/octet-stream\r\n" +
                                        "Content-Length: 4\r\n" +
                                        "Connection: close\r\n\r\n" +
                                        "race"
                                    ).encodeToByteArray(),
                            )
                        }
                    }
                }
            }.start()
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                managerRef.set(
                    GeckoDownloadTransferManager(
                        context = context,
                        executor = testExecutor(),
                        sink = object : GeckoDownloadStreamSink {
                            override fun open(
                                fileName: String,
                                mimeType: String,
                            ): GeckoDownloadStreamEntry {
                                openEntered.countDown()
                                check(allowOpen.await(10, TimeUnit.SECONDS))
                                return entry
                            }
                        },
                    ),
                )
            }
            val manager = checkNotNull(managerRef.get())
            val cancellationRef = AtomicReference<GeckoDownloadCancellation?>()
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                cancellationRef.set(
                    manager.start(
                        transfer = GeckoDownloadTransferRequest(
                            owner = GeckoDownloadOwner(
                                "test-profile",
                                isPrivate = false,
                                sessionKey = this,
                            ),
                            request = WebRequest.Builder(
                                "http://127.0.0.1:${server.localPort}/setup-race",
                            ).build(),
                            fetchFlags = GeckoWebExecutor.FETCH_FLAGS_NONE,
                        ),
                        listener = object : GeckoDownloadTransferListener {
                            override fun onStarted(start: GeckoDownloadTransferStart) = Unit

                            override fun onFailed(reason: GeckoDownloadFailure) {
                                failure.set(reason)
                                finished.countDown()
                            }
                        },
                    ),
                )
            }
            val cancellation = checkNotNull(cancellationRef.get())
            assertTrue("sink did not open", openEntered.await(10, TimeUnit.SECONDS))

            cancellation.cancel()
            allowOpen.countDown()

            assertTrue("cancel callback missing", finished.await(10, TimeUnit.SECONDS))
            assertTrue("late entry was not aborted", aborted.await(10, TimeUnit.SECONDS))
            assertEquals(GeckoDownloadFailure.Cancelled, failure.get())
            assertTrue(DownloadRuntimeRegistry.snapshot().isEmpty())
        } finally {
            allowOpen.countDown()
            runCatching(server::close)
            managerRef.get()?.close()
        }
    }

    @Test
    fun cancelledLinkDownloadStartsAgainByGetAndSavesTheSameFile() {
        val body = ByteArray(64 * 1024) { index -> (index % 251).toByte() }
        val server = SequentialFixtureServer(
            // The first answer sends a little and waits until the test has cancelled it.
            { output, release ->
                output.write(fileHeaders("candy-retry-fixture.bin", "application/octet-stream", body.size))
                output.write(body, 0, 1024)
                output.flush()
                release.await(20, TimeUnit.SECONDS)
            },
            { output, _ ->
                output.write(fileHeaders("candy-retry-fixture.bin", "application/octet-stream", body.size))
                output.write(body)
                output.flush()
            },
        )
        val manager = createManager()
        val firstId = AtomicReference<Int>()
        try {
            val started = CountDownLatch(1)
            val cancelled = CountDownLatch(1)
            val cancellation = AtomicReference<GeckoDownloadCancellation?>()
            val page = "http://127.0.0.1:${server.port}/page"
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                cancellation.set(
                    manager.start(
                        GeckoDownloadTransferRequest(
                            owner = GeckoDownloadOwner("test-profile", isPrivate = false, sessionKey = this),
                            request = WebRequest.Builder("http://127.0.0.1:${server.port}/file")
                                .method("GET")
                                .referrer(page)
                                .build(),
                            fetchFlags = GeckoWebExecutor.FETCH_FLAGS_NONE,
                            retryable = true,
                        ),
                        object : GeckoDownloadTransferListener {
                            override fun onStarted(start: GeckoDownloadTransferStart) {
                                firstId.set(start.id)
                                savedNames += start.fileName
                                started.countDown()
                            }

                            override fun onFailed(reason: GeckoDownloadFailure) {
                                if (reason == GeckoDownloadFailure.Cancelled) cancelled.countDown()
                            }
                        },
                    ),
                )
            }
            assertTrue("download did not start", started.await(20, TimeUnit.SECONDS))
            checkNotNull(cancellation.get()).cancel()
            assertTrue("download was not cancelled", cancelled.await(10, TimeUnit.SECONDS))
            server.releaseFirst()
            val failedRow = checkNotNull(DownloadRuntimeRegistry.entryForTransfer(firstId.get()))
            assertEquals(DownloadStatus.Cancelled, failedRow.status)
            assertEquals(DownloadRetry.Available, failedRow.retry)

            assertTrue(DownloadRuntimeRegistry.retry(failedRow.id))

            assertTrue(
                "retried file was not saved",
                waitFor { storedDownload("candy-retry-fixture.bin")?.contentEquals(body) == true },
            )
            assertTrue("the old row stayed", waitFor { DownloadRuntimeRegistry.entryForTransfer(firstId.get()) == null })
            val (first, second) = server.requests
            assertTrue(second.requestLine, second.requestLine.startsWith("GET /file "))
            // Gecko trims the referrer by its policy (to the origin here); the retry sends what the first did.
            assertNotNull(first.headers["referer"])
            assertEquals(first.headers["referer"], second.headers["referer"])
        } finally {
            server.releaseFirst()
            firstId.get()?.let(DownloadRuntimeRegistry::completed)
            manager.close()
            server.close()
        }
    }

    @Test
    fun retryThatGetsAnotherFileSavesNothingAndNamesThePage() {
        val server = SequentialFixtureServer(
            // A page's form answered by GET: the server sends its HTML page, not the report.
            { output, _ ->
                val page = "<html><body>Sign in again</body></html>".encodeToByteArray()
                output.write(
                    (
                        "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n" +
                            "Content-Length: ${page.size}\r\nConnection: close\r\n\r\n"
                        ).encodeToByteArray(),
                )
                output.write(page)
                output.flush()
            },
        )
        val manager = createManager()
        val release = CountDownLatch(1)
        val firstId = AtomicReference<Int>()
        try {
            val started = CountDownLatch(1)
            val cancelled = CountDownLatch(1)
            val cancellation = AtomicReference<GeckoDownloadCancellation?>()
            val page = "http://127.0.0.1:${server.port}/form"
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                cancellation.set(
                    manager.startResponse(
                        owner = GeckoDownloadOwner("test-profile", isPrivate = false, sessionKey = this),
                        response = WebResponse.Builder("http://127.0.0.1:${server.port}/report")
                            .statusCode(200)
                            .header("Content-Type", "application/pdf")
                            .header("Content-Disposition", "attachment; filename=\"candy-retry-report.pdf\"")
                            .body(BlockingInputStream(release))
                            .build(),
                        referrer = page,
                        listener = object : GeckoDownloadTransferListener {
                            override fun onStarted(start: GeckoDownloadTransferStart) {
                                firstId.set(start.id)
                                savedNames += start.fileName
                                started.countDown()
                            }

                            override fun onFailed(reason: GeckoDownloadFailure) {
                                if (reason == GeckoDownloadFailure.Cancelled) cancelled.countDown()
                            }
                        },
                    ),
                )
            }
            assertTrue("download did not start", started.await(20, TimeUnit.SECONDS))
            checkNotNull(cancellation.get()).cancel()
            release.countDown()
            assertTrue("download was not cancelled", cancelled.await(10, TimeUnit.SECONDS))
            val failedRow = checkNotNull(DownloadRuntimeRegistry.entryForTransfer(firstId.get()))
            assertEquals(DownloadRetry.Available, failedRow.retry)

            assertTrue(DownloadRuntimeRegistry.retry(failedRow.id))

            assertTrue(
                "the retry did not end",
                waitFor { DownloadRuntimeRegistry.entryForTransfer(firstId.get())?.status == DownloadStatus.Failed },
            )
            assertEquals(
                DownloadRetry.Unavailable(DownloadRetryUnavailable.ResponseChanged, pageUrl = page),
                DownloadRuntimeRegistry.entryForTransfer(firstId.get())?.retry,
            )
            assertFalse(DownloadRuntimeRegistry.retry(failedRow.id))
            assertNull(storedDownload("candy-retry-report.pdf"))
            assertTrue(server.requests.single().requestLine.startsWith("GET /report "))
        } finally {
            release.countDown()
            firstId.get()?.let(DownloadRuntimeRegistry::completed)
            manager.close()
            server.close()
        }
    }

    private fun createManager(): GeckoDownloadTransferManager {
        val managerRef = AtomicReference<GeckoDownloadTransferManager>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            managerRef.set(GeckoDownloadTransferManager(context, testExecutor()))
        }
        return checkNotNull(managerRef.get())
    }

    private fun fileHeaders(name: String, mimeType: String, length: Int): ByteArray = (
        "HTTP/1.1 200 OK\r\n" +
            "Content-Type: $mimeType\r\n" +
            "Content-Disposition: attachment; filename=\"$name\"\r\n" +
            "Content-Length: $length\r\n" +
            "Connection: close\r\n\r\n"
        ).encodeToByteArray()

    private fun waitFor(timeoutMillis: Long = 20_000L, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(100)
        }
        return condition()
    }

    /** Sends a few bytes, then blocks reading until [release]; a transfer stays open until cancelled. */
    private class BlockingInputStream(private val release: CountDownLatch) : java.io.InputStream() {
        private var sent = 0

        override fun read(): Int {
            if (sent < 512) return (sent++ % 251)
            release.await(20, TimeUnit.SECONDS)
            return -1
        }
    }

    private class FixtureRequest(val requestLine: String, val headers: Map<String, String>)

    /** Answers one connection after another with [responders]; each gets the request, output, and release latch. */
    private class SequentialFixtureServer(
        responders: List<(FixtureRequest, java.io.OutputStream, CountDownLatch) -> Unit>,
    ) : AutoCloseable {
        constructor(vararg responders: (java.io.OutputStream, CountDownLatch) -> Unit) : this(
            responders.map { responder ->
                { _, output, release -> responder(output, release) }
            },
        )

        private val socket = ServerSocket(0)
        private val firstRelease = CountDownLatch(1)
        val port: Int = socket.localPort
        val requests: MutableList<FixtureRequest> = java.util.concurrent.CopyOnWriteArrayList()

        init {
            Thread {
                runCatching {
                    responders.forEach { respond ->
                        socket.accept().use { client ->
                            val input = client.getInputStream().bufferedReader()
                            val requestLine = input.readLine().orEmpty()
                            val headers = linkedMapOf<String, String>()
                            while (true) {
                                val line = input.readLine()
                                if (line.isNullOrEmpty()) break
                                val separator = line.indexOf(':')
                                if (separator > 0) {
                                    headers[line.substring(0, separator).lowercase()] =
                                        line.substring(separator + 1).trim()
                                }
                            }
                            val request = FixtureRequest(requestLine, headers)
                            requests += request
                            respond(request, client.getOutputStream(), firstRelease)
                        }
                    }
                }
            }.apply { isDaemon = true }.start()
        }

        fun releaseFirst() = firstRelease.countDown()

        override fun close() {
            firstRelease.countDown()
            runCatching(socket::close)
        }
    }

    private fun storedDownload(name: String): ByteArray? = context.contentResolver.query(
        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
        arrayOf(MediaStore.Downloads._ID),
        "${MediaStore.Downloads.DISPLAY_NAME} = ?",
        arrayOf(name),
        null,
    )?.use { cursor ->
        if (!cursor.moveToFirst()) null else {
            val id = cursor.getLong(0)
            context.contentResolver.openInputStream(
                android.content.ContentUris.withAppendedId(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    id,
                ),
            )?.use { input -> input.readBytes() }
        }
    }

    private fun testExecutor(): GeckoWebExecutor {
        val handle = GeckoRuntimeOwner.getOrCreate(context) as GeckoViewRuntimeHandle
        val runtimeField = GeckoViewRuntimeHandle::class.java.getDeclaredField("runtime").apply {
            isAccessible = true
        }
        return GeckoWebExecutor(runtimeField.get(handle) as GeckoRuntime)
    }
}
