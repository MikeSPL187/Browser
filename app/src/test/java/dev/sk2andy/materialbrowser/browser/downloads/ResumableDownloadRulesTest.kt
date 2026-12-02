package dev.sk2andy.materialbrowser.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResumableDownloadRulesTest {
    @Test
    fun `validator prefers strong ETag over Last-Modified and rejects weak ETag for If-Range`() {
        val strong = ResumableDownloadRules.parseValidator(
            eTag = " \"abc-123\" ",
            lastModified = "Wed, 21 Oct 2015 07:28:00 GMT",
            acceptRanges = "bytes",
        )
        assertEquals("\"abc-123\"", strong.strongETag)
        assertEquals("\"abc-123\"", strong.ifRangeHeader)
        assertTrue(strong.supportsByteRanges)

        val weakUpper = ResumableDownloadRules.parseValidator(
            eTag = "W/\"weak-1\"",
            lastModified = "Wed, 21 Oct 2015 07:28:00 GMT",
            acceptRanges = null,
        )
        assertNull(weakUpper.strongETag)
        assertEquals("Wed, 21 Oct 2015 07:28:00 GMT", weakUpper.ifRangeHeader)
        assertTrue(weakUpper.supportsByteRanges)

        val weakLower = ResumableDownloadRules.parseValidator(
            eTag = "w/\"weak-2\"",
            lastModified = null,
            acceptRanges = "none",
        )
        assertNull(weakLower.strongETag)
        assertNull(weakLower.ifRangeHeader)
        assertFalse(weakLower.supportsByteRanges)
    }

    @Test
    fun `validator sanitizes CR LF NUL and treats Accept-Ranges none case-insensitively`() {
        val injected = ResumableDownloadRules.parseValidator(
            eTag = "\"bad\r\nX-Injected: 1\"",
            lastModified = "Wed, 21 Oct 2015 07:28:00 GMT\u0000",
            acceptRanges = " NONE ",
        )
        assertNull(injected.eTag)
        assertNull(injected.lastModified)
        assertNull(injected.strongETag)
        assertNull(injected.ifRangeHeader)
        assertFalse(injected.supportsByteRanges)
    }

    @Test
    fun `buildResumeHeaders omits Range when offset is zero, non-http, or Accept-Ranges none`() {
        val base = ResumableDownloadState(
            url = "https://example.com/archive.zip",
            referrer = null,
            fileName = "archive.zip",
            mimeType = "application/zip",
            bytesWritten = 1024L,
            totalBytes = 4096L,
            validator = DownloadResumeValidator(eTag = "\"v1\"", acceptRanges = "bytes"),
        )

        assertEquals(
            ResumeRequestHeaders(rangeHeader = "bytes=1024-", ifRangeHeader = "\"v1\""),
            ResumableDownloadRules.buildResumeHeaders(base),
        )
        assertEquals(
            ResumeRequestHeaders(rangeHeader = null, ifRangeHeader = null),
            ResumableDownloadRules.buildResumeHeaders(base.copy(bytesWritten = 0L)),
        )
        assertEquals(
            ResumeRequestHeaders(rangeHeader = null, ifRangeHeader = null),
            ResumableDownloadRules.buildResumeHeaders(
                base.copy(validator = base.validator.copy(acceptRanges = "none")),
            ),
        )
        assertEquals(
            ResumeRequestHeaders(rangeHeader = null, ifRangeHeader = null),
            ResumableDownloadRules.buildResumeHeaders(
                base.copy(url = "blob:https://example.com/1234"),
            ),
        )
        assertEquals(
            ResumeRequestHeaders(rangeHeader = null, ifRangeHeader = null),
            ResumableDownloadRules.buildResumeHeaders(
                base.copy(url = "data:application/octet-stream;base64,AA=="),
            ),
        )
    }

    @Test
    fun `parseContentRange parses standard, unknown total, and unsatisfied forms and rejects malformed`() {
        assertEquals(
            ContentRangeSpec(start = 0L, end = 99L, completeLength = 200L),
            ResumableDownloadRules.parseContentRange("bytes 0-99/200"),
        )
        assertEquals(
            ContentRangeSpec(start = 512L, end = 1023L, completeLength = null),
            ResumableDownloadRules.parseContentRange("BYTES 512-1023/*"),
        )
        assertEquals(
            ContentRangeSpec(start = null, end = null, completeLength = 4096L),
            ResumableDownloadRules.parseContentRange("bytes */4096"),
        )
        assertEquals(
            ContentRangeSpec(start = null, end = null, completeLength = null),
            ResumableDownloadRules.parseContentRange("bytes */*"),
        )

        assertNull(ResumableDownloadRules.parseContentRange(null))
        assertNull(ResumableDownloadRules.parseContentRange(""))
        assertNull(ResumableDownloadRules.parseContentRange("items 0-10/20"))
        assertNull(ResumableDownloadRules.parseContentRange("bytes 50-40/100"))
        assertNull(ResumableDownloadRules.parseContentRange("bytes 0-100/100"))
        assertNull(ResumableDownloadRules.parseContentRange("bytes 0-99/50"))
        assertNull(ResumableDownloadRules.parseContentRange("bytes 0-99"))
        assertNull(ResumableDownloadRules.parseContentRange("bytes -1-99/100"))
    }

    @Test
    fun `evaluateResumeResponse handles 206 append, start at zero, misaligned, and ETag mismatch`() {
        val prevValidator = DownloadResumeValidator(eTag = "\"v1\"", acceptRanges = "bytes")

        val append = ResumableDownloadRules.evaluateResumeResponse(
            requestedOffset = 500L,
            previousTotalBytes = 1000L,
            previousValidator = prevValidator,
            sameFileMetadata = true,
            statusCode = 206,
            contentRangeHeader = "bytes 500-999/1000",
            contentLengthHeader = 500L,
            responseValidator = DownloadResumeValidator(eTag = "\"v1\""),
            restartFromZeroAttempts = 0,
        )
        assertEquals(
            ResumeResponseAction.AppendFromOffset(
                startOffset = 500L,
                totalBytes = 1000L,
                updatedValidator = prevValidator,
            ),
            append,
        )

        val restartFrom206AtZero = ResumableDownloadRules.evaluateResumeResponse(
            requestedOffset = 500L,
            previousTotalBytes = 1000L,
            previousValidator = prevValidator,
            sameFileMetadata = true,
            statusCode = 206,
            contentRangeHeader = "bytes 0-999/1000",
            contentLengthHeader = 1000L,
            responseValidator = DownloadResumeValidator(eTag = "\"v1\""),
            restartFromZeroAttempts = 0,
        )
        assertEquals(
            ResumeResponseAction.RestartFromZero(
                totalBytes = 1000L,
                updatedValidator = prevValidator,
            ),
            restartFrom206AtZero,
        )

        val misaligned = ResumableDownloadRules.evaluateResumeResponse(
            requestedOffset = 500L,
            previousTotalBytes = 1000L,
            previousValidator = prevValidator,
            sameFileMetadata = true,
            statusCode = 206,
            contentRangeHeader = "bytes 400-999/1000",
            contentLengthHeader = 600L,
            responseValidator = prevValidator,
            restartFromZeroAttempts = 0,
        )
        assertEquals(ResumeResponseAction.FailRetainingPartial(206), misaligned)

        val eTagChangedFirstTry = ResumableDownloadRules.evaluateResumeResponse(
            requestedOffset = 500L,
            previousTotalBytes = 1000L,
            previousValidator = prevValidator,
            sameFileMetadata = true,
            statusCode = 206,
            contentRangeHeader = "bytes 500-999/1000",
            contentLengthHeader = 500L,
            responseValidator = DownloadResumeValidator(eTag = "\"v2\""),
            restartFromZeroAttempts = 0,
        )
        assertEquals(ResumeResponseAction.RetryWithoutRangeFromZero, eTagChangedFirstTry)

        val eTagChangedSecondTry = ResumableDownloadRules.evaluateResumeResponse(
            requestedOffset = 500L,
            previousTotalBytes = 1000L,
            previousValidator = prevValidator,
            sameFileMetadata = true,
            statusCode = 206,
            contentRangeHeader = "bytes 500-999/1000",
            contentLengthHeader = 500L,
            responseValidator = DownloadResumeValidator(eTag = "\"v2\""),
            restartFromZeroAttempts = 1,
        )
        assertEquals(ResumeResponseAction.FailResponseChanged(206), eTagChangedSecondTry)

        assertEquals(
            ResumeResponseAction.FailRetainingPartial(206),
            ResumableDownloadRules.evaluateResumeResponse(
                requestedOffset = 50L,
                previousTotalBytes = 100L,
                previousValidator = prevValidator,
                sameFileMetadata = true,
                statusCode = 206,
                contentRangeHeader = "bytes 50-99/*",
                contentLengthHeader = 20L,
                responseValidator = prevValidator,
                restartFromZeroAttempts = 0,
            ),
        )
        assertEquals(
            ResumeResponseAction.FailRetainingPartial(206),
            ResumableDownloadRules.evaluateResumeResponse(
                requestedOffset = 50L,
                previousTotalBytes = 100L,
                previousValidator = prevValidator,
                sameFileMetadata = true,
                statusCode = 206,
                contentRangeHeader = "bytes 50-99/100",
                contentLengthHeader = 100L,
                responseValidator = prevValidator,
                restartFromZeroAttempts = 0,
            ),
        )
        assertEquals(
            ResumeResponseAction.FailRetainingPartial(206),
            ResumableDownloadRules.evaluateResumeResponse(
                requestedOffset = 50L,
                previousTotalBytes = 100L,
                previousValidator = prevValidator,
                sameFileMetadata = true,
                statusCode = 206,
                contentRangeHeader = "bytes 0-99/100",
                contentLengthHeader = 50L,
                responseValidator = prevValidator,
                restartFromZeroAttempts = 0,
            ),
        )
    }

    @Test
    fun `evaluateResumeResponse handles 206 missing Content-Range`() {
        val validator = DownloadResumeValidator(eTag = "\"v1\"")

        assertEquals(
            ResumeResponseAction.AppendFromOffset(500L, 1000L, validator),
            ResumableDownloadRules.evaluateResumeResponse(
                requestedOffset = 500L,
                previousTotalBytes = 1000L,
                previousValidator = validator,
                sameFileMetadata = true,
                statusCode = 206,
                contentRangeHeader = null,
                contentLengthHeader = 500L,
                responseValidator = validator,
                restartFromZeroAttempts = 0,
            ),
        )

        assertEquals(
            ResumeResponseAction.RestartFromZero(1000L, validator),
            ResumableDownloadRules.evaluateResumeResponse(
                requestedOffset = 500L,
                previousTotalBytes = 1000L,
                previousValidator = validator,
                sameFileMetadata = true,
                statusCode = 206,
                contentRangeHeader = null,
                contentLengthHeader = 1000L,
                responseValidator = validator,
                restartFromZeroAttempts = 0,
            ),
        )

        assertEquals(
            ResumeResponseAction.FailRetainingPartial(206),
            ResumableDownloadRules.evaluateResumeResponse(
                requestedOffset = 500L,
                previousTotalBytes = -1L,
                previousValidator = validator,
                sameFileMetadata = true,
                statusCode = 206,
                contentRangeHeader = null,
                contentLengthHeader = 500L,
                responseValidator = validator,
                restartFromZeroAttempts = 0,
            ),
        )
    }

    @Test
    fun `evaluateResumeResponse handles 200 OK fallback, metadata mismatch, and 204 or 205`() {
        val oldValidator = DownloadResumeValidator(eTag = "\"v1\"", acceptRanges = "bytes")
        val newValidator = DownloadResumeValidator(eTag = "\"v2\"", acceptRanges = "none")

        assertEquals(
            ResumeResponseAction.RestartFromZero(totalBytes = 2048L, updatedValidator = newValidator),
            ResumableDownloadRules.evaluateResumeResponse(
                requestedOffset = 500L,
                previousTotalBytes = 1000L,
                previousValidator = oldValidator,
                sameFileMetadata = true,
                statusCode = 200,
                contentRangeHeader = null,
                contentLengthHeader = 2048L,
                responseValidator = newValidator,
                restartFromZeroAttempts = 0,
            ),
        )

        assertEquals(
            ResumeResponseAction.FailResponseChanged(200),
            ResumableDownloadRules.evaluateResumeResponse(
                requestedOffset = 500L,
                previousTotalBytes = 1000L,
                previousValidator = oldValidator,
                sameFileMetadata = false,
                statusCode = 200,
                contentRangeHeader = null,
                contentLengthHeader = 150L,
                responseValidator = newValidator,
                restartFromZeroAttempts = 0,
            ),
        )

        assertEquals(
            ResumeResponseAction.FailRetainingPartial(204),
            ResumableDownloadRules.evaluateResumeResponse(
                requestedOffset = 500L,
                previousTotalBytes = 1000L,
                previousValidator = oldValidator,
                sameFileMetadata = true,
                statusCode = 204,
                contentRangeHeader = null,
                contentLengthHeader = 0L,
                responseValidator = oldValidator,
                restartFromZeroAttempts = 0,
            ),
        )

        assertEquals(
            ResumeResponseAction.FailRetainingPartial(205),
            ResumableDownloadRules.evaluateResumeResponse(
                requestedOffset = 500L,
                previousTotalBytes = 1000L,
                previousValidator = oldValidator,
                sameFileMetadata = true,
                statusCode = 205,
                contentRangeHeader = null,
                contentLengthHeader = 0L,
                responseValidator = oldValidator,
                restartFromZeroAttempts = 0,
            ),
        )
    }

    @Test
    fun `evaluateResumeResponse handles 416 already-complete, mismatched restart max once, and 5xx or auth`() {
        val validator = DownloadResumeValidator(eTag = "\"v1\"")

        assertEquals(
            ResumeResponseAction.CompleteAlreadyDownloaded(totalBytes = 1000L),
            ResumableDownloadRules.evaluateResumeResponse(
                requestedOffset = 1000L,
                previousTotalBytes = -1L,
                previousValidator = validator,
                sameFileMetadata = true,
                statusCode = 416,
                contentRangeHeader = "bytes */1000",
                contentLengthHeader = 0L,
                responseValidator = validator,
                restartFromZeroAttempts = 0,
            ),
        )

        assertEquals(
            ResumeResponseAction.RetryWithoutRangeFromZero,
            ResumableDownloadRules.evaluateResumeResponse(
                requestedOffset = 1500L,
                previousTotalBytes = 1500L,
                previousValidator = validator,
                sameFileMetadata = true,
                statusCode = 416,
                contentRangeHeader = "bytes */1000",
                contentLengthHeader = 0L,
                responseValidator = validator,
                restartFromZeroAttempts = 0,
            ),
        )

        assertEquals(
            ResumeResponseAction.FailRetainingPartial(416),
            ResumableDownloadRules.evaluateResumeResponse(
                requestedOffset = 1500L,
                previousTotalBytes = 1500L,
                previousValidator = validator,
                sameFileMetadata = true,
                statusCode = 416,
                contentRangeHeader = "bytes */1000",
                contentLengthHeader = 0L,
                responseValidator = validator,
                restartFromZeroAttempts = 1,
            ),
        )

        listOf(401, 403, 408, 429, 500, 503).forEach { code ->
            assertEquals(
                ResumeResponseAction.FailRetainingPartial(code),
                ResumableDownloadRules.evaluateResumeResponse(
                    requestedOffset = 500L,
                    previousTotalBytes = 1000L,
                    previousValidator = validator,
                    sameFileMetadata = false,
                    statusCode = code,
                    contentRangeHeader = null,
                    contentLengthHeader = null,
                    responseValidator = DownloadResumeValidator(),
                    restartFromZeroAttempts = 0,
                ),
            )
        }
    }

    @Test
    fun `shouldDeletePartialOnFailure deletes only unrecoverable or cancelled partial files`() {
        assertTrue(ResumableDownloadRules.shouldDeletePartialOnFailure(PartialFailureCause.ExplicitCancel))
        assertTrue(ResumableDownloadRules.shouldDeletePartialOnFailure(PartialFailureCause.PrivateClosed))
        assertTrue(ResumableDownloadRules.shouldDeletePartialOnFailure(PartialFailureCause.MetadataRejected))
        assertTrue(ResumableDownloadRules.shouldDeletePartialOnFailure(PartialFailureCause.StorageFailure))

        assertFalse(ResumableDownloadRules.shouldDeletePartialOnFailure(PartialFailureCause.Paused))
        assertFalse(
            ResumableDownloadRules.shouldDeletePartialOnFailure(
                PartialFailureCause.RecoverableNetworkOrHttpFailure,
            ),
        )
    }
}
