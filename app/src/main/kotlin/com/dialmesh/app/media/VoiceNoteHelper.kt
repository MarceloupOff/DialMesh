package com.dialmesh.app.media

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import java.io.File

/**
 * Lightweight AAC voice note recorder (~2 KB/sec at 16 kbps mono) and inline MediaPlayer.
 */
class VoiceNoteRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var currentFile: File? = null
    private var startedAtMs: Long = 0L

    val isRecording: Boolean get() = recorder != null

    fun start(): Boolean {
        if (recorder != null) return false
        return runCatching {
            val outFile = File(context.cacheDir, "voice_note_${System.currentTimeMillis()}.m4a")
            val r = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(16_000)
            r.setAudioEncodingBitRate(16_000)
            r.setAudioChannels(1)
            r.setMaxDuration(20_000) // 20s cap -> <= 40 KB
            r.setOutputFile(outFile.absolutePath)
            r.prepare()
            r.start()
            recorder = r
            currentFile = outFile
            startedAtMs = System.currentTimeMillis()
            true
        }.getOrElse {
            cancel()
            false
        }
    }

    /** Stops recording and returns `(bytes, durationSeconds)` or null on error. */
    fun stopAndRead(): Pair<ByteArray, Int>? {
        val r = recorder ?: return null
        val file = currentFile
        val elapsedSec = ((System.currentTimeMillis() - startedAtMs) / 1000L).toInt().coerceAtLeast(1)
        recorder = null
        currentFile = null
        return runCatching {
            r.stop()
            r.release()
            if (file != null && file.exists() && file.length() > 0L) {
                val bytes = file.readBytes()
                file.delete()
                bytes to elapsedSec
            } else {
                null
            }
        }.getOrElse {
            runCatching { r.release() }
            file?.delete()
            null
        }
    }

    fun cancel() {
        val r = recorder
        val file = currentFile
        recorder = null
        currentFile = null
        runCatching { r?.stop() }
        runCatching { r?.release() }
        file?.delete()
    }
}

object VoiceNotePlayer {
    private var player: MediaPlayer? = null
    private var activePath: String? = null

    fun isPlaying(path: String): Boolean =
        activePath == path && (runCatching { player?.isPlaying == true }.getOrDefault(false))

    fun toggle(file: File, onStateChanged: () -> Unit) {
        if (isPlaying(file.absolutePath)) {
            stop()
            onStateChanged()
            return
        }
        stop()
        runCatching {
            val mp = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener {
                    stop()
                    onStateChanged()
                }
                prepare()
                start()
            }
            player = mp
            activePath = file.absolutePath
            onStateChanged()
        }.onFailure {
            stop()
            onStateChanged()
        }
    }

    fun stop() {
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        activePath = null
    }
}
