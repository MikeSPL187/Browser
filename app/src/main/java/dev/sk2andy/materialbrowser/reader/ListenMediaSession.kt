/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package dev.sk2andy.materialbrowser.reader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import dev.sk2andy.materialbrowser.MainActivity
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.hasPostNotificationsPermission
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Pure JVM-testable rules for TTS media transport, seeking, speed persistence, and privacy redaction. */
internal object ListenMediaRules {
    const val DEFAULT_SKIP_SECONDS = 15
    private const val PARAGRAPH_REWIND_THRESHOLD_CHARS = 24
    private const val MILLIS_PER_SECOND = 1_000L
    private const val SPEED_TOLERANCE = 0.05f

    /** Never exposes a private page's title to lockscreen, notification shade, or Bluetooth metadata. */
    fun sanitizeNotificationTitle(
        title: String,
        isPrivate: Boolean,
        redactedTitle: String,
    ): String = if (isPrivate) redactedTitle else title.trim().ifEmpty { redactedTitle }

    /** Snaps a stored speed to the closest supported [ListenRules.SPEEDS] step, or defaults to 1x. */
    fun normalizePersistedSpeed(raw: Float): Float {
        if (!raw.isFinite() || raw <= 0f) return ListenRules.SPEEDS.first()
        return ListenRules.SPEEDS.minByOrNull { candidate -> abs(candidate - raw) }
            ?.takeIf { candidate -> abs(candidate - raw) <= SPEED_TOLERANCE }
            ?: ListenRules.SPEEDS.first()
    }

    /** Estimated total duration in milliseconds for [MediaMetadata.METADATA_KEY_DURATION]. */
    fun durationMillis(text: String, speed: Float): Long =
        ListenRules.durationSeconds(text, speed).toLong() * MILLIS_PER_SECOND

    /** Estimated playback position in milliseconds for [PlaybackState]. */
    fun positionMillis(text: String, characterOffset: Int, speed: Float): Long {
        val totalMs = durationMillis(text, speed)
        if (totalMs <= 0L) return 0L
        return (totalMs * ListenRules.progress(text, characterOffset)).roundToLong().coerceIn(0L, totalMs)
    }

    /** Maps a target media position in milliseconds back to a character offset snapped to a word boundary. */
    fun offsetForPositionMillis(text: String, positionMillis: Long, speed: Float): Int {
        if (text.isEmpty()) return 0
        val totalMs = durationMillis(text, speed)
        if (totalMs <= 0L) return 0
        val fraction = (positionMillis.toDouble() / totalMs.toDouble()).coerceIn(0.0, 1.0)
        val rawOffset = (text.length * fraction).roundToInt().coerceIn(0, text.length)
        return snapToWordBoundary(text, rawOffset)
    }

    /**
     * Moves [currentOffset] forward or backward by [deltaSeconds] (e.g. `±15s`) at [speed],
     * snapping cleanly to the nearest word boundary.
     */
    fun seekBySeconds(
        text: String,
        currentOffset: Int,
        deltaSeconds: Int,
        speed: Float,
    ): Int {
        if (text.isEmpty()) return 0
        val clamped = currentOffset.coerceIn(0, text.length)
        if (deltaSeconds == 0) return clamped
        val totalSeconds = ListenRules.durationSeconds(text, speed)
        if (totalSeconds <= 0) return if (deltaSeconds > 0) text.length else 0
        val charsPerSecond = text.length.toDouble() / totalSeconds.toDouble()
        val deltaChars = (charsPerSecond * deltaSeconds).roundToInt()
        val target = (clamped + deltaChars).coerceIn(0, text.length)
        return snapToWordBoundary(text, target)
    }

    /** Advances [currentOffset] to the start of the next paragraph (`\n\n` or `\n` boundary). */
    fun nextParagraphOffset(text: String, currentOffset: Int): Int {
        if (text.isEmpty()) return 0
        val starts = paragraphStarts(text)
        val clamped = currentOffset.coerceIn(0, text.length)
        return starts.firstOrNull { start -> start > clamped } ?: text.length
    }

    /**
     * Moves [currentOffset] to the start of the current paragraph (if more than
     * [PARAGRAPH_REWIND_THRESHOLD_CHARS] into it), or otherwise to the start of the previous paragraph.
     */
    fun previousParagraphOffset(text: String, currentOffset: Int): Int {
        if (text.isEmpty()) return 0
        val starts = paragraphStarts(text)
        val clamped = currentOffset.coerceIn(0, text.length)
        val currentIndex = starts.indexOfLast { start -> start <= clamped }.coerceAtLeast(0)
        val currentStart = starts[currentIndex]
        return if (clamped - currentStart > PARAGRAPH_REWIND_THRESHOLD_CHARS || currentIndex == 0) {
            currentStart
        } else {
            starts[currentIndex - 1]
        }
    }

    internal fun paragraphStarts(text: String): List<Int> {
        if (text.isBlank()) return listOf(0)
        val starts = mutableListOf<Int>()
        var index = 0
        while (index < text.length && text[index].isWhitespace()) index++
        if (index < text.length) starts += index
        var cursor = index
        while (cursor < text.length) {
            val newline = text.indexOf('\n', cursor)
            if (newline < 0) break
            var next = newline + 1
            while (next < text.length && text[next].isWhitespace()) next++
            if (next < text.length && starts.lastOrNull() != next) {
                starts += next
            }
            cursor = next
        }
        return starts.ifEmpty { listOf(0) }
    }

    private fun snapToWordBoundary(text: String, target: Int): Int {
        if (target <= 0) return 0
        if (target >= text.length) return text.length
        if (text[target].isWhitespace()) {
            var forward = target
            while (forward < text.length && text[forward].isWhitespace()) forward++
            return forward
        }
        if (text[target - 1].isWhitespace()) return target
        var backward = target
        while (backward > 0 && !text[backward - 1].isWhitespace()) backward--
        return backward
    }
}

/**
 * Framework [MediaSession] and [Notification.MediaStyle] bridge for read-aloud TTS playback.
 * Uses a distinct notification channel and ID from Media3's `BrowserMediaPlaybackService` and
 * never leaks private page titles or URLs.
 */
internal class ListenMediaSession(
    context: Context,
    private val callbacks: Callbacks,
) {
    interface Callbacks {
        fun onPlay()
        fun onPause()
        fun onStop()
        fun onRewind()
        fun onFastForward()
        fun onSkipToPrevious()
        fun onSkipToNext()
        fun onSeekTo(positionMillis: Long)
    }

    private val appContext = context.applicationContext
    private val notificationManager = appContext.getSystemService(NotificationManager::class.java)
    private var mediaSession: MediaSession? = null
    private var receiverRegistered = false
    private var lastNotificationKey: NotificationKey? = null

    private val actionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_PLAY_PAUSE -> {
                    val isPlaying = mediaSession?.controller?.playbackState?.state == PlaybackState.STATE_PLAYING
                    if (isPlaying) callbacks.onPause() else callbacks.onPlay()
                }
                ACTION_REWIND -> callbacks.onRewind()
                ACTION_FAST_FORWARD -> callbacks.onFastForward()
                ACTION_STOP -> callbacks.onStop()
            }
        }
    }

    fun update(
        item: ListenItem?,
        speechState: ReaderSpeechState,
        speed: Float,
    ) {
        if (
            item == null ||
            speechState.status == ReaderSpeechStatus.Closed ||
            speechState.status == ReaderSpeechStatus.Unavailable ||
            speechState.status == ReaderSpeechStatus.Ready
        ) {
            release()
            return
        }
        if (speechState.status == ReaderSpeechStatus.Initializing) {
            return
        }
        val session = ensureSession()
        val isPlaying = speechState.status == ReaderSpeechStatus.Speaking
        val redactedTitle = appContext.getString(R.string.v5_listen_private_notification_title)
        val displayTitle = ListenMediaRules.sanitizeNotificationTitle(
            title = item.title,
            isPrivate = item.isPrivate,
            redactedTitle = redactedTitle,
        )
        val appLabel = appContext.getString(R.string.app_name)
        val durationMs = ListenMediaRules.durationMillis(item.text, speed)
        val positionMs = ListenMediaRules.positionMillis(item.text, speechState.characterOffset, speed)

        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, displayTitle)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, appLabel)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs)
                .build(),
        )
        val playbackState = PlaybackState.Builder()
            .setActions(SUPPORTED_ACTIONS)
            .setState(
                if (isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                positionMs,
                if (isPlaying) speed else 0f,
            )
            .build()
        session.setPlaybackState(playbackState)
        session.isActive = true

        val key = NotificationKey(
            title = displayTitle,
            isPlaying = isPlaying,
            isPrivate = item.isPrivate,
        )
        if (key != lastNotificationKey) {
            lastNotificationKey = key
            postNotification(session, displayTitle, appLabel, isPlaying, item.isPrivate)
        }
    }

    fun release() {
        lastNotificationKey = null
        notificationManager?.cancel(NOTIFICATION_ID)
        if (receiverRegistered) {
            runCatching { appContext.unregisterReceiver(actionReceiver) }
            receiverRegistered = false
        }
        mediaSession?.let { session ->
            session.isActive = false
            session.release()
        }
        mediaSession = null
    }

    private fun ensureSession(): MediaSession {
        mediaSession?.let { return it }
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(ACTION_PLAY_PAUSE)
                addAction(ACTION_REWIND)
                addAction(ACTION_FAST_FORWARD)
                addAction(ACTION_STOP)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(actionReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                appContext.registerReceiver(actionReceiver, filter)
            }
            receiverRegistered = true
        }
        return MediaSession(appContext, SESSION_TAG).apply {
            setCallback(
                object : MediaSession.Callback() {
                    override fun onPlay() = callbacks.onPlay()
                    override fun onPause() = callbacks.onPause()
                    override fun onStop() = callbacks.onStop()
                    override fun onRewind() = callbacks.onRewind()
                    override fun onFastForward() = callbacks.onFastForward()
                    override fun onSkipToPrevious() = callbacks.onSkipToPrevious()
                    override fun onSkipToNext() = callbacks.onSkipToNext()
                    override fun onSeekTo(pos: Long) = callbacks.onSeekTo(pos)
                },
            )
            mediaSession = this
        }
    }

    private fun postNotification(
        session: MediaSession,
        title: String,
        subtitle: String,
        isPlaying: Boolean,
        isPrivate: Boolean,
    ) {
        val manager = notificationManager ?: return
        if (!appContext.hasPostNotificationsPermission() || !manager.areNotificationsEnabled()) return
        ensureChannel(manager)
        val contentIntent = PendingIntent.getActivity(
            appContext,
            REQ_OPEN,
            Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val rewindAction = Notification.Action.Builder(
            Icon.createWithResource(appContext, android.R.drawable.ic_media_rew),
            appContext.getString(R.string.v5_listen_rewind_15s),
            broadcastPendingIntent(ACTION_REWIND, REQ_REWIND),
        ).build()
        val playPauseAction = Notification.Action.Builder(
            Icon.createWithResource(
                appContext,
                if (isPlaying) R.drawable.ic_reader_pause else android.R.drawable.ic_media_play,
            ),
            appContext.getString(if (isPlaying) R.string.v5_listen_pause else R.string.v5_listen_play),
            broadcastPendingIntent(ACTION_PLAY_PAUSE, REQ_PLAY_PAUSE),
        ).build()
        val forwardAction = Notification.Action.Builder(
            Icon.createWithResource(appContext, android.R.drawable.ic_media_ff),
            appContext.getString(R.string.v5_listen_forward_15s),
            broadcastPendingIntent(ACTION_FAST_FORWARD, REQ_FORWARD),
        ).build()
        val stopAction = Notification.Action.Builder(
            Icon.createWithResource(appContext, R.drawable.ic_reader_stop),
            appContext.getString(R.string.v5_listen_stop),
            broadcastPendingIntent(ACTION_STOP, REQ_STOP),
        ).build()

        val notification = Notification.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_media_playback)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(contentIntent)
            .setDeleteIntent(broadcastPendingIntent(ACTION_STOP, REQ_DELETE))
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setVisibility(
                if (isPrivate) Notification.VISIBILITY_SECRET else Notification.VISIBILITY_PUBLIC,
            )
            .setOngoing(isPlaying)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .addAction(rewindAction)
            .addAction(playPauseAction)
            .addAction(forwardAction)
            .addAction(stopAction)
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2),
            )
            .build()
        runCatching {
            manager.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun broadcastPendingIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getBroadcast(
            appContext,
            requestCode,
            Intent(action).setPackage(appContext.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun ensureChannel(manager: NotificationManager) {
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                appContext.getString(R.string.v5_listen_notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = appContext.getString(R.string.v5_listen_notification_channel_description)
                setShowBadge(false)
            },
        )
    }

    private data class NotificationKey(
        val title: String,
        val isPlaying: Boolean,
        val isPrivate: Boolean,
    )

    internal companion object {
        const val CHANNEL_ID = "vola_listen_aloud"
        const val NOTIFICATION_ID = 0x4C495354
        private const val SESSION_TAG = "VolaListenSession"
        private const val ACTION_PLAY_PAUSE = "dev.sk2andy.materialbrowser.action.LISTEN_PLAY_PAUSE"
        private const val ACTION_REWIND = "dev.sk2andy.materialbrowser.action.LISTEN_REWIND"
        private const val ACTION_FAST_FORWARD = "dev.sk2andy.materialbrowser.action.LISTEN_FAST_FORWARD"
        private const val ACTION_STOP = "dev.sk2andy.materialbrowser.action.LISTEN_STOP"
        private const val REQ_OPEN = 0x4C50
        private const val REQ_PLAY_PAUSE = 0x4C51
        private const val REQ_REWIND = 0x4C52
        private const val REQ_FORWARD = 0x4C53
        private const val REQ_STOP = 0x4C54
        private const val REQ_DELETE = 0x4C55
        private const val SUPPORTED_ACTIONS =
            PlaybackState.ACTION_PLAY or
                PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_STOP or
                PlaybackState.ACTION_REWIND or
                PlaybackState.ACTION_FAST_FORWARD or
                PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                PlaybackState.ACTION_SKIP_TO_NEXT or
                PlaybackState.ACTION_SEEK_TO
    }
}
