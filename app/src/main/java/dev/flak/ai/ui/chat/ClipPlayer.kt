package dev.flak.ai.ui.chat

import android.media.MediaPlayer
import java.io.File

/**
 * Plays one synthesized clip of «Озвучити». The clip is a cache file made for this playback only:
 * it is removed when playback ends, fails or is stopped (Stop, another message, the chat closing),
 * so an interrupted reading leaves nothing behind.
 */
internal class ClipPlayer(private val newPlayer: () -> MediaPlayer = ::MediaPlayer) {
    private var player: MediaPlayer? = null
    private var clip: File? = null

    /** Starts [path]; [onDone] runs when it ends or fails. False when it could not start (the clip is removed). */
    fun play(path: String, onDone: () -> Unit): Boolean {
        stop()
        clip = File(path)
        var created: MediaPlayer? = null
        player = runCatching {
            newPlayer().also { created = it }.apply {
                setDataSource(path)
                // this@ClipPlayer: inside apply a bare stop() is MediaPlayer.stop() and would keep the clip.
                setOnCompletionListener { this@ClipPlayer.stop(); onDone() }
                setOnErrorListener { _, _, _ -> this@ClipPlayer.stop(); onDone(); true }
                prepare()
                start()
            }
        }.onFailure { runCatching { created?.release() } }.getOrNull()
        if (player == null) stop()
        return player != null
    }

    val playing: Boolean get() = player != null

    fun stop() {
        player?.let { p -> runCatching { p.stop() }; p.release() }
        player = null
        clip?.delete()
        clip = null
    }
}
