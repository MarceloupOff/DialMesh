package com.dialmesh.call

import com.dialmesh.audio.AdaptiveJitterBuffer
import com.dialmesh.audio.AudioCaptureEngine
import com.dialmesh.audio.AudioInterruptionListener
import com.dialmesh.audio.AudioLevelSnapshot
import com.dialmesh.audio.AudioPlaybackEngine
import com.dialmesh.audio.AudioRouteType
import com.dialmesh.audio.AudioSessionManager
import com.dialmesh.audio.JitterPopResult
import com.dialmesh.audio.ModemSoundPlayer
import com.dialmesh.audio.RealConnectionEvent
import com.dialmesh.bluetooth.BluetoothConnectionManager
import com.dialmesh.bluetooth.BluetoothLinkEvent
import com.dialmesh.codec.AdaptiveBitrateController
import com.dialmesh.codec.LinkQualityTelemetry
import com.dialmesh.codec.OpusConfig
import com.dialmesh.codec.VoiceCodec
import com.dialmesh.codec.VoiceCodecFactory
import com.dialmesh.codec.VoiceQualityTier
import com.dialmesh.diagnostics.DialMeshLogger
import com.dialmesh.diagnostics.DiagnosticsCollector
import com.dialmesh.diagnostics.LinkMetricsSnapshot
import com.dialmesh.diagnostics.NoOpLogger
import com.dialmesh.protocol.AudioFrameHeader
import com.dialmesh.protocol.CallAcceptPayload
import com.dialmesh.protocol.CallEndPayload
import com.dialmesh.protocol.CallRejectPayload
import com.dialmesh.protocol.CallRequestPayload
import com.dialmesh.protocol.ControlPayloadCodec
import com.dialmesh.protocol.HandshakePayload
import com.dialmesh.protocol.HandshakeStep
import com.dialmesh.protocol.NodeId
import com.dialmesh.protocol.PacketFlags
import com.dialmesh.protocol.PacketType
import com.dialmesh.protocol.ProtocolConstants
import com.dialmesh.protocol.SessionId
import com.dialmesh.protocol.WirePacket
import com.dialmesh.relay.RelayEngine
import com.dialmesh.routing.MeshRouter
import com.dialmesh.routing.RouteCandidate
import com.dialmesh.routing.RouteChangeEvent
import com.dialmesh.security.DialMeshSecurityManager
import com.dialmesh.security.E2eeSessionCipher
import com.dialmesh.security.HandshakeFailureReason
import com.dialmesh.security.HandshakeSecurityException
import com.dialmesh.security.SafetyNumber
import com.dialmesh.security.SecurityLevel
import com.dialmesh.security.decryptControlPacket
import com.dialmesh.security.decryptVoiceFramePacket
import com.dialmesh.security.encryptControlPacket
import com.dialmesh.security.encryptVoiceFramePacket
import com.dialmesh.security.toPeerTrustPolicy
import com.dialmesh.storage.AudioQualityProfile
import com.dialmesh.storage.SettingsRepository
import java.io.Closeable
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * End-to-End Voice Call Orchestrator & State Machine (`CallController`).
 *
 * Unifies:
 * - Bluetooth Classic RFCOMM peer links ([BluetoothConnectionManager]),
 * - Multi-hop loop-free routing ([MeshRouter]) & explicit opt-in transit relaying ([RelayEngine]),
 * - 3-step authenticated `X25519`/`Ed25519` handshake & `ChaCha20-Poly1305` E2EE ([DialMeshSecurityManager]),
 * - Real-time 20 ms `Opus 1.5.2` encoding, in-band FEC, PLC & AIMD bitrate control ([VoiceCodec], [AdaptiveBitrateController]),
 * - Hardware-paced `AudioRecord` capture (active-call only!), [AdaptiveJitterBuffer], `AudioTrack` low-latency playout,
 *   `AudioFocus` / speaker-earpiece routing ([AudioSessionManager]), and truthful 56K modem PCM phase cues ([ModemSoundPlayer]).
 */
class CallController(
    val connectionManager: BluetoothConnectionManager,
    val meshRouter: MeshRouter,
    val relayEngine: RelayEngine,
    val securityManager: DialMeshSecurityManager,
    val settingsRepository: SettingsRepository,
    val audioCaptureEngine: AudioCaptureEngine,
    val audioPlaybackEngine: AudioPlaybackEngine,
    val audioSessionManager: AudioSessionManager,
    val modemSoundPlayer: ModemSoundPlayer,
    private val codecFactory: (OpusConfig) -> VoiceCodec = { cfg ->
        VoiceCodecFactory.create(cfg, allowJvmFallbackForTests = true)
    },
    private val recordAudioPermissionChecker: () -> Boolean = { true },
    val config: CallControllerConfig = CallControllerConfig(),
    private val diagnostics: DiagnosticsCollector? = null,
    private val logger: DialMeshLogger = NoOpLogger,
    private val clockMs: () -> Long = System::currentTimeMillis,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    parentScope: CoroutineScope? = null,
) : Closeable {

    private class ActiveCallContext(
        val callId: String,
        var sessionId: SessionId,
        val peerNodeId: NodeId,
        var peerDisplayName: String,
        var peerBluetoothAddress: String?,
        val isIncoming: Boolean,
        var cipher: E2eeSessionCipher? = null,
        var codec: VoiceCodec? = null,
        var jitterBuffer: AdaptiveJitterBuffer? = null,
        var bitrateController: AdaptiveBitrateController? = null,
        var callStartedAtMs: Long = 0L,
        val txFrameSeq: AtomicLong = AtomicLong(0L),
        val rxFramesCount: AtomicLong = AtomicLong(0L),
        var dialTimeoutJob: Job? = null,
        var reconnectTimeoutJob: Job? = null,
        var telemetryJob: Job? = null,
        var handshakeCompletedDeferred: CompletableDeferred<E2eeSessionCipher>? = null,
    )

    private val ownsScope = parentScope == null
    private val scope: CoroutineScope = parentScope ?: CoroutineScope(SupervisorJob() + dispatcher)
    private val stateMutex = Mutex()
    private val closed = AtomicBoolean(false)
    private val controlPacketSeq = AtomicLong(100_000L)

    // Established E2EE ciphers keyed by SessionId hex (supports incoming handshake before CALL_REQUEST arrives)
    private val establishedCiphersBySession = ConcurrentHashMap<String, E2eeSessionCipher>()
    private val peerSigningKeyBySession = ConcurrentHashMap<String, ByteArray>()

    @Volatile
    private var activeCall: ActiveCallContext? = null
    private var resetIdleJob: Job? = null

    private val _uiState = MutableStateFlow(CallUiState())
    val uiState: StateFlow<CallUiState> = _uiState.asStateFlow()

    val localNodeId: NodeId
        get() = securityManager.localNodeId

    private val audioInterruptionListener = object : AudioInterruptionListener {
        override fun onInterruptionStarted(transient: Boolean) {
            audioPlaybackEngine.setPausedForInterruption(true)
            if (!transient) {
                scope.launch { hangUp() }
            }
        }

        override fun onInterruptionEnded() {
            audioPlaybackEngine.setPausedForInterruption(false)
        }

        override fun onDuckingChanged(gainMultiplier: Float) {
            audioPlaybackEngine.setGainMultiplier(gainMultiplier)
        }

        override fun onRouteChanged(newRoute: AudioRouteType) {
            val sessionSnap = audioSessionManager.state.value
            _uiState.value = _uiState.value.copy(
                activeAudioRoute = newRoute,
                availableAudioRoutes = sessionSnap.availableRoutes,
                isSpeakerphoneEnabled = (newRoute == AudioRouteType.SPEAKERPHONE),
            )
        }
    }

    init {
        audioSessionManager.addListener(audioInterruptionListener)
        observeSettings()
        observeInboundPackets()
        observeRoutingAndLinkChanges()
        diagnostics?.updateCallState(CallPhase.IDLE.name)
        diagnostics?.updateAudioPipelineState("IDLE")
    }

    /**
     * Initiates an outgoing E2EE voice call to [targetNodeId] (connecting directly via [bluetoothAddress]
     * if not yet reachable in [MeshRouter], or routing across consented multi-hop relays automatically!).
     */
    fun startOutgoingCall(
        targetNodeId: NodeId,
        bluetoothAddress: String? = null,
        peerDisplayNameHint: String = "",
    ): Boolean {
        if (closed.get() || targetNodeId == localNodeId || targetNodeId.isZero || targetNodeId.isBroadcast) {
            return false
        }
        if (!recordAudioPermissionChecker()) {
            transitionToEndedImmediate(
                peerNodeId = targetNodeId,
                peerName = peerDisplayNameHint,
                reason = CallEndReason.AUDIO_PERMISSION_OR_HARDWARE_ERROR,
            )
            return false
        }

        val currentPhase = _uiState.value.phase
        if (_uiState.value.isCallInProgress || currentPhase == CallPhase.ENDING) {
            logger.w(TAG, "Cannot start outgoing call while already in phase $currentPhase")
            return false
        }

        resetIdleJob?.cancel()
        val callId = UUID.randomUUID().toString()
        val sessionId = SessionId.random()
        val resolvedName = resolvePeerDisplayName(targetNodeId, peerDisplayNameHint)
        val handshakeDeferred = CompletableDeferred<E2eeSessionCipher>()

        val ctx = ActiveCallContext(
            callId = callId,
            sessionId = sessionId,
            peerNodeId = targetNodeId,
            peerDisplayName = resolvedName,
            peerBluetoothAddress = bluetoothAddress,
            isIncoming = false,
            handshakeCompletedDeferred = handshakeDeferred,
        )
        activeCall = ctx

        val initialRoute = meshRouter.resolveRoute(targetNodeId)
        val initialPhase = if (initialRoute == null) {
            CallPhase.CONNECTING_RFCOMM
        } else {
            CallPhase.NEGOTIATING_E2EE_HANDSHAKE
        }

        modemSoundPlayer.onConnectionEvent(
            event = RealConnectionEvent.DIALING_INITIATED,
            peerIdentifier = targetNodeId.toHex(),
        )
        updateUiPhase(
            phase = initialPhase,
            ctx = ctx,
            route = initialRoute,
            detail = if (initialPhase == CallPhase.CONNECTING_RFCOMM) {
                "Connexion Bluetooth RFCOMM…"
            } else {
                "Handshake cryptographique X25519/Ed25519…"
            },
        )

        scope.launch {
            executeOutgoingCallSetup(ctx, handshakeDeferred)
        }
        return true
    }

    /**
     * Explicitly accepts a currently ringing incoming E2EE call (`INCOMING_RINGING` -> `ACTIVE_CALL`).
     * Never called automatically!
     */
    fun acceptIncomingCall(): Boolean {
        val ctx = activeCall ?: return false
        if (_uiState.value.phase != CallPhase.INCOMING_RINGING) {
            return false
        }
        if (!recordAudioPermissionChecker()) {
            scope.launch {
                terminateCallSession(ctx, CallEndReason.AUDIO_PERMISSION_OR_HARDWARE_ERROR, notifyRemote = true)
            }
            return false
        }

        ctx.dialTimeoutJob?.cancel()
        val cipher = ctx.cipher ?: run {
            scope.launch {
                terminateCallSession(ctx, CallEndReason.HANDSHAKE_SECURITY_FAILED, notifyRemote = false)
            }
            return false
        }

        scope.launch {
            stateMutex.withLock {
                if (activeCall !== ctx || _uiState.value.phase != CallPhase.INCOMING_RINGING) {
                    return@withLock
                }
                val profile = settingsRepository.settings.value.audioQuality
                val acceptPayload = CallAcceptPayload(
                    callId = ctx.callId,
                    responderDisplayName = settingsRepository.settings.value.displayName,
                    negotiatedSampleRateHz = profile.sampleRateHz,
                    negotiatedBitrateBps = profile.targetBitrateBps,
                    timestampMs = clockMs(),
                )
                val acceptPacket = cipher.encryptControlPacket(
                    type = PacketType.CALL_ACCEPT,
                    controlPayload = acceptPayload,
                )
                val sent = sendMeshPacket(ctx.peerNodeId, acceptPacket)
                if (!sent) {
                    terminateCallSessionLocked(ctx, CallEndReason.NO_MESH_ROUTE, notifyRemote = false)
                    return@withLock
                }

                // Confirmed! Play 56K SYNC_CONFIRM chime and start bidirectional encrypted voice pipeline
                modemSoundPlayer.onConnectionEvent(
                    event = RealConnectionEvent.SESSION_AUTHENTICATED_AND_READY,
                    peerIdentifier = ctx.peerNodeId.toHex(),
                    isSessionVerified = true,
                )
                startActiveVoicePipelineLocked(
                    ctx = ctx,
                    sampleRateHz = profile.sampleRateHz,
                    initialBitrateBps = profile.targetBitrateBps,
                )
            }
        }
        return true
    }

    /**
     * Explicitly declines an incoming ringing call (`INCOMING_RINGING` -> `ENDED(LOCAL_REJECTED)`).
     */
    fun rejectIncomingCall(reasonText: String = "Declined by user"): Boolean {
        val ctx = activeCall ?: return false
        if (_uiState.value.phase != CallPhase.INCOMING_RINGING) {
            return false
        }
        scope.launch {
            stateMutex.withLock {
                if (activeCall !== ctx) return@withLock
                ctx.cipher?.let { cipher ->
                    runCatching {
                        val rejectPkt = cipher.encryptControlPacket(
                            type = PacketType.CALL_REJECT,
                            controlPayload = CallRejectPayload(
                                callId = ctx.callId,
                                reason = reasonText,
                                timestampMs = clockMs(),
                            ),
                        )
                        sendMeshPacket(ctx.peerNodeId, rejectPkt)
                    }
                }
                terminateCallSessionLocked(ctx, CallEndReason.LOCAL_REJECTED, notifyRemote = false)
            }
        }
        return true
    }

    /**
     * Hangs up any outgoing, ringing, reconnecting, or active call and releases all audio/crypto resources.
     */
    fun hangUp() {
        val ctx = activeCall ?: run {
            if (_uiState.value.phase == CallPhase.ENDED) {
                resetToIdle()
            }
            return
        }
        scope.launch {
            terminateCallSession(ctx, CallEndReason.LOCAL_HANGUP, notifyRemote = true)
        }
    }

    /** Resets `ENDED` banner state back to `IDLE`. */
    fun resetToIdle() {
        resetIdleJob?.cancel()
        if (activeCall == null) {
            _uiState.value = CallUiState()
            diagnostics?.updateCallState(CallPhase.IDLE.name)
        }
    }

    /** Mutes or unmutes the local microphone during a call. */
    fun setMicMuted(muted: Boolean) {
        audioCaptureEngine.setMuted(muted)
        _uiState.value = _uiState.value.copy(
            isMicMuted = muted,
            txAudioLevel = if (muted) AudioLevelSnapshot.MUTED else audioCaptureEngine.inputLevel.value,
        )
    }

    /** Toggles speakerphone vs earpiece/headset communication routing. */
    fun setSpeakerphoneEnabled(enabled: Boolean) {
        audioSessionManager.setSpeakerphoneEnabled(enabled)
        val snap = audioSessionManager.state.value
        _uiState.value = _uiState.value.copy(
            isSpeakerphoneEnabled = enabled,
            activeAudioRoute = snap.activeRoute,
            availableAudioRoutes = snap.availableRoutes,
        )
    }

    /** Marks the active or selected peer's Safety Number as visually verified by the user. */
    fun verifyCurrentPeerSafetyNumber(): Boolean {
        val ctx = activeCall ?: return false
        val sessionHex = ctx.sessionId.toHex()
        val peerPub = peerSigningKeyBySession[sessionHex]
            ?: securityManager.trustVerifier.getPinnedPeer(ctx.peerNodeId.toHex())?.signingPublicKeyBytes
            ?: return false

        securityManager.trustVerifier.markPeerVerified(
            localSigningPublicKey = securityManager.localIdentity.signingPublicKeyBytes,
            peerSigningPublicKey = peerPub,
            displayName = ctx.peerDisplayName,
            bluetoothAddress = ctx.peerBluetoothAddress,
        )
        _uiState.value = _uiState.value.copy(
            securityLevel = SecurityLevel.VERIFIED_E2EE,
            isPeerVerifiedByUser = true,
        )
        return true
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        resetIdleJob?.cancel()
        audioSessionManager.removeListener(audioInterruptionListener)
        val ctx = activeCall
        activeCall = null
        if (ctx != null) {
            teardownMediaAndCryptoSynchronous(ctx)
        }
        establishedCiphersBySession.values.forEach { runCatching { it.close() } }
        establishedCiphersBySession.clear()
        peerSigningKeyBySession.clear()
        modemSoundPlayer.cancelCurrentPlayback()
        if (ownsScope) {
            scope.cancel()
        }
    }

    // ---- Outgoing Setup Flow ----

    private suspend fun executeOutgoingCallSetup(
        ctx: ActiveCallContext,
        handshakeDeferred: CompletableDeferred<E2eeSessionCipher>,
    ) {
        try {
            // 1. Ensure route exists (connect RFCOMM if direct Bluetooth address supplied, or run MeshRouter discovery)
            var route = meshRouter.resolveRoute(ctx.peerNodeId)
            if (route == null && !ctx.peerBluetoothAddress.isNullOrBlank()) {
                val connRes = connectionManager.connectToAddress(ctx.peerBluetoothAddress!!)
                if (connRes.isFailure) {
                    // Fallback: check if multi-hop route exists anyway
                    meshRouter.initiateRouteDiscovery(ctx.peerNodeId)
                    route = awaitRouteToDestination(ctx.peerNodeId, config.routeDiscoveryWaitTimeoutMs)
                    if (route == null) {
                        terminateCallSession(ctx, CallEndReason.RFCOMM_CONNECT_FAILED, notifyRemote = false)
                        return
                    }
                } else {
                    route = meshRouter.resolveRoute(ctx.peerNodeId)
                        ?: awaitRouteToDestination(ctx.peerNodeId, 1_500L)
                }
            } else if (route == null) {
                meshRouter.initiateRouteDiscovery(ctx.peerNodeId)
                route = awaitRouteToDestination(ctx.peerNodeId, config.routeDiscoveryWaitTimeoutMs)
            }

            if (activeCall !== ctx) return
            if (route == null) {
                terminateCallSession(ctx, CallEndReason.NO_MESH_ROUTE, notifyRemote = false)
                return
            }

            // 2. RFCOMM / Mesh path ready -> Play 56K HANDSHAKE_ANSAM & initiate 3-step X25519/Ed25519 handshake
            modemSoundPlayer.onConnectionEvent(
                event = RealConnectionEvent.RFCOMM_SOCKET_CONNECTED_NEGOTIATING,
                peerIdentifier = ctx.peerNodeId.toHex(),
            )
            updateUiPhase(
                phase = CallPhase.NEGOTIATING_E2EE_HANDSHAKE,
                ctx = ctx,
                route = route,
                detail = "Authentification mutuelle Ed25519 / X25519…",
            )

            val policy = settingsRepository.settings.value.privacyPolicy.toPeerTrustPolicy()
            val initOut = securityManager.handshakeCoordinator.createHandshakeInit(
                responderNodeId = ctx.peerNodeId,
                sessionId = ctx.sessionId,
                policy = policy,
                peerBluetoothAddress = ctx.peerBluetoothAddress,
                sequenceNumber = controlPacketSeq.getAndIncrement(),
            )
            if (!sendMeshPacket(ctx.peerNodeId, initOut.wirePacket)) {
                terminateCallSession(ctx, CallEndReason.NO_MESH_ROUTE, notifyRemote = false)
                return
            }

            val establishedCipher = withTimeoutOrNull(config.handshakeTimeoutMs) {
                handshakeDeferred.await()
            }
            if (activeCall !== ctx) return
            if (establishedCipher == null) {
                terminateCallSession(ctx, CallEndReason.HANDSHAKE_SECURITY_FAILED, notifyRemote = false)
                return
            }

            // 3. E2EE Handshake verified -> Play 56K TRAINING_SCRAMBLER & send encrypted CALL_REQUEST
            val settings = settingsRepository.settings.value
            val profile = settings.audioQuality
            val callReq = CallRequestPayload(
                callId = ctx.callId,
                callerDisplayName = settings.displayName,
                preferredSampleRateHz = profile.sampleRateHz,
                preferredBitrateBps = profile.targetBitrateBps,
                timestampMs = clockMs(),
            )
            val encryptedReqPacket = establishedCipher.encryptControlPacket(
                type = PacketType.CALL_REQUEST,
                controlPayload = callReq,
            )

            stateMutex.withLock {
                if (activeCall !== ctx) return
                ctx.cipher = establishedCipher
                modemSoundPlayer.onConnectionEvent(
                    event = RealConnectionEvent.CRYPTO_AND_ROUTE_TRAINING,
                    peerIdentifier = ctx.peerNodeId.toHex(),
                )
                val latestRoute = meshRouter.resolveRoute(ctx.peerNodeId) ?: route
                val verifiedPin = securityManager.trustVerifier.getPinnedPeer(ctx.peerNodeId.toHex())?.verifiedByUser == true
                updateUiPhase(
                    phase = CallPhase.DIALING_OUTGOING,
                    ctx = ctx,
                    route = latestRoute,
                    securityLevel = establishedCipher.securityLevel,
                    safetyNumber = establishedCipher.safetyNumber,
                    isVerified = verifiedPin,
                    detail = "Sonnerie distante (canal E2EE prêt)…",
                )

                if (!sendMeshPacket(ctx.peerNodeId, encryptedReqPacket)) {
                    terminateCallSessionLocked(ctx, CallEndReason.NO_MESH_ROUTE, notifyRemote = false)
                    return
                }

                ctx.dialTimeoutJob = scope.launch {
                    delay(config.outgoingRingTimeoutMs)
                    stateMutex.withLock {
                        if (activeCall === ctx && _uiState.value.phase == CallPhase.DIALING_OUTGOING) {
                            terminateCallSessionLocked(ctx, CallEndReason.DIALING_TIMEOUT, notifyRemote = true)
                        }
                    }
                }
            }
        } catch (hse: HandshakeSecurityException) {
            if (activeCall === ctx) {
                terminateCallSession(ctx, mapHandshakeException(hse), notifyRemote = false)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            logger.e(TAG, "Outgoing call setup error: ${t.message}", t)
            diagnostics?.recordError("CALL_SETUP", t.message, t)
            if (activeCall === ctx) {
                terminateCallSession(ctx, CallEndReason.HANDSHAKE_SECURITY_FAILED, notifyRemote = false)
            }
        }
    }

    private suspend fun awaitRouteToDestination(target: NodeId, timeoutMs: Long): RouteCandidate? {
        val deadline = clockMs() + timeoutMs
        while (clockMs() < deadline && !closed.get()) {
            meshRouter.resolveRoute(target)?.let { return it }
            delay(config.routeDiscoveryPollIntervalMs)
        }
        return meshRouter.resolveRoute(target)
    }

    // ---- Inbound Packet Dispatch ----

    private fun observeInboundPackets() {
        scope.launch {
            connectionManager.inboundPackets.collect { inbound ->
                val pkt = inbound.packet
                val dest = pkt.header.destination

                // Strict Relay Separation:
                // Packets NOT destined to localNodeId (and not BROADCAST) belong solely to RelayEngine
                // (which already subscribes to connectionManager.inboundPackets when consented).
                // This phone NEVER rings, NEVER opens microphone, and NEVER attempts E2EE decryption on transit traffic!
                if (dest != localNodeId) {
                    return@collect
                }

                when (pkt.header.type) {
                    PacketType.HANDSHAKE -> handleInboundHandshake(pkt)
                    PacketType.CALL_REQUEST -> handleInboundCallRequest(pkt)
                    PacketType.CALL_ACCEPT -> handleInboundCallAccept(pkt)
                    PacketType.CALL_REJECT -> handleInboundCallReject(pkt)
                    PacketType.CALL_END -> handleInboundCallEnd(pkt)
                    PacketType.AUDIO -> handleInboundAudioFrame(pkt)
                    else -> Unit
                }
            }
        }
    }

    private suspend fun handleInboundHandshake(packet: WirePacket) {
        val decoded = ControlPayloadCodec.decode<HandshakePayload>(packet.payload).getOrElse { err ->
            logger.w(TAG, "Dropped malformed HANDSHAKE packet: ${err.message}")
            return
        }

        try {
            when (decoded.step) {
                HandshakeStep.INIT -> {
                    val policy = settingsRepository.settings.value.privacyPolicy.toPeerTrustPolicy()
                    val peerBtAddr = connectionManager.getConnectedPeer(packet.header.origin)?.bluetoothAddress
                    val peerName = resolvePeerDisplayName(packet.header.origin, "")
                    val respOut = securityManager.handshakeCoordinator.processHandshakeInit(
                        packet = packet,
                        policy = policy,
                        peerDisplayName = peerName,
                        peerBluetoothAddress = peerBtAddr,
                        responseSequenceNumber = controlPacketSeq.getAndIncrement(),
                    )
                    peerSigningKeyBySession[respOut.sessionId.toHex()] = decoded.identitySigningPubKey.copyOf()
                    sendMeshPacket(packet.header.origin, respOut.wirePacket)
                }

                HandshakeStep.RESPONSE -> {
                    val ctx = activeCall
                    val peerName = ctx?.peerDisplayName ?: resolvePeerDisplayName(packet.header.origin, "")
                    val confirmOut = securityManager.handshakeCoordinator.processHandshakeResponse(
                        packet = packet,
                        peerDisplayName = peerName,
                        confirmSequenceNumber = controlPacketSeq.getAndIncrement(),
                    )
                    peerSigningKeyBySession[confirmOut.sessionId.toHex()] = decoded.identitySigningPubKey.copyOf()
                    establishedCiphersBySession[confirmOut.sessionId.toHex()] = confirmOut.sessionCipher
                    sendMeshPacket(packet.header.origin, confirmOut.confirmPacket)
                    if (ctx != null && ctx.sessionId == confirmOut.sessionId) {
                        ctx.handshakeCompletedDeferred?.complete(confirmOut.sessionCipher)
                    }
                }

                HandshakeStep.CONFIRM -> {
                    val session = securityManager.handshakeCoordinator.processHandshakeConfirm(packet)
                    peerSigningKeyBySession[session.sessionId.toHex()] = session.peerSigningPublicKey
                    establishedCiphersBySession[session.sessionId.toHex()] = session.sessionCipher
                }
            }
        } catch (hse: HandshakeSecurityException) {
            logger.w(TAG, "Handshake rejected (${hse.reason}): ${hse.message}")
            diagnostics?.recordError("E2EE_HANDSHAKE", "${hse.reason}: ${hse.message}", hse)
            val ctx = activeCall
            if (ctx != null && ctx.peerNodeId == packet.header.origin && ctx.sessionId == packet.header.sessionId) {
                ctx.handshakeCompletedDeferred?.completeExceptionally(hse)
                terminateCallSession(ctx, mapHandshakeException(hse), notifyRemote = false)
            }
        } catch (t: Throwable) {
            logger.e(TAG, "Unexpected error handling HANDSHAKE: ${t.message}", t)
            diagnostics?.recordError("E2EE_HANDSHAKE", t.message, t)
        }
    }

    private suspend fun handleInboundCallRequest(packet: WirePacket) {
        val sessionKey = packet.header.sessionId.toHex()
        val cipher = establishedCiphersBySession[sessionKey] ?: run {
            logger.w(TAG, "Rejected CALL_REQUEST with unknown E2EE session ${packet.header.sessionId}")
            return
        }

        val req = try {
            cipher.decryptControlPacket<CallRequestPayload>(packet, PacketType.CALL_REQUEST)
        } catch (se: SecurityException) {
            logger.w(TAG, "Failed decrypting CALL_REQUEST: ${se.message}")
            diagnostics?.recordError("E2EE_DECRYPT", se.message, se)
            return
        }

        stateMutex.withLock {
            // Busy check: if already in another call, reply CALL_REJECT(busy) without disturbing current call!
            val existing = activeCall
            if (existing != null && _uiState.value.isCallInProgress) {
                runCatching {
                    val busyPkt = cipher.encryptControlPacket(
                        type = PacketType.CALL_REJECT,
                        controlPayload = CallRejectPayload(
                            callId = req.callId,
                            reason = "BUSY",
                            timestampMs = clockMs(),
                        ),
                    )
                    sendMeshPacket(packet.header.origin, busyPkt)
                }
                establishedCiphersBySession.remove(sessionKey)?.close()
                return@withLock
            }

            resetIdleJob?.cancel()
            val peerId = packet.header.origin
            val btAddr = connectionManager.getConnectedPeer(peerId)?.bluetoothAddress
            val cleanName = req.callerDisplayName.trim().ifEmpty { resolvePeerDisplayName(peerId, "") }
            val ctx = ActiveCallContext(
                callId = req.callId,
                sessionId = packet.header.sessionId,
                peerNodeId = peerId,
                peerDisplayName = cleanName,
                peerBluetoothAddress = btAddr,
                isIncoming = true,
                cipher = cipher,
            )
            activeCall = ctx

            // Incoming ringing: play subtle 56K ANSam ring cue if modem sounds enabled; NEVER auto-answer!
            modemSoundPlayer.onConnectionEvent(
                event = RealConnectionEvent.RFCOMM_SOCKET_CONNECTED_NEGOTIATING,
                peerIdentifier = peerId.toHex(),
            )

            val route = meshRouter.resolveRoute(peerId)
            val verifiedPin = securityManager.trustVerifier.getPinnedPeer(peerId.toHex())?.verifiedByUser == true
            updateUiPhase(
                phase = CallPhase.INCOMING_RINGING,
                ctx = ctx,
                route = route,
                securityLevel = cipher.securityLevel,
                safetyNumber = cipher.safetyNumber,
                isVerified = verifiedPin,
                detail = "Appel entrant chiffré de $cleanName",
            )

            ctx.dialTimeoutJob = scope.launch {
                delay(config.incomingRingTimeoutMs)
                stateMutex.withLock {
                    if (activeCall === ctx && _uiState.value.phase == CallPhase.INCOMING_RINGING) {
                        terminateCallSessionLocked(ctx, CallEndReason.DIALING_TIMEOUT, notifyRemote = false)
                    }
                }
            }
        }
    }

    private suspend fun handleInboundCallAccept(packet: WirePacket) {
        stateMutex.withLock {
            val ctx = activeCall ?: return@withLock
            if (ctx.isIncoming || ctx.peerNodeId != packet.header.origin || ctx.sessionId != packet.header.sessionId) {
                return@withLock
            }
            if (_uiState.value.phase != CallPhase.DIALING_OUTGOING) {
                return@withLock
            }
            val cipher = ctx.cipher ?: return@withLock

            val accept = try {
                cipher.decryptControlPacket<CallAcceptPayload>(packet, PacketType.CALL_ACCEPT)
            } catch (se: SecurityException) {
                logger.w(TAG, "Rejected unauthenticated CALL_ACCEPT: ${se.message}")
                return@withLock
            }
            if (accept.callId != ctx.callId) return@withLock

            ctx.dialTimeoutJob?.cancel()
            if (accept.responderDisplayName.isNotBlank()) {
                ctx.peerDisplayName = accept.responderDisplayName.trim()
            }

            // Genuine connection + E2EE + remote user acceptance confirmed! Trigger 56K SYNC_CONFIRM chime!
            modemSoundPlayer.onConnectionEvent(
                event = RealConnectionEvent.SESSION_AUTHENTICATED_AND_READY,
                peerIdentifier = ctx.peerNodeId.toHex(),
                isSessionVerified = true,
            )

            val negotiatedRate = if (accept.negotiatedSampleRateHz in OpusConfig.SUPPORTED_SAMPLE_RATES_HZ) {
                accept.negotiatedSampleRateHz
            } else {
                16_000
            }
            val negotiatedBitrate = accept.negotiatedBitrateBps.coerceIn(10_000, 32_000)

            startActiveVoicePipelineLocked(
                ctx = ctx,
                sampleRateHz = negotiatedRate,
                initialBitrateBps = negotiatedBitrate,
            )
        }
    }

    private suspend fun handleInboundCallReject(packet: WirePacket) {
        stateMutex.withLock {
            val ctx = activeCall ?: return@withLock
            if (ctx.peerNodeId != packet.header.origin || ctx.sessionId != packet.header.sessionId) return@withLock
            val cipher = ctx.cipher ?: return@withLock
            val reject = runCatching {
                cipher.decryptControlPacket<CallRejectPayload>(packet, PacketType.CALL_REJECT)
            }.getOrNull() ?: return@withLock
            if (reject.callId != ctx.callId) return@withLock

            val reason = if (reject.reason.equals("BUSY", ignoreCase = true)) {
                CallEndReason.BUSY
            } else {
                CallEndReason.CALL_REJECTED
            }
            terminateCallSessionLocked(ctx, reason, notifyRemote = false)
        }
    }

    private suspend fun handleInboundCallEnd(packet: WirePacket) {
        stateMutex.withLock {
            val ctx = activeCall ?: return@withLock
            if (ctx.peerNodeId != packet.header.origin || ctx.sessionId != packet.header.sessionId) return@withLock
            val cipher = ctx.cipher ?: return@withLock
            val end = runCatching {
                cipher.decryptControlPacket<CallEndPayload>(packet, PacketType.CALL_END)
            }.getOrNull() ?: return@withLock
            if (end.callId != ctx.callId) return@withLock

            terminateCallSessionLocked(ctx, CallEndReason.REMOTE_HANGUP, notifyRemote = false)
        }
    }

    private fun handleInboundAudioFrame(packet: WirePacket) {
        val ctx = activeCall ?: return
        val phase = _uiState.value.phase
        if (phase != CallPhase.ACTIVE_CALL && phase != CallPhase.RECONNECTING) return
        if (packet.header.origin != ctx.peerNodeId || packet.header.sessionId != ctx.sessionId) return

        val cipher = ctx.cipher ?: return
        val jitterBuffer = ctx.jitterBuffer ?: return

        val audioFrame: AudioFrameHeader = try {
            cipher.decryptVoiceFramePacket(packet)
        } catch (se: SecurityException) {
            logger.w(TAG, "Dropped tampered/replayed AUDIO packet: ${se.message}")
            diagnostics?.recordError("AUDIO_AEAD_DROP", se.message)
            return
        }

        // If we were RECONNECTING and authenticated audio resumes (e.g. via failover relay D!), restore ACTIVE_CALL!
        if (_uiState.value.phase == CallPhase.RECONNECTING) {
            ctx.reconnectTimeoutJob?.cancel()
            ctx.reconnectTimeoutJob = null
            val restoredRoute = meshRouter.resolveRoute(ctx.peerNodeId)
            val hops = restoredRoute?.hopCount ?: 1
            _uiState.value = _uiState.value.copy(
                phase = CallPhase.ACTIVE_CALL,
                activeRoutePath = restoredRoute?.path ?: listOf(ctx.peerNodeId),
                hopCount = hops,
                relayCount = (hops - 1).coerceAtLeast(0),
                statusDetail = "Liaison rétablie (${if (hops > 1) "${hops - 1} relais" else "direct"})",
            )
            diagnostics?.updateCallState(CallPhase.ACTIVE_CALL.name)
        }

        jitterBuffer.push(
            sequenceNumber = audioFrame.frameSeq,
            payload = audioFrame.encryptedOpusPayload,
            arrivalTimestampMs = clockMs(),
        )
        ctx.rxFramesCount.incrementAndGet()
    }

    // ---- Active Bidirectional Encrypted Voice Pipeline ----

    private fun startActiveVoicePipelineLocked(
        ctx: ActiveCallContext,
        sampleRateHz: Int,
        initialBitrateBps: Int,
    ) {
        val route = meshRouter.resolveRoute(ctx.peerNodeId)
        val hopCount = route?.hopCount ?: 1

        val opusConfig = OpusConfig(
            sampleRateHz = sampleRateHz,
            channels = 1,
            frameDurationMs = 20,
            initialBitrateBps = initialBitrateBps,
            enableFec = true,
            expectedLossPercent = 5,
        )

        val codec: VoiceCodec
        try {
            codec = codecFactory(opusConfig)
        } catch (t: Throwable) {
            logger.e(TAG, "Failed creating VoiceCodec: ${t.message}", t)
            diagnostics?.recordError("CODEC_INIT", t.message, t)
            terminateCallSessionLocked(ctx, CallEndReason.AUDIO_PERMISSION_OR_HARDWARE_ERROR, notifyRemote = true)
            return
        }

        val jitterBuffer = AdaptiveJitterBuffer(
            frameDurationMs = opusConfig.frameDurationMs,
            clockMs = clockMs,
        )
        val bitrateController = AdaptiveBitrateController(
            minBitrateBps = 10_000,
            maxBitrateBps = 32_000,
            initialBitrateBps = initialBitrateBps.coerceIn(10_000, 32_000),
            logger = logger,
        )
        // Apply immediate multi-hop cap if starting over a 2+ hop relay
        bitrateController.applyTo(
            codec = codec,
            telemetry = LinkQualityTelemetry(
                rttMs = route?.estimatedRttMs ?: 45.0,
                lossRatio = route?.packetLossRatio ?: 0.0,
                jitterMs = route?.jitterMs ?: 5.0,
                hopCount = hopCount,
                timestampMs = clockMs(),
            ),
        )

        ctx.codec = codec
        ctx.jitterBuffer = jitterBuffer
        ctx.bitrateController = bitrateController
        ctx.callStartedAtMs = clockMs()

        // Acquire AudioFocus & MODE_IN_COMMUNICATION
        val preferSpeaker = _uiState.value.isSpeakerphoneEnabled
        audioSessionManager.acquireCallSession(preferSpeakerphone = preferSpeaker)

        // Start low-latency AudioTrack pull playout feeding from AdaptiveJitterBuffer + Opus FEC/PLC
        try {
            audioPlaybackEngine.startPullPlayout(
                sampleRateHz = opusConfig.sampleRateHz,
                frameDurationMs = opusConfig.frameDurationMs,
                onError = { err ->
                    logger.e(TAG, "AudioPlaybackEngine error: ${err.message}", err)
                    diagnostics?.recordError("AUDIO_PLAYOUT", err.message, err)
                },
            ) { pcmOut ->
                pullAndDecodePlayoutFrame(ctx, codec, jitterBuffer, pcmOut)
            }

            // Start AudioRecord microphone capture ONLY NOW inside ACTIVE_CALL!
            audioCaptureEngine.setMuted(_uiState.value.isMicMuted)
            audioCaptureEngine.startCapture(
                sampleRateHz = opusConfig.sampleRateHz,
                frameDurationMs = opusConfig.frameDurationMs,
                onFrameError = { err ->
                    logger.e(TAG, "AudioCaptureEngine error: ${err.message}", err)
                    diagnostics?.recordError("AUDIO_CAPTURE", err.message, err)
                },
            ) { pcmIn ->
                encodeEncryptAndSendCaptureFrame(ctx, codec, pcmIn)
            }
        } catch (t: Throwable) {
            logger.e(TAG, "Failed starting audio capture/playback pipeline: ${t.message}", t)
            diagnostics?.recordError("AUDIO_START", t.message, t)
            terminateCallSessionLocked(ctx, CallEndReason.AUDIO_PERMISSION_OR_HARDWARE_ERROR, notifyRemote = true)
            return
        }

        val sessionSnap = audioSessionManager.state.value
        val cipher = ctx.cipher
        val verifiedPin = securityManager.trustVerifier.getPinnedPeer(ctx.peerNodeId.toHex())?.verifiedByUser == true
        diagnostics?.updateAudioPipelineState("ACTIVE_${opusConfig.sampleRateHz}HZ_${codec.currentBitrateBps}BPS")

        updateUiPhase(
            phase = CallPhase.ACTIVE_CALL,
            ctx = ctx,
            route = route,
            securityLevel = cipher?.securityLevel,
            safetyNumber = cipher?.safetyNumber,
            isVerified = verifiedPin,
            detail = "Appel chiffré de bout en bout actif",
        )
        _uiState.value = _uiState.value.copy(
            audioSampleRateHz = opusConfig.sampleRateHz,
            currentBitrateBps = codec.currentBitrateBps,
            activeAudioRoute = sessionSnap.activeRoute,
            availableAudioRoutes = sessionSnap.availableRoutes,
            isSpeakerphoneEnabled = (sessionSnap.activeRoute == AudioRouteType.SPEAKERPHONE),
        )

        // Start periodic 1s telemetry, duration counter & adaptive bitrate loop
        ctx.telemetryJob = scope.launch {
            while (isActive && activeCall === ctx) {
                delay(config.telemetryIntervalMs)
                refreshActiveCallTelemetry(ctx)
            }
        }
    }

    private fun encodeEncryptAndSendCaptureFrame(
        ctx: ActiveCallContext,
        codec: VoiceCodec,
        pcmFrame: ShortArray,
    ) {
        if (activeCall !== ctx || codec.isClosed) return
        val cipher = ctx.cipher ?: return
        if (cipher.isClosed) return

        try {
            val opusBytes = codec.encode(pcmFrame)
            val seq = ctx.txFrameSeq.getAndIncrement()
            val audioFlags: Byte = if (codec.isFecEnabled) AudioFrameHeader.FLAG_INBAND_FEC else 0
            val encryptedPacket = cipher.encryptVoiceFramePacket(
                frameSeq = seq,
                codecRateHz = codec.config.sampleRateHz,
                bitrateBps = codec.currentBitrateBps,
                opusFrameBytes = opusBytes,
                audioFlags = audioFlags,
            )
            sendMeshPacket(ctx.peerNodeId, encryptedPacket)
        } catch (t: Throwable) {
            if (activeCall === ctx && !codec.isClosed) {
                logger.w(TAG, "Transient voice encode/send failure: ${t.message}")
            }
        }
    }

    private fun pullAndDecodePlayoutFrame(
        ctx: ActiveCallContext,
        codec: VoiceCodec,
        jitterBuffer: AdaptiveJitterBuffer,
        pcmOut: ShortArray,
    ) {
        if (activeCall !== ctx || codec.isClosed) {
            pcmOut.fill(0)
            return
        }
        try {
            when (val popResult = jitterBuffer.pop()) {
                is JitterPopResult.Frame -> {
                    codec.decodeInto(
                        opusPacket = popResult.payload,
                        pcmOutput = pcmOut,
                    )
                }

                is JitterPopResult.NextFrameForFec -> {
                    codec.decodeFecInto(
                        nextOpusPacket = popResult.nextPacketPayload,
                        pcmOutput = pcmOut,
                    )
                }

                is JitterPopResult.MissingFrameForPlc -> {
                    codec.decodePlcInto(pcmOutput = pcmOut)
                }

                is JitterPopResult.Buffering -> {
                    pcmOut.fill(0)
                }
            }
        } catch (_: Throwable) {
            pcmOut.fill(0)
        }
    }

    private fun refreshActiveCallTelemetry(ctx: ActiveCallContext) {
        if (activeCall !== ctx) return
        val phase = _uiState.value.phase
        if (phase != CallPhase.ACTIVE_CALL && phase != CallPhase.RECONNECTING) return

        val now = clockMs()
        val durationSec = ((now - ctx.callStartedAtMs).coerceAtLeast(0L)) / 1_000L
        val route = meshRouter.resolveRoute(ctx.peerNodeId)
        val jbStats = ctx.jitterBuffer?.snapshotStats()
        val codec = ctx.codec
        val abr = ctx.bitrateController

        val hopCount = route?.hopCount ?: _uiState.value.hopCount.coerceAtLeast(1)
        val rttMs = route?.estimatedRttMs ?: _uiState.value.measuredRttMs
        val routeLoss = route?.packetLossRatio ?: 0.0
        val jbLossRatio = if (jbStats != null && (jbStats.framesPlayed + jbStats.plcFramesSignaled) > 0L) {
            jbStats.plcFramesSignaled.toDouble() /
                (jbStats.framesPlayed + jbStats.plcFramesSignaled + jbStats.fecRecoveriesSignaled).toDouble()
        } else {
            0.0
        }
        val combinedLossRatio = maxOf(routeLoss, jbLossRatio).coerceIn(0.0, 1.0)
        val jitterMs = maxOf(route?.jitterMs ?: 0.0, jbStats?.estimatedJitterMs ?: 0.0)

        val decision = if (codec != null && !codec.isClosed && abr != null) {
            abr.applyTo(
                codec = codec,
                telemetry = LinkQualityTelemetry(
                    rttMs = rttMs,
                    lossRatio = combinedLossRatio,
                    jitterMs = jitterMs,
                    hopCount = hopCount,
                    timestampMs = now,
                ),
            )
        } else {
            null
        }

        val jbDepthMs = jbStats?.targetDepthMs ?: 60
        val estimatedOneWayLatencyMs = ((rttMs / 2.0) + jbDepthMs.toDouble() + 20.0).roundToInt()

        diagnostics?.updateLinkMetrics(
            LinkMetricsSnapshot(
                peerId = ctx.peerNodeId.shortId(),
                rttMs = rttMs,
                packetLossRatio = combinedLossRatio,
                jitterMs = jitterMs,
                hops = hopCount,
                bytesSent = ctx.txFrameSeq.get() * 60L,
                bytesReceived = ctx.rxFramesCount.get() * 60L,
                updatedAtMs = now,
            ),
        )
        if (codec != null && !codec.isClosed) {
            diagnostics?.updateAudioPipelineState(
                "${phase.name}_${codec.config.sampleRateHz}HZ_${codec.currentBitrateBps}BPS",
            )
        }

        _uiState.value = _uiState.value.copy(
            callDurationSeconds = durationSec,
            currentBitrateBps = codec?.currentBitrateBps ?: _uiState.value.currentBitrateBps,
            qualityTier = decision?.qualityTier ?: _uiState.value.qualityTier,
            estimatedLatencyMs = estimatedOneWayLatencyMs,
            measuredRttMs = rttMs,
            packetLossPercent = combinedLossRatio * 100.0,
            jitterMs = jitterMs,
            jitterBufferTargetMs = jbDepthMs,
            activeRoutePath = route?.path ?: _uiState.value.activeRoutePath,
            hopCount = hopCount,
            relayCount = (hopCount - 1).coerceAtLeast(0),
            isMicMuted = audioCaptureEngine.isMuted,
            txAudioLevel = audioCaptureEngine.inputLevel.value,
            rxAudioLevel = audioPlaybackEngine.outputLevel.value,
            framesSent = ctx.txFrameSeq.get(),
            framesReceived = ctx.rxFramesCount.get(),
            fecFramesRecovered = jbStats?.fecRecoveriesSignaled ?: 0L,
            plcFramesSynthesized = jbStats?.plcFramesSignaled ?: 0L,
            keyRotationEpoch = ctx.cipher?.currentTxEpoch ?: 0,
        )
    }

    // ---- Route Failover & Reconnection Handling ----

    private fun observeRoutingAndLinkChanges() {
        scope.launch {
            meshRouter.events.collect { event ->
                val ctx = activeCall ?: return@collect
                when (event) {
                    is RouteChangeEvent.RouteSwitched -> {
                        if (event.destination == ctx.peerNodeId) {
                            onActiveCallRouteUpdated(ctx, event.newRoute)
                        }
                    }

                    is RouteChangeEvent.RouteEstablished -> {
                        if (event.route.destination == ctx.peerNodeId) {
                            onActiveCallRouteUpdated(ctx, event.route)
                        }
                    }

                    is RouteChangeEvent.RouteInvalidated -> {
                        if (event.destination == ctx.peerNodeId) {
                            onActiveCallRouteLost(ctx, event.reason)
                        }
                    }
                }
            }
        }

        scope.launch {
            connectionManager.linkEvents.collect { linkEvent ->
                val activePeers = connectionManager.state.value.connectedPeers.size
                diagnostics?.updateBluetoothState(
                    "ADAPTER_${connectionManager.state.value.adapterState.name}_PEERS_$activePeers",
                )
                if (linkEvent is BluetoothLinkEvent.PeerDisconnected) {
                    val ctx = activeCall ?: return@collect
                    // Check if MeshRouter still has an alternate multi-hop route to peerNodeId!
                    val survivingRoute = meshRouter.resolveRoute(ctx.peerNodeId)
                    if (survivingRoute != null) {
                        onActiveCallRouteUpdated(ctx, survivingRoute)
                    } else if (_uiState.value.phase == CallPhase.ACTIVE_CALL) {
                        onActiveCallRouteLost(ctx, linkEvent.reason)
                    }
                }
            }
        }
    }

    private fun onActiveCallRouteUpdated(ctx: ActiveCallContext, newRoute: RouteCandidate) {
        if (activeCall !== ctx) return
        val phase = _uiState.value.phase
        val hops = newRoute.hopCount
        if (phase == CallPhase.RECONNECTING) {
            ctx.reconnectTimeoutJob?.cancel()
            ctx.reconnectTimeoutJob = null
            _uiState.value = _uiState.value.copy(
                phase = CallPhase.ACTIVE_CALL,
                activeRoutePath = newRoute.path,
                hopCount = hops,
                relayCount = (hops - 1).coerceAtLeast(0),
                statusDetail = "Route basculée (${if (hops > 1) "${hops - 1} relais" else "direct"})",
            )
            diagnostics?.updateCallState(CallPhase.ACTIVE_CALL.name)
        } else if (phase == CallPhase.ACTIVE_CALL || phase == CallPhase.DIALING_OUTGOING) {
            _uiState.value = _uiState.value.copy(
                activeRoutePath = newRoute.path,
                hopCount = hops,
                relayCount = (hops - 1).coerceAtLeast(0),
            )
        }
    }

    private fun onActiveCallRouteLost(ctx: ActiveCallContext, reason: String) {
        if (activeCall !== ctx) return
        val phase = _uiState.value.phase
        if (phase != CallPhase.ACTIVE_CALL) return

        logger.w(TAG, "Active call route to ${ctx.peerNodeId} lost ($reason); entering RECONNECTING grace window")
        _uiState.value = _uiState.value.copy(
            phase = CallPhase.RECONNECTING,
            statusDetail = "Recherche de route alternative / reconnexion…",
        )
        diagnostics?.updateCallState(CallPhase.RECONNECTING.name)

        // Proactively trigger multi-hop ROUTE_REQUEST discovery across any remaining neighbors
        meshRouter.initiateRouteDiscovery(ctx.peerNodeId)

        if (ctx.reconnectTimeoutJob?.isActive != true) {
            ctx.reconnectTimeoutJob = scope.launch {
                delay(config.reconnectGraceTimeoutMs)
                stateMutex.withLock {
                    if (activeCall === ctx && _uiState.value.phase == CallPhase.RECONNECTING) {
                        val recovered = meshRouter.resolveRoute(ctx.peerNodeId)
                        if (recovered != null) {
                            onActiveCallRouteUpdated(ctx, recovered)
                        } else {
                            terminateCallSessionLocked(ctx, CallEndReason.ROUTE_LOST_TIMEOUT, notifyRemote = false)
                        }
                    }
                }
            }
        }
    }

    // ---- Settings Synchronization ----

    private fun observeSettings() {
        scope.launch {
            settingsRepository.settings.collect { settings ->
                modemSoundPlayer.setEnabled(settings.modemSoundEnabled)
                modemSoundPlayer.setVolume(settings.modemVolume)
                connectionManager.setLocalDisplayName(settings.displayName)
                connectionManager.setMaxSimultaneousConnections(settings.maxRelayConnections)
            }
        }
    }

    // ---- Teardown & Helpers ----

    private suspend fun terminateCallSession(
        ctx: ActiveCallContext,
        reason: CallEndReason,
        notifyRemote: Boolean,
    ) {
        stateMutex.withLock {
            terminateCallSessionLocked(ctx, reason, notifyRemote)
        }
    }

    private fun terminateCallSessionLocked(
        ctx: ActiveCallContext,
        reason: CallEndReason,
        notifyRemote: Boolean,
    ) {
        if (activeCall !== ctx) return
        _uiState.value = _uiState.value.copy(
            phase = CallPhase.ENDING,
            statusDetail = "Fermeture de session…",
        )

        if (notifyRemote) {
            ctx.cipher?.let { cipher ->
                if (!cipher.isClosed) {
                    val durMs = if (ctx.callStartedAtMs > 0L) (clockMs() - ctx.callStartedAtMs).coerceAtLeast(0L) else 0L
                    runCatching {
                        val endPkt = cipher.encryptControlPacket(
                            type = PacketType.CALL_END,
                            controlPayload = CallEndPayload(
                                callId = ctx.callId,
                                reason = reason.name,
                                durationMs = durMs,
                                timestampMs = clockMs(),
                            ),
                        )
                        sendMeshPacket(ctx.peerNodeId, endPkt)
                    }
                }
            }
        }

        val isFailureTone = when (reason) {
            CallEndReason.RFCOMM_CONNECT_FAILED,
            CallEndReason.NO_MESH_ROUTE,
            CallEndReason.HANDSHAKE_SECURITY_FAILED,
            CallEndReason.UNTRUSTED_KEY_CHANGE,
            CallEndReason.STRICT_POLICY_UNVERIFIED,
            CallEndReason.CALL_REJECTED,
            CallEndReason.DIALING_TIMEOUT,
            CallEndReason.ROUTE_LOST_TIMEOUT,
            CallEndReason.BUSY -> true

            CallEndReason.LOCAL_HANGUP,
            CallEndReason.REMOTE_HANGUP,
            CallEndReason.LOCAL_REJECTED,
            CallEndReason.AUDIO_PERMISSION_OR_HARDWARE_ERROR -> false
        }

        if (isFailureTone) {
            modemSoundPlayer.onConnectionEvent(
                event = RealConnectionEvent.CONNECTION_OR_HANDSHAKE_FAILED,
                peerIdentifier = ctx.peerNodeId.toHex(),
            )
        } else {
            modemSoundPlayer.onConnectionEvent(RealConnectionEvent.CALL_ABORTED_OR_ENDED)
        }

        val finalDurationSec = if (ctx.callStartedAtMs > 0L) {
            ((clockMs() - ctx.callStartedAtMs).coerceAtLeast(0L)) / 1_000L
        } else {
            _uiState.value.callDurationSeconds
        }

        activeCall = null
        teardownMediaAndCryptoSynchronous(ctx)
        diagnostics?.updateAudioPipelineState("IDLE")
        diagnostics?.updateCallState("${CallPhase.ENDED.name}:${reason.name}")

        _uiState.value = _uiState.value.copy(
            phase = CallPhase.ENDED,
            callDurationSeconds = finalDurationSec,
            isMicMuted = false,
            txAudioLevel = AudioLevelSnapshot.SILENT,
            rxAudioLevel = AudioLevelSnapshot.SILENT,
            endReason = reason,
            statusDetail = reason.frenchLabel,
        )

        if (config.autoResetEndedToIdle) {
            resetIdleJob?.cancel()
            resetIdleJob = scope.launch {
                delay(config.endedStateResetDelayMs)
                if (activeCall == null && _uiState.value.phase == CallPhase.ENDED) {
                    _uiState.value = CallUiState()
                    diagnostics?.updateCallState(CallPhase.IDLE.name)
                }
            }
        }
    }

    private fun teardownMediaAndCryptoSynchronous(ctx: ActiveCallContext) {
        ctx.dialTimeoutJob?.cancel()
        ctx.reconnectTimeoutJob?.cancel()
        ctx.telemetryJob?.cancel()
        ctx.handshakeCompletedDeferred?.cancel()

        runCatching { audioCaptureEngine.stopCapture() }
        runCatching { audioPlaybackEngine.stopPlayback() }
        runCatching { audioSessionManager.releaseCallSession() }
        runCatching { ctx.jitterBuffer?.reset() }
        runCatching { ctx.codec?.close() }

        val sessionHex = ctx.sessionId.toHex()
        establishedCiphersBySession.remove(sessionHex)?.let { runCatching { it.close() } }
        peerSigningKeyBySession.remove(sessionHex)
        runCatching { ctx.cipher?.close() }
        ctx.cipher = null
        ctx.codec = null
    }

    private fun transitionToEndedImmediate(
        peerNodeId: NodeId,
        peerName: String,
        reason: CallEndReason,
    ) {
        diagnostics?.updateCallState("${CallPhase.ENDED.name}:${reason.name}")
        _uiState.value = CallUiState(
            phase = CallPhase.ENDED,
            peerNodeId = peerNodeId,
            peerDisplayName = peerName.ifBlank { peerNodeId.formattedShortId() },
            endReason = reason,
            statusDetail = reason.frenchLabel,
        )
    }

    private fun sendMeshPacket(destination: NodeId, packet: WirePacket): Boolean {
        val nextHop = meshRouter.selectNextHop(destination)
            ?: if (connectionManager.getConnectedPeer(destination) != null) destination else null
            ?: return false
        return connectionManager.sendToNeighbor(nextHop, packet).isSuccess
    }

    private fun resolvePeerDisplayName(nodeId: NodeId, hint: String): String {
        if (hint.isNotBlank()) return hint.trim()
        connectionManager.getConnectedPeer(nodeId)?.displayName?.takeIf { it.isNotBlank() }?.let { return it }
        securityManager.trustVerifier.getPinnedPeer(nodeId.toHex())?.displayName?.takeIf { it.isNotBlank() }?.let {
            return it
        }
        return "Node-${nodeId.shortId()}"
    }

    private fun updateUiPhase(
        phase: CallPhase,
        ctx: ActiveCallContext,
        route: RouteCandidate?,
        securityLevel: SecurityLevel? = _uiState.value.securityLevel,
        safetyNumber: SafetyNumber? = _uiState.value.safetyNumber,
        isVerified: Boolean = _uiState.value.isPeerVerifiedByUser,
        detail: String,
    ) {
        val hops = route?.hopCount ?: if (route != null) 1 else 0
        diagnostics?.updateCallState(phase.name)
        _uiState.value = CallUiState(
            phase = phase,
            callId = ctx.callId,
            sessionId = ctx.sessionId,
            peerNodeId = ctx.peerNodeId,
            peerDisplayName = ctx.peerDisplayName,
            peerBluetoothAddress = ctx.peerBluetoothAddress,
            isIncoming = ctx.isIncoming,
            securityLevel = securityLevel,
            safetyNumber = safetyNumber,
            isPeerVerifiedByUser = isVerified,
            modemPhase = modemSoundPlayer.state.value.activePhase,
            activeRoutePath = route?.path ?: emptyList(),
            hopCount = hops,
            relayCount = (hops - 1).coerceAtLeast(0),
            isMicMuted = audioCaptureEngine.isMuted,
            isSpeakerphoneEnabled = _uiState.value.isSpeakerphoneEnabled,
            activeAudioRoute = audioSessionManager.state.value.activeRoute,
            availableAudioRoutes = audioSessionManager.state.value.availableRoutes,
            statusDetail = detail,
        )
    }

    private fun mapHandshakeException(e: HandshakeSecurityException): CallEndReason = when (e.reason) {
        HandshakeFailureReason.UNTRUSTED_KEY_CHANGE -> CallEndReason.UNTRUSTED_KEY_CHANGE
        HandshakeFailureReason.STRICT_POLICY_UNVERIFIED -> CallEndReason.STRICT_POLICY_UNVERIFIED
        else -> CallEndReason.HANDSHAKE_SECURITY_FAILED
    }

    companion object {
        private const val TAG = "CallController"
    }
}
