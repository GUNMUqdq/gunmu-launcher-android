package com.tungsten.fcl.music

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * 进程内音乐播放管理器：负责 MediaPlayer 生命周期、播放列表、AudioFocus 与状态回调。
 * UI（MusicActivity）与前台服务（MusicService）共享同一实例。
 */
object MusicPlayerManager {
    enum class State { IDLE, PREPARING, PLAYING, PAUSED, ERROR }

    interface Listener {
        fun onTrackChanged(track: MusicTrack?) {}
        fun onStateChanged(state: State) {}
        fun onPlaylistChanged() {}
    }

    var tracks: List<MusicTrack> = emptyList()
        private set
    var currentIndex: Int = -1
        private set
    var state: State = State.IDLE
        private set

    val currentTrack: MusicTrack? get() = tracks.getOrNull(currentIndex)
    val duration: Long get() = currentTrack?.duration ?: 0L
    val position: Long
        get() = try {
            if (prepared && mediaPlayer != null) mediaPlayer!!.currentPosition.toLong() else 0L
        } catch (_: Exception) {
            0L
        }

    private var mediaPlayer: MediaPlayer? = null
    private var prepared = false
    private var appContext: Context? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = mutableSetOf<Listener>()
    private var audioFocusRequest: AudioFocusRequest? = null

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            if (state == State.PLAYING) {
                pause()
            }
        }
    }

    fun init(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
        }
    }

    fun addListener(listener: Listener) {
        listeners.add(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    /** 更新播放列表，并尽量保留当前播放曲目。 */
    fun setTracks(list: List<MusicTrack>) {
        val currentId = currentTrack?.id
        tracks = list
        currentIndex = if (currentId != null) list.indexOfFirst { it.id == currentId } else -1
        mainHandler.post {
            listeners.toList().forEach { it.onPlaylistChanged() }
        }
    }

    private fun notifyTrack() {
        mainHandler.post { listeners.toList().forEach { it.onTrackChanged(currentTrack) } }
    }

    private fun notifyState() {
        mainHandler.post { listeners.toList().forEach { it.onStateChanged(state) } }
    }

    fun playAt(index: Int) {
        if (index !in tracks.indices) return
        currentIndex = index
        val track = tracks[index]
        releasePlayer()
        state = State.PREPARING
        notifyTrack()
        notifyState()
        try {
            val player = MediaPlayer()
            mediaPlayer = player
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            player.setDataSource(appContext!!, track.uri)
            player.setOnPreparedListener { mp ->
                prepared = true
                requestAudioFocus()
                mp.start()
                state = State.PLAYING
                notifyState()
            }
            player.setOnCompletionListener { next() }
            player.setOnErrorListener { _, _, _ ->
                prepared = false
                state = State.ERROR
                notifyState()
                true
            }
            player.prepareAsync()
        } catch (_: Exception) {
            prepared = false
            state = State.ERROR
            notifyState()
        }
    }

    fun toggle() {
        when (state) {
            State.PLAYING -> pause()
            State.PAUSED -> resume()
            State.PREPARING -> Unit
            else -> {
                if (tracks.isNotEmpty()) {
                    val idx = if (currentIndex in tracks.indices) currentIndex else 0
                    playAt(idx)
                }
            }
        }
    }

    fun pause() {
        if (state == State.PLAYING) {
            try {
                mediaPlayer?.pause()
            } catch (_: Exception) {
            }
            state = State.PAUSED
            abandonAudioFocus()
            notifyState()
        }
    }

    fun resume() {
        if (state == State.PAUSED && prepared) {
            try {
                requestAudioFocus()
                mediaPlayer?.start()
                state = State.PLAYING
                notifyState()
            } catch (_: Exception) {
                state = State.ERROR
                notifyState()
            }
        }
    }

    fun next() {
        if (tracks.isEmpty()) return
        val idx = if (currentIndex in tracks.indices) (currentIndex + 1) % tracks.size else 0
        playAt(idx)
    }

    fun previous() {
        if (tracks.isEmpty()) return
        val idx = if (currentIndex in tracks.indices) (currentIndex - 1 + tracks.size) % tracks.size else 0
        playAt(idx)
    }

    fun seekTo(ms: Long) {
        if (prepared) {
            try {
                mediaPlayer?.seekTo(ms.toInt())
            } catch (_: Exception) {
            }
        }
    }

    fun release() {
        releasePlayer()
        currentIndex = -1
        state = State.IDLE
        notifyTrack()
        notifyState()
    }

    private fun releasePlayer() {
        prepared = false
        try {
            mediaPlayer?.setOnPreparedListener(null)
            mediaPlayer?.setOnCompletionListener(null)
            mediaPlayer?.setOnErrorListener(null)
            mediaPlayer?.reset()
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
        abandonAudioFocus()
    }

    private fun requestAudioFocus() {
        val ctx = appContext ?: return
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setOnAudioFocusChangeListener(focusChangeListener)
                .build()
                .also { audioFocusRequest = it }
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(focusChangeListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        }
    }

    private fun abandonAudioFocus() {
        val ctx = appContext ?: return
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(focusChangeListener)
        }
    }
}
