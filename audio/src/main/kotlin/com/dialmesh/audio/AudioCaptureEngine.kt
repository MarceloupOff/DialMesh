package com.dialmesh.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import androidx.core.content.ContextCompat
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

data class CaptureHardwareEffectsStatus(
    val acousticEchoCancelerActive: Boolean = false,
    val noiseSuppressorActive: Boolean = false,
    val automaticGainControlActive: Boolean = false,
)

data class AudioCaptureState(
    val isCapturing: Boolean = false,
    val isMuted: Boolean = false,
    val sampleRateHz: Int = DEFAULT_VOICE_SAMPLE_RATE_HZ,
    val frameSamples: Int = DEFAULT_VOICE_FRAME_SAMPLES,
    val framesCaptured: Long = 0L,
    val effectsStatus: CaptureHardwareEffectsStatus = CaptureHardwareEffectsStatus(),
) {
    companion object {
        const val DEFAULT_VOICE_SAMPLE_RATE_HZ: Int = 16_000
        const val DEFAULT_VOICE_FRAME_SAMPLES: Int = 320 // 20 ms @ 16 kHz
    }
}

class AudioCaptureException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Low-level PCM capture session abstraction so [AudioCaptureEngine] uses real Android
 * `AudioRecord` + hardware `AcousticEchoCanceler` / `NoiseSuppressor` / `AutomaticGainControl`
 * on devices while remaining 100% deterministic in JVM unit tests.
 */
interface PcmCaptureSession : Closeable {
    val negotiatedSampleRateHz: Int
    val effectsStatus: CaptureHardwareEffectsStatus

    /**
     * Reads up to [length] 16-bit PCM samples into [buffer] at [offset].
     * @return Number of samples read (`> 0`), `0` on end/stop, or `< 0` on error.
     */
    fun readSamples(buffer: ShortArray, offset: Int, length: Int): Int
}

fun interface PcmCaptureSessionFactory {
    fun openSession(requestedSampleRateHz: Int, frameSamples: Int): PcmCaptureSession
}

class AndroidAudioRecordSessionFactory(
    context: Context,
) : PcmCaptureSessionFactory {

    private val appContext = context.applicationContext

    @SuppressLint("MissingPermission")
    override fun openSession(requestedSampleRateHz: Int, frameSamples: Int): PcmCaptureSession {
        val hasPerm = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm) {
            throw AudioCaptureException("RECORD_AUDIO permission is not granted")
        }

        val candidateRates = linkedSetOf(requestedSampleRateHz, 16_000, 24_000, 48_000, 8_000)
        var lastError: Throwable? = null

        for (rate in candidateRates) {
            val minBufBytes = AudioRecord.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBufBytes <= 0) continue

            val frameBytes = ((rate * 20) / 1000) * Short.SIZE_BYTES
            val targetBufferBytes = max(minBufBytes * 2, frameBytes * 4)

            try {
                val format = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build()

                val record = AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(targetBufferBytes)
                    .build()

                if (record.state != AudioRecord.STATE_INITIALIZED) {
                    record.release()
                    continue
                }

                return AndroidPcmCaptureSession(record, rate)
            } catch (t: Throwable) {
                lastError = t
            }
        }

        throw AudioCaptureException(
            "Unable to initialize AudioRecord for VOICE_COMMUNICATION",
            lastError,
        )
    }

    private class AndroidPcmCaptureSession(
        private val audioRecord: AudioRecord,
        override val negotiatedSampleRateHz: Int,
    ) : PcmCaptureSession {

        private val closed = AtomicBoolean(false)
        private var aec: AcousticEchoCanceler? = null
        private var ns: NoiseSuppressor? = null
        private var agc: AutomaticGainControl? = null

        override val effectsStatus: CaptureHardwareEffectsStatus

        init {
            val sessionId = audioRecord.audioSessionId
            var aecOn = false
            var nsOn = false
            var agcOn = false

            if (sessionId != AudioManagerCompat.ERROR_SESSION_ID) {
                if (runCatching { AcousticEchoCanceler.isAvailable() }.getOrDefault(false)) {
                    aec = runCatching {
                        AcousticEchoCanceler.create(sessionId)?.apply {
                            enabled = true
                            aecOn = enabled
                        }
                    }.getOrNull()
                }
                if (runCatching { NoiseSuppressor.isAvailable() }.getOrDefault(false)) {
                    ns = runCatching {
                        NoiseSuppressor.create(sessionId)?.apply {
                            enabled = true
                            nsOn = enabled
                        }
                    }.getOrNull()
                }
                if (runCatching { AutomaticGainControl.isAvailable() }.getOrDefault(false)) {
                    agc = runCatching {
                        AutomaticGainControl.create(sessionId)?.apply {
                            enabled = true
                            agcOn = enabled
                        }
                    }.getOrNull()
                }
            }

            effectsStatus = CaptureHardwareEffectsStatus(
                acousticEchoCancelerActive = aecOn,
                noiseSuppressorActive = nsOn,
                automaticGainControlActive = agcOn,
            )

            try {
                audioRecord.startRecording()
                if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    close()
                    throw AudioCaptureException("AudioRecord failed to enter RECORDSTATE_RECORDING")
                }
            } catch (t: Throwable) {
                close()
                throw if (t is AudioCaptureException) t else AudioCaptureException("Failed to start AudioRecord", t)
            }
        }

        override fun readSamples(buffer: ShortArray, offset: Int, length: Int): Int {
            if (closed.get()) return 0
            return audioRecord.read(buffer, offset, length, AudioRecord.READ_BLOCKING)
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            runCatching { aec?.release() }
            aec = null
            runCatching { ns?.release() }
            ns = null
            runCatching { agc?.release() }
            agc = null
            runCatching {
                if (audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    audioRecord.stop()
                }
            }
            runCatching { audioRecord.release() }
        }
    }

    private object AudioManagerCompat {
        const val ERROR_SESSION_ID: Int = 0
    }
}

/**
 * Real-time 20 ms voice microphone capture engine.
 *
 * Privacy & Lifecycle Guarantees:
 * - Microphone hardware is **never** opened until [startCapture] is explicitly called for an
 *   accepted/active call, and is **never** activated in Relay Mode.
 * - [stopCapture] / [close] synchronously signals the audio capture thread to exit and releases
 *   `AudioRecord` + hardware `AcousticEchoCanceler` / `NoiseSuppressor` / `AutomaticGainControl`.
 * - When [isMuted] is `true`, captured samples are immediately zeroed before invoking the frame
 *   callback so zero room audio leaves the engine while preserving steady 20 ms VoIP framing.
 */
class AudioCaptureEngine(
    private val sessionFactory: PcmCaptureSessionFactory,
    private val logger: DialMeshLogger = NoOpLogger,
) : Closeable {

    constructor(
        context: Context,
        logger: DialMeshLogger = NoOpLogger,
    ) : this(AndroidAudioRecordSessionFactory(context), logger)

    private val lifecycleLock = ReentrantLock()
    private val running = AtomicBoolean(false)
    private val muted = AtomicBoolean(false)

    private var activeSession: PcmCaptureSession? = null
    private var captureThread: Thread? = null

    private val _state = MutableStateFlow(AudioCaptureState())
    val state: StateFlow<AudioCaptureState> = _state.asStateFlow()

    private val _inputLevel = MutableStateFlow(AudioLevelSnapshot.SILENT)
    val inputLevel: StateFlow<AudioLevelSnapshot> = _inputLevel.asStateFlow()

    val isCapturing: Boolean
        get() = running.get()

    val isMuted: Boolean
        get() = muted.get()

    /**
     * Opens the microphone and emits exact `frameDurationMs` PCM frames on a high-priority
     * real-time audio thread (`THREAD_PRIORITY_URGENT_AUDIO`).
     */
    fun startCapture(
        sampleRateHz: Int = AudioCaptureState.DEFAULT_VOICE_SAMPLE_RATE_HZ,
        frameDurationMs: Int = 20,
        onFrameError: ((Throwable) -> Unit)? = null,
        onPcmFrame: (ShortArray) -> Unit,
    ) = lifecycleLock.withLock {
        require(frameDurationMs in setOf(10, 20, 40, 60)) {
            "Unsupported frameDurationMs=$frameDurationMs"
        }
        if (running.get()) {
            throw IllegalStateException("AudioCaptureEngine is already capturing")
        }

        val requestedFrameSamples = (sampleRateHz * frameDurationMs) / 1000
        val session = sessionFactory.openSession(sampleRateHz, requestedFrameSamples)
        val actualSampleRate = session.negotiatedSampleRateHz
        val actualFrameSamples = (actualSampleRate * frameDurationMs) / 1000

        running.set(true)
        activeSession = session
        logger.i(
            "AudioCapture",
            "Started voice capture (${actualSampleRate}Hz, ${actualFrameSamples} samples/frame, effects=${session.effectsStatus})",
        )
        _state.value = AudioCaptureState(
            isCapturing = true,
            isMuted = muted.get(),
            sampleRateHz = actualSampleRate,
            frameSamples = actualFrameSamples,
            framesCaptured = 0L,
            effectsStatus = session.effectsStatus,
        )

        val worker = Thread(
            {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
                runCaptureLoop(
                    session = session,
                    frameSamples = actualFrameSamples,
                    onFrameError = onFrameError,
                    onPcmFrame = onPcmFrame,
                )
            },
            "DialMesh-AudioCapture",
        ).apply {
            isDaemon = true
            start()
        }
        captureThread = worker
    }

    fun setMuted(mute: Boolean) {
        muted.set(mute)
        if (mute) {
            _inputLevel.value = AudioLevelSnapshot.MUTED
        }
        _state.value = _state.value.copy(isMuted = mute)
    }

    fun stopCapture() {
        val threadToJoin: Thread?
        val sessionToClose: PcmCaptureSession?

        lifecycleLock.withLock {
            running.set(false)
            sessionToClose = activeSession
            activeSession = null
            threadToJoin = captureThread
            captureThread = null
        }

        // Closing the AudioRecord unblocks any in-flight READ_BLOCKING call immediately
        runCatching { sessionToClose?.close() }
        if (threadToJoin != null && threadToJoin !== Thread.currentThread()) {
            runCatching { threadToJoin.join(1_500L) }
        }

        _inputLevel.value = if (muted.get()) AudioLevelSnapshot.MUTED else AudioLevelSnapshot.SILENT
        _state.value = _state.value.copy(
            isCapturing = false,
            effectsStatus = CaptureHardwareEffectsStatus(),
        )
    }

    override fun close() {
        stopCapture()
    }

    private fun runCaptureLoop(
        session: PcmCaptureSession,
        frameSamples: Int,
        onFrameError: ((Throwable) -> Unit)?,
        onPcmFrame: (ShortArray) -> Unit,
    ) {
        val readBuffer = ShortArray(frameSamples)
        var capturedCount = 0L

        try {
            while (running.get()) {
                var filled = 0
                while (filled < frameSamples && running.get()) {
                    val read = session.readSamples(readBuffer, filled, frameSamples - filled)
                    if (read > 0) {
                        filled += read
                    } else if (read == 0) {
                        return
                    } else {
                        if (running.get()) {
                            onFrameError?.invoke(
                                AudioCaptureException("AudioRecord read error code: $read")
                            )
                        }
                        return
                    }
                }

                if (!running.get() || filled < frameSamples) {
                    break
                }

                val currentlyMuted = muted.get()
                if (currentlyMuted) {
                    readBuffer.fill(0)
                    _inputLevel.value = AudioLevelSnapshot.MUTED
                } else {
                    _inputLevel.value = AudioLevelMeter.measure(readBuffer, 0, frameSamples, isMuted = false)
                }

                capturedCount++
                if (capturedCount % 25L == 0L) {
                    _state.value = _state.value.copy(framesCaptured = capturedCount)
                }

                // Deliver an isolated frame copy so downstream async encoding cannot race on readBuffer
                onPcmFrame(readBuffer.copyOf())
            }
        } catch (t: Throwable) {
            if (running.get()) {
                onFrameError?.invoke(t)
            }
        } finally {
            runCatching { session.close() }
        }
    }
}
