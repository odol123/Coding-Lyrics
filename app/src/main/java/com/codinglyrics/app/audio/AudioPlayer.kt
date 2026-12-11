package com.codinglyrics.app.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri

/** Thin MediaPlayer wrapper used for the tap-to-sync workflow and preview playback. */
class AudioPlayer {

    private var player: MediaPlayer? = null

    var onCompletion: (() -> Unit)? = null

    val isPlaying: Boolean
        get() = runCatching { player?.isPlaying == true }.getOrDefault(false)

    val durationMs: Long
        get() = runCatching { player?.duration?.toLong() ?: 0L }.getOrDefault(0L)

    val positionMs: Long
        get() = runCatching { player?.currentPosition?.toLong() ?: 0L }.getOrDefault(0L)

    fun load(context: Context, uri: Uri): Boolean {
        release()
        val mp = MediaPlayer()
        player = mp
        return try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            mp.setDataSource(context, uri)
            mp.prepare()
            mp.setOnCompletionListener { onCompletion?.invoke() }
            true
        } catch (t: Throwable) {
            release()
            false
        }
    }

    fun play() {
        runCatching { player?.start() }
    }

    fun pause() {
        runCatching { player?.pause() }
    }

    fun seekTo(ms: Long) {
        runCatching { player?.seekTo(ms.coerceAtLeast(0L).toInt()) }
    }

    fun release() {
        runCatching { player?.release() }
        player = null
    }
}
