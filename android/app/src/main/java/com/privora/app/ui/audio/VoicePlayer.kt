package com.privora.app.ui.audio

import android.content.Context
import android.media.MediaPlayer
import com.privora.app.data.crypto.CryptoPrimitives
import java.io.File

/** Plays decrypted voice messages from a short-lived cache file. */
internal class VoicePlayer(private val context: Context) {
    private var player: MediaPlayer? = null
    private var tempFile: File? = null

    val positionMs: Int
        get() = runCatching { player?.currentPosition ?: 0 }.getOrDefault(0)

    fun play(audioBase64: String, mime: String, onDone: () -> Unit): Boolean {
        stop()
        val bytes = runCatching { CryptoPrimitives.base64Decode(audioBase64) }.getOrNull() ?: return false
        if (bytes.isEmpty()) return false
        val extension = when {
            mime.startsWith("audio/webm") -> ".webm"
            mime.startsWith("audio/mp4") -> ".m4a"
            mime.startsWith("audio/ogg") -> ".ogg"
            else -> ".audio"
        }
        val file = runCatching {
            File.createTempFile("privora-play-", extension, context.cacheDir).also { it.writeBytes(bytes) }
        }.getOrNull() ?: return false
        val media = MediaPlayer()
        return try {
            media.setDataSource(file.absolutePath)
            media.prepare()
            media.setOnCompletionListener {
                stop()
                onDone()
            }
            media.setOnErrorListener { _, _, _ ->
                stop()
                onDone()
                true
            }
            media.start()
            player = media
            tempFile = file
            true
        } catch (error: Exception) {
            runCatching { media.release() }
            file.delete()
            false
        }
    }

    fun stop() {
        val current = player
        player = null
        runCatching { current?.stop() }
        runCatching { current?.release() }
        tempFile?.delete()
        tempFile = null
    }
}
