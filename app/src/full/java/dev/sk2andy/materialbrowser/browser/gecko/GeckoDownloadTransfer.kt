package dev.sk2andy.materialbrowser.browser.gecko

import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.sk2andy.materialbrowser.browser.downloads.CandyDownloadNotifier
import dev.sk2andy.materialbrowser.browser.downloads.DownloadResumeValidator
import dev.sk2andy.materialbrowser.browser.downloads.ResumableDownloadRules
import dev.sk2andy.materialbrowser.browser.downloads.ResumableDownloadState
import dev.sk2andy.materialbrowser.browser.downloads.ResumeRequestHeaders
import dev.sk2andy.materialbrowser.browser.downloads.ResumeResponseAction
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
import dev.sk2andy.materialbrowser.browser.engine.GeckoProfileStorageRules
import dev.sk2andy.materialbrowser.browser.engine.MediaStoreDownloadStreamSink
import dev.sk2andy.materialbrowser.browser.engine.ResumableGeckoDownloadStreamEntry
import dev.sk2andy.materialbrowser.data.BrowserDownloadRequestFactory
import dev.sk2andy.materialbrowser.data.DownloadRetry
import dev.sk2andy.materialbrowser.data.DownloadRetryUnavailable
import dev.sk2andy.materialbrowser.data.DownloadRuntimeRegistry
import dev.sk2andy.materialbrowser.data.SafeDownloadValues
import java.io.IOException
import java.io.InputStream
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import org.mozilla.geckoview.GeckoWebExecutor
import org.mozilla.geckoview.WebRequest
import org.mozilla.geckoview.WebResponse

internal data class GeckoDownloadOwner(
    val profileId: String,
    val isPrivate: Boolean,
    val sessionKey: Any,
    /** The owner tab's own cookie jar ([GeckoProfileStorageRules.contextId]); null for the shared one. */
    val contextId: String? = null,
)

internal object GeckoDownloadFetchRules {
    /**
     * Gecko's fetch always runs in the shared cookie jar (or the shared private one) and cannot
     * reach a tab's own: an isolated profile's or a private tab's. Rather than send another jar's
     * cookies and keep the ones the site sets in it, such a fetch goes without cookies (V29).
     */
    fun flags(requested: Int, owner: GeckoDownloadOwner): Int {
        var flags = requested
        if (owner.isPrivate) {
            flags = flags or GeckoWebExecutor.FETCH_FLAGS_PRIVATE or GeckoWebExecutor.FETCH_FLAGS_ANONYMOUS
        } else if (!owner.contextId.isNullOrBlank()) {
            flags = flags or GeckoWebExecutor.FETCH_FLAGS_ANONYMOUS
        }
        return flags
    }
}

internal enum class TransferState {
    Connecting,
    Running,
    Paused,
    Failed,
    Cancelled,
    Terminal,
}

internal data class RetainedResumeContext(
    val entry: GeckoDownloadStreamEntry,
    val state: ResumableDownloadState,
)

/** Looper-free pure-Kotlin rules for [GeckoDownloadTransferManager] ownership & stream lifecycle. */
internal object GeckoDownloadTransferRules {
    fun shouldCancelOnOwnerClose(owner: GeckoDownloadOwner, ownerKey: Any): Boolean =
        owner.isPrivate && owner.sessionKey === ownerKey

    fun shouldForgetRetryOnOwnerClose(
        isPrivate: Boolean,
        ticketOwnerKey: Any?,
        ownerKey: Any,
    ): Boolean = isPrivate && ticketOwnerKey === ownerKey

    fun isPrematureEof(received: Long, totalBytes: Long): Boolean =
        totalBytes > 0L && received < totalBytes

    fun shouldRetainPartialOnDisconnect(
        isResumableSink: Boolean,
        received: Long,
        hasRetrySource: Boolean,
        cancelled: Boolean,
    ): Boolean = !cancelled && isResumableSink && received > 0L && hasRetrySource

    fun canResumeFrom(
        state: TransferState,
        closed: Boolean,
        cancelled: Boolean,
        terminal: Boolean,
    ): Boolean = state == TransferState.Paused && !closed && !cancelled && !terminal
}

internal data class GeckoDownloadTransferRequest(
    val owner: GeckoDownloadOwner,
    val request: WebRequest,
    val fetchFlags: Int,
    val suggestedFileName: String? = null,
    val allowHttpErrors: Boolean = false,
    /**
     * Whether a failed or cancelled transfer may start again by the same GET ([GeckoDownloadRetryRules]).
     * An extension's own download is not: the extension follows it and would not see a retry.
     */
    val retryable: Boolean = false,
)

/**
 * Fetches downloads inside Gecko, then streams into scoped storage. No cookie material crosses the
 * engine boundary; a tab with its own cookie jar fetches without cookies ([GeckoDownloadFetchRules]).
 */
internal class GeckoDownloadTransferManager(
    context: Context,
    private val executor: GeckoWebExecutor,
    private val sink: GeckoDownloadStreamSink = MediaStoreDownloadStreamSink(context),
    private val notifier: CandyDownloadNotifier = CandyDownloadNotifier(context),
) : AutoCloseable {
    private class Operation(
        val owner: GeckoDownloadOwner,
        /** How to fetch it again, or null when it may not be retried. */
        val retrySource: RetrySource?,
        val allowHttpErrors: Boolean,
        var resumableState: ResumableDownloadState,
        val replacesFailedId: Int? = null,
        val cancelled: AtomicBoolean = AtomicBoolean(false),
        val terminal: AtomicBoolean = AtomicBoolean(false),
    ) {
        val stateLock = Any()
        val streamLock = ReentrantLock()
        val copySettledLock = ReentrantLock()
        val copySettledCondition = copySettledLock.newCondition()
        @Volatile var state: TransferState = TransferState.Connecting
        @Volatile var generation: Long = 1L
        @Volatile var copyActive: Boolean = false
        var totalBytes: Long = resumableState.totalBytes
        var startedEmitted: Boolean = false
        @Volatile var response: WebResponse? = null
        @Volatile var entry: GeckoDownloadStreamEntry? = null
        @Volatile var metadata: GeckoDownloadTransferMetadata? = null
    }

    private val io = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "candy-gecko-download").apply { isDaemon = true }
    }
    private val operations = ConcurrentHashMap<Int, Operation>()

    private class RetrySource(
        val owner: GeckoDownloadOwner,
        val url: String,
        val referrer: String?,
        val fetchFlags: Int,
        val suggestedFileName: String? = null,
    ) {
        /** The page a row may offer to open instead; a private tab's is not named outside it. */
        val pageUrl: String? get() = referrer.takeUnless { owner.isPrivate }
    }

    /**
     * A failed row's way back, in memory only. The tab is held weakly: a closed tab's download is
     * still retried (by the profile's jar), a closed private tab's is not.
     */
    private class RetryTicket(
        val profileId: String,
        val isPrivate: Boolean,
        val contextId: String?,
        val ownerKey: WeakReference<Any>,
        val url: String,
        val referrer: String?,
        val fetchFlags: Int,
        val expected: GeckoDownloadTransferMetadata,
        val retainedContext: RetainedResumeContext? = null,
    )

    private val retryTickets = ConcurrentHashMap<Int, RetryTicket>()
    private val closed = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    fun start(
        transfer: GeckoDownloadTransferRequest,
        listener: GeckoDownloadTransferListener,
    ): GeckoDownloadCancellation? = startInternal(
        transfer = transfer,
        listener = listener,
        resumeContext = null,
        replacesFailedId = null,
    )

    @SuppressLint("WrongConstant") // Gecko combines these @IntDef bit flags at runtime.
    internal fun startInternal(
        transfer: GeckoDownloadTransferRequest,
        listener: GeckoDownloadTransferListener,
        resumeContext: RetainedResumeContext? = null,
        replacesFailedId: Int? = null,
    ): GeckoDownloadCancellation? {
        if (closed.get() || !isValid(transfer)) {
            dispatch { listener.onFailed(GeckoDownloadFailure.InvalidRequest) }
            return null
        }
        val id = DownloadRuntimeRegistry.nextTransferId()
        val effectiveSuggestedName = resumeContext?.state?.fileName ?: transfer.suggestedFileName
        val retrySource = if (transfer.retryable) {
            RetrySource(
                owner = transfer.owner,
                url = transfer.request.uri,
                referrer = transfer.request.referrer,
                fetchFlags = transfer.fetchFlags,
                suggestedFileName = effectiveSuggestedName,
            )
        } else {
            null
        }
        val initialState = resumeContext?.state ?: ResumableDownloadState(
            url = transfer.request.uri,
            referrer = transfer.request.referrer,
            fileName = effectiveSuggestedName.orEmpty(),
            mimeType = "",
            bytesWritten = 0L,
            totalBytes = -1L,
            validator = DownloadResumeValidator(),
        )
        val operation = Operation(
            owner = transfer.owner,
            retrySource = retrySource,
            allowHttpErrors = transfer.allowHttpErrors,
            resumableState = initialState,
            replacesFailedId = replacesFailedId,
        ).apply {
            if (resumeContext != null) {
                entry = resumeContext.entry
                metadata = GeckoDownloadTransferMetadata(
                    fileName = resumeContext.state.fileName,
                    mimeType = resumeContext.state.mimeType,
                    sourceUrl = resumeContext.state.url,
                )
            }
        }
        operations[id] = operation
        val attemptGen = synchronized(operation.stateLock) { operation.generation }
        val flags = GeckoDownloadFetchRules.flags(transfer.fetchFlags, transfer.owner)
        executor.fetch(transfer.request, flags).accept(
            { response ->
                if (response == null) {
                    if (resumeContext != null) {
                        failRetainingPartialIfEligible(
                            id = id,
                            operation = operation,
                            attemptGen = attemptGen,
                            listener = listener,
                            failure = GeckoDownloadFailure.Network,
                        )
                    } else {
                        fail(id, operation, listener, GeckoDownloadFailure.Network)
                    }
                } else if (resumeContext != null) {
                    receiveResumeResponse(
                        id = id,
                        operation = operation,
                        attemptGen = attemptGen,
                        response = response,
                        listener = listener,
                    )
                } else {
                    receiveResponse(
                        id = id,
                        operation = operation,
                        attemptGen = attemptGen,
                        response = response,
                        suggestedFileName = effectiveSuggestedName,
                        referrer = transfer.request.referrer,
                        allowHttpErrors = transfer.allowHttpErrors,
                        listener = listener,
                    )
                }
            },
            {
                if (resumeContext != null) {
                    failRetainingPartialIfEligible(
                        id = id,
                        operation = operation,
                        attemptGen = attemptGen,
                        listener = listener,
                        failure = GeckoDownloadFailure.Network,
                    )
                } else {
                    fail(id, operation, listener, GeckoDownloadFailure.Network)
                }
            },
        )
        return GeckoDownloadCancellation {
            cancel(id, operation, listener)
        }
    }

    /** Consumes Gecko's original response body without a second, context-losing network request. */
    fun startResponse(
        owner: GeckoDownloadOwner,
        response: WebResponse,
        referrer: String?,
        listener: GeckoDownloadTransferListener,
    ): GeckoDownloadCancellation? {
        val validUri = GeckoDownloadResponseRules.isLocalDownloadUri(response.uri) ||
            BrowserDownloadRequestFactory.create(url = response.uri) != null
        if (closed.get() || owner.profileId.isBlank() || response.body == null || !validUri) {
            runCatching { response.body?.close() }
            dispatch { listener.onFailed(GeckoDownloadFailure.InvalidRequest) }
            return null
        }
        val id = DownloadRuntimeRegistry.nextTransferId()
        // Gecko does not say how the page asked for it; a retry asks by GET (GeckoDownloadRetryRules).
        val retrySource = RetrySource(owner, response.uri, referrer, GeckoWebExecutor.FETCH_FLAGS_NONE)
        val initialState = ResumableDownloadState(
            url = response.uri,
            referrer = referrer,
            fileName = "",
            mimeType = "",
            bytesWritten = 0L,
            totalBytes = -1L,
            validator = DownloadResumeValidator(),
        )
        val operation = Operation(
            owner = owner,
            retrySource = retrySource,
            allowHttpErrors = false,
            resumableState = initialState,
        )
        operations[id] = operation
        receiveResponse(
            id = id,
            operation = operation,
            attemptGen = 1L,
            response = response,
            suggestedFileName = null,
            referrer = referrer,
            allowHttpErrors = false,
            listener = listener,
        )
        return GeckoDownloadCancellation { cancel(id, operation, listener) }
    }

    fun cancelOwner(ownerKey: Any) {
        operations.entries
            .filter { (_, operation) ->
                GeckoDownloadTransferRules.shouldCancelOnOwnerClose(operation.owner, ownerKey)
            }
            .forEach { (id, operation) ->
                cancel(id, operation, null, GeckoDownloadRetryRules.privateClosed)
            }
        retryTickets.entries
            .filter { (_, ticket) ->
                GeckoDownloadTransferRules.shouldForgetRetryOnOwnerClose(
                    isPrivate = ticket.isPrivate,
                    ticketOwnerKey = ticket.ownerKey.get(),
                    ownerKey = ownerKey,
                )
            }
            .forEach { (id, _) -> forgetRetry(id, GeckoDownloadRetryRules.privateClosed) }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val closeReason = DownloadRetry.Unavailable(DownloadRetryUnavailable.NotRemembered)
        operations.entries.toList().forEach { (id, operation) ->
            cancel(id, operation, null, closeReason)
        }
        retryTickets.keys.toList().forEach { id ->
            forgetRetry(id, closeReason)
        }
        io.shutdownNow()
    }

    /** Lets the failed row of [id] start again, if its transfer had begun writing and may be retried. */
    private fun offerRetry(
        id: Int,
        operation: Operation,
        retainedContext: RetainedResumeContext? = null,
    ) {
        val source = operation.retrySource
        val metadata = operation.metadata
        if (source == null || metadata == null) {
            retainedContext?.entry?.let { entry -> runCatching(entry::abort) }
            return
        }
        when (val offer = GeckoDownloadRetryRules.offer(source.url, source.pageUrl)) {
            is DownloadRetry.Unavailable -> {
                retainedContext?.entry?.let { entry -> runCatching(entry::abort) }
                DownloadRuntimeRegistry.withholdRetry(id, offer)
            }
            DownloadRetry.Available -> {
                // Rows the registry stopped remembering, or the user cleared, drop their tickets.
                val retryable = DownloadRuntimeRegistry.retryableTransferIds()
                retryTickets.keys.filter { it !in retryable }.forEach(::evictRetryTicket)
                retryTickets[id] = RetryTicket(
                    profileId = source.owner.profileId,
                    isPrivate = source.owner.isPrivate,
                    contextId = source.owner.contextId,
                    ownerKey = WeakReference(source.owner.sessionKey),
                    url = source.url,
                    referrer = source.referrer,
                    fetchFlags = source.fetchFlags,
                    expected = metadata,
                    retainedContext = retainedContext,
                )
                if (!DownloadRuntimeRegistry.offerRetry(id, onEvicted = { evictRetryTicket(id) }) { retry(id) }) {
                    evictRetryTicket(id)
                }
            }
        }
    }

    private fun evictRetryTicket(id: Int) {
        val removed = retryTickets.remove(id)
        removed?.retainedContext?.entry?.let { entry -> runCatching(entry::abort) }
    }

    private fun forgetRetry(id: Int, reason: DownloadRetry.Unavailable) {
        evictRetryTicket(id)
        DownloadRuntimeRegistry.retryFailed(id, System.currentTimeMillis(), reason)
        DownloadRuntimeRegistry.withholdRetry(id, reason)
    }

    /** Fetches the failed row [failedId] again; its row stays until a new one starts writing. */
    private fun retry(failedId: Int): Boolean {
        val ticket = retryTickets[failedId]
        val ownerKey = ticket?.ownerKey?.get() ?: if (ticket?.isPrivate == false) Any() else null
        if (closed.get() || ticket == null || ownerKey == null) {
            evictRetryTicket(failedId)
            val reason = if (ticket?.isPrivate == true) {
                GeckoDownloadRetryRules.privateClosed
            } else {
                DownloadRetry.Unavailable(DownloadRetryUnavailable.NotRemembered)
            }
            DownloadRuntimeRegistry.retryFailed(failedId, System.currentTimeMillis(), reason)
            return false
        }
        // Gecko answers a fetch on the looper that asked for it.
        mainHandler.post { startRetry(failedId, ticket, ownerKey) }
        return true
    }

    private fun startRetry(failedId: Int, ticket: RetryTicket, ownerKey: Any) {
        if (closed.get() || (ticket.isPrivate && !retryTickets.containsKey(failedId))) {
            evictRetryTicket(failedId)
            val reason = if (ticket.isPrivate) {
                GeckoDownloadRetryRules.privateClosed
            } else {
                DownloadRetry.Unavailable(DownloadRetryUnavailable.NotRemembered)
            }
            DownloadRuntimeRegistry.retryFailed(failedId, System.currentTimeMillis(), reason)
            return
        }
        val retained = ticket.retainedContext
        val resumeHeaders = retained?.let { context ->
            ResumableDownloadRules.buildResumeHeaders(context.state)
        }
        val request = buildGetRequest(
            url = ticket.url,
            referrer = ticket.referrer,
            headers = resumeHeaders,
            bypassCache = retained != null,
        )
        if (request == null) {
            forgetRetry(failedId, DownloadRetry.Unavailable(DownloadRetryUnavailable.NotRemembered))
            DownloadRuntimeRegistry.retryFailed(failedId, System.currentTimeMillis())
            return
        }
        startInternal(
            transfer = GeckoDownloadTransferRequest(
                owner = GeckoDownloadOwner(ticket.profileId, ticket.isPrivate, ownerKey, ticket.contextId),
                request = request,
                fetchFlags = ticket.fetchFlags,
                suggestedFileName = retained?.state?.fileName ?: ticket.expected.fileName,
                retryable = true,
            ),
            resumeContext = retained,
            replacesFailedId = failedId,
            listener = object : GeckoDownloadTransferListener {
                override fun onMetadata(
                    metadata: GeckoDownloadTransferMetadata,
                    decision: GeckoDownloadMetadataDecision,
                ) {
                    if (GeckoDownloadRetryRules.isSameFile(ticket.expected, metadata)) {
                        decision.proceed()
                    } else {
                        decision.abort()
                        evictRetryTicket(failedId)
                        DownloadRuntimeRegistry.retryFailed(
                            id = failedId,
                            updatedAt = System.currentTimeMillis(),
                            retry = DownloadRetry.Unavailable(
                                DownloadRetryUnavailable.ResponseChanged,
                                pageUrl = ticket.referrer.takeUnless { ticket.isPrivate },
                            ),
                        )
                    }
                }

                override fun onStarted(start: GeckoDownloadTransferStart) {
                    retryTickets.remove(failedId)
                    DownloadRuntimeRegistry.completed(failedId)
                }

                // Before a new row: the old one may try again. After: the new row has its own ticket.
                override fun onFailed(reason: GeckoDownloadFailure) {
                    DownloadRuntimeRegistry.retryFailed(failedId, System.currentTimeMillis())
                }
            },
        )
    }

    private fun receiveResponse(
        id: Int,
        operation: Operation,
        attemptGen: Long,
        response: WebResponse,
        suggestedFileName: String?,
        referrer: String?,
        allowHttpErrors: Boolean,
        listener: GeckoDownloadTransferListener,
    ) {
        val body = response.body
        val stale = synchronized(operation.stateLock) {
            if (
                operation.cancelled.get() ||
                operation.terminal.get() ||
                operation.state != TransferState.Connecting ||
                operation.generation != attemptGen
            ) {
                true
            } else {
                operation.response = response
                false
            }
        }
        if (stale) {
            runCatching { body?.close() }
            if (synchronized(operation.stateLock) { operation.cancelled.get() || operation.terminal.get() }) {
                operations.remove(id, operation)
            }
            return
        }
        if (body == null) {
            fail(id, operation, listener, GeckoDownloadFailure.Network)
            return
        }
        if (
            GeckoDownloadResponseRules.shouldRejectStatus(
                uri = response.uri,
                statusCode = response.statusCode,
                allowHttpErrors = allowHttpErrors,
            )
        ) {
            runIo { runCatching(body::close) }
            fail(id, operation, listener, GeckoDownloadFailure.Http)
            return
        }
        val contentType = response.header("content-type")
        val contentDisposition = response.header("content-disposition")
            ?: GeckoDownloadResponseRules.syntheticContentDisposition(suggestedFileName)
        val candidateMimeType = SafeDownloadValues.mimeType(contentType, response.uri)
        val safeFileName = SafeDownloadValues.fileName(
            response.uri,
            contentDisposition,
            candidateMimeType,
        )
        val safeMimeType = SafeDownloadValues.finalMimeType(safeFileName, candidateMimeType)
        val totalBytes = response.header("content-length")?.toLongOrNull()?.takeIf { it >= 0L } ?: -1L
        val validator = ResumableDownloadRules.parseValidator(
            eTag = response.header("etag"),
            lastModified = response.header("last-modified"),
            acceptRanges = response.header("accept-ranges"),
        )
        val metadata = GeckoDownloadTransferMetadata(safeFileName, safeMimeType, response.uri)
        val answered = AtomicBoolean(false)
        val decision = object : GeckoDownloadMetadataDecision {
            override fun proceed() {
                if (answered.compareAndSet(false, true)) {
                    open(
                        id = id,
                        operation = operation,
                        attemptGen = attemptGen,
                        body = body,
                        metadata = metadata,
                        referrer = referrer,
                        totalBytes = totalBytes,
                        validator = validator,
                        listener = listener,
                    )
                }
            }

            override fun abort() {
                if (answered.compareAndSet(false, true)) discard(id, operation, body)
            }
        }
        dispatch { listener.onMetadata(metadata, decision) }
    }

    /** Starts writing once the final [metadata] may be saved. */
    private fun open(
        id: Int,
        operation: Operation,
        attemptGen: Long,
        body: InputStream,
        metadata: GeckoDownloadTransferMetadata,
        referrer: String?,
        totalBytes: Long,
        validator: DownloadResumeValidator,
        listener: GeckoDownloadTransferListener,
    ) {
        val abortedEarly = synchronized(operation.stateLock) {
            operation.cancelled.get() ||
                operation.terminal.get() ||
                operation.state != TransferState.Connecting ||
                operation.generation != attemptGen
        }
        if (abortedEarly) {
            discard(id, operation, body)
            return
        }
        val safeFileName = metadata.fileName
        val safeMimeType = metadata.mimeType
        val entry = runCatching { sink.open(safeFileName, safeMimeType) }.getOrElse {
            runIo { runCatching(body::close) }
            fail(id, operation, listener, GeckoDownloadFailure.Storage)
            return
        }
        val started = GeckoDownloadTransferStart(
            id = id,
            fileName = safeFileName,
            mimeType = safeMimeType,
            sourceUrl = metadata.sourceUrl,
            referrer = referrer,
            startedAtMillis = System.currentTimeMillis(),
            totalBytes = totalBytes,
        )
        var immediatePauseBody: InputStream? = null
        var shouldLaunchCopy = false
        var rejectedOnLaunch = false
        synchronized(operation.stateLock) {
            if (
                operation.cancelled.get() ||
                operation.terminal.get() ||
                operation.state != TransferState.Connecting ||
                operation.generation != attemptGen
            ) {
                runIo { runCatching(body::close) }
                runCatching(entry::abort)
                if (operation.cancelled.get() || operation.terminal.get()) {
                    operations.remove(id, operation)
                }
                return
            }
            operation.metadata = metadata
            operation.entry = entry
            operation.totalBytes = totalBytes
            operation.state = TransferState.Running
            operation.startedEmitted = true
            operation.resumableState = operation.resumableState.copy(
                fileName = safeFileName,
                mimeType = safeMimeType,
                bytesWritten = 0L,
                totalBytes = totalBytes,
                validator = validator,
            )
            val supportsPause = ResumableDownloadRules.isHttpOrHttps(metadata.sourceUrl)
            DownloadRuntimeRegistry.started(
                id = started.id,
                name = started.fileName,
                source = started.sourceUrl,
                mime = started.mimeType,
                total = started.totalBytes,
                startedAt = started.startedAtMillis,
                mediaStoreId = runCatching { ContentUris.parseId(entry.uri) }.getOrNull(),
                cancel = { cancel(id, operation, listener) },
                pause = if (supportsPause) ({ setPaused(id, operation, paused = true, listener = listener) }) else null,
                resume = if (supportsPause) ({ setPaused(id, operation, paused = false, listener = listener) }) else null,
                isPrivate = operation.owner.isPrivate,
            )
            dispatch { listener.onStarted(started) }
            notifier.started(started.id)

            when {
                operation.cancelled.get() || operation.terminal.get() -> return
                operation.state == TransferState.Paused -> {
                    immediatePauseBody = body
                }
                operation.state == TransferState.Running && operation.generation == attemptGen -> {
                    if (closed.get() || io.isShutdown) {
                        rejectedOnLaunch = true
                        operation.terminal.set(true)
                        operation.state = TransferState.Cancelled
                        operations.remove(id, operation)
                    } else {
                        operation.copySettledLock.withLock {
                            operation.copyActive = true
                        }
                        shouldLaunchCopy = true
                    }
                }
            }
        }
        if (immediatePauseBody != null) {
            runIo {
                runCatching { immediatePauseBody?.close() }
                operation.streamLock.withLock {
                    synchronized(operation.stateLock) {
                        if (operation.state == TransferState.Paused && !operation.cancelled.get()) {
                            runCatching { (operation.entry as? ResumableGeckoDownloadStreamEntry)?.pauseStream() }
                        }
                    }
                }
            }
            return
        }
        if (rejectedOnLaunch) {
            runCatching(body::close)
            runCatching(entry::abort)
            DownloadRuntimeRegistry.failed(id, cancelled = true, updatedAt = System.currentTimeMillis())
            notifier.cancel(id)
            dispatch { listener.onFailed(GeckoDownloadFailure.Cancelled) }
            return
        }
        if (shouldLaunchCopy) {
            val submitted = runIo {
                copy(
                    id = id,
                    operation = operation,
                    copyGen = attemptGen,
                    body = body,
                    startOffset = 0L,
                    totalBytes = totalBytes,
                    listener = listener,
                )
            }
            if (!submitted) {
                operation.copySettledLock.withLock {
                    operation.copyActive = false
                    operation.copySettledCondition.signalAll()
                }
                val failOnSubmit = synchronized(operation.stateLock) {
                    if (operation.terminal.compareAndSet(false, true)) {
                        operation.state = TransferState.Cancelled
                        operations.remove(id, operation)
                        true
                    } else {
                        false
                    }
                }
                if (failOnSubmit) {
                    runCatching(body::close)
                    runCatching(entry::abort)
                    DownloadRuntimeRegistry.failed(id, cancelled = true, updatedAt = System.currentTimeMillis())
                    notifier.cancel(id)
                    dispatch { listener.onFailed(GeckoDownloadFailure.Cancelled) }
                }
            }
        }
    }

    private fun receiveResumeResponse(
        id: Int,
        operation: Operation,
        attemptGen: Long,
        response: WebResponse,
        listener: GeckoDownloadTransferListener,
    ) {
        val snapshot: ResumableDownloadState
        val expectedMetadata: GeckoDownloadTransferMetadata
        val isActiveAttempt = synchronized(operation.stateLock) {
            if (
                closed.get() ||
                operation.cancelled.get() ||
                operation.terminal.get() ||
                operation.state != TransferState.Connecting ||
                operation.generation != attemptGen
            ) {
                false
            } else {
                operation.response = response
                true
            }
        }
        if (!isActiveAttempt) {
            runIo { runCatching { response.body?.close() } }
            return
        }
        synchronized(operation.stateLock) {
            snapshot = operation.resumableState
            expectedMetadata = operation.metadata ?: GeckoDownloadTransferMetadata(
                fileName = snapshot.fileName,
                mimeType = snapshot.mimeType,
                sourceUrl = snapshot.url,
            )
        }

        val contentType = response.header("content-type")
            ?: snapshot.mimeType.takeIf { response.statusCode == 206 && it.isNotBlank() }
        val contentDisposition = response.header("content-disposition")
            ?: GeckoDownloadResponseRules.syntheticContentDisposition(snapshot.fileName)
        val candidateMimeType = SafeDownloadValues.mimeType(contentType, response.uri)
        val safeFileName = SafeDownloadValues.fileName(
            response.uri,
            contentDisposition,
            candidateMimeType,
        )
        val safeMimeType = SafeDownloadValues.finalMimeType(safeFileName, candidateMimeType)
        val actualMetadata = GeckoDownloadTransferMetadata(safeFileName, safeMimeType, response.uri)
        val sameFileMetadata = GeckoDownloadRetryRules.isSameFile(expectedMetadata, actualMetadata)
        val contentRangeHeader = response.header("content-range")
        val contentLengthHeader = response.header("content-length")?.toLongOrNull()?.takeIf { it >= 0L }
        val responseValidator = ResumableDownloadRules.parseValidator(
            eTag = response.header("etag"),
            lastModified = response.header("last-modified"),
            acceptRanges = response.header("accept-ranges"),
        )

        when (
            val action = ResumableDownloadRules.evaluateResumeResponse(
                requestedOffset = snapshot.bytesWritten,
                previousTotalBytes = snapshot.totalBytes,
                previousValidator = snapshot.validator,
                sameFileMetadata = sameFileMetadata,
                statusCode = response.statusCode,
                contentRangeHeader = contentRangeHeader,
                contentLengthHeader = contentLengthHeader,
                responseValidator = responseValidator,
                restartFromZeroAttempts = snapshot.restartFromZeroAttempts,
            )
        ) {
            is ResumeResponseAction.AppendFromOffset -> {
                val body = response.body
                if (body == null) {
                    failRetainingPartialIfEligible(
                        id = id,
                        operation = operation,
                        attemptGen = attemptGen,
                        listener = listener,
                        failure = GeckoDownloadFailure.Network,
                    )
                    return
                }
                startResumedBody(
                    id = id,
                    operation = operation,
                    attemptGen = attemptGen,
                    body = body,
                    startOffset = action.startOffset,
                    totalBytes = action.totalBytes,
                    updatedValidator = action.updatedValidator,
                    overwrite = false,
                    listener = listener,
                )
            }
            is ResumeResponseAction.RestartFromZero -> {
                val body = response.body
                if (body == null) {
                    failRetainingPartialIfEligible(
                        id = id,
                        operation = operation,
                        attemptGen = attemptGen,
                        listener = listener,
                        failure = GeckoDownloadFailure.Network,
                    )
                    return
                }
                startResumedBody(
                    id = id,
                    operation = operation,
                    attemptGen = attemptGen,
                    body = body,
                    startOffset = 0L,
                    totalBytes = action.totalBytes,
                    updatedValidator = action.updatedValidator,
                    overwrite = true,
                    listener = listener,
                )
            }
            is ResumeResponseAction.CompleteAlreadyDownloaded -> {
                runIo { runCatching { response.body?.close() } }
                val dispatched = runIo {
                    var commitFailed = false
                    operation.streamLock.withLock {
                        val commitTarget = synchronized(operation.stateLock) {
                            if (
                                closed.get() ||
                                operation.cancelled.get() ||
                                operation.terminal.get() ||
                                operation.state != TransferState.Connecting ||
                                operation.generation != attemptGen
                            ) {
                                null
                            } else {
                                operation.entry
                            }
                        } ?: return@withLock
                        runCatching { commitTarget.commit() }.fold(
                            onSuccess = {
                                val completionInfo = synchronized(operation.stateLock) {
                                    if (!operation.terminal.compareAndSet(false, true)) return@synchronized null
                                    operation.state = TransferState.Terminal
                                    operations.remove(id, operation)
                                    val failedId = operation.replacesFailedId
                                    val startedAlready = operation.startedEmitted
                                    val meta = operation.metadata ?: expectedMetadata
                                    Triple(failedId, startedAlready, meta)
                                } ?: return@fold
                                val (failedId, startedAlready, meta) = completionInfo
                                if (failedId != null && !startedAlready) {
                                    retryTickets.remove(failedId)
                                    DownloadRuntimeRegistry.completed(failedId)
                                }
                                DownloadRuntimeRegistry.completed(id)
                                dispatch { listener.onComplete(action.totalBytes) }
                                notifier.complete(
                                    transferId = id,
                                    fileName = meta.fileName,
                                    mimeType = meta.mimeType,
                                    uri = commitTarget.uri,
                                )
                            },
                            onFailure = {
                                commitFailed = true
                            },
                        )
                    }
                    if (commitFailed) {
                        failUnrecoverableFromConnect(
                            id = id,
                            operation = operation,
                            attemptGen = attemptGen,
                            listener = listener,
                            failure = GeckoDownloadFailure.Storage,
                            withholdReason = null,
                        )
                    }
                }
                if (!dispatched) {
                    failRetainingPartialIfEligible(
                        id = id,
                        operation = operation,
                        attemptGen = attemptGen,
                        listener = listener,
                        failure = GeckoDownloadFailure.Network,
                    )
                }
            }
            ResumeResponseAction.RetryWithoutRangeFromZero -> {
                runIo { runCatching { response.body?.close() } }
                val nextAttempt = synchronized(operation.stateLock) {
                    if (
                        closed.get() ||
                        operation.cancelled.get() ||
                        operation.terminal.get() ||
                        operation.state != TransferState.Connecting ||
                        operation.generation != attemptGen
                    ) {
                        null
                    } else {
                        val updated = operation.resumableState.copy(
                            restartFromZeroAttempts = operation.resumableState.restartFromZeroAttempts + 1,
                        )
                        operation.resumableState = updated
                        val nextGen = ++operation.generation
                        nextGen to updated
                    }
                } ?: return
                val (nextGen, nextSnapshot) = nextAttempt
                mainHandler.post {
                    executeResumeFetch(
                        id = id,
                        operation = operation,
                        attemptGen = nextGen,
                        snapshot = nextSnapshot,
                        headers = ResumeRequestHeaders(rangeHeader = null, ifRangeHeader = null),
                        listener = listener,
                    )
                }
            }
            is ResumeResponseAction.FailResponseChanged -> {
                runIo { runCatching { response.body?.close() } }
                failUnrecoverableFromConnect(
                    id = id,
                    operation = operation,
                    attemptGen = attemptGen,
                    listener = listener,
                    failure = GeckoDownloadFailure.Http,
                    withholdReason = DownloadRetry.Unavailable(
                        DownloadRetryUnavailable.ResponseChanged,
                        pageUrl = operation.retrySource?.pageUrl,
                    ),
                )
            }
            is ResumeResponseAction.FailRetainingPartial -> {
                runIo { runCatching { response.body?.close() } }
                failRetainingPartialIfEligible(
                    id = id,
                    operation = operation,
                    attemptGen = attemptGen,
                    listener = listener,
                    failure = GeckoDownloadFailure.Http,
                )
            }
        }
    }

    private fun startResumedBody(
        id: Int,
        operation: Operation,
        attemptGen: Long,
        body: InputStream,
        startOffset: Long,
        totalBytes: Long,
        updatedValidator: DownloadResumeValidator,
        overwrite: Boolean,
        listener: GeckoDownloadTransferListener,
    ) {
        val dispatched = runIo {
            var launchCopy = false
            var failReason: GeckoDownloadFailure? = null
            operation.streamLock.withLock {
                val active = synchronized(operation.stateLock) {
                    !closed.get() &&
                        !operation.cancelled.get() &&
                        !operation.terminal.get() &&
                        operation.state == TransferState.Connecting &&
                        operation.generation == attemptGen
                }
                if (!active) {
                    runCatching(body::close)
                    return@withLock
                }
                val entry = operation.entry
                if (entry == null) {
                    runCatching(body::close)
                    failReason = GeckoDownloadFailure.Storage
                    return@withLock
                }
                val previousBytesWritten = synchronized(operation.stateLock) {
                    operation.resumableState.bytesWritten
                }
                if (previousBytesWritten > 0L && entry !is ResumableGeckoDownloadStreamEntry) {
                    runCatching(body::close)
                    failReason = GeckoDownloadFailure.Storage
                    return@withLock
                }
                val reopenError = runCatching {
                    if (overwrite) {
                        (entry as? ResumableGeckoDownloadStreamEntry)?.reopenForOverwrite()
                    } else if (startOffset > 0L) {
                        (entry as ResumableGeckoDownloadStreamEntry).reopenForAppend()
                    }
                }.exceptionOrNull()
                if (reopenError != null) {
                    runCatching(body::close)
                    failReason = GeckoDownloadFailure.Storage
                    return@withLock
                }

                var startedToEmit: GeckoDownloadTransferStart? = null
                synchronized(operation.stateLock) {
                    if (
                        closed.get() ||
                        operation.cancelled.get() ||
                        operation.terminal.get() ||
                        operation.state != TransferState.Connecting ||
                        operation.generation != attemptGen
                    ) {
                        runCatching(body::close)
                        return@withLock
                    }
                    val now = System.currentTimeMillis()
                    operation.resumableState = operation.resumableState.copy(
                        bytesWritten = startOffset,
                        totalBytes = totalBytes,
                        validator = updatedValidator,
                        restartFromZeroAttempts = if (overwrite) 0 else operation.resumableState.restartFromZeroAttempts,
                    )
                    operation.totalBytes = totalBytes
                    operation.state = TransferState.Running
                    operation.copySettledLock.withLock {
                        operation.copyActive = true
                    }
                    launchCopy = true

                    if (!operation.startedEmitted) {
                        operation.startedEmitted = true
                        val snapshot = operation.resumableState
                        val started = GeckoDownloadTransferStart(
                            id = id,
                            fileName = snapshot.fileName,
                            mimeType = snapshot.mimeType,
                            sourceUrl = snapshot.url,
                            referrer = snapshot.referrer,
                            startedAtMillis = now,
                            totalBytes = totalBytes,
                        )
                        startedToEmit = started
                        val supportsPause = ResumableDownloadRules.isHttpOrHttps(snapshot.url)
                        DownloadRuntimeRegistry.started(
                            id = started.id,
                            name = started.fileName,
                            source = started.sourceUrl,
                            mime = started.mimeType,
                            total = started.totalBytes,
                            startedAt = started.startedAtMillis,
                            mediaStoreId = runCatching { ContentUris.parseId(entry.uri) }.getOrNull(),
                            cancel = { cancel(id, operation, listener) },
                            pause = if (supportsPause) ({ setPaused(id, operation, paused = true, listener = listener) }) else null,
                            resume = if (supportsPause) ({ setPaused(id, operation, paused = false, listener = listener) }) else null,
                            isPrivate = operation.owner.isPrivate,
                        )
                        operation.replacesFailedId?.let { failedId ->
                            retryTickets.remove(failedId)
                            DownloadRuntimeRegistry.completed(failedId)
                        }
                    }
                    DownloadRuntimeRegistry.progress(
                        id = id,
                        bytes = startOffset,
                        total = totalBytes,
                        updatedAt = now,
                    )
                }
                startedToEmit?.let { started ->
                    dispatch { listener.onStarted(started) }
                }
                notifier.started(id)
            }
            failReason?.let { reason ->
                failUnrecoverableFromConnect(
                    id = id,
                    operation = operation,
                    attemptGen = attemptGen,
                    listener = listener,
                    failure = reason,
                    withholdReason = null,
                )
                return@runIo
            }
            if (launchCopy) {
                copy(
                    id = id,
                    operation = operation,
                    copyGen = attemptGen,
                    body = body,
                    startOffset = startOffset,
                    totalBytes = totalBytes,
                    listener = listener,
                )
            }
        }
        if (!dispatched) {
            runCatching(body::close)
            failRetainingPartialIfEligible(
                id = id,
                operation = operation,
                attemptGen = attemptGen,
                listener = listener,
                failure = GeckoDownloadFailure.Network,
            )
        }
    }

    /** Drops a response that will not be written, without reporting a failure. */
    private fun discard(id: Int, operation: Operation, body: InputStream) {
        synchronized(operation.stateLock) {
            operation.terminal.set(true)
            operation.state = TransferState.Terminal
            operations.remove(id, operation)
        }
        runIo { runCatching(body::close) }
    }

    private fun copy(
        id: Int,
        operation: Operation,
        copyGen: Long,
        body: InputStream,
        startOffset: Long,
        totalBytes: Long,
        listener: GeckoDownloadTransferListener,
    ) {
        var received = startOffset
        var lastProgressAt = 0L
        var caughtError: Throwable? = null
        var stoppedForPauseOrSupersede = false

        try {
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            while (true) {
                val keepReading = synchronized(operation.stateLock) {
                    !operation.cancelled.get() &&
                        !operation.terminal.get() &&
                        operation.state == TransferState.Running &&
                        operation.generation == copyGen
                }
                if (!keepReading) {
                    stoppedForPauseOrSupersede = true
                    break
                }
                val count = body.read(buffer)
                if (count < 0) break

                var reportProgress = false
                var abortedDuringWrite = false
                operation.streamLock.withLock {
                    val canWrite = synchronized(operation.stateLock) {
                        !operation.cancelled.get() &&
                            !operation.terminal.get() &&
                            operation.state == TransferState.Running &&
                            operation.generation == copyGen
                    }
                    if (!canWrite) {
                        abortedDuringWrite = true
                    } else {
                        val entry = checkNotNull(operation.entry)
                        try {
                            entry.output.write(buffer, 0, count)
                        } catch (error: IOException) {
                            throw StorageWriteException(error)
                        }
                        received += count
                        val now = System.currentTimeMillis()
                        if (now - lastProgressAt >= PROGRESS_INTERVAL_MILLIS) {
                            lastProgressAt = now
                            reportProgress = true
                            synchronized(operation.stateLock) {
                                operation.resumableState = operation.resumableState.copy(bytesWritten = received)
                                DownloadRuntimeRegistry.progress(
                                    id = id,
                                    bytes = received,
                                    total = totalBytes,
                                    updatedAt = now,
                                )
                            }
                        }
                    }
                }
                if (abortedDuringWrite) {
                    stoppedForPauseOrSupersede = true
                    break
                }
                if (reportProgress) {
                    val progressBytes = received
                    dispatch { listener.onProgress(progressBytes, totalBytes) }
                    notifier.progress(id)
                }
            }
        } catch (error: Throwable) {
            caughtError = error
        } finally {
            runCatching(body::close)
        }

        var notifyAction: (() -> Unit)? = null
        operation.streamLock.withLock {
            synchronized(operation.stateLock) {
                when {
                    operation.cancelled.get() -> {
                        if (operation.terminal.compareAndSet(false, true)) {
                            operation.state = TransferState.Cancelled
                            operations.remove(id, operation)
                            runCatching { operation.entry?.abort() }
                            operation.resumableState = operation.resumableState.copy(bytesWritten = 0L)
                            DownloadRuntimeRegistry.failed(
                                id = id,
                                cancelled = true,
                                updatedAt = System.currentTimeMillis(),
                            )
                            offerRetry(id, operation, retainedContext = null)
                            notifyAction = {
                                notifier.cancel(id)
                                dispatch { listener.onFailed(GeckoDownloadFailure.Cancelled) }
                            }
                        }
                    }
                    operation.terminal.get() -> Unit
                    operation.state == TransferState.Paused || operation.generation != copyGen -> {
                        val pauseError = runCatching {
                            (operation.entry as? ResumableGeckoDownloadStreamEntry)?.pauseStream()
                        }.exceptionOrNull()
                        if (pauseError != null) {
                            notifyAction = finishTerminalFailureLocked(
                                id = id,
                                operation = operation,
                                listener = listener,
                                failure = GeckoDownloadFailure.Storage,
                                retainPartial = false,
                                received = 0L,
                            )
                        } else {
                            operation.resumableState = operation.resumableState.copy(bytesWritten = received)
                            DownloadRuntimeRegistry.progress(
                                id = id,
                                bytes = received,
                                total = totalBytes,
                                updatedAt = System.currentTimeMillis(),
                            )
                        }
                    }
                    caughtError == null && !stoppedForPauseOrSupersede -> {
                        if (GeckoDownloadTransferRules.isPrematureEof(received, totalBytes)) {
                            notifyAction = handleDisconnectInCopyLocked(
                                id = id,
                                operation = operation,
                                listener = listener,
                                received = received,
                            )
                        } else {
                            val finalBytes = received
                            val now = System.currentTimeMillis()
                            operation.resumableState = operation.resumableState.copy(bytesWritten = finalBytes)
                            DownloadRuntimeRegistry.progress(
                                id = id,
                                bytes = finalBytes,
                                total = totalBytes,
                                updatedAt = now,
                            )
                            val commitResult = runCatching { checkNotNull(operation.entry).commit() }
                            commitResult.fold(
                                onSuccess = {
                                    if (operation.terminal.compareAndSet(false, true)) {
                                        operation.state = TransferState.Terminal
                                        operations.remove(id, operation)
                                        DownloadRuntimeRegistry.completed(id)
                                        val meta = operation.metadata
                                        val fileName = meta?.fileName ?: operation.resumableState.fileName
                                        val mimeType = meta?.mimeType ?: operation.resumableState.mimeType
                                        val uri = operation.entry?.uri
                                        notifyAction = {
                                            dispatch { listener.onProgress(finalBytes, totalBytes) }
                                            dispatch { listener.onComplete(finalBytes) }
                                            if (uri != null) {
                                                notifier.complete(
                                                    transferId = id,
                                                    fileName = fileName,
                                                    mimeType = mimeType,
                                                    uri = uri,
                                                )
                                            }
                                        }
                                    }
                                },
                                onFailure = {
                                    notifyAction = finishTerminalFailureLocked(
                                        id = id,
                                        operation = operation,
                                        listener = listener,
                                        failure = GeckoDownloadFailure.Storage,
                                        retainPartial = false,
                                        received = 0L,
                                    )
                                },
                            )
                        }
                    }
                    caughtError is StorageWriteException -> {
                        notifyAction = finishTerminalFailureLocked(
                            id = id,
                            operation = operation,
                            listener = listener,
                            failure = GeckoDownloadFailure.Storage,
                            retainPartial = false,
                            received = 0L,
                        )
                    }
                    else -> {
                        notifyAction = handleDisconnectInCopyLocked(
                            id = id,
                            operation = operation,
                            listener = listener,
                            received = received,
                        )
                    }
                }
            }
        }
        operation.copySettledLock.withLock {
            operation.copyActive = false
            operation.copySettledCondition.signalAll()
        }
        notifyAction?.invoke()
    }

    private fun handleDisconnectInCopyLocked(
        id: Int,
        operation: Operation,
        listener: GeckoDownloadTransferListener,
        received: Long,
    ): () -> Unit {
        val entry = operation.entry
        val wantRetain = GeckoDownloadTransferRules.shouldRetainPartialOnDisconnect(
            isResumableSink = entry is ResumableGeckoDownloadStreamEntry,
            received = received,
            hasRetrySource = operation.retrySource != null,
            cancelled = operation.cancelled.get(),
        )
        if (wantRetain) {
            val pauseError = runCatching {
                (entry as ResumableGeckoDownloadStreamEntry).pauseStream()
            }.exceptionOrNull()
            if (pauseError != null) {
                return finishTerminalFailureLocked(
                    id = id,
                    operation = operation,
                    listener = listener,
                    failure = GeckoDownloadFailure.Storage,
                    retainPartial = false,
                    received = 0L,
                )
            }
        }
        return finishTerminalFailureLocked(
            id = id,
            operation = operation,
            listener = listener,
            failure = GeckoDownloadFailure.Network,
            retainPartial = wantRetain,
            received = received,
        )
    }

    private fun finishTerminalFailureLocked(
        id: Int,
        operation: Operation,
        listener: GeckoDownloadTransferListener,
        failure: GeckoDownloadFailure,
        retainPartial: Boolean,
        received: Long,
    ): () -> Unit {
        if (!operation.terminal.compareAndSet(false, true)) return {}
        operation.state = if (failure == GeckoDownloadFailure.Cancelled) {
            TransferState.Cancelled
        } else {
            TransferState.Failed
        }
        operations.remove(id, operation)
        val entry = operation.entry
        val retainedContext = if (retainPartial && entry != null && received > 0L) {
            val settledState = operation.resumableState.copy(bytesWritten = received)
            operation.resumableState = settledState
            RetainedResumeContext(entry, settledState)
        } else {
            runCatching { entry?.abort() }
            operation.resumableState = operation.resumableState.copy(bytesWritten = 0L)
            null
        }
        DownloadRuntimeRegistry.failed(
            id = id,
            cancelled = failure == GeckoDownloadFailure.Cancelled,
            updatedAt = System.currentTimeMillis(),
        )
        offerRetry(id, operation, retainedContext = retainedContext)
        return {
            notifier.cancel(id)
            dispatch { listener.onFailed(failure) }
        }
    }

    private fun cancel(
        id: Int,
        operation: Operation,
        listener: GeckoDownloadTransferListener?,
        ownerClosedReason: DownloadRetry.Unavailable? = null,
    ) {
        val bodyToClose: InputStream?
        val entryToAbort: GeckoDownloadStreamEntry?
        val wasStarted: Boolean
        val failedIdToEvict: Int?
        synchronized(operation.stateLock) {
            if (!operation.terminal.compareAndSet(false, true)) return
            operation.cancelled.set(true)
            operation.state = TransferState.Cancelled
            operation.generation++
            bodyToClose = operation.response?.body
            entryToAbort = operation.entry
            wasStarted = operation.startedEmitted
            failedIdToEvict = operation.replacesFailedId
            operations.remove(id, operation)
            operation.resumableState = operation.resumableState.copy(bytesWritten = 0L)
        }
        operation.copySettledLock.withLock {
            operation.copySettledCondition.signalAll()
        }
        if (bodyToClose != null) {
            if (!runIo { runCatching(bodyToClose::close) }) {
                runCatching(bodyToClose::close)
            }
        }
        if (entryToAbort != null) {
            operation.streamLock.withLock {
                runCatching(entryToAbort::abort)
            }
        }
        if (wasStarted) {
            DownloadRuntimeRegistry.failed(
                id = id,
                cancelled = true,
                updatedAt = System.currentTimeMillis(),
            )
            offerRetry(id, operation, retainedContext = null)
            notifier.cancel(id)
        } else if (failedIdToEvict != null) {
            if (listener == null) {
                val reason = ownerClosedReason ?: if (operation.owner.isPrivate) {
                    GeckoDownloadRetryRules.privateClosed
                } else {
                    DownloadRetry.Unavailable(DownloadRetryUnavailable.NotRemembered)
                }
                DownloadRuntimeRegistry.retryFailed(failedIdToEvict, System.currentTimeMillis(), reason)
                forgetRetry(failedIdToEvict, reason)
                notifier.cancel(failedIdToEvict)
            } else {
                // Cancelled before new row took over; clear any retained ticket if present.
                retryTickets[failedIdToEvict]?.let { existing ->
                    if (existing.retainedContext != null) {
                        evictRetryTicket(failedIdToEvict)
                    }
                }
            }
        }
        listener?.let { target -> dispatch { target.onFailed(GeckoDownloadFailure.Cancelled) } }
    }

    private fun setPaused(
        id: Int,
        operation: Operation,
        paused: Boolean,
        listener: GeckoDownloadTransferListener,
    ): Boolean {
        if (paused) {
            val bodyToClose: InputStream?
            synchronized(operation.stateLock) {
                if (operation.terminal.get() || operation.cancelled.get()) return false
                if (operation.state != TransferState.Running && operation.state != TransferState.Connecting) {
                    return false
                }
                val sourceUrl = operation.metadata?.sourceUrl ?: operation.resumableState.url
                if (!ResumableDownloadRules.isHttpOrHttps(sourceUrl)) return false
                operation.generation++
                operation.state = TransferState.Paused
                bodyToClose = operation.response?.body
                DownloadRuntimeRegistry.paused(id, paused = true, updatedAt = System.currentTimeMillis())
            }
            operation.copySettledLock.withLock {
                operation.copySettledCondition.signalAll()
            }
            notifier.paused(id)
            if (bodyToClose != null) {
                runIo { runCatching(bodyToClose::close) }
            }
            return true
        } else {
            val attemptGen = synchronized(operation.stateLock) {
                if (
                    !GeckoDownloadTransferRules.canResumeFrom(
                        state = operation.state,
                        closed = closed.get(),
                        cancelled = operation.cancelled.get(),
                        terminal = operation.terminal.get(),
                    )
                ) {
                    return false
                }
                val nextGen = ++operation.generation
                operation.state = TransferState.Connecting
                DownloadRuntimeRegistry.paused(id, paused = false, updatedAt = System.currentTimeMillis())
                nextGen
            }
            notifier.started(id)
            val submitted = runIo {
                dispatchResumeAfterCopySettles(id, operation, attemptGen, listener)
            }
            if (!submitted) {
                val reverted = synchronized(operation.stateLock) {
                    if (
                        operation.state == TransferState.Connecting &&
                        operation.generation == attemptGen &&
                        !operation.cancelled.get() &&
                        !operation.terminal.get()
                    ) {
                        operation.state = TransferState.Paused
                        DownloadRuntimeRegistry.paused(id, paused = true, updatedAt = System.currentTimeMillis())
                        true
                    } else {
                        false
                    }
                }
                if (reverted) notifier.paused(id)
                return false
            }
            return true
        }
    }

    private fun dispatchResumeAfterCopySettles(
        id: Int,
        operation: Operation,
        attemptGen: Long,
        listener: GeckoDownloadTransferListener,
    ) {
        operation.copySettledLock.withLock {
            while (
                operation.copyActive &&
                !closed.get() &&
                !operation.cancelled.get() &&
                !operation.terminal.get() &&
                operation.state == TransferState.Connecting &&
                operation.generation == attemptGen
            ) {
                try {
                    operation.copySettledCondition.await()
                } catch (_: InterruptedException) {
                    return
                }
            }
        }
        val settledSnapshot = operation.streamLock.withLock {
            synchronized(operation.stateLock) {
                if (
                    closed.get() ||
                    operation.cancelled.get() ||
                    operation.terminal.get() ||
                    operation.state != TransferState.Connecting ||
                    operation.generation != attemptGen
                ) {
                    null
                } else {
                    operation.resumableState
                }
            }
        } ?: return

        val headers = ResumableDownloadRules.buildResumeHeaders(settledSnapshot)
        mainHandler.post {
            executeResumeFetch(
                id = id,
                operation = operation,
                attemptGen = attemptGen,
                snapshot = settledSnapshot,
                headers = headers,
                listener = listener,
            )
        }
    }

    @SuppressLint("WrongConstant") // Gecko combines these @IntDef bit flags at runtime.
    private fun executeResumeFetch(
        id: Int,
        operation: Operation,
        attemptGen: Long,
        snapshot: ResumableDownloadState,
        headers: ResumeRequestHeaders,
        listener: GeckoDownloadTransferListener,
    ) {
        val active = synchronized(operation.stateLock) {
            !closed.get() &&
                !operation.cancelled.get() &&
                !operation.terminal.get() &&
                operation.state == TransferState.Connecting &&
                operation.generation == attemptGen
        }
        if (!active) return

        val request = buildGetRequest(
            url = snapshot.url,
            referrer = snapshot.referrer,
            headers = headers,
            bypassCache = true,
        )
        if (request == null) {
            failRetainingPartialIfEligible(
                id = id,
                operation = operation,
                attemptGen = attemptGen,
                listener = listener,
                failure = GeckoDownloadFailure.InvalidRequest,
            )
            return
        }
        val requestedFlags = operation.retrySource?.fetchFlags ?: GeckoWebExecutor.FETCH_FLAGS_NONE
        val flags = GeckoDownloadFetchRules.flags(requestedFlags, operation.owner)
        executor.fetch(request, flags).accept(
            { response ->
                if (response == null) {
                    failRetainingPartialIfEligible(
                        id = id,
                        operation = operation,
                        attemptGen = attemptGen,
                        listener = listener,
                        failure = GeckoDownloadFailure.Network,
                    )
                } else {
                    receiveResumeResponse(
                        id = id,
                        operation = operation,
                        attemptGen = attemptGen,
                        response = response,
                        listener = listener,
                    )
                }
            },
            {
                failRetainingPartialIfEligible(
                    id = id,
                    operation = operation,
                    attemptGen = attemptGen,
                    listener = listener,
                    failure = GeckoDownloadFailure.Network,
                )
            },
        )
    }

    private fun failRetainingPartialIfEligible(
        id: Int,
        operation: Operation,
        attemptGen: Long,
        listener: GeckoDownloadTransferListener,
        failure: GeckoDownloadFailure,
    ) {
        val entry: GeckoDownloadStreamEntry?
        val snapshot: ResumableDownloadState
        val startedAlready: Boolean
        val failedId: Int?
        val canRetain: Boolean
        synchronized(operation.stateLock) {
            if (
                operation.state != TransferState.Connecting ||
                operation.generation != attemptGen ||
                !operation.terminal.compareAndSet(false, true)
            ) {
                return
            }
            operation.state = TransferState.Failed
            operations.remove(id, operation)
            entry = operation.entry
            snapshot = operation.resumableState
            startedAlready = operation.startedEmitted
            failedId = operation.replacesFailedId
            canRetain = GeckoDownloadTransferRules.shouldRetainPartialOnDisconnect(
                isResumableSink = entry is ResumableGeckoDownloadStreamEntry,
                received = snapshot.bytesWritten,
                hasRetrySource = operation.retrySource != null,
                cancelled = operation.cancelled.get() || (operation.owner.isPrivate && closed.get()),
            )
        }
        if (failedId != null && !startedAlready) {
            if (canRetain) {
                DownloadRuntimeRegistry.retryFailed(
                    id = failedId,
                    updatedAt = System.currentTimeMillis(),
                    retry = DownloadRetry.Available,
                )
            } else {
                evictRetryTicket(failedId)
                DownloadRuntimeRegistry.retryFailed(failedId, System.currentTimeMillis())
            }
            dispatch { listener.onFailed(failure) }
            return
        }
        if (startedAlready) {
            val retained = if (canRetain && entry != null) {
                RetainedResumeContext(entry, snapshot)
            } else {
                if (entry != null) {
                    operation.streamLock.withLock { runCatching(entry::abort) }
                }
                null
            }
            DownloadRuntimeRegistry.failed(
                id = id,
                cancelled = false,
                updatedAt = System.currentTimeMillis(),
            )
            offerRetry(id, operation, retainedContext = retained)
            notifier.cancel(id)
        } else if (entry != null) {
            operation.streamLock.withLock { runCatching(entry::abort) }
        }
        dispatch { listener.onFailed(failure) }
    }

    private fun failUnrecoverableFromConnect(
        id: Int,
        operation: Operation,
        attemptGen: Long,
        listener: GeckoDownloadTransferListener,
        failure: GeckoDownloadFailure,
        withholdReason: DownloadRetry.Unavailable?,
    ) {
        val entry: GeckoDownloadStreamEntry?
        val startedAlready: Boolean
        val failedId: Int?
        synchronized(operation.stateLock) {
            if (
                operation.state != TransferState.Connecting ||
                operation.generation != attemptGen ||
                !operation.terminal.compareAndSet(false, true)
            ) {
                return
            }
            operation.state = TransferState.Failed
            operations.remove(id, operation)
            entry = operation.entry
            startedAlready = operation.startedEmitted
            failedId = operation.replacesFailedId
            operation.resumableState = operation.resumableState.copy(bytesWritten = 0L)
        }
        if (failedId != null && !startedAlready) {
            evictRetryTicket(failedId)
            DownloadRuntimeRegistry.retryFailed(
                id = failedId,
                updatedAt = System.currentTimeMillis(),
                retry = withholdReason ?: DownloadRetry.Available,
            )
            dispatch { listener.onFailed(failure) }
            return
        }
        if (entry != null) {
            operation.streamLock.withLock { runCatching(entry::abort) }
        }
        if (startedAlready) {
            DownloadRuntimeRegistry.failed(
                id = id,
                cancelled = false,
                updatedAt = System.currentTimeMillis(),
            )
            if (withholdReason != null) {
                DownloadRuntimeRegistry.withholdRetry(id, withholdReason)
            } else {
                offerRetry(id, operation, retainedContext = null)
            }
            notifier.cancel(id)
        }
        dispatch { listener.onFailed(failure) }
    }

    private fun fail(
        id: Int,
        operation: Operation,
        listener: GeckoDownloadTransferListener,
        failure: GeckoDownloadFailure,
    ) {
        val startedAlready: Boolean
        synchronized(operation.stateLock) {
            if (!operation.terminal.compareAndSet(false, true)) return
            operation.state = if (failure == GeckoDownloadFailure.Cancelled) {
                TransferState.Cancelled
            } else {
                TransferState.Failed
            }
            startedAlready = operation.startedEmitted
            operations.remove(id, operation)
        }
        if (startedAlready) {
            DownloadRuntimeRegistry.failed(
                id = id,
                cancelled = failure == GeckoDownloadFailure.Cancelled,
                updatedAt = System.currentTimeMillis(),
            )
            offerRetry(id, operation, retainedContext = null)
            notifier.cancel(id)
        }
        dispatch { listener.onFailed(failure) }
    }

    private fun buildGetRequest(
        url: String,
        referrer: String?,
        headers: ResumeRequestHeaders?,
        bypassCache: Boolean,
    ): WebRequest? = runCatching {
        WebRequest.Builder(url)
            .method("GET")
            .apply {
                if (bypassCache) cacheMode(WebRequest.CACHE_MODE_RELOAD)
                referrer?.let(::referrer)
                headers?.rangeHeader?.let { header("Range", it) }
                headers?.ifRangeHeader?.let { header("If-Range", it) }
            }
            .build()
    }.getOrNull()

    private fun runIo(task: () -> Unit): Boolean {
        if (closed.get() || io.isShutdown) return false
        return runCatching { io.execute(task) }.isSuccess
    }

    private fun isValid(transfer: GeckoDownloadTransferRequest): Boolean =
        transfer.owner.profileId.isNotBlank() &&
            BrowserDownloadRequestFactory.create(url = transfer.request.uri) != null

    private fun dispatch(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else mainHandler.post(action)
    }

    private fun WebResponse.header(name: String): String? = headers.entries.firstOrNull {
        (headerName, _) -> headerName.equals(name, ignoreCase = true)
    }?.value

    private class StorageWriteException(cause: Throwable) : IOException(cause)

    private companion object {
        const val COPY_BUFFER_BYTES = 32 * 1024
        const val PROGRESS_INTERVAL_MILLIS = 250L
    }
}
