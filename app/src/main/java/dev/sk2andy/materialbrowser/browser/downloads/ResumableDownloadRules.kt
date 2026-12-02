package dev.sk2andy.materialbrowser.browser.downloads

internal data class DownloadResumeValidator(
    val eTag: String? = null,
    val lastModified: String? = null,
    val acceptRanges: String? = null,
) {
    /** Strong ETag per RFC 9110 §8.8.3 / §13.1.5 (must not start with weak prefix W/ or w/). */
    val strongETag: String?
        get() = eTag
            ?.let(ResumableDownloadRules::sanitizeHeaderValue)
            ?.takeIf { value ->
                value.length >= 2 &&
                    value.startsWith('"') &&
                    value.endsWith('"') &&
                    !value.startsWith("W/", ignoreCase = true)
            }

    /** Exact header value to send in `If-Range`: strong ETag preferred, else Last-Modified, else null. */
    val ifRangeHeader: String?
        get() = strongETag ?: lastModified?.let(ResumableDownloadRules::sanitizeHeaderValue)

    /** False only when server explicitly sent `Accept-Ranges: none`. */
    val supportsByteRanges: Boolean
        get() = !acceptRanges?.trim().equals("none", ignoreCase = true)
}

internal data class ResumableDownloadState(
    val url: String,
    val referrer: String?,
    val fileName: String,
    val mimeType: String,
    val bytesWritten: Long,
    val totalBytes: Long,
    val validator: DownloadResumeValidator,
    val restartFromZeroAttempts: Int = 0,
)

internal data class ResumeRequestHeaders(
    val rangeHeader: String?,
    val ifRangeHeader: String?,
)

internal data class ContentRangeSpec(
    val start: Long?,
    val end: Long?,
    val completeLength: Long?,
)

internal sealed interface ResumeResponseAction {
    /** 206 Partial Content: append bytes starting at [startOffset], total entity length [totalBytes] (-1L if unknown). */
    data class AppendFromOffset(
        val startOffset: Long,
        val totalBytes: Long,
        val updatedValidator: DownloadResumeValidator,
    ) : ResumeResponseAction

    /** 200 OK (or 206 starting at 0): truncate partial file and stream from byte 0. */
    data class RestartFromZero(
        val totalBytes: Long,
        val updatedValidator: DownloadResumeValidator,
    ) : ResumeResponseAction

    /** 416 where partial bytesWritten already equals server completeLength (> 0): commit partial file as complete! */
    data class CompleteAlreadyDownloaded(val totalBytes: Long) : ResumeResponseAction

    /** 416 where partial exceeded server file (or range invalid): issue one clean GET without Range/If-Range. */
    data object RetryWithoutRangeFromZero : ResumeResponseAction

    /** Response metadata changed (e.g. HTML login page instead of PDF) or unrecoverable mismatch: do not overwrite. */
    data class FailResponseChanged(val statusCode: Int) : ResumeResponseAction

    /** Transient HTTP/network error (e.g. 5xx, 408, 429, 401/403) or non-completable 416: fail while RETAINING partial file. */
    data class FailRetainingPartial(val statusCode: Int) : ResumeResponseAction
}

internal enum class PartialFailureCause {
    ExplicitCancel,
    PrivateClosed,
    MetadataRejected,
    StorageFailure,
    Paused,
    RecoverableNetworkOrHttpFailure,
}

/** Pure-Kotlin HTTP Range / If-Range / ETag pause-resume rules. */
internal object ResumableDownloadRules {
    fun sanitizeHeaderValue(value: String?): String? = value
        ?.takeIf { raw -> raw.none { ch -> ch == '\r' || ch == '\n' || ch == '\u0000' } }
        ?.trim()
        ?.takeIf(String::isNotEmpty)

    fun parseValidator(
        eTag: String?,
        lastModified: String?,
        acceptRanges: String?,
    ): DownloadResumeValidator = DownloadResumeValidator(
        eTag = sanitizeHeaderValue(eTag),
        lastModified = sanitizeHeaderValue(lastModified),
        acceptRanges = sanitizeHeaderValue(acceptRanges),
    )

    fun mergeValidator(
        previous: DownloadResumeValidator,
        response: DownloadResumeValidator,
    ): DownloadResumeValidator = DownloadResumeValidator(
        eTag = response.eTag ?: previous.eTag,
        lastModified = response.lastModified ?: previous.lastModified,
        acceptRanges = response.acceptRanges ?: previous.acceptRanges,
    )

    fun isHttpOrHttps(url: String?): Boolean {
        val trimmed = url?.trim() ?: return false
        return trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
    }

    fun buildResumeHeaders(state: ResumableDownloadState): ResumeRequestHeaders {
        if (state.bytesWritten <= 0L || !state.validator.supportsByteRanges || !isHttpOrHttps(state.url)) {
            return ResumeRequestHeaders(rangeHeader = null, ifRangeHeader = null)
        }
        return ResumeRequestHeaders(
            rangeHeader = "bytes=${state.bytesWritten}-",
            ifRangeHeader = state.validator.ifRangeHeader,
        )
    }

    fun parseContentRange(header: String?): ContentRangeSpec? {
        val trimmed = header?.let(::sanitizeHeaderValue) ?: return null
        if (trimmed.length < 6 || !trimmed.regionMatches(0, "bytes", 0, 5, ignoreCase = true)) {
            return null
        }
        if (!trimmed[5].isWhitespace()) return null
        val rest = trimmed.substring(5).trim()
        val slashIndex = rest.indexOf('/')
        if (slashIndex <= 0 || slashIndex != rest.lastIndexOf('/')) return null

        val rangePart = rest.substring(0, slashIndex).trim()
        val completePart = rest.substring(slashIndex + 1).trim()
        val completeLength = if (completePart == "*") {
            null
        } else {
            completePart.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.toLongOrNull()
                ?: return null
        }

        if (rangePart == "*") {
            return ContentRangeSpec(start = null, end = null, completeLength = completeLength)
        }

        val dashIndex = rangePart.indexOf('-')
        if (dashIndex <= 0 || dashIndex != rangePart.lastIndexOf('-')) return null
        val startStr = rangePart.substring(0, dashIndex)
        val endStr = rangePart.substring(dashIndex + 1)
        val start = startStr.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.toLongOrNull()
            ?: return null
        val end = endStr.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.toLongOrNull()
            ?: return null
        if (start < 0L || end < start) return null
        if (completeLength != null && completeLength <= end) return null
        return ContentRangeSpec(start = start, end = end, completeLength = completeLength)
    }

    fun evaluateResumeResponse(
        requestedOffset: Long,
        previousTotalBytes: Long,
        previousValidator: DownloadResumeValidator,
        sameFileMetadata: Boolean,
        statusCode: Int,
        contentRangeHeader: String?,
        contentLengthHeader: Long?,
        responseValidator: DownloadResumeValidator,
        restartFromZeroAttempts: Int,
    ): ResumeResponseAction {
        if (!sameFileMetadata && statusCode in 200..299) {
            return ResumeResponseAction.FailResponseChanged(statusCode)
        }

        if (statusCode == 206) {
            val contentRange = parseContentRange(contentRangeHeader)
            if (contentRange != null) {
                if (
                    contentRange.start == null ||
                    contentRange.end == null ||
                    contentRange.end < contentRange.start
                ) {
                    return ResumeResponseAction.FailRetainingPartial(206)
                }
                if (
                    contentLengthHeader != null &&
                    contentLengthHeader >= 0L &&
                    (contentRange.end - contentRange.start) != contentLengthHeader - 1L
                ) {
                    return ResumeResponseAction.FailRetainingPartial(206)
                }
            }
            if (requestedOffset <= 0L) {
                return if (
                    (contentRange == null && contentRangeHeader.isNullOrBlank()) ||
                    (contentRange != null && contentRange.start == 0L)
                ) {
                    ResumeResponseAction.RestartFromZero(
                        totalBytes = contentRange?.completeLength
                            ?: contentLengthHeader?.takeIf { it >= 0L }
                            ?: -1L,
                        updatedValidator = mergeValidator(previousValidator, responseValidator),
                    )
                } else {
                    ResumeResponseAction.FailRetainingPartial(206)
                }
            }

            if (contentRange != null) {
                if (contentRange.start == 0L) {
                    return ResumeResponseAction.RestartFromZero(
                        totalBytes = contentRange.completeLength
                            ?: contentLengthHeader?.takeIf { it >= 0L }
                            ?: -1L,
                        updatedValidator = mergeValidator(previousValidator, responseValidator),
                    )
                }
                if (contentRange.start != requestedOffset) {
                    return ResumeResponseAction.FailRetainingPartial(206)
                }
                if (
                    previousTotalBytes > 0L &&
                    contentRange.completeLength != null &&
                    contentRange.completeLength != previousTotalBytes
                ) {
                    return if (restartFromZeroAttempts == 0) {
                        ResumeResponseAction.RetryWithoutRangeFromZero
                    } else {
                        ResumeResponseAction.FailResponseChanged(206)
                    }
                }
                if (
                    previousValidator.strongETag != null &&
                    responseValidator.strongETag != null &&
                    previousValidator.strongETag != responseValidator.strongETag
                ) {
                    return if (restartFromZeroAttempts == 0) {
                        ResumeResponseAction.RetryWithoutRangeFromZero
                    } else {
                        ResumeResponseAction.FailResponseChanged(206)
                    }
                }
                val total = contentRange.completeLength
                    ?: contentLengthHeader?.takeIf { it >= 0L }?.let { requestedOffset + it }
                    ?: previousTotalBytes
                return ResumeResponseAction.AppendFromOffset(
                    startOffset = requestedOffset,
                    totalBytes = total,
                    updatedValidator = mergeValidator(previousValidator, responseValidator),
                )
            }

            if (!contentRangeHeader.isNullOrBlank()) {
                return ResumeResponseAction.FailRetainingPartial(206)
            }
            if (previousTotalBytes > 0L && contentLengthHeader == previousTotalBytes) {
                return ResumeResponseAction.RestartFromZero(
                    totalBytes = previousTotalBytes,
                    updatedValidator = mergeValidator(previousValidator, responseValidator),
                )
            }
            if (
                previousTotalBytes > 0L &&
                contentLengthHeader != null &&
                contentLengthHeader >= 0L &&
                requestedOffset + contentLengthHeader == previousTotalBytes
            ) {
                return ResumeResponseAction.AppendFromOffset(
                    startOffset = requestedOffset,
                    totalBytes = previousTotalBytes,
                    updatedValidator = mergeValidator(previousValidator, responseValidator),
                )
            }
            return ResumeResponseAction.FailRetainingPartial(206)
        }

        if (statusCode == 200 || statusCode == 203) {
            return ResumeResponseAction.RestartFromZero(
                totalBytes = contentLengthHeader?.takeIf { it >= 0L } ?: -1L,
                updatedValidator = responseValidator,
            )
        }

        if (statusCode in 200..299) {
            return ResumeResponseAction.FailRetainingPartial(statusCode)
        }

        if (statusCode == 416) {
            val contentRange = parseContentRange(contentRangeHeader)
            val serverTotal = contentRange?.completeLength
            val alreadyComplete = requestedOffset > 0L && (
                (serverTotal != null && serverTotal == requestedOffset) ||
                    (serverTotal == null && previousTotalBytes > 0L && requestedOffset == previousTotalBytes)
                )
            return when {
                alreadyComplete -> ResumeResponseAction.CompleteAlreadyDownloaded(totalBytes = requestedOffset)
                restartFromZeroAttempts == 0 && (serverTotal == null || serverTotal != requestedOffset) ->
                    ResumeResponseAction.RetryWithoutRangeFromZero
                else -> ResumeResponseAction.FailRetainingPartial(416)
            }
        }

        return ResumeResponseAction.FailRetainingPartial(statusCode)
    }

    fun shouldDeletePartialOnFailure(cause: PartialFailureCause): Boolean = when (cause) {
        PartialFailureCause.ExplicitCancel,
        PartialFailureCause.PrivateClosed,
        PartialFailureCause.MetadataRejected,
        PartialFailureCause.StorageFailure -> true
        PartialFailureCause.Paused,
        PartialFailureCause.RecoverableNetworkOrHttpFailure -> false
    }
}
