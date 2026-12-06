package com.dialmesh.call

import android.content.pm.ServiceInfo
import com.dialmesh.audio.AudioCaptureEngine
import com.dialmesh.audio.AudioDeviceEndpoint
import com.dialmesh.audio.AudioPlatformAdapter
import com.dialmesh.audio.AudioPlaybackEngine
import com.dialmesh.audio.AudioRouteType
import com.dialmesh.audio.AudioSessionManager
import com.dialmesh.audio.CaptureHardwareEffectsStatus
import com.dialmesh.audio.ModemSoundPlayer
import com.dialmesh.audio.PcmCaptureSession
import com.dialmesh.audio.PcmCaptureSessionFactory
import com.dialmesh.audio.PcmPlaybackSession
import com.dialmesh.audio.PcmPlaybackSessionFactory
import com.dialmesh.bluetooth.BluetoothConnectionConfig
import com.dialmesh.bluetooth.BluetoothConnectionManager
import com.dialmesh.bluetooth.SimulatedLinkImpairment
import com.dialmesh.bluetooth.SimulatedRfcommNetwork
import com.dialmesh.codec.VoiceCodecFactory
import com.dialmesh.diagnostics.DiagnosticsCollector
import com.dialmesh.diagnostics.InMemoryLogger
import com.dialmesh.protocol.NodeId
import com.dialmesh.relay.RelayEngine
import com.dialmesh.routing.MeshRouter
import com.dialmesh.routing.MeshRouterConfig
import com.dialmesh.security.DialMeshSecurityManager
import com.dialmesh.security.SecurityLevel
import com.dialmesh.security.SoftwareMasterKeyWrapper
import com.dialmesh.storage.DialMeshSettings
import com.dialmesh.storage.InMemoryKeyBlobStore
import com.dialmesh.storage.InMemorySettingsRepository
import com.dialmesh.storage.InMemoryTrustedPeerStore
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallModuleTest {

    // ---- Android 14+ Foreground Service Type Resolution ----

    @Test
    fun foregroundServiceTypeResolver_enforcesConnectedDeviceOnlyForRelay_andMicrophoneOnlyInActiveCall() {
        // Relay-only (IDLE call): NEVER requests FOREGROUND_SERVICE_TYPE_MICROPHONE even if RECORD_AUDIO is granted!
        val relayOnlyMask = ForegroundServiceTypeResolver.resolveForegroundType(
            callPhase = CallPhase.IDLE,
            hasBluetoothConnectPermission = true,
            hasRecordAudioPermission = true,
        )
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE, relayOnlyMask)
        assertEquals(0, relayOnlyMask and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)

        // Ringing incoming call before user accepts: still CONNECTED_DEVICE only!
        val ringingMask = ForegroundServiceTypeResolver.resolveForegroundType(
            callPhase = CallPhase.INCOMING_RINGING,
            hasBluetoothConnectPermission = true,
            hasRecordAudioPermission = true,
        )
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE, ringingMask)

        // Active accepted call with RECORD_AUDIO granted -> CONNECTED_DEVICE | MICROPHONE
        val activeCallMask = ForegroundServiceTypeResolver.resolveForegroundType(
            callPhase = CallPhase.ACTIVE_CALL,
            hasBluetoothConnectPermission = true,
            hasRecordAudioPermission = true,
        )
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            activeCallMask,
        )

        // Active call without BLUETOOTH_CONNECT -> 0 (must not crash Android 14+)
        assertEquals(
            0,
            ForegroundServiceTypeResolver.resolveForegroundType(
                callPhase = CallPhase.ACTIVE_CALL,
                hasBluetoothConnectPermission = false,
                hasRecordAudioPermission = true,
            ),
        )
    }

    // ---- TEST A: 2 Phones Direct Bluetooth Classic RFCOMM Call ----

    @Test
    fun testA_twoPhonesDirect_handshakeAcceptBidirectionalEncryptedVoice_muteSpeakerVerifyAndHangup(): Unit = runBlocking {
        val rfcommNet = SimulatedRfcommNetwork()
        val phoneA = VirtualPhoneRig.create(rfcommNet, "AA:00:00:00:00:01", "Phone-Alice", toneFreqHz = 440.0)
        val phoneB = VirtualPhoneRig.create(rfcommNet, "BB:00:00:00:00:02", "Phone-Bob", toneFreqHz = 660.0)

        try {
            rfcommNet.bondPair(phoneA.btAddress, phoneB.btAddress)

            // Verify microphone is strictly OFF before call
            assertFalse(phoneA.audioCapture.isCapturing)
            assertFalse(phoneB.audioCapture.isCapturing)

            // Phone A initiates outgoing call to Phone B via Bluetooth Classic RFCOMM address
            assertTrue(
                phoneA.callController.startOutgoingCall(
                    targetNodeId = phoneB.nodeId,
                    bluetoothAddress = phoneB.btAddress,
                    peerDisplayNameHint = "Phone-Bob",
                ),
            )

            // Wait for RFCOMM + HELLO + 3-message X25519/Ed25519 handshake + encrypted CALL_REQUEST -> Phone B rings!
            awaitCondition("Phone B enters INCOMING_RINGING") {
                phoneB.callController.uiState.value.phase == CallPhase.INCOMING_RINGING
            }
            // CRITICAL: Phone B NEVER auto-answers and NEVER opens microphone while ringing!
            assertFalse(phoneB.audioCapture.isCapturing)
            assertFalse(phoneA.audioCapture.isCapturing)
            assertEquals(phoneA.nodeId, phoneB.callController.uiState.value.peerNodeId)
            assertEquals(SecurityLevel.TOFU_AUTHENTICATED_E2EE, phoneB.callController.uiState.value.securityLevel)

            // Verify Safety Numbers match symmetrically on both phones!
            awaitCondition("Phone A enters DIALING_OUTGOING") {
                phoneA.callController.uiState.value.phase == CallPhase.DIALING_OUTGOING
            }
            val safetyAtA = phoneA.callController.uiState.value.safetyNumber
            val safetyAtB = phoneB.callController.uiState.value.safetyNumber
            assertNotNull(safetyAtA)
            assertEquals(safetyAtA, safetyAtB)

            // User on Phone B explicitly accepts incoming call -> both transition to ACTIVE_CALL!
            assertTrue(phoneB.callController.acceptIncomingCall())
            awaitCondition("Both phones reach ACTIVE_CALL") {
                phoneA.callController.uiState.value.phase == CallPhase.ACTIVE_CALL &&
                    phoneB.callController.uiState.value.phase == CallPhase.ACTIVE_CALL
            }

            // Verify direct 1-hop route (0 relays) and active microphones on both endpoints
            assertEquals(1, phoneA.callController.uiState.value.hopCount)
            assertEquals(0, phoneA.callController.uiState.value.relayCount)
            assertTrue(phoneA.audioCapture.isCapturing)
            assertTrue(phoneB.audioCapture.isCapturing)

            // Wait for bidirectional encrypted audio frames to flow & decode into non-silent PCM on both ends!
            awaitCondition("Bidirectional encrypted audio frames decoded on A and B") {
                phoneA.nonSilentPlayoutFrames.get() >= 5 && phoneB.nonSilentPlayoutFrames.get() >= 5
            }

            // Test Mute & Speakerphone routing controls + Safety Number verification
            phoneA.callController.setMicMuted(true)
            assertTrue(phoneA.callController.uiState.value.isMicMuted)
            phoneA.callController.setSpeakerphoneEnabled(true)
            assertEquals(AudioRouteType.SPEAKERPHONE, phoneA.callController.uiState.value.activeAudioRoute)
            assertTrue(phoneA.callController.verifyCurrentPeerSafetyNumber())
            assertEquals(SecurityLevel.VERIFIED_E2EE, phoneA.callController.uiState.value.securityLevel)

            // Phone A hangs up -> encrypted CALL_END notifies Phone B; both close microphones, codecs & audio focus!
            phoneA.callController.hangUp()
            awaitCondition("Both phones reach ENDED and release microphones") {
                phoneA.callController.uiState.value.phase == CallPhase.ENDED &&
                    phoneB.callController.uiState.value.phase == CallPhase.ENDED &&
                    !phoneA.audioCapture.isCapturing &&
                    !phoneB.audioCapture.isCapturing
            }
            assertEquals(CallEndReason.LOCAL_HANGUP, phoneA.callController.uiState.value.endReason)
            assertEquals(CallEndReason.REMOTE_HANGUP, phoneB.callController.uiState.value.endReason)
            assertFalse(phoneA.audioPlayback.isPlaying)
            assertFalse(phoneB.audioPlayback.isPlaying)
        } finally {
            phoneA.close()
            phoneB.close()
            rfcommNet.close()
        }
    }

    // ---- TEST B: 3 Phones Multi-Hop Relayed Call (A <-> Relay B <-> C) ----

    @Test
    fun testB_threePhonesRelayed_phoneACallsPhoneCViaConsentedRelayB_relayNeverRingsOrOpensMic(): Unit = runBlocking {
        val rfcommNet = SimulatedRfcommNetwork()
        val phoneA = VirtualPhoneRig.create(rfcommNet, "AA:00:00:00:00:11", "Alice-A", toneFreqHz = 400.0)
        val relayB = VirtualPhoneRig.create(rfcommNet, "BB:00:00:00:00:22", "Relay-B", toneFreqHz = 500.0)
        val phoneC = VirtualPhoneRig.create(rfcommNet, "CC:00:00:00:00:33", "Charlie-C", toneFreqHz = 700.0)

        try {
            // Physically isolate Phone A and Phone C (out of direct Bluetooth range!)
            rfcommNet.setLinkImpairment(
                phoneA.btAddress,
                phoneC.btAddress,
                SimulatedLinkImpairment(reachable = false),
            )
            rfcommNet.bondPair(phoneA.btAddress, relayB.btAddress)
            rfcommNet.bondPair(relayB.btAddress, phoneC.btAddress)

            // Enable explicit user consent for Relay Mode on Phone B ONLY
            relayB.relayEngine.setRelayModeEnabled(true)
            assertTrue(relayB.settingsRepo.settings.value.relayModeEnabled)

            // Connect RFCOMM links A <-> B and B <-> C
            assertTrue(phoneA.btManager.connectToAddress(relayB.btAddress).isSuccess)
            assertTrue(phoneC.btManager.connectToAddress(relayB.btAddress).isSuccess)

            // Exchange route advertisements through Relay B so A learns 2-hop route to C and C learns 2-hop route to A
            relayB.router.broadcastRouteAdvertisements()
            awaitCondition("A and C learn 2-hop route via Relay B") {
                phoneA.router.resolveRoute(phoneC.nodeId)?.hopCount == 2 &&
                    phoneC.router.resolveRoute(phoneA.nodeId)?.hopCount == 2
            }

            // Phone A places E2EE voice call to Phone C (across untrusted Relay B!)
            assertTrue(phoneA.callController.startOutgoingCall(targetNodeId = phoneC.nodeId))

            awaitCondition("Phone C rings via Relay B") {
                phoneC.callController.uiState.value.phase == CallPhase.INCOMING_RINGING
            }

            // CRITICAL PRIVACY VERIFICATION ON RELAY B:
            // Relay B MUST stay IDLE, MUST NOT ring, and MUST NEVER activate its microphone or audio playback!
            assertEquals(CallPhase.IDLE, relayB.callController.uiState.value.phase)
            assertFalse("Relay B microphone must NEVER open", relayB.audioCapture.isCapturing)
            assertFalse("Relay B speaker/playback must NEVER open", relayB.audioPlayback.isPlaying)
            assertEquals(0, relayB.captureSessionsOpened.get())

            // Phone C accepts -> full 2-hop E2EE bidirectional Opus/ADPCM audio flows A <-> B <-> C!
            assertTrue(phoneC.callController.acceptIncomingCall())
            awaitCondition("A and C enter ACTIVE_CALL over 2-hop relay") {
                phoneA.callController.uiState.value.phase == CallPhase.ACTIVE_CALL &&
                    phoneC.callController.uiState.value.phase == CallPhase.ACTIVE_CALL
            }

            // Verify UI state on A and C accurately reports 2 hops / 1 relay via B
            assertEquals(2, phoneA.callController.uiState.value.hopCount)
            assertEquals(1, phoneA.callController.uiState.value.relayCount)
            assertEquals(listOf(relayB.nodeId, phoneC.nodeId), phoneA.callController.uiState.value.activeRoutePath)
            assertEquals(2, phoneC.callController.uiState.value.hopCount)
            assertEquals(1, phoneC.callController.uiState.value.relayCount)

            // Verify bidirectional encrypted voice frames arrive & decode at both A and C while B forwards opaquely
            awaitCondition("Encrypted voice frames relayed through B and decoded at A and C") {
                phoneA.nonSilentPlayoutFrames.get() >= 5 &&
                    phoneC.nonSilentPlayoutFrames.get() >= 5 &&
                    relayB.relayEngine.state.value.packetsForwarded >= 10L
            }

            // Re-verify Relay B NEVER touched microphone during active relayed call
            assertEquals(CallPhase.IDLE, relayB.callController.uiState.value.phase)
            assertEquals(0, relayB.captureSessionsOpened.get())
            assertTrue(relayB.relayEngine.state.value.activeRelayedSessions.isNotEmpty())

            phoneC.callController.hangUp()
            awaitCondition("Relayed call ends cleanly on both A and C") {
                phoneA.callController.uiState.value.phase == CallPhase.ENDED &&
                    phoneC.callController.uiState.value.phase == CallPhase.ENDED
            }
        } finally {
            phoneA.close()
            relayB.close()
            phoneC.close()
            rfcommNet.close()
        }
    }

    // ---- TEST C: Loss of Relay B Mid-Call -> Failover to Alternate Relay D & Clean Isolation Timeout ----

    @Test
    fun testC_lossOfRelayBMidCall_failsOverToAlternateRelayD_andHandlesTotalIsolationCleanly(): Unit = runBlocking {
        val rfcommNet = SimulatedRfcommNetwork()
        val fastConfig = CallControllerConfig(
            reconnectGraceTimeoutMs = 1_500L,
            telemetryIntervalMs = 200L,
            routeDiscoveryPollIntervalMs = 100L,
        )
        val phoneA = VirtualPhoneRig.create(rfcommNet, "AA:00:00:00:01:01", "Alice-A", 420.0, fastConfig)
        val relayB = VirtualPhoneRig.create(rfcommNet, "BB:00:00:00:01:02", "Relay-B", 500.0, fastConfig)
        val relayD = VirtualPhoneRig.create(rfcommNet, "DD:00:00:00:01:04", "Relay-D", 550.0, fastConfig)
        val phoneC = VirtualPhoneRig.create(rfcommNet, "CC:00:00:00:01:03", "Charlie-C", 680.0, fastConfig)

        try {
            // Diamond topology: A--B--C and A--D--C; A<->C and B<->D out of direct range
            rfcommNet.setLinkImpairment(phoneA.btAddress, phoneC.btAddress, SimulatedLinkImpairment(reachable = false))
            rfcommNet.setLinkImpairment(relayB.btAddress, relayD.btAddress, SimulatedLinkImpairment(reachable = false))

            relayB.relayEngine.setRelayModeEnabled(true)
            relayD.relayEngine.setRelayModeEnabled(true)

            assertTrue(phoneA.btManager.connectToAddress(relayB.btAddress).isSuccess)
            assertTrue(phoneC.btManager.connectToAddress(relayB.btAddress).isSuccess)
            assertTrue(phoneA.btManager.connectToAddress(relayD.btAddress).isSuccess)
            assertTrue(phoneC.btManager.connectToAddress(relayD.btAddress).isSuccess)

            relayB.router.broadcastRouteAdvertisements()
            relayD.router.broadcastRouteAdvertisements()
            awaitCondition("A and C have multi-hop route before dialing") {
                phoneA.router.resolveRoute(phoneC.nodeId) != null &&
                    phoneC.router.resolveRoute(phoneA.nodeId) != null
            }

            // Start active E2EE call between A and C
            assertTrue(phoneA.callController.startOutgoingCall(phoneC.nodeId))
            awaitCondition("C rings") { phoneC.callController.uiState.value.phase == CallPhase.INCOMING_RINGING }
            assertTrue(phoneC.callController.acceptIncomingCall())
            awaitCondition("Active call established") {
                phoneA.callController.uiState.value.phase == CallPhase.ACTIVE_CALL &&
                    phoneC.callController.uiState.value.phase == CallPhase.ACTIVE_CALL
            }

            // Suddenly drop whichever relay is currently primary (e.g. dropNode on Relay B!)
            val initialNextHopA = phoneA.router.selectNextHop(phoneC.nodeId)
            val relayToDrop = if (initialNextHopA == relayD.nodeId) relayD else relayB
            val survivingRelay = if (relayToDrop === relayB) relayD else relayB

            rfcommNet.dropNode(relayToDrop.btAddress)
            survivingRelay.router.broadcastRouteAdvertisements()

            // Verify call DOES NOT CRASH and seamlessly fails over to survivingRelay while keeping E2EE session alive!
            val framesBeforeFailoverAtC = phoneC.nonSilentPlayoutFrames.get()
            awaitCondition("Route switches to surviving relay and E2EE voice frames keep flowing") {
                phoneA.router.selectNextHop(phoneC.nodeId) == survivingRelay.nodeId &&
                    phoneA.callController.uiState.value.phase == CallPhase.ACTIVE_CALL &&
                    phoneC.nonSilentPlayoutFrames.get() >= framesBeforeFailoverAtC + 5
            }

            // Now trigger emergency kill switch / drop on the LAST remaining relay -> total isolation!
            rfcommNet.dropNode(survivingRelay.btAddress)

            // Both endpoints enter RECONNECTING and then cleanly terminate with ROUTE_LOST_TIMEOUT without crashing!
            awaitCondition("Isolated call cleanly terminates after reconnect grace timeout") {
                phoneA.callController.uiState.value.phase == CallPhase.ENDED &&
                    phoneC.callController.uiState.value.phase == CallPhase.ENDED
            }
            assertEquals(CallEndReason.ROUTE_LOST_TIMEOUT, phoneA.callController.uiState.value.endReason)
            assertFalse(phoneA.audioCapture.isCapturing)
            assertFalse(phoneC.audioCapture.isCapturing)
        } finally {
            phoneA.close()
            relayB.close()
            relayD.close()
            phoneC.close()
            rfcommNet.close()
        }
    }

    // ---- TEST D: Unstable Bluetooth Link (Packet Loss + Latency/Jitter) ----

    @Test
    fun testD_unstableNetworkWithPacketLossAndJitter_plcFecAndAdaptiveBitrateSustainCallWithoutCrash(): Unit = runBlocking {
        val rfcommNet = SimulatedRfcommNetwork(randomSeed = 1998L)
        val fastConfig = CallControllerConfig(telemetryIntervalMs = 200L)
        val phoneA = VirtualPhoneRig.create(
            rfcommNet,
            "AA:00:00:00:02:01",
            "Alice-Unstable",
            440.0,
            fastConfig,
            initialSettings = DialMeshSettings(
                displayName = "Alice-Unstable",
                audioQuality = com.dialmesh.storage.AudioQualityProfile.HIGH_VOICE_32K,
            ),
        )
        val phoneB = VirtualPhoneRig.create(
            rfcommNet,
            "BB:00:00:00:02:02",
            "Bob-Unstable",
            600.0,
            fastConfig,
            initialSettings = DialMeshSettings(
                displayName = "Bob-Unstable",
                audioQuality = com.dialmesh.storage.AudioQualityProfile.HIGH_VOICE_32K,
            ),
        )

        try {
            assertTrue(phoneA.btManager.connectToAddress(phoneB.btAddress).isSuccess)
            awaitCondition("Direct route ready") { phoneA.router.resolveRoute(phoneB.nodeId) != null }

            assertTrue(phoneA.callController.startOutgoingCall(phoneB.nodeId))
            awaitCondition("B rings") { phoneB.callController.uiState.value.phase == CallPhase.INCOMING_RINGING }
            assertTrue(phoneB.callController.acceptIncomingCall())
            awaitCondition("Call active at 32 kbps") {
                phoneA.callController.uiState.value.phase == CallPhase.ACTIVE_CALL &&
                    phoneB.callController.uiState.value.phase == CallPhase.ACTIVE_CALL
            }

            // Inject 18% random RFCOMM frame loss + 25ms base delay + 35ms jitter mid-call!
            rfcommNet.setLinkImpairment(
                phoneA.btAddress,
                phoneB.btAddress,
                SimulatedLinkImpairment(
                    baseDelayMs = 25L,
                    jitterMs = 35L,
                    frameDropProbability = 0.18,
                    reachable = true,
                ),
            )

            // Wait for audio frames + FEC/PLC concealment & AdaptiveBitrateController step-down below 32 kbps!
            awaitCondition("Call survives loss/jitter, triggers FEC/PLC, and adapts bitrate downward", timeoutMs = 8_000L) {
                val stateB = phoneB.callController.uiState.value
                val stateA = phoneA.callController.uiState.value
                val concealmentActive = (stateB.fecFramesRecovered + stateB.plcFramesSynthesized) >= 1L ||
                    (stateA.fecFramesRecovered + stateA.plcFramesSynthesized) >= 1L
                val bitrateAdapted = stateA.currentBitrateBps < 32_000 || stateB.currentBitrateBps < 32_000
                stateA.phase == CallPhase.ACTIVE_CALL &&
                    stateB.phase == CallPhase.ACTIVE_CALL &&
                    phoneB.nonSilentPlayoutFrames.get() >= 12 &&
                    concealmentActive &&
                    bitrateAdapted
            }

            // Restore clean RFCOMM link and hang up cleanly
            rfcommNet.setLinkImpairment(phoneA.btAddress, phoneB.btAddress, SimulatedLinkImpairment())
            phoneA.callController.hangUp()
            awaitCondition("Call ends cleanly") {
                phoneA.callController.uiState.value.phase == CallPhase.ENDED &&
                    phoneB.callController.uiState.value.phase == CallPhase.ENDED
            }
        } finally {
            phoneA.close()
            phoneB.close()
            rfcommNet.close()
        }
    }

    // ---- Virtual Phone Test Rig (Real Crypto, Real Routing, Real Relay, Real Codec, Simulated RFCOMM + Audio HAL) ----

    private class VirtualPhoneRig private constructor(
        val btAddress: String,
        val logger: InMemoryLogger,
        val diagnostics: DiagnosticsCollector,
        val settingsRepo: InMemorySettingsRepository,
        val securityManager: DialMeshSecurityManager,
        val btManager: BluetoothConnectionManager,
        val router: MeshRouter,
        val relayEngine: RelayEngine,
        val audioCapture: AudioCaptureEngine,
        val audioPlayback: AudioPlaybackEngine,
        val audioSession: AudioSessionManager,
        val modemPlayer: ModemSoundPlayer,
        val callController: CallController,
        val captureSessionsOpened: AtomicInteger,
        val nonSilentPlayoutFrames: AtomicLong,
    ) : Closeable {

        val nodeId: NodeId get() = securityManager.localNodeId

        override fun close() {
            runCatching { callController.close() }
            runCatching { relayEngine.close() }
            runCatching { router.close() }
            runCatching { btManager.close() }
            runCatching { audioCapture.close() }
            runCatching { audioPlayback.close() }
            runCatching { modemPlayer.close() }
            runCatching { securityManager.close() }
        }

        companion object {
            fun create(
                network: SimulatedRfcommNetwork,
                btAddress: String,
                displayName: String,
                toneFreqHz: Double,
                callConfig: CallControllerConfig = CallControllerConfig(telemetryIntervalMs = 250L),
                initialSettings: DialMeshSettings = DialMeshSettings(displayName = displayName),
            ): VirtualPhoneRig {
                val logger = InMemoryLogger()
                val diagnostics = DiagnosticsCollector(logger = logger)
                val settingsRepo = InMemorySettingsRepository(initialSettings)
                val keyBlobs = InMemoryKeyBlobStore()
                val peerStore = InMemoryTrustedPeerStore()
                val secMgr = DialMeshSecurityManager.create(
                    keyBlobStore = keyBlobs,
                    trustedPeerStore = peerStore,
                    logger = logger,
                    masterKeyWrapper = SoftwareMasterKeyWrapper(),
                )

                val transport = network.createTransport(address = btAddress, deviceName = displayName)
                val btMgr = BluetoothConnectionManager(
                    localNodeId = secMgr.localNodeId,
                    initialDisplayName = displayName,
                    transport = transport,
                    config = BluetoothConnectionConfig(
                        pingIntervalMs = 400L,
                        keepaliveIntervalMs = 1_500L,
                        readInactivityTimeoutMs = 8_000L,
                    ),
                    logger = logger,
                    diagnostics = diagnostics,
                )
                btMgr.startServer()

                val router = MeshRouter(
                    localNodeId = secMgr.localNodeId,
                    connectionManager = btMgr,
                    config = MeshRouterConfig(periodicAdvertisementIntervalMs = 600L),
                    logger = logger,
                    diagnostics = diagnostics,
                )

                val relay = RelayEngine(
                    localNodeId = secMgr.localNodeId,
                    settingsRepository = settingsRepo,
                    router = router,
                    connectionManager = btMgr,
                    logger = logger,
                    diagnostics = diagnostics,
                )

                val captureOpenedCount = AtomicInteger(0)
                val nonSilentPlayout = AtomicLong(0L)

                // Paced 20 ms synthetic sine-wave microphone HAL
                val captureFactory = PcmCaptureSessionFactory { requestedRate, _ ->
                    captureOpenedCount.incrementAndGet()
                    object : PcmCaptureSession {
                        private val closed = AtomicBoolean(false)
                        private var sampleIndex = 0L
                        override val negotiatedSampleRateHz: Int = requestedRate
                        override val effectsStatus = CaptureHardwareEffectsStatus(
                            acousticEchoCancelerActive = true,
                            noiseSuppressorActive = true,
                        )

                        override fun readSamples(buffer: ShortArray, offset: Int, length: Int): Int {
                            if (closed.get()) return 0
                            try {
                                Thread.sleep(20L)
                            } catch (_: InterruptedException) {
                                return 0
                            }
                            if (closed.get()) return 0
                            for (i in 0 until length) {
                                val phase = 2.0 * PI * toneFreqHz * (sampleIndex.toDouble() / requestedRate.toDouble())
                                buffer[offset + i] = (sin(phase) * 10_000.0).toInt().toShort()
                                sampleIndex++
                            }
                            return length
                        }

                        override fun close() {
                            closed.set(true)
                        }
                    }
                }

                // Paced 20 ms speaker/earpiece AudioTrack HAL counting decoded non-silent frames
                val voicePlaybackFactory = PcmPlaybackSessionFactory { rate, _ ->
                    object : PcmPlaybackSession {
                        private val closed = AtomicBoolean(false)
                        override val sampleRateHz: Int = rate

                        override fun writeSamples(buffer: ShortArray, offset: Int, length: Int): Int {
                            if (closed.get()) return 0
                            var hasEnergy = false
                            for (i in offset until (offset + length)) {
                                if (kotlin.math.abs(buffer[i].toInt()) > 50) {
                                    hasEnergy = true
                                    break
                                }
                            }
                            if (hasEnergy) {
                                nonSilentPlayout.incrementAndGet()
                            }
                            try {
                                Thread.sleep(20L)
                            } catch (_: InterruptedException) {
                                return 0
                            }
                            return if (closed.get()) 0 else length
                        }

                        override fun pause() = Unit
                        override fun resume() = Unit
                        override fun close() {
                            closed.set(true)
                        }
                    }
                }

                // Fast non-sleeping sink for 56K modem audio cues in headless JVM tests
                val modemPlaybackFactory = PcmPlaybackSessionFactory { rate, _ ->
                    object : PcmPlaybackSession {
                        override val sampleRateHz: Int = rate
                        override fun writeSamples(buffer: ShortArray, offset: Int, length: Int): Int = length
                        override fun pause() = Unit
                        override fun resume() = Unit
                        override fun close() = Unit
                    }
                }

                val fakeAudioPlatform = object : AudioPlatformAdapter {
                    private var selectedId = 1
                    override fun requestVoiceFocus(onFocusChange: (Int) -> Unit): Boolean = true
                    override fun abandonVoiceFocus() = Unit
                    override fun enterCommunicationMode() = Unit
                    override fun exitCommunicationMode() = Unit
                    override fun listAvailableEndpoints(): List<AudioDeviceEndpoint> = listOf(
                        AudioDeviceEndpoint(1, AudioRouteType.EARPIECE, "Earpiece"),
                        AudioDeviceEndpoint(2, AudioRouteType.SPEAKERPHONE, "Speaker"),
                    )
                    override fun selectCommunicationEndpoint(endpointId: Int): Boolean {
                        selectedId = endpointId
                        return true
                    }
                    override fun clearCommunicationEndpoint() = Unit
                    override fun registerDeviceHotplugListener(onDevicesUpdated: () -> Unit) = Unit
                    override fun unregisterDeviceHotplugListener() = Unit
                }

                val captureEngine = AudioCaptureEngine(captureFactory, logger)
                val playbackEngine = AudioPlaybackEngine(voicePlaybackFactory, logger)
                val sessionMgr = AudioSessionManager(fakeAudioPlatform, allowBluetoothAudioRouting = false, logger = logger)
                val modemPlayer = ModemSoundPlayer(playbackSessionFactory = modemPlaybackFactory, logger = logger)

                val controller = CallController(
                    connectionManager = btMgr,
                    meshRouter = router,
                    relayEngine = relay,
                    securityManager = secMgr,
                    settingsRepository = settingsRepo,
                    audioCaptureEngine = captureEngine,
                    audioPlaybackEngine = playbackEngine,
                    audioSessionManager = sessionMgr,
                    modemSoundPlayer = modemPlayer,
                    codecFactory = { cfg -> VoiceCodecFactory.createForTesting(cfg) },
                    recordAudioPermissionChecker = { true },
                    config = callConfig,
                    diagnostics = diagnostics,
                    logger = logger,
                )

                return VirtualPhoneRig(
                    btAddress = btAddress,
                    logger = logger,
                    diagnostics = diagnostics,
                    settingsRepo = settingsRepo,
                    securityManager = secMgr,
                    btManager = btMgr,
                    router = router,
                    relayEngine = relay,
                    audioCapture = captureEngine,
                    audioPlayback = playbackEngine,
                    audioSession = sessionMgr,
                    modemPlayer = modemPlayer,
                    callController = controller,
                    captureSessionsOpened = captureOpenedCount,
                    nonSilentPlayoutFrames = nonSilentPlayout,
                )
            }
        }
    }

    private fun awaitCondition(
        description: String,
        timeoutMs: Long = 6_000L,
        predicate: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(30L)
        }
        assertTrue("Timed out waiting for condition: $description", predicate())
    }
}
