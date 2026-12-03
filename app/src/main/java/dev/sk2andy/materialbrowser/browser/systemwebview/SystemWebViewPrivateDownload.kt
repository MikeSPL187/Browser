package dev.sk2andy.materialbrowser.browser.systemwebview

import android.content.ContentUris
import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.sk2andy.materialbrowser.browser.downloads.CandyDownloadNotifier
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadCancellation
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadFailure
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadMetadataDecision
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadResponseRules
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadRetryRules
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadStreamEntry
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadStreamSink
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadTransferListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadTransferMetadata
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadTransferStart
import dev.sk2andy.materialbrowser.browser.engine.MediaStoreDownloadStreamSink
import dev.sk2andy.materialbrowser.browser.integration.BrowserUriPolicy
import dev.sk2andy.materialbrowser.data.DownloadRetry
import dev.sk2andy.materialbrowser.data.DownloadRetryUnavailable
import dev.sk2andy.materialbrowser.data.DownloadRuntimeRegistry
import dev.sk2andy.materialbrowser.data.SafeDownloadValues
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** What a WebView download sends: the cookies are read again for every hop. */
internal data class SystemWebViewPrivateDownloadRequest(
    val url: String,
    val fileName: String,
    val mimeType: String,
    val pageUrl: String?,
    val userAgent: String,
    val cookiesFor: (String) -> String?,
    val referrer: String? = null,
    val isPrivate: Boolean = true,
    val contentDisposition: String? = null,
    val reportedMimeType: String? = null,
)

/**
 * Streams a WebView download straight into Downloads, as blob downloads already are (V29).
 * Android's DownloadManager keeps every download's address and request headers, including private
 * profile cookies, in its own database; this transfer leaves only the file and provides full
 * 64-bit MediaStore IDs, per-hop cookies, and downgrade-safe Referer headers.
 */
internal class SystemWebViewPrivateDownloadTransfer(
    context: Context,
    private val sink: GeckoDownloadStreamSink = MediaStoreDownloadStreamSink(context),
    private val notifier: CandyDownloadNotifier = CandyDownloadNotifier(context),
    private val forgetRetriesOnClose: Boolean = true,
) : AutoCloseable {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val io = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "candy-system-private-download").apply { isDaemon = true }
    }

    /** Set when the tab goes away: its downloads finish, as DownloadManager's did, but quietly. */
    @Volatile
    private var detached = false

    private data class RetryTicket(
        val request: SystemWebViewPrivateDownloadRequest,
        val expected: GeckoDownloadTransferMetadata,
    )

    /** The requests and approved metadata of this tab's rows that may start again, by transfer id. */
    private val retryRequests = ConcurrentHashMap<Int, RetryTicket>()

    fun start(
        request: SystemWebViewPrivateDownloadRequest,
        listener: GeckoDownloadTransferListener,
    ): GeckoDownloadCancellation {
        val id = DownloadRuntimeRegistry.nextTransferId()
        val cancelled = AtomicBoolean(false)
        if (detached || io.isShutdown || runCatching { io.execute { transfer(id, request, listener, cancelled) } }.isFailure) {
            mainHandler.post { listener.onFailed(GeckoDownloadFailure.Cancelled) }
        }
        return GeckoDownloadCancellation { cancelled.set(true) }
    }

    /** The session or factory is gone: its downloads finish quietly; private rows forget retries. */
    override fun close() {
        detached = true
        if (forgetRetriesOnClose) {
            retryRequests.keys.toList().forEach { id -> forgetRetry(id) }
        } else {
            retryRequests.clear()
        }
        io.shutdown()
    }

    /** Lets the failed or cancelled row of [id] start again with the same [request] and [expected] metadata. */
    private fun offerRetry(
        id: Int,
        request: SystemWebViewPrivateDownloadRequest,
        expected: GeckoDownloadTransferMetadata,
    ) {
        // Rows the registry stopped remembering, or the user cleared, drop their requests.
        retryRequests.keys.retainAll(DownloadRuntimeRegistry.retryableTransferIds())
        retryRequests[id] = RetryTicket(request = request, expected = expected)
        if (!DownloadRuntimeRegistry.offerRetry(id) { retry(id) }) retryRequests.remove(id)
        // The tab may have closed meanwhile; then close() has not seen this row.
        if (detached && forgetRetriesOnClose) forgetRetry(id)
    }

    private fun forgetRetry(id: Int) {
        retryRequests.remove(id)
        DownloadRuntimeRegistry.withholdRetry(id, PRIVATE_CLOSED)
    }

    /** Fetches the failed row [failedId] again; its row stays until the new one starts writing. */
    private fun retry(failedId: Int): Boolean {
        val ticket = retryRequests[failedId]
        if (detached || ticket == null) {
            retryRequests.remove(failedId)
            val reason = if (detached && forgetRetriesOnClose) PRIVATE_CLOSED else NOT_REMEMBERED
            DownloadRuntimeRegistry.retryFailed(failedId, System.currentTimeMillis(), reason)
            return false
        }
        val id = DownloadRuntimeRegistry.nextTransferId()
        if (detached || io.isShutdown || runCatching {
                io.execute {
                    transfer(
                        id = id,
                        request = ticket.request,
                        listener = RetryListener,
                        cancelled = AtomicBoolean(false),
                        replaces = failedId,
                        expectedMetadata = ticket.expected,
                    )
                }
            }.isFailure
        ) {
            val reason = if (forgetRetriesOnClose) PRIVATE_CLOSED else NOT_REMEMBERED
            DownloadRuntimeRegistry.retryFailed(failedId, System.currentTimeMillis(), reason)
            return false
        }
        return true
    }

    /**
     * Streams [request] as transfer [id]. A retry [replaces] the failed row: the new row takes its
     * place once it starts writing, and until then a failure leaves the old row to try again.
     */
    private fun transfer(
        id: Int,
        request: SystemWebViewPrivateDownloadRequest,
        listener: GeckoDownloadTransferListener,
        cancelled: AtomicBoolean,
        replaces: Int? = null,
        expectedMetadata: GeckoDownloadTransferMetadata? = null,
    ) {
        var entry: GeckoDownloadStreamEntry? = null
        var started = false
        var metadataAborted = false
        var responseChanged = false
        var approvedMetadata: GeckoDownloadTransferMetadata? = null
        val failure = try {
            val connection = connect(request, cancelled)
            try {
                val total = connection.contentLengthLong
                val metadata = SystemWebViewPrivateDownloadRules.resolveResponseMetadata(
                    request = request,
                    finalUrl = connection.url?.toString(),
                    responseContentType = connection.contentType,
                    responseContentDisposition = connection.getHeaderField("Content-Disposition"),
                )
                val approved = if (listener === RetryListener) {
                    if (
                        expectedMetadata == null ||
                        !SystemWebViewPrivateDownloadRules.isSameRetryFile(expectedMetadata, metadata)
                    ) {
                        throw ResponseChangedFailure()
                    }
                    true
                } else {
                    SystemWebViewPrivateDownloadRules.awaitMetadataDecision(
                        metadata = metadata,
                        listener = listener,
                        postToMain = { action -> mainHandler.post(action) },
                        isCancelled = cancelled::get,
                        isDetached = { detached },
                    )
                }
                if (!approved) {
                    metadataAborted = true
                    throw MetadataAbortedFailure()
                }
                approvedMetadata = metadata
                val opened = try {
                    sink.open(metadata.fileName, metadata.mimeType)
                } catch (cause: Exception) {
                    throw StorageFailure(cause)
                }
                entry = opened
                val start = GeckoDownloadTransferStart(
                    id = id,
                    fileName = metadata.fileName,
                    mimeType = metadata.mimeType,
                    sourceUrl = request.pageUrl ?: metadata.sourceUrl,
                    referrer = SystemWebViewPrivateDownloadRules
                        .sanitizeReferrer(metadata.sourceUrl, request.referrer)
                        .takeUnless { request.isPrivate },
                    startedAtMillis = System.currentTimeMillis(),
                    totalBytes = total,
                )
                DownloadRuntimeRegistry.started(
                    id = id,
                    name = start.fileName,
                    source = start.sourceUrl,
                    mime = start.mimeType,
                    total = total,
                    startedAt = start.startedAtMillis,
                    mediaStoreId = runCatching { ContentUris.parseId(opened.uri) }.getOrNull(),
                    cancel = { cancelled.set(true) },
                    isPrivate = request.isPrivate,
                )
                started = true
                if (replaces != null) {
                    retryRequests.remove(replaces)
                    DownloadRuntimeRegistry.completed(replaces)
                }
                dispatch { listener.onStarted(start) }
                notifier.started(id)
                val received = copy(id, connection, opened, total, listener, cancelled)
                if (total >= 0 && received != total) throw IOException("Download ended early")
                try {
                    opened.commit()
                } catch (cause: Exception) {
                    throw StorageFailure(cause)
                }
                DownloadRuntimeRegistry.completed(id)
                dispatch { listener.onComplete(received) }
                notifier.complete(id, start.fileName, start.mimeType, opened.uri)
                null
            } finally {
                connection.disconnect()
            }
        } catch (error: ResponseChangedFailure) {
            responseChanged = true
            null
        } catch (error: MetadataAbortedFailure) {
            null
        } catch (error: InvalidRequestFailure) {
            GeckoDownloadFailure.InvalidRequest
        } catch (error: StorageFailure) {
            GeckoDownloadFailure.Storage
        } catch (error: HttpFailure) {
            GeckoDownloadFailure.Http
        } catch (error: Exception) {
            if (cancelled.get()) GeckoDownloadFailure.Cancelled else GeckoDownloadFailure.Network
        }
        if (metadataAborted) return
        if (responseChanged) {
            if (replaces != null) {
                retryRequests.remove(replaces)
                DownloadRuntimeRegistry.retryFailed(
                    id = replaces,
                    updatedAt = System.currentTimeMillis(),
                    retry = DownloadRetry.Unavailable(
                        DownloadRetryUnavailable.ResponseChanged,
                        pageUrl = request.pageUrl.takeUnless { request.isPrivate },
                    ),
                )
            }
            return
        }
        if (failure != null) {
            runCatching { entry?.abort() }
            if (started) {
                DownloadRuntimeRegistry.failed(
                    id = id,
                    cancelled = failure == GeckoDownloadFailure.Cancelled,
                    updatedAt = System.currentTimeMillis(),
                )
                notifier.cancel(id)
                approvedMetadata?.let { expected -> offerRetry(id, request, expected) }
            } else if (replaces != null) {
                DownloadRuntimeRegistry.retryFailed(
                    id = replaces,
                    updatedAt = System.currentTimeMillis(),
                    retry = when {
                        !detached -> DownloadRetry.Available
                        forgetRetriesOnClose -> PRIVATE_CLOSED
                        else -> NOT_REMEMBERED
                    },
                )
            }
            dispatch { listener.onFailed(failure) }
        }
    }

    /** Follows redirects itself, so each hop gets only its own site's cookies. */
    private fun connect(
        request: SystemWebViewPrivateDownloadRequest,
        cancelled: AtomicBoolean,
    ): HttpURLConnection {
        var url = SystemWebViewPrivateDownloadRules.normalizeInitialUrl(request.url)
            ?: throw InvalidRequestFailure()
        val safeUserAgent = SystemWebViewPrivateDownloadRules.sanitizeHeaderValue(request.userAgent)
        repeat(SystemWebViewPrivateDownloadRules.MAX_REDIRECTS + 1) {
            if (cancelled.get()) throw IOException("Cancelled")
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = TIMEOUT_MILLIS
                readTimeout = TIMEOUT_MILLIS
                safeUserAgent?.let { setRequestProperty("User-Agent", it) }
                SystemWebViewPrivateDownloadRules.sanitizeReferrer(url, request.referrer)
                    ?.let { setRequestProperty("Referer", it) }
                SystemWebViewPrivateDownloadRules.sanitizeHeaderValue(request.cookiesFor(url))
                    ?.let { setRequestProperty("Cookie", it) }
            }
            val status = connection.responseCode
            if (status in 200..299) return connection
            val next = if (status in 300..399) {
                SystemWebViewPrivateDownloadRules.nextHop(url, connection.getHeaderField("Location"))
            } else {
                null
            }
            connection.disconnect()
            url = next ?: throw HttpFailure()
        }
        throw HttpFailure()
    }

    private fun copy(
        id: Int,
        connection: HttpURLConnection,
        entry: GeckoDownloadStreamEntry,
        total: Long,
        listener: GeckoDownloadTransferListener,
        cancelled: AtomicBoolean,
    ): Long {
        var received = 0L
        var reportedAt = 0L
        val buffer = ByteArray(BUFFER_BYTES)
        connection.inputStream.use { input ->
            while (true) {
                if (cancelled.get()) throw IOException("Cancelled")
                val count = input.read(buffer)
                if (count < 0) break
                try {
                    entry.output.write(buffer, 0, count)
                } catch (cause: IOException) {
                    throw StorageFailure(cause)
                }
                received += count
                if (total >= 0 && received > total) throw IOException("Download exceeded declared length")
                val now = System.currentTimeMillis()
                if (now - reportedAt >= PROGRESS_INTERVAL_MILLIS) {
                    reportedAt = now
                    val bytes = received
                    DownloadRuntimeRegistry.progress(id, bytes, total, now)
                    dispatch { listener.onProgress(bytes, total) }
                    notifier.progress(id)
                }
            }
        }
        return received
    }

    private fun dispatch(action: () -> Unit) {
        mainHandler.post { if (!detached) action() }
    }

    private class MetadataAbortedFailure : IOException()

    private class ResponseChangedFailure : IOException()

    private class InvalidRequestFailure : IOException()

    private class StorageFailure(cause: Throwable) : IOException(cause)

    private class HttpFailure : IOException()

    /** A retry reports through its row and notification; the tab has nothing to show for it. */
    private object RetryListener : GeckoDownloadTransferListener {
        override fun onStarted(start: GeckoDownloadTransferStart) = Unit
    }

    private companion object {
        /** A private tab's row never names its page. */
        val PRIVATE_CLOSED = DownloadRetry.Unavailable(DownloadRetryUnavailable.PrivateClosed)
        val NOT_REMEMBERED = DownloadRetry.Unavailable(DownloadRetryUnavailable.NotRemembered)

        const val TIMEOUT_MILLIS = 30_000
        const val BUFFER_BYTES = 64 * 1_024
        const val PROGRESS_INTERVAL_MILLIS = 250L
    }
}

internal object SystemWebViewPrivateDownloadRules {
    const val MAX_REDIRECTS = 5
    private const val METADATA_POLL_MILLIS = 100L

    /**
     * Resolves final post-redirect download metadata from the HTTP response headers, preferring
     * the server's final URL, Content-Disposition, and Content-Type over initial request guesses.
     */
    fun resolveResponseMetadata(
        request: SystemWebViewPrivateDownloadRequest,
        finalUrl: String?,
        responseContentType: String?,
        responseContentDisposition: String?,
    ): GeckoDownloadTransferMetadata {
        val resolvedUrl = BrowserUriPolicy.normalizeHttpUrl(finalUrl) ?: request.url
        val effectiveContentType = responseContentType?.trim()?.takeIf(String::isNotEmpty)
            ?: request.reportedMimeType?.trim()?.takeIf(String::isNotEmpty)
            ?: request.mimeType.trim().takeIf {
                it.isNotEmpty() && !it.equals("application/octet-stream", ignoreCase = true)
            }
        val effectiveDisposition = responseContentDisposition?.trim()?.takeIf(String::isNotEmpty)
            ?: request.contentDisposition?.trim()?.takeIf(String::isNotEmpty)
            ?: if (resolvedUrl == request.url) {
                GeckoDownloadResponseRules.syntheticContentDisposition(request.fileName)
            } else {
                null
            }
        val candidateMime = SafeDownloadValues.mimeType(effectiveContentType, resolvedUrl)
        val safeFileName = SafeDownloadValues.fileName(
            resolvedUrl,
            effectiveDisposition,
            candidateMime,
        )
        val safeMimeType = SafeDownloadValues.finalMimeType(safeFileName, candidateMime)
        return GeckoDownloadTransferMetadata(
            fileName = safeFileName,
            mimeType = safeMimeType,
            sourceUrl = resolvedUrl,
        )
    }

    /**
     * Dispatches [GeckoDownloadTransferListener.onMetadata] on the main thread and blocks the
     * transfer IO worker until the safety gate invokes `proceed()` or `abort()` (or the transfer
     * is cancelled/detached).
     */
    fun awaitMetadataDecision(
        metadata: GeckoDownloadTransferMetadata,
        listener: GeckoDownloadTransferListener,
        postToMain: (() -> Unit) -> Boolean,
        isCancelled: () -> Boolean,
        isDetached: () -> Boolean,
        pollMillis: Long = METADATA_POLL_MILLIS,
    ): Boolean {
        if (isCancelled() || isDetached()) return false
        val latch = CountDownLatch(1)
        val approved = AtomicBoolean(false)
        val answered = AtomicBoolean(false)
        val decision = object : GeckoDownloadMetadataDecision {
            override fun proceed() {
                if (answered.compareAndSet(false, true)) {
                    approved.set(true)
                    latch.countDown()
                }
            }

            override fun abort() {
                if (answered.compareAndSet(false, true)) {
                    approved.set(false)
                    latch.countDown()
                }
            }
        }
        val posted = postToMain {
            if (isDetached() || isCancelled()) {
                decision.abort()
            } else {
                try {
                    listener.onMetadata(metadata, decision)
                } catch (t: Throwable) {
                    decision.abort()
                    throw t
                }
            }
        }
        if (!posted) {
            decision.abort()
            return false
        }
        while (!latch.await(pollMillis.coerceAtLeast(1L), TimeUnit.MILLISECONDS)) {
            if (isCancelled() || isDetached()) {
                decision.abort()
                break
            }
        }
        return approved.get() && !isCancelled()
    }

    /** Only http(s) addresses without credentials or control characters may start a download. */
    fun normalizeInitialUrl(url: String?): String? = BrowserUriPolicy.normalizeHttpUrl(url)

    /** Rejects blank or CR/LF/NUL-tainted header values before they reach HttpURLConnection. */
    fun sanitizeHeaderValue(value: String?): String? =
        value?.trim()?.takeIf { it.isNotEmpty() && it.none { ch -> ch == '\r' || ch == '\n' || ch == '\u0000' } }

    /** Returns true only when a retry response matches the originally approved file and MIME type. */
    fun isSameRetryFile(
        expected: GeckoDownloadTransferMetadata,
        actual: GeckoDownloadTransferMetadata,
    ): Boolean = GeckoDownloadRetryRules.isSameFile(expected, actual)

    /**
     * Validates an HTTP(S) referrer and enforces `strict-origin-when-cross-origin`:
     * drops `https://` referrers on `http://` hops, keeps full URL (minus fragment) on same-origin,
     * and strips path/query down to origin (`scheme://host[:port]/`) on cross-origin hops.
     */
    fun sanitizeReferrer(currentUrl: String, referrer: String?): String? {
        val normalizedReferrer = BrowserUriPolicy.normalizeHttpUrl(referrer) ?: return null
        val referrerParts = BrowserUriPolicy.parseHttpParts(normalizedReferrer) ?: return null
        val currentParts = BrowserUriPolicy.parseHttpParts(currentUrl) ?: return null
        if (referrerParts.scheme == "https" && currentParts.scheme != "https") return null
        val sameOrigin = referrerParts.scheme == currentParts.scheme &&
            referrerParts.asciiHost == currentParts.asciiHost &&
            referrerParts.effectivePort == currentParts.effectivePort
        if (sameOrigin) return normalizedReferrer.substringBefore('#')
        val defaultPort = if (referrerParts.scheme == "https") 443 else 80
        val portSuffix = referrerParts.port?.takeIf { it != defaultPort }?.let { ":$it" }.orEmpty()
        return "${referrerParts.scheme}://${referrerParts.asciiHost}$portSuffix/"
    }

    /**
     * Where a redirect may lead: an http(s) address without credentials in it, never from HTTPS
     * down to plain HTTP. Anything else ends the download.
     */
    fun nextHop(current: String, location: String?): String? = runCatching {
        if (location.isNullOrBlank()) return null
        val from = URI(current)
        val next = from.resolve(location.trim())
        val scheme = next.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (from.scheme.equals("https", ignoreCase = true) && scheme != "https") return null
        if (next.rawUserInfo != null || next.host.isNullOrBlank()) return null
        BrowserUriPolicy.normalizeHttpUrl(next.toString())
    }.getOrNull()
}
