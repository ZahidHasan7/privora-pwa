package com.privora.app.ui.audio

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import com.privora.app.data.crypto.CryptoPrimitives
import java.io.File

internal data class VoiceRecording(
    val audioBase64: String,
    val mime: String,
    val durationSeconds: Double,
    val sizeBytes: Int,
)

/** Records short voice messages with the phone microphone into a cache file. */
internal class VoiceRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null
    private var startedAtMs = 0L
    private var activeMime = ""

    val elapsedMs: Long
        get() = if (recorder == null) 0L else System.currentTimeMillis() - startedAtMs

    fun start(): Boolean {
        if (recorder != null) return true
        // MP4/AAC plays on most phones and browsers. WebM/Opus is the fallback.
        val candidates = listOf(
            Triple(MediaRecorder.OutputFormat.MPEG_4, MediaRecorder.AudioEncoder.AAC, "audio/mp4"),
            Triple(MediaRecorder.OutputFormat.WEBM, MediaRecorder.AudioEncoder.OPUS, "audio/webm;codecs=opus"),
        )
        for ((format, encoder, mime) in candidates) {
            val file = File(context.cacheDir, "privora-voice-${System.currentTimeMillis()}")
            val created = runCatching { buildRecorder(file, format, encoder) }.getOrNull()
            if (created == null) {
                file.delete()
                continue
            }
            val started = runCatching { created.start() }.isSuccess
            if (!started) {
                runCatching { created.release() }
                file.delete()
                continue
            }
            recorder = created
            outputFile = file
            activeMime = mime
            startedAtMs = System.currentTimeMillis()
            return true
        }
        return false
    }

    private fun buildRecorder(file: File, format: Int, encoder: Int): MediaRecorder {
        val created = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        created.setAudioSource(MediaRecorder.AudioSource.MIC)
        created.setOutputFormat(format)
        created.setAudioEncoder(encoder)
        created.setAudioSamplingRate(16000)
        created.setAudioChannels(1)
        created.setAudioEncodingBitRate(16000)
        created.setOutputFile(file.absolutePath)
        created.prepare()
        return created
    }

    fun stop(): VoiceRecording? {
        val active = recorder ?: return null
        val file = outputFile
        val mime = activeMime
        val seconds = (System.currentTimeMillis() - startedAtMs) / 1000.0
        recorder = null
        outputFile = null
        activeMime = ""
        return try {
            active.stop()
            active.release()
            val bytes = file?.takeIf { it.exists() }?.readBytes()
            if (bytes == null || bytes.isEmpty()) {
                null
            } else {
                VoiceRecording(
                    audioBase64 = CryptoPrimitives.base64Encode(bytes),
                    mime = mime,
                    durationSeconds = seconds.coerceAtLeast(0.1),
                    sizeBytes = bytes.size,
                )
            }
        } catch (error: Exception) {
            runCatching { active.release() }
            null
        } finally {
            file?.delete()
        }
    }

    fun cancel() {
        val active = recorder ?: return
        recorder = null
        runCatching { active.stop() }
        runCatching { active.release() }
        outputFile?.delete()
        outputFile = null
        activeMime = ""
    }
}
