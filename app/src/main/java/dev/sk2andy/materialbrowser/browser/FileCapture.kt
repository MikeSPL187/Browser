package dev.sk2andy.materialbrowser.browser

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean

/** A photo or video the camera takes for a site's file field: a pending MediaStore row. */
internal data class FileCaptureOutput(
    val uri: Uri,
    val mimeType: String,
)

/** Dispatches capture settlement off the UI thread with fallback on cancel/shutdown. */
internal object FileCaptureSettleRules {
    fun dispatch(
        executor: Executor,
        fallbackExecutor: Executor,
        settle: () -> Unit,
    ) {
        val settled = AtomicBoolean(false)
        val settleOnce = {
            if (settled.compareAndSet(false, true)) {
                settle()
            }
        }
        val dispatchFallback = {
            if (!settled.get()) {
                runCatching { fallbackExecutor.execute(settleOnce) }
            }
        }
        if ((executor as? ExecutorService)?.isShutdown == true) {
            dispatchFallback()
            return
        }
        runCatching {
            executor.executeOrCancel(
                task = settleOnce,
                onCancelled = { dispatchFallback() },
            )
        }.onFailure {
            dispatchFallback()
        }
    }
}

/** Creates the camera's output row and settles it once the site's file prompt is answered. */
internal class FileCaptureStore(context: Context) {
    private val resolver = context.applicationContext.contentResolver

    fun create(action: String): FileCaptureOutput? {
        val isVideo = action == MediaStore.ACTION_VIDEO_CAPTURE
        val mimeType = if (isVideo) "video/mp4" else "image/jpeg"
        val collection = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val name = "${CAPTURE_NAME_PREFIX}${System.currentTimeMillis()}.${if (isVideo) "mp4" else "jpg"}"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = runCatching { resolver.insert(collection, values) }.getOrNull() ?: return null
        return FileCaptureOutput(uri = uri, mimeType = mimeType)
    }

    /** Publishes the capture to the gallery when [keep], or deletes it. */
    fun settle(output: FileCaptureOutput?, keep: Boolean) {
        output ?: return
        runCatching {
            if (keep) {
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                    .let { values -> resolver.update(output.uri, values, null, null) }
            } else {
                resolver.delete(output.uri, null, null)
            }
        }
    }

    /**
     * Runs [settle] on [executor], falling back to process-wide [BrowserDispatchers.io] (never the
     * UI thread) if [executor] is shut down or its backing scope is cancelled before execution.
     */
    fun settleAsync(
        executor: Executor,
        output: FileCaptureOutput?,
        keep: Boolean,
        fallbackExecutor: Executor = BrowserDispatchers.asExecutor(BrowserDispatchers.io),
    ) {
        output ?: return
        FileCaptureSettleRules.dispatch(executor, fallbackExecutor) { settle(output, keep) }
    }

    /** Deletes orphaned pending capture rows left behind if the app was killed mid-capture. */
    fun clearOrphans() {
        listOf(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
        ).forEach(::clearOrphansIn)
    }

    private fun clearOrphansIn(collection: Uri) {
        runCatching {
            val queryUri = MediaStore.setIncludePending(collection)
            val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME)
            val selection = "${MediaStore.MediaColumns.IS_PENDING} = 1 AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?"
            val args = arrayOf("${CAPTURE_NAME_PREFIX}%")
            val staleIds = mutableListOf<Long>()
            resolver.query(queryUri, projection, selection, args, null)?.use { cursor ->
                val idCol = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                val nameCol = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                if (idCol >= 0 && nameCol >= 0) {
                    while (cursor.moveToNext()) {
                        if (isOwnedCaptureName(cursor.getString(nameCol))) {
                            staleIds += cursor.getLong(idCol)
                        }
                    }
                }
            }
            staleIds.forEach { id ->
                runCatching { resolver.delete(ContentUris.withAppendedId(collection, id), null, null) }
            }
        }
    }

    companion object {
        internal const val CAPTURE_NAME_PREFIX = "candy-capture-"

        internal fun isOwnedCaptureName(name: String?): Boolean =
            name != null &&
                name.startsWith(CAPTURE_NAME_PREFIX) &&
                (name.endsWith(".jpg") || name.endsWith(".mp4"))
    }
}
