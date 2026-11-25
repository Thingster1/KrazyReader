package com.example.services.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.example.R
import com.example.model.AudioSettings
import com.example.model.AudioSkipUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

data class AudioPlaybackState(
    val isPlaying: Boolean = false,
    val isStreaming: Boolean = false,
    val isTtsActive: Boolean = false,
    val title: String = "No Track",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val speed: Float = 1.0f,
    val errorMessage: String? = null,
    val currentTtsParagraphIndex: Int = 0
)

/**
 * Media3 MediaSessionService maintaining background audiobook playback, resilient HTTP range
 * streaming with retry/resume, and a foreground streaming indicator notification.
 */
@OptIn(UnstableApi::class)
class AudioPlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        val httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
        val dataSourceFactory = DefaultDataSource.Factory(this, httpFactory)
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(8))

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .build()

        mediaSession = MediaSession.Builder(this, player).build()
        AudioPlayerController.attachPlayer(this, player)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, buildStreamingNotification(AudioPlayerController.state.value))
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onDestroy() {
        AudioPlayerController.detachPlayer()
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java)
            mgr.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Audiobook & Streaming Playback",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
    }

    private fun buildStreamingNotification(state: AudioPlaybackState): Notification {
        val status = if (state.isStreaming) "Streaming" else "Playing"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(state.title)
            .setContentText(if (state.isPlaying) "$status audiobook" else "Paused")
            .setOngoing(state.isPlaying)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "folio_audio_playback"
        private const val NOTIF_ID = 4102
    }
}

object AudioPlayerController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var player: ExoPlayer? = null
    private var appContext: Context? = null
    private var progressTicker: Job? = null

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsParagraphs: List<String> = emptyList()
    private var ttsIndex = 0

    private val _state = MutableStateFlow(AudioPlaybackState())
    val state: StateFlow<AudioPlaybackState> = _state.asStateFlow()

    fun attachPlayer(context: Context, exoPlayer: ExoPlayer) {
        appContext = context.applicationContext
        player = exoPlayer
        exoPlayer.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _state.value = _state.value.copy(
                    isPlaying = isPlaying,
                    durationMs = exoPlayer.duration.coerceAtLeast(0L)
                )
                if (isPlaying) startTicker() else progressTicker?.cancel()
            }

            override fun onPlayerError(error: PlaybackException) {
                val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                _state.value = _state.value.copy(
                    errorMessage = "Stream interrupted (${error.errorCodeName}). Retrying from ${pos / 1000}s..."
                )
                scope.launch {
                    delay(1800)
                    exoPlayer.prepare()
                    exoPlayer.seekTo(pos)
                    exoPlayer.playWhenReady = true
                }
            }
        })
    }

    fun detachPlayer() {
        progressTicker?.cancel()
        player = null
    }

    fun playUri(context: Context, uri: Uri, title: String, startMs: Long = 0L) {
        appContext = context.applicationContext
        val isStreaming = uri.scheme?.startsWith("http") == true
        runCatching {
            val intent = Intent(context, AudioPlaybackService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
        val exo = player ?: ExoPlayer.Builder(context.applicationContext).build().also {
            attachPlayer(context.applicationContext, it)
        }
        val item = MediaItem.Builder()
            .setUri(uri)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build())
            .build()
        exo.setMediaItem(item)
        exo.prepare()
        if (startMs > 0L) exo.seekTo(startMs)
        exo.playWhenReady = true
        _state.value = _state.value.copy(
            title = title,
            isStreaming = isStreaming,
            isTtsActive = false,
            errorMessage = null
        )
    }

    fun togglePlayPause() {
        if (_state.value.isTtsActive) {
            if (_state.value.isPlaying) {
                tts?.stop()
                _state.value = _state.value.copy(isPlaying = false)
            } else {
                speakCurrentParagraph()
            }
            return
        }
        val exo = player ?: return
        if (exo.isPlaying) exo.pause() else exo.play()
    }

    fun skip(unit: AudioSkipUnit, forward: Boolean, settings: AudioSettings) {
        if (_state.value.isTtsActive) {
            val delta = when (unit) {
                AudioSkipUnit.SENTENCE -> if (forward) 1 else -1
                AudioSkipUnit.PARAGRAPH -> if (forward) 1 else -1
                AudioSkipUnit.PAGE -> if (forward) 3 else -3
            }
            if (ttsParagraphs.isNotEmpty()) {
                ttsIndex = (ttsIndex + delta).coerceIn(0, ttsParagraphs.lastIndex)
                speakCurrentParagraph()
            }
            return
        }
        val exo = player ?: return
        val deltaMs = when (unit) {
            AudioSkipUnit.SENTENCE -> settings.sentenceSkipSeconds * 1000L
            AudioSkipUnit.PARAGRAPH -> settings.paragraphSkipSeconds * 1000L
            AudioSkipUnit.PAGE -> settings.pageSkipSeconds * 1000L
        } * if (forward) 1 else -1
        val target = (exo.currentPosition + deltaMs).coerceIn(0L, exo.duration.coerceAtLeast(Long.MAX_VALUE))
        exo.seekTo(target)
        _state.value = _state.value.copy(positionMs = target)
    }

    fun seekTo(positionMs: Long) {
        player?.seekTo(positionMs.coerceAtLeast(0L))
        _state.value = _state.value.copy(positionMs = positionMs)
    }

    fun setSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 3.0f)
        player?.setPlaybackSpeed(clamped)
        tts?.setSpeechRate(clamped)
        _state.value = _state.value.copy(speed = clamped)
    }

    fun startTts(context: Context, title: String, plainText: String, settings: AudioSettings) {
        val paragraphs = plainText.split('\n', '.').map { it.trim() }.filter { it.length > 2 }
        if (paragraphs.isEmpty()) return
        ttsParagraphs = paragraphs
        ttsIndex = 0
        _state.value = _state.value.copy(
            title = "$title (TTS)",
            isTtsActive = true,
            isPlaying = true,
            currentTtsParagraphIndex = 0
        )
        if (tts == null) {
            tts = TextToSpeech(context.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    ttsReady = true
                    tts?.language = Locale.getDefault()
                    tts?.setSpeechRate(settings.ttsSpeechRate)
                    tts?.setPitch(settings.ttsPitch)
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) = Unit
                        override fun onDone(utteranceId: String?) {
                            scope.launch {
                                if (_state.value.isTtsActive && ttsIndex + 1 < ttsParagraphs.size) {
                                    ttsIndex++
                                    speakCurrentParagraph()
                                } else {
                                    _state.value = _state.value.copy(isPlaying = false)
                                }
                            }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) = Unit
                    })
                    speakCurrentParagraph()
                }
            }
        } else if (ttsReady) {
            speakCurrentParagraph()
        }
    }

    fun stopTts() {
        tts?.stop()
        _state.value = _state.value.copy(isTtsActive = false, isPlaying = false)
    }

    private fun speakCurrentParagraph() {
        val text = ttsParagraphs.getOrNull(ttsIndex) ?: return
        _state.value = _state.value.copy(
            isPlaying = true,
            currentTtsParagraphIndex = ttsIndex
        )
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), "folio_tts_$ttsIndex")
    }

    private fun startTicker() {
        progressTicker?.cancel()
        progressTicker = scope.launch {
            while (true) {
                val exo = player
                if (exo != null && exo.isPlaying) {
                    _state.value = _state.value.copy(
                        positionMs = exo.currentPosition.coerceAtLeast(0L),
                        durationMs = exo.duration.coerceAtLeast(0L)
                    )
                }
                delay(500)
            }
        }
    }
}
