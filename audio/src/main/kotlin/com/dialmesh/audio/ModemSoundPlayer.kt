package com.dialmesh.audio

import com.dialmesh.diagnostics.DialMeshLogger
import com.dialmesh.diagnostics.NoOpLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import java.io.Closeable
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Real connection lifecycle milestones fed into [ModemSoundPlayer] so 56K audio cues strictly
 * mirror genuine Bluetooth RFCOMM + cryptographic session progress.
 */
enum class RealConnectionEvent {
    DIALING_INITIATED,
    RFCOMM_SOCKET_CONNECTED_NEGOTIATING,
    CRYPTO_AND_ROUTE_TRAINING,
    SESSION_AUTHENTICATED_AND_READY,
    CONNECTION_OR_HANDSHAKE_FAILED,
    CALL_ABORTED_OR_ENDED,
}

data class ModemSoundState(
    val activePhase: ModemPhase? = null,
    val enabled: Boolean = true,
    val volume: Float = 0.75f,
    val completedPhasesCount: Long = 0L,
)

/**
 * Asynchronous, mid-phase cancellable player for [Modem56kSynthesizer] waveforms.
 *
 * Truthfulness Guarantee:
 * - [ModemPhase.SYNC_CONFIRM] **cannot** be played unless `isConnectionConfirmed == true`
 *   (or via [onConnectionEvent] receiving [RealConnectionEvent.SESSION_AUTHENTICATED_AND_READY]).
 * - Advancing to a new phase, failing, hanging up, or disabling modem sound immediately
 *   cancels in-flight 20 ms chunk playback without blocking the caller.
 */
class ModemSoundPlayer(
    val synthesizer: Modem56kSynthesizer = Modem56kSynthesizer(),
    private val playbackSessionFactory: PcmPlaybackSessionFactory = AndroidAudioTrackSessionFactory(),
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    initialEnabled: Boolean = true,
    initialVolume: Float = 0.75f,
    private val logger: DialMeshLogger = NoOpLogger,
) : Closeable {

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lock = ReentrantLock()

    @Volatile
    private var enabled: Boolean = initialEnabled

    @Volatile
    private var volume: Float = initialVolume.coerceIn(0.0f, 1.0f)

    private var currentJob: Job? = null
    private var currentSession: PcmPlaybackSession? = null

    private val _state = MutableStateFlow(
        ModemSoundState(
            activePhase = null,
            enabled = enabled,
            volume = volume,
        )
    )
    val state: StateFlow<ModemSoundState> = _state.asStateFlow()

    fun setEnabled(isEnabled: Boolean) {
        enabled = isEnabled
        _state.value = _state.value.copy(enabled = isEnabled)
        if (!isEnabled) {
            cancelCurrentPlayback()
        }
    }

    fun setVolume(newVolume: Float) {
        val clamped = newVolume.coerceIn(0.0f, 1.0f)
        volume = clamped
        _state.value = _state.value.copy(volume = clamped)
        if (clamped <= 0.0f) {
            cancelCurrentPlayback()
        }
    }

    /**
     * Drives the 56K modem audio sequence directly from verified protocol/session milestones.
     */
    fun onConnectionEvent(
        event: RealConnectionEvent,
        peerIdentifier: String = "",
        isSessionVerified: Boolean = (event == RealConnectionEvent.SESSION_AUTHENTICATED_AND_READY),
    ): Boolean {
        val seed = Modem56kSynthesizer.peerSeedFromIdentifier(peerIdentifier)
        return when (event) {
            RealConnectionEvent.DIALING_INITIATED ->
                playPhase(ModemPhase.OFF_HOOK_DIAL_TONE, seed)

            RealConnectionEvent.RFCOMM_SOCKET_CONNECTED_NEGOTIATING ->
                playPhase(ModemPhase.HANDSHAKE_ANSAM, seed)

            RealConnectionEvent.CRYPTO_AND_ROUTE_TRAINING ->
                playPhase(ModemPhase.TRAINING_SCRAMBLER, seed)

            RealConnectionEvent.SESSION_AUTHENTICATED_AND_READY ->
                playSyncConfirm(seed, isConnectionConfirmed = isSessionVerified)

            RealConnectionEvent.CONNECTION_OR_HANDSHAKE_FAILED ->
                playPhase(ModemPhase.CONNECTION_FAILED, seed)

            RealConnectionEvent.CALL_ABORTED_OR_ENDED -> {
                cancelCurrentPlayback()
                false
            }
        }
    }

    /**
     * Plays [ModemPhase.SYNC_CONFIRM] **only** when [isConnectionConfirmed] is `true`.
     * If `false`, cancels any in-progress training sound and refuses to play the confirmation chime.
     */
    fun playSyncConfirm(
        peerSeed: Int = Modem56kSynthesizer.DEFAULT_PEER_SEED,
        isConnectionConfirmed: Boolean,
    ): Boolean {
        if (!isConnectionConfirmed) {
            logger.w("Modem56k", "Blocked SYNC_CONFIRM sound because session is not verified")
            cancelCurrentPlayback()
            return false
        }
        logger.i("Modem56k", "Playing verified 56K SYNC_CONFIRM chime")
        return startPhaseInternal(ModemPhase.SYNC_CONFIRM, peerSeed)
    }

    /**
     * Plays a non-confirm [phase] (or [ModemPhase.SYNC_CONFIRM] only if [isConnectionConfirmed] is `true`).
     * Cancels any currently playing phase immediately.
     */
    fun playPhase(
        phase: ModemPhase,
        peerSeed: Int = Modem56kSynthesizer.DEFAULT_PEER_SEED,
        isConnectionConfirmed: Boolean = false,
    ): Boolean {
        if (phase == ModemPhase.SYNC_CONFIRM && !isConnectionConfirmed) {
            cancelCurrentPlayback()
            return false
        }
        return startPhaseInternal(phase, peerSeed)
    }

    fun cancelCurrentPlayback() {
        val jobToCancel: Job?
        val sessionToClose: PcmPlaybackSession?
        lock.withLock {
            jobToCancel = currentJob
            currentJob = null
            sessionToClose = currentSession
            currentSession = null
            _state.value = _state.value.copy(activePhase = null)
        }
        jobToCancel?.cancel()
        runCatching { sessionToClose?.close() }
    }

    override fun close() {
        cancelCurrentPlayback()
        scope.cancel()
    }

    private fun startPhaseInternal(phase: ModemPhase, peerSeed: Int): Boolean {
        cancelCurrentPlayback()
        if (!enabled || volume <= 0.0f) {
            return false
        }

        // Synthesize at unit scale so live volume changes mid-playback apply cleanly per 20 ms chunk!
        val unitWaveform = synthesizer.synthesizePhase(
            phase = phase,
            peerSeed = peerSeed,
            volume = 1.0f,
            enabled = true,
        )
        val chunkSamples = (synthesizer.sampleRateHz * 20) / 1000

        lock.withLock {
            _state.value = _state.value.copy(activePhase = phase)
            currentJob = scope.launch {
                var openedSession: PcmPlaybackSession? = null
                try {
                    val session = playbackSessionFactory.openSession(
                        sampleRateHz = synthesizer.sampleRateHz,
                        frameSamples = chunkSamples,
                    )
                    lock.withLock {
                        if (!isActive) {
                            session.close()
                            return@launch
                        }
                        currentSession = session
                    }
                    openedSession = session

                    val chunkBuf = ShortArray(chunkSamples)
                    var cursor = 0
                    while (cursor < unitWaveform.size && isActive && enabled) {
                        val currentVol = volume
                        if (currentVol <= 0.0f) break

                        val count = min(chunkSamples, unitWaveform.size - cursor)
                        for (i in 0 until count) {
                            chunkBuf[i] = (unitWaveform[cursor + i].toFloat() * currentVol)
                                .roundToInt()
                                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                                .toShort()
                        }
                        session.writeSamples(chunkBuf, 0, count)
                        cursor += count
                        yield()
                    }

                    if (isActive && cursor >= unitWaveform.size) {
                        lock.withLock {
                            _state.value = _state.value.copy(
                                activePhase = if (_state.value.activePhase == phase) null else _state.value.activePhase,
                                completedPhasesCount = _state.value.completedPhasesCount + 1L,
                            )
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    lock.withLock {
                        if (_state.value.activePhase == phase) {
                            _state.value = _state.value.copy(activePhase = null)
                        }
                    }
                } finally {
                    runCatching { openedSession?.close() }
                    lock.withLock {
                        if (currentSession === openedSession) {
                            currentSession = null
                        }
                    }
                }
            }
        }
        return true
    }
}
