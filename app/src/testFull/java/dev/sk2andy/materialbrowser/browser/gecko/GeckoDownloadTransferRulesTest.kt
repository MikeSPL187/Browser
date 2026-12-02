package dev.sk2andy.materialbrowser.browser.gecko

import android.net.Uri
import dev.sk2andy.materialbrowser.browser.downloads.DownloadResumeValidator
import dev.sk2andy.materialbrowser.browser.downloads.PartialFailureCause
import dev.sk2andy.materialbrowser.browser.downloads.ResumableDownloadRules
import dev.sk2andy.materialbrowser.browser.downloads.ResumableDownloadState
import dev.sk2andy.materialbrowser.browser.downloads.ResumeRequestHeaders
import dev.sk2andy.materialbrowser.browser.downloads.ResumeResponseAction
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadResponseRules
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadRetryRules
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadStreamEntry
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadTransferMetadata
import dev.sk2andy.materialbrowser.data.DownloadRuntimeRegistry
import dev.sk2andy.materialbrowser.data.SafeDownloadValues
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GeckoDownloadTransferRulesTest {
    @Test
    fun `cancelOwner cancels only matching private session by identity`() {
        val privateKey = Any()
        val otherKey = Any()
        val publicKey = Any()

        val privateOwner = GeckoDownloadOwner("default", isPrivate = true, sessionKey = privateKey)
        val publicOwner = GeckoDownloadOwner("default", isPrivate = false, sessionKey = publicKey)

        assertTrue(GeckoDownloadTransferRules.shouldCancelOnOwnerClose(privateOwner, privateKey))
        assertFalse(GeckoDownloadTransferRules.shouldCancelOnOwnerClose(privateOwner, otherKey))
        assertFalse(GeckoDownloadTransferRules.shouldCancelOnOwnerClose(publicOwner, publicKey))

        val equalStringA = String("session-1".toCharArray())
        val equalStringB = String("session-1".toCharArray())
        val stringKeyOwner = GeckoDownloadOwner("default", isPrivate = true, sessionKey = equalStringA)
        assertFalse(GeckoDownloadTransferRules.shouldCancelOnOwnerClose(stringKeyOwner, equalStringB))
    }

    @Test
    fun `shouldForgetRetryOnOwnerClose forgets only matching private tickets`() {
        val privateKey = Any()
        val otherKey = Any()

        assertTrue(
            GeckoDownloadTransferRules.shouldForgetRetryOnOwnerClose(
                isPrivate = true,
                ticketOwnerKey = privateKey,
                ownerKey = privateKey,
            ),
        )
        assertFalse(
            GeckoDownloadTransferRules.shouldForgetRetryOnOwnerClose(
                isPrivate = true,
                ticketOwnerKey = null,
                ownerKey = privateKey,
            ),
        )
        assertFalse(
            GeckoDownloadTransferRules.shouldForgetRetryOnOwnerClose(
                isPrivate = true,
                ticketOwnerKey = otherKey,
                ownerKey = privateKey,
            ),
        )
        assertFalse(
            GeckoDownloadTransferRules.shouldForgetRetryOnOwnerClose(
                isPrivate = false,
                ticketOwnerKey = privateKey,
                ownerKey = privateKey,
            ),
        )
    }

    @Test
    fun `isPrematureEof detects truncated known-length streams without flagging unknown length`() {
        assertTrue(GeckoDownloadTransferRules.isPrematureEof(received = 512L, totalBytes = 1024L))
        assertFalse(GeckoDownloadTransferRules.isPrematureEof(received = 1024L, totalBytes = 1024L))
        assertFalse(GeckoDownloadTransferRules.isPrematureEof(received = 2048L, totalBytes = 1024L))
        assertFalse(GeckoDownloadTransferRules.isPrematureEof(received = 512L, totalBytes = -1L))
        assertFalse(GeckoDownloadTransferRules.isPrematureEof(received = 0L, totalBytes = 0L))
    }

    @Test
    fun `shouldRetainPartialOnDisconnect requires non-cancelled resumable sink with bytes and retry source`() {
        assertTrue(
            GeckoDownloadTransferRules.shouldRetainPartialOnDisconnect(
                isResumableSink = true,
                received = 1L,
                hasRetrySource = true,
                cancelled = false,
            ),
        )
        assertFalse(
            GeckoDownloadTransferRules.shouldRetainPartialOnDisconnect(
                isResumableSink = false,
                received = 1024L,
                hasRetrySource = true,
                cancelled = false,
            ),
        )
        assertFalse(
            GeckoDownloadTransferRules.shouldRetainPartialOnDisconnect(
                isResumableSink = true,
                received = 0L,
                hasRetrySource = true,
                cancelled = false,
            ),
        )
        assertFalse(
            GeckoDownloadTransferRules.shouldRetainPartialOnDisconnect(
                isResumableSink = true,
                received = 1024L,
                hasRetrySource = false,
                cancelled = false,
            ),
        )
        assertFalse(
            GeckoDownloadTransferRules.shouldRetainPartialOnDisconnect(
                isResumableSink = true,
                received = 1024L,
                hasRetrySource = true,
                cancelled = true,
            ),
        )
    }

    @Test
    fun `canResumeFrom allows only paused non-terminal non-cancelled non-closed transfers`() {
        assertTrue(
            GeckoDownloadTransferRules.canResumeFrom(
                state = TransferState.Paused,
                closed = false,
                cancelled = false,
                terminal = false,
            ),
        )
        listOf(
            TransferState.Connecting,
            TransferState.Running,
            TransferState.Failed,
            TransferState.Cancelled,
            TransferState.Terminal,
        ).forEach { nonPausedState ->
            assertFalse(
                GeckoDownloadTransferRules.canResumeFrom(
                    state = nonPausedState,
                    closed = false,
                    cancelled = false,
                    terminal = false,
                ),
            )
        }
        assertFalse(
            GeckoDownloadTransferRules.canResumeFrom(
                state = TransferState.Paused,
                closed = true,
                cancelled = false,
                terminal = false,
            ),
        )
        assertFalse(
            GeckoDownloadTransferRules.canResumeFrom(
                state = TransferState.Paused,
                closed = false,
                cancelled = true,
                terminal = false,
            ),
        )
        assertFalse(
            GeckoDownloadTransferRules.canResumeFrom(
                state = TransferState.Paused,
                closed = false,
                cancelled = false,
                terminal = true,
            ),
        )
    }

    @Test
    fun `retained resume context preserves validator headers and synthetic suggested filename`() {
        val validator = ResumableDownloadRules.parseValidator(
            eTag = "\"release-v3\"",
            lastModified = "Wed, 21 Oct 2015 07:28:00 GMT",
            acceptRanges = "bytes",
        )
        val state = ResumableDownloadState(
            url = "https://cdn.example.com/download?id=99",
            referrer = "https://example.com/files",
            fileName = "invoice-2026.pdf",
            mimeType = "application/pdf",
            bytesWritten = 4096L,
            totalBytes = 8192L,
            validator = validator,
        )
        val fakeEntry = FakeStreamEntry()
        val retained = RetainedResumeContext(entry = fakeEntry, state = state)

        assertSame(fakeEntry, retained.entry)
        assertEquals(
            ResumeRequestHeaders(rangeHeader = "bytes=4096-", ifRangeHeader = "\"release-v3\""),
            ResumableDownloadRules.buildResumeHeaders(retained.state),
        )

        // When a 206 resume response omits Content-Disposition, syntheticContentDisposition keeps fileName.
        val syntheticDisposition = GeckoDownloadResponseRules.syntheticContentDisposition(retained.state.fileName)
        val resolvedName = SafeDownloadValues.fileName(
            "https://cdn.example.com/download?id=99",
            syntheticDisposition,
            "application/pdf",
        )
        val expected = GeckoDownloadTransferMetadata(
            fileName = retained.state.fileName,
            mimeType = retained.state.mimeType,
            sourceUrl = retained.state.url,
        )
        val actual = GeckoDownloadTransferMetadata(
            fileName = resolvedName,
            mimeType = "application/pdf",
            sourceUrl = "https://cdn.example.com/download?id=99",
        )
        assertTrue(GeckoDownloadRetryRules.isSameFile(expected, actual))
    }

    @Test
    fun `204 and 205 never truncate partial files and 416 mismatch restarts once`() {
        val validator = DownloadResumeValidator(eTag = "\"v1\"", acceptRanges = "bytes")

        assertEquals(
            ResumeResponseAction.FailRetainingPartial(204),
            ResumableDownloadRules.evaluateResumeResponse(
                requestedOffset = 1024L,
                previousTotalBytes = 4096L,
                previousValidator = validator,
                sameFileMetadata = true,
                statusCode = 204,
                contentRangeHeader = null,
                contentLengthHeader = 0L,
                responseValidator = validator,
                restartFromZeroAttempts = 0,
            ),
        )
        assertEquals(
            ResumeResponseAction.FailRetainingPartial(205),
            ResumableDownloadRules.evaluateResumeResponse(
                requestedOffset = 1024L,
                previousTotalBytes = 4096L,
                previousValidator = validator,
                sameFileMetadata = true,
                statusCode = 205,
                contentRangeHeader = null,
                contentLengthHeader = 0L,
                responseValidator = validator,
                restartFromZeroAttempts = 0,
            ),
        )

        assertEquals(
            ResumeResponseAction.RetryWithoutRangeFromZero,
            ResumableDownloadRules.evaluateResumeResponse(
                requestedOffset = 5000L,
                previousTotalBytes = 5000L,
                previousValidator = validator,
                sameFileMetadata = true,
                statusCode = 416,
                contentRangeHeader = "bytes */2000",
                contentLengthHeader = 0L,
                responseValidator = validator,
                restartFromZeroAttempts = 0,
            ),
        )
        assertEquals(
            ResumeResponseAction.FailRetainingPartial(416),
            ResumableDownloadRules.evaluateResumeResponse(
                requestedOffset = 5000L,
                previousTotalBytes = 5000L,
                previousValidator = validator,
                sameFileMetadata = true,
                statusCode = 416,
                contentRangeHeader = "bytes */2000",
                contentLengthHeader = 0L,
                responseValidator = validator,
                restartFromZeroAttempts = 1,
            ),
        )
    }

    @Test
    fun `explicit cancel and ticket eviction abort retained partial entries`() {
        assertTrue(ResumableDownloadRules.shouldDeletePartialOnFailure(PartialFailureCause.ExplicitCancel))
        assertTrue(ResumableDownloadRules.shouldDeletePartialOnFailure(PartialFailureCause.PrivateClosed))
        assertFalse(ResumableDownloadRules.shouldDeletePartialOnFailure(PartialFailureCause.Paused))
        assertFalse(
            ResumableDownloadRules.shouldDeletePartialOnFailure(
                PartialFailureCause.RecoverableNetworkOrHttpFailure,
            ),
        )

        val ids = List(DownloadRuntimeRegistry.MAX_RETRIES + 1) { DownloadRuntimeRegistry.nextTransferId() }
        val entries = ids.map { FakeStreamEntry() }
        try {
            ids.forEachIndexed { index, id ->
                val retainedEntry = entries[index]
                DownloadRuntimeRegistry.started(
                    id = id,
                    name = "partial-$index.bin",
                    source = "https://example.com/partial-$index.bin",
                    mime = "application/octet-stream",
                    total = 1024L,
                    startedAt = index.toLong(),
                )
                DownloadRuntimeRegistry.failed(id, cancelled = false, updatedAt = index.toLong())
                assertTrue(
                    DownloadRuntimeRegistry.offerRetry(
                        id = id,
                        onEvicted = { retainedEntry.abort() },
                        start = { true },
                    ),
                )
            }
            assertTrue(entries.first().aborted)
            assertFalse(entries.last().aborted)
        } finally {
            ids.forEach(DownloadRuntimeRegistry::completed)
        }
        assertTrue(entries.last().aborted)
    }

    private class FakeStreamEntry : GeckoDownloadStreamEntry {
        var aborted = false
        override val uri: Uri get() = error("Uri unused in Looper-free JVM test")
        override val output: OutputStream = ByteArrayOutputStream()
        override fun commit() = Unit
        override fun abort() {
            aborted = true
        }
        override fun close() = abort()
    }
}
