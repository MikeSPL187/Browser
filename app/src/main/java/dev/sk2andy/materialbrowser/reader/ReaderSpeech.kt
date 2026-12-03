package dev.sk2andy.materialbrowser.reader

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

class ReaderSpeechController(
    context: Context,
    private val onStateChanged: ((ReaderSpeechState) -> Unit)? = null,
) : ReaderSpeech {
    override var state by mutableStateOf(ReaderSpeechState())
        private set

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var engine: TextToSpeech? = null
    private var text: String = ""

    /** What [play] was asked to read before the engine was ready; it starts once it is. */
    private var pendingContent: String? = null

    /** Bumped on every play, pause, stop and close; callbacks of older queues are ignored. */
    private var generation = 0

    /** How fast the voice speaks, 1 being the engine's usual pace. */
    private var speed = 1f

    /** Optional BCP-47 language tag from the article's `lang` attribute. */
    private var requestedLanguageTag: String? = null

    /** Whether playback was paused by transient audio focus loss and should auto-resume. */
    private var resumeOnFocusGain = false
    private var hasAudioFocus = false
    private var focusRequested = false

    /** Read on the TTS binder thread. */
    @Volatile
    private var chunkStarts: Map<String, Int> = emptyMap()

    private val audioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                resumeOnFocusGain = false
                hasAudioFocus = false
                focusRequested = false
                if (state.status == ReaderSpeechStatus.Speaking) pauseInternal(abandonFocus = false)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
            -> {
                hasAudioFocus = false
                if (state.status == ReaderSpeechStatus.Speaking) {
                    resumeOnFocusGain = true
                    pauseInternal(abandonFocus = false)
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasAudioFocus = true
                focusRequested = true
                if (resumeOnFocusGain && state.status == ReaderSpeechStatus.Paused && text.isNotBlank()) {
                    resumeOnFocusGain = false
                    play(text)
                }
            }
        }
    }

    private val audioFocusRequest: AudioFocusRequest =
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(audioAttributes)
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(focusChangeListener, handler)
            .build()

    init {
        engine = TextToSpeech(appContext) { result ->
            handler.post {
                if (state.status == ReaderSpeechStatus.Closed) return@post
                if (result == TextToSpeech.SUCCESS) {
                    engine?.setAudioAttributes(audioAttributes)
                    engine?.setOnUtteranceProgressListener(listener)
                    engine?.setSpeechRate(speed)
                    applyRequestedLanguage()
                    val queued = pendingContent
                    pendingContent = null
                    dispatch(ReaderSpeechEvent.Initialized, notify = queued == null)
                    if (queued != null) {
                        play(queued)
                        if (state.status == ReaderSpeechStatus.Ready) {
                            onStateChanged?.invoke(state)
                        }
                    }
                } else {
                    pendingContent = null
                    dispatch(ReaderSpeechEvent.InitializationFailed)
                }
            }
        }
    }

    /** Configures the TTS voice language from a page BCP-47 tag with safe default fallback. */
    fun setLanguage(languageTag: String?) {
        requestedLanguageTag = ReaderExtractionContract.sanitizeLang(languageTag)
        if (state.status != ReaderSpeechStatus.Initializing && state.status != ReaderSpeechStatus.Closed) {
            applyRequestedLanguage()
        }
    }

    override fun play(content: String) {
        if (state.status == ReaderSpeechStatus.Initializing) {
            pendingContent = content
            return
        }
        if (state.status != ReaderSpeechStatus.Ready && state.status != ReaderSpeechStatus.Paused) return
        text = content
        val start = state.characterOffset.coerceIn(0, text.length)
        if (start >= text.length) dispatch(ReaderSpeechEvent.Stop)
        if (text.isBlank() || start >= text.length) return
        val tts = engine ?: return
        if (!requestAudioFocus()) return
        resumeOnFocusGain = false
        val playGeneration = ++generation
        val chunks = chunks(
            text,
            start,
            TextToSpeech.getMaxSpeechInputLength().coerceAtMost(3_500),
            playGeneration,
        )
        chunkStarts = chunks.associate { it.first to it.second }
        chunks.forEachIndexed { index, (id, _, chunk) ->
            val result = tts.speak(
                chunk,
                if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD,
                Bundle(),
                id,
            )
            if (result == TextToSpeech.ERROR) {
                generation++
                chunkStarts = emptyMap()
                tts.stop()
                abandonAudioFocus()
                dispatch(ReaderSpeechEvent.InitializationFailed)
                return
            }
        }
        dispatch(ReaderSpeechEvent.Play)
    }

    /** The voice's speed; a speaking voice goes on from where it is at the new speed. */
    fun setSpeed(value: Float) {
        if (value == speed) return
        speed = value
        engine?.setSpeechRate(value)
        if (state.status == ReaderSpeechStatus.Speaking) {
            pauseInternal(abandonFocus = false)
            play(text)
        }
    }

    /** Seeks to [characterOffset]; continues speaking from the new offset if already active. */
    fun seekToOffset(characterOffset: Int) {
        if (text.isBlank()) return
        val clamped = characterOffset.coerceIn(0, text.length)
        val wasSpeaking = state.status == ReaderSpeechStatus.Speaking
        if (wasSpeaking) {
            pauseInternal(abandonFocus = false)
        }
        dispatch(ReaderSpeechEvent.SeekTo(clamped))
        if (wasSpeaking && clamped < text.length) {
            play(text)
        } else if (clamped >= text.length) {
            abandonAudioFocus()
            dispatch(ReaderSpeechEvent.Completed)
        }
    }

    override fun pause() {
        resumeOnFocusGain = false
        pauseInternal(abandonFocus = true)
    }

    override fun stop() {
        pendingContent = null
        resumeOnFocusGain = false
        generation++
        engine?.stop()
        abandonAudioFocus()
        dispatch(ReaderSpeechEvent.Stop)
    }

    override fun close() {
        pendingContent = null
        resumeOnFocusGain = false
        generation++
        engine?.stop()
        engine?.shutdown()
        engine = null
        abandonAudioFocus()
        dispatch(ReaderSpeechEvent.Close)
    }

    private fun pauseInternal(abandonFocus: Boolean) {
        if (state.status != ReaderSpeechStatus.Speaking) return
        generation++
        engine?.stop()
        if (abandonFocus) abandonAudioFocus()
        dispatch(ReaderSpeechEvent.Pause)
    }

    private fun requestAudioFocus(): Boolean {
        if (hasAudioFocus) return true
        val manager = audioManager ?: return true
        val granted = manager.requestAudioFocus(audioFocusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        hasAudioFocus = granted
        if (granted) focusRequested = true
        return granted
    }

    private fun abandonAudioFocus() {
        if (!hasAudioFocus && !focusRequested) return
        hasAudioFocus = false
        focusRequested = false
        audioManager?.abandonAudioFocusRequest(audioFocusRequest)
    }

    private fun applyRequestedLanguage() {
        val tts = engine ?: return
        val tag = requestedLanguageTag
        val targetLocale = if (tag != null) Locale.forLanguageTag(tag) else Locale.getDefault()
        val availability = runCatching { tts.isLanguageAvailable(targetLocale) }
            .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        if (availability >= TextToSpeech.LANG_AVAILABLE) {
            runCatching { tts.setLanguage(targetLocale) }
        } else if (tag != null) {
            val fallback = Locale.getDefault()
            val fallbackAvailability = runCatching { tts.isLanguageAvailable(fallback) }
                .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            if (fallbackAvailability >= TextToSpeech.LANG_AVAILABLE) {
                runCatching { tts.setLanguage(fallback) }
            }
        }
    }

    private val listener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = Unit

        override fun onDone(utteranceId: String?) {
            if (utteranceId == null || utteranceId != chunkStarts.keys.lastOrNull()) return
            postIfCurrent(utteranceId) {
                abandonAudioFocus()
                dispatch(ReaderSpeechEvent.Completed)
            }
        }

        @Deprecated("Deprecated in Android")
        override fun onError(utteranceId: String?) {
            postIfCurrent(utteranceId) {
                abandonAudioFocus()
                dispatch(ReaderSpeechEvent.InitializationFailed)
            }
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            postIfCurrent(utteranceId) {
                abandonAudioFocus()
                dispatch(ReaderSpeechEvent.InitializationFailed)
            }
        }

        override fun onRangeStart(
            utteranceId: String?,
            start: Int,
            end: Int,
            frame: Int,
        ) {
            val base = chunkStarts[utteranceId] ?: return
            postIfCurrent(utteranceId) { dispatch(ReaderSpeechEvent.RangeStarted(base + start)) }
        }
    }

    /**
     * Runs [action] on the main thread only while [utteranceId] belongs to the current queue;
     * the check repeats inside the posted runnable, after any stop or new play queued before it.
     */
    private fun postIfCurrent(utteranceId: String?, action: () -> Unit) {
        val utteranceGeneration = ReaderUtteranceIds.generationOf(utteranceId) ?: return
        handler.post {
            if (ReaderUtteranceIds.isCurrent(utteranceGeneration, generation)) action()
        }
    }

    private fun dispatch(event: ReaderSpeechEvent, notify: Boolean = true) {
        val next = ReaderSpeechRules.reduce(state, event, text.length)
        if (next != state) {
            state = next
            if (notify) onStateChanged?.invoke(next)
        }
    }

    private fun chunks(
        content: String,
        startOffset: Int,
        maxLength: Int,
        generation: Int,
    ): List<Triple<String, Int, String>> {
        val result = mutableListOf<Triple<String, Int, String>>()
        var cursor = startOffset
        var ordinal = 0
        while (cursor < content.length) {
            val hardEnd = minOf(cursor + maxLength, content.length)
            val split = if (hardEnd == content.length) {
                hardEnd
            } else {
                content.lastIndexOfAny(charArrayOf('\n', '.', '!', '?', ' '), hardEnd)
                    .takeIf { it > cursor + maxLength / 2 }
                    ?.plus(1)
                    ?: hardEnd
            }
            result += Triple(
                ReaderUtteranceIds.id(generation, ordinal, cursor),
                cursor,
                content.substring(cursor, split),
            )
            cursor = split
            ordinal++
        }
        return result
    }
}

/**
 * Utterance ids carry the playback generation, so a late callback from a stopped or replaced
 * queue (the same chunk ordinal and offset as the new one) cannot change the new playback.
 */
internal object ReaderUtteranceIds {
    private const val PREFIX = "reader"

    fun id(generation: Int, ordinal: Int, cursor: Int): String =
        "$PREFIX-$generation-$ordinal-$cursor"

    fun generationOf(utteranceId: String?): Int? {
        val parts = utteranceId?.split('-') ?: return null
        if (parts.size != 4 || parts[0] != PREFIX) return null
        return parts[1].toIntOrNull()
    }

    fun isCurrent(utteranceGeneration: Int, currentGeneration: Int): Boolean =
        utteranceGeneration == currentGeneration
}
