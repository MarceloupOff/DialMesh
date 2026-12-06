package com.dialmesh.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import com.dialmesh.diagnostics.DialMeshLogger
import com.dialmesh.diagnostics.NoOpLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.max
import kotlin.math.roundToInt

data class AudioPlaybackState(
    val isPlaying: Boolean = false,
    val sampleRateHz: Int = 16_000,
    val frameSamples: Int = 320,
    val gainMultiplier: Float = 1.0f,
    val framesWritten: Long = 0L,
)

class AudioPlaybackException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

interface PcmPlaybackSession : Closeable {
    val sampleRateHz: Int
    fun writeSamples(buffer: ShortArray, offset: Int, length: Int): Int
    fun pause()
    fun resume()
}

fun interface PcmPlaybackSessionFactory {
    fun openSession(sampleRateHz: Int, frameSamples: Int): PcmPlaybackSession
}

class AndroidAudioTrackSessionFactory : PcmPlaybackSessionFactory {
    override fun openSession(sampleRateHz: Int, frameSamples: Int): PcmPlaybackSession {
        val minBufBytes = AudioTrack.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBufBytes <= 0) {
            throw AudioPlaybackException("Invalid AudioTrack minBufferSize=$minBufBytes for $sampleRateHz Hz")
        }

        val frameBytes = frameSamples * Short.SIZE_BYTES
        // 3 frames (~60 ms) minimum hardware cushion balances low latency and scheduling jitter
        val bufferBytes = max(minBufBytes, frameBytes * 3)

        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRateHz)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()

        val track = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufferBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            throw AudioPlaybackException("AudioTrack failed to initialize for $sampleRateHz Hz")
        }

        track.play()
        return AndroidPcmPlaybackSession(track, sampleRateHz)
    }

    private class AndroidPcmPlaybackSession(
        private val audioTrack: AudioTrack,
        override val sampleRateHz: Int,
    ) : PcmPlaybackSession {

        private val closed = AtomicBoolean(false)

        override fun writeSamples(buffer: ShortArray, offset: Int, length: Int): Int {
            if (closed.get()) return 0
            return audioTrack.write(buffer, offset, length, AudioTrack.WRITE_BLOCKING)
        }

        override fun pause() {
            if (!closed.get()) {
                runCatching { audioTrack.pause() }
                runCatching { audioTrack.flush() }
            }
        }

        override fun resume() {
            if (!closed.get()) {
                runCatching { audioTrack.play() }
            }
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            runCatching {
                if (audioTrack.playState != AudioTrack.PLAYSTATE_STOPPED) {
                    audioTrack.stop()
                }
            }
            runCatching { audioTrack.release() }
        }
    }
}

/**
 * Low-latency real-time VoIP audio playback engine.
 *
 * Supports both:
 * 1. **Hardware-paced pull playout** ([startPullPlayout]): a dedicated `THREAD_PRIORITY_URGENT_AUDIO`
 *    thread pulls 20 ms decoded/FEC/PLC frames on demand at exact DAC clock rate (`WRITE_BLOCKING`),
 *    preventing clock-drift buildup between sender and receiver!
 * 2. **Push playout** ([startPushPlayout] + [writePcmFrame]) when externally clocked.
 */
class AudioPlaybackEngine(
    private val sessionFactory: PcmPlaybackSessionFactory = AndroidAudioTrackSessionFactory(),
    private val logger: DialMeshLogger = NoOpLogger,
) : Closeable {

    private val lock = ReentrantLock()
    private val running = AtomicBoolean(false)
    private val pausedForInterruption = AtomicBoolean(false)

    @Volatile
    private var gainMultiplier: Float = 1.0f

    private var activeSession: PcmPlaybackSession? = null
    private var playoutThread: Thread? = null

    private val _state = MutableStateFlow(AudioPlaybackState())
    val state: StateFlow<AudioPlaybackState> = _state.asStateFlow()

    private val _outputLevel = MutableStateFlow(AudioLevelSnapshot.SILENT)
    val outputLevel: StateFlow<AudioLevelSnapshot> = _outputLevel.asStateFlow()

    val isPlaying: Boolean
        get() = running.get()

    /**
     * Starts DAC-clocked pull playout: [frameSupplier] is invoked every `frameDurationMs`
     * on a dedicated high-priority audio thread to pull the next PCM frame from the
     * jitter buffer + Opus decoder.
     */
    fun startPullPlayout(
        sampleRateHz: Int = 16_000,
        frameDurationMs: Int = 20,
        onError: ((Throwable) -> Unit)? = null,
        frameSupplier: (ShortArray) -> Unit,
    ) = lock.withLock {
        if (running.get()) {
            throw IllegalStateException("AudioPlaybackEngine is already running")
        }
        val frameSamples = (sampleRateHz * frameDurationMs) / 1000
        val session = sessionFactory.openSession(sampleRateHz, frameSamples)
        running.set(true)
        pausedForInterruption.set(false)
        activeSession = session
        logger.i("AudioPlayback", "Started push playout (${sampleRateHz}Hz, ${frameSamples} samples/frame)")
        _state.value = AudioPlaybackState(
            isPlaying = true,
            sampleRateHz = sampleRateHz,
            frameSamples = frameSamples,
            gainMultiplier = gainMultiplier,
            framesWritten = 0L,
        )

        val worker = Thread(
            {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
                runPullLoop(session, frameSamples, onError, frameSupplier)
            },
            "DialMesh-AudioPlayout",
        ).apply {
            isDaemon = true
            start()
        }
        playoutThread = worker
    }

    /** Starts push-mode playback where callers invoke [writePcmFrame] directly. */
    fun startPushPlayout(
        sampleRateHz: Int = 16_000,
        frameDurationMs: Int = 20,
    ) = lock.withLock {
        if (running.get()) {
            throw IllegalStateException("AudioPlaybackEngine is already running")
        }
        val frameSamples = (sampleRateHz * frameDurationMs) / 1000
        val session = sessionFactory.openSession(sampleRateHz, frameSamples)
        running.set(true)
        pausedForInterruption.set(false)
        activeSession = session
        logger.i("AudioPlayback", "Started push playout (${sampleRateHz}Hz, ${frameSamples} samples/frame)")
        _state.value = AudioPlaybackState(
            isPlaying = true,
            sampleRateHz = sampleRateHz,
            frameSamples = frameSamples,
            gainMultiplier = gainMultiplier,
            framesWritten = 0L,
        )
    }

    fun writePcmFrame(pcmFrame: ShortArray): Int {
        val session = activeSession ?: return 0
        if (!running.get() || pausedForInterruption.get()) {
            return 0
        }
        val scaled = applyGainIfNeeded(pcmFrame, pcmFrame.size)
        _outputLevel.value = AudioLevelMeter.measure(scaled, 0, scaled.size)
        val written = session.writeSamples(scaled, 0, scaled.size)
        if (written > 0) {
            val nextCount = _state.value.framesWritten + 1L
            if (nextCount % 25L == 0L) {
                _state.value = _state.value.copy(framesWritten = nextCount)
            }
        }
        return written
    }

    /** Sets output gain (`0.0f..1.0f`), e.g. for transient audio focus ducking. */
    fun setGainMultiplier(multiplier: Float) {
        val clamped = multiplier.coerceIn(0.0f, 1.0f)
        gainMultiplier = clamped
        _state.value = _state.value.copy(gainMultiplier = clamped)
    }

    fun setPausedForInterruption(paused: Boolean) {
        pausedForInterruption.set(paused)
        val session = activeSession ?: return
        if (paused) {
            session.pause()
            _outputLevel.value = AudioLevelSnapshot.SILENT
        } else {
            session.resume()
        }
    }

    fun stopPlayback() {
        val threadToJoin: Thread?
        val sessionToClose: PcmPlaybackSession?
        lock.withLock {
            running.set(false)
            pausedForInterruption.set(false)
            sessionToClose = activeSession
            activeSession = null
            threadToJoin = playoutThread
            playoutThread = null
        }

        runCatching { sessionToClose?.close() }
        if (threadToJoin != null && threadToJoin !== Thread.currentThread()) {
            runCatching { threadToJoin.join(1_500L) }
        }
        _outputLevel.value = AudioLevelSnapshot.SILENT
        _state.value = _state.value.copy(isPlaying = false)
    }

    override fun close() {
        stopPlayback()
    }

    private fun runPullLoop(
        session: PcmPlaybackSession,
        frameSamples: Int,
        onError: ((Throwable) -> Unit)?,
        frameSupplier: (ShortArray) -> Unit,
    ) {
        val frameBuffer = ShortArray(frameSamples)
        var framesOut = 0L

        try {
            while (running.get()) {
                if (pausedForInterruption.get()) {
                    Thread.sleep(20L)
                    continue
                }
                frameBuffer.fill(0)
                frameSupplier(frameBuffer)

                val g = gainMultiplier
                if (g < 0.999f) {
                    scaleInPlace(frameBuffer, frameSamples, g)
                }

                _outputLevel.value = AudioLevelMeter.measure(frameBuffer, 0, frameSamples)

                var offset = 0
                while (offset < frameSamples && running.get() && !pausedForInterruption.get()) {
                    val written = session.writeSamples(frameBuffer, offset, frameSamples - offset)
                    if (written > 0) {
                        offset += written
                    } else if (written == 0) {
                        break
                    } else {
                        if (running.get()) {
                            onError?.invoke(AudioPlaybackException("AudioTrack write error: $written"))
                        }
                        return
                    }
                }

                framesOut++
                if (framesOut % 25L == 0L) {
                    _state.value = _state.value.copy(framesWritten = framesOut)
                }
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (t: Throwable) {
            if (running.get()) {
                onError?.invoke(t)
            }
        } finally {
            runCatching { session.close() }
        }
    }

    private fun applyGainIfNeeded(source: ShortArray, length: Int): ShortArray {
        val g = gainMultiplier
        if (g >= 0.999f) return source
        val copy = source.copyOf(length)
        scaleInPlace(copy, length, g)
        return copy
    }

    private fun scaleInPlace(pcm: ShortArray, length: Int, gain: Float) {
        if (gain <= 0.0001f) {
            pcm.fill(0, 0, length)
            return
        }
        for (i in 0 until length) {
            pcm[i] = (pcm[i].toFloat() * gain).roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
    }
}
