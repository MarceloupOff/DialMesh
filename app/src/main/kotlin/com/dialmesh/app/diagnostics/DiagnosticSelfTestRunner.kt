package com.dialmesh.app.diagnostics

import com.dialmesh.app.di.DialMeshContainer
import com.dialmesh.bluetooth.AdapterRadioState
import com.dialmesh.bluetooth.BluetoothTechnology
import com.dialmesh.codec.OpusConfig
import com.dialmesh.codec.VoiceCodecFactory
import com.dialmesh.protocol.DeduplicationCache
import com.dialmesh.protocol.HopGuard
import com.dialmesh.protocol.NodeId
import com.dialmesh.protocol.PacketType
import com.dialmesh.security.CryptoPrimitives
import com.dialmesh.security.ReplayCheckResult
import com.dialmesh.security.ReplayWindow
import kotlin.math.PI
import kotlin.math.sin

enum class DiagnosticTestStatus(val frenchLabel: String) {
    PASSED("Réussi"),
    FAILED("Échoué"),
    NOT_TESTED("Non testé"),
    UNSUPPORTED("Non pris en charge"),
}

enum class DiagnosticTestType(
    val frenchTitle: String,
    val description: String,
) {
    BLUETOOTH_AVAILABILITY("Disponibilité Bluetooth", "Inspecte la radio Classic/BLE, le matériel et les permissions."),
    DISCOVERY("Test de découverte", "Démarre puis arrête immédiatement un scan réel Classic/BLE."),
    TRANSPORT("Test de transport", "Vérifie RFCOMM, BLE Advertising/GATT et le moteur de sélection."),
    CONNECTION("Test de connexion", "Évalue les sessions RFCOMM réellement confirmées (HELLO)."),
    LOCAL_AUDIO("Test audio local", "Exécute un cycle réel d'encodage/décodage Opus 20 ms et vérifie les sorties."),
    CRYPTOGRAPHY("Test de chiffrement E2EE", "Vérifie Ed25519, X25519, HKDF, ChaCha20-Poly1305 et anti-rejeu."),
    ROUTING("Test de routage Mesh", "Vérifie la table Mesh active, la prévention de boucles et la déduplication."),
}

data class DiagnosticTestResult(
    val type: DiagnosticTestType,
    val status: DiagnosticTestStatus,
    val summary: String,
    val durationMs: Long = 0L,
    val executedAtMs: Long = 0L,
)

/**
 * Executes genuine local diagnostic self-tests against the live [DialMeshContainer].
 *
 * STRICT HONESTY RULE:
 * Never reports [DiagnosticTestStatus.PASSED] unless the underlying check genuinely executed and
 * succeeded. Zero fabricated radio links or simulated successes.
 */
class DiagnosticSelfTestRunner(
    private val container: DialMeshContainer,
    private val recordAudioGrantedProvider: () -> Boolean,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    fun runSingle(type: DiagnosticTestType): DiagnosticTestResult {
        val start = clockMs()
        val (status, summary) = try {
            when (type) {
                DiagnosticTestType.BLUETOOTH_AVAILABILITY -> testBluetoothAvailability()
                DiagnosticTestType.DISCOVERY -> testDiscovery()
                DiagnosticTestType.TRANSPORT -> testTransport()
                DiagnosticTestType.CONNECTION -> testConnection()
                DiagnosticTestType.LOCAL_AUDIO -> testLocalAudio()
                DiagnosticTestType.CRYPTOGRAPHY -> testCryptography()
                DiagnosticTestType.ROUTING -> testRouting()
            }
        } catch (t: Throwable) {
            DiagnosticTestStatus.FAILED to "Exception : ${t.message ?: t.javaClass.simpleName}"
        }
        val end = clockMs()
        return DiagnosticTestResult(
            type = type,
            status = status,
            summary = summary,
            durationMs = (end - start).coerceAtLeast(0L),
            executedAtMs = end,
        )
    }

    fun runAll(): Map<DiagnosticTestType, DiagnosticTestResult> {
        val out = linkedMapOf<DiagnosticTestType, DiagnosticTestResult>()
        for (type in DiagnosticTestType.entries) {
            out[type] = runSingle(type)
        }
        return out
    }

    private fun testBluetoothAvailability(): Pair<DiagnosticTestStatus, String> {
        val snap = container.transportManager.refreshHardwareAndSnapshot()
        val hw = snap.hardwareProfile
        if (!hw.isClassicSupported && !hw.isBleSupported) {
            return DiagnosticTestStatus.UNSUPPORTED to "Aucun adaptateur Bluetooth détecté sur cet appareil."
        }
        if (!container.permissionChecker.hasConnectPermission() || !container.permissionChecker.hasScanPermission()) {
            return DiagnosticTestStatus.FAILED to "Permissions BLUETOOTH_SCAN / CONNECT manquantes."
        }
        if (hw.adapterState != AdapterRadioState.ON) {
            return DiagnosticTestStatus.FAILED to "Radio Bluetooth actuellement désactivée (${hw.adapterState.name})."
        }
        val modeDesc = when {
            hw.isClassicSupported && hw.isBleSupported -> "Dual Mode (Classic + BLE)"
            hw.isClassicSupported -> "Bluetooth Classic uniquement"
            else -> "BLE uniquement (voix RFCOMM indisponible)"
        }
        return DiagnosticTestStatus.PASSED to "Radio ON • $modeDesc • LE Audio : ${if (hw.isLeAudioSupported) "Oui" else "Non"}."
    }

    private fun testDiscovery(): Pair<DiagnosticTestStatus, String> {
        val hw = container.transportManager.refreshHardwareAndSnapshot().hardwareProfile
        if (!hw.isClassicSupported && !hw.isBleSupported) {
            return DiagnosticTestStatus.UNSUPPORTED to "Découverte Bluetooth non prise en charge."
        }
        if (!container.permissionChecker.hasScanPermission()) {
            return DiagnosticTestStatus.FAILED to "Permission BLUETOOTH_SCAN manquante."
        }
        if (hw.adapterState != AdapterRadioState.ON) {
            return DiagnosticTestStatus.FAILED to "Radio Bluetooth désactivée — impossible de scanner."
        }
        val started = container.transportManager.startSmartDiscovery()
        if (started) {
            container.transportManager.stopAllDiscovery()
            val knownCount = container.connectionManager.state.value.discoveredDevices.size +
                container.connectionManager.state.value.bondedDevices.size
            return DiagnosticTestStatus.PASSED to "Scan Classic/BLE démarré puis stoppé proprement ($knownCount appareil(s) connu(s))."
        }
        return DiagnosticTestStatus.FAILED to "Le système Android a refusé le démarrage du scan Bluetooth."
    }

    private fun testTransport(): Pair<DiagnosticTestStatus, String> {
        val tm = container.transportManager.refreshHardwareAndSnapshot()
        val hw = tm.hardwareProfile
        if (!hw.isClassicSupported) {
            return DiagnosticTestStatus.UNSUPPORTED to "Bluetooth Classic RFCOMM non pris en charge par le matériel."
        }
        if (hw.adapterState != AdapterRadioState.ON) {
            return DiagnosticTestStatus.FAILED to "Radio Bluetooth éteinte — serveur RFCOMM inactif."
        }
        val rfcommListening = container.connectionManager.state.value.isListeningServer
        val gattRunning = container.transportManager.bleGattTransport.isServerRunning.value
        val bleAdv = container.transportManager.bleAdvertisingTransport.isAdvertising.value
        val rfcommStatus = hw.statusOf(BluetoothTechnology.RFCOMM)
        return if (rfcommListening || tm.activeVoiceLinkCount > 0) {
            DiagnosticTestStatus.PASSED to "RFCOMM ${rfcommStatus.frenchLabel} (serveur actif) • GATT Server=${if (gattRunning) "ON" else "OFF"} • BLE Adv=${if (bleAdv) "ON" else "OFF"}."
        } else {
            DiagnosticTestStatus.FAILED to "Serveur RFCOMM non démarré (vérifiez BLUETOOTH_CONNECT et la radio)."
        }
    }

    private fun testConnection(): Pair<DiagnosticTestStatus, String> {
        val peers = container.connectionManager.state.value.connectedPeers.values
        if (peers.isEmpty()) {
            return DiagnosticTestStatus.NOT_TESTED to "Aucun appareil RFCOMM connecté actuellement. Connectez un pair physique pour mesurer la liaison."
        }
        val avgRtt = peers.map { it.rttMs }.average()
        val maxLossPct = peers.maxOf { it.packetLossRatio * 100.0 }
        return DiagnosticTestStatus.PASSED to "${peers.size} session(s) RFCOMM confirmée(s) • RTT moyen ${avgRtt.toInt()} ms • perte max ${"%.1f".format(maxLossPct)} %."
    }

    private fun testLocalAudio(): Pair<DiagnosticTestStatus, String> {
        val config = OpusConfig.balanced20k()
        val pcmIn = ShortArray(config.samplesPerChannel) { idx ->
            (sin(2.0 * PI * 440.0 * idx / config.sampleRateHz) * 12_000.0).toInt().toShort()
        }
        val encodedSize: Int
        val decodedSamples: Int
        val backendName: String

        VoiceCodecFactory.create(config, allowJvmFallbackForTests = true).use { codec ->
            backendName = codec.javaClass.simpleName
            val encoded = codec.encode(pcmIn)
            encodedSize = encoded.size
            val decoded = codec.decode(encoded)
            decodedSamples = decoded.size
        }

        if (encodedSize <= 0 || decodedSamples != config.samplesPerChannel) {
            return DiagnosticTestStatus.FAILED to "Échec du cycle encode/decode ($backendName : $encodedSize B / $decodedSamples éch.)."
        }
        val micPerm = if (recordAudioGrantedProvider()) "micro autorisé" else "micro à autoriser lors d'un appel"
        val routes = container.audioSessionManager.state.value.availableRoutes.joinToString(", ") { it.frenchLabel }
        return DiagnosticTestStatus.PASSED to "$backendName OK (640 B → $encodedSize B / 20 ms) • $micPerm • sorties : $routes."
    }

    private fun testCryptography(): Pair<DiagnosticTestStatus, String> {
        val ed = CryptoPrimitives.generateEd25519KeyPair()
        val aliceDh = CryptoPrimitives.generateX25519KeyPair()
        val bobDh = CryptoPrimitives.generateX25519KeyPair()
        var sharedA: ByteArray? = null
        var sharedB: ByteArray? = null
        var key: ByteArray? = null
        return try {
            val msg = "DialMesh-3.0-SelfTest".toByteArray()
            val sig = CryptoPrimitives.ed25519Sign(ed.privateKeySeed, msg)
            val sigOk = CryptoPrimitives.ed25519Verify(ed.publicKeyBytes, msg, sig)
            val badSigRejected = !CryptoPrimitives.ed25519Verify(ed.publicKeyBytes, "tampered".toByteArray(), sig)

            sharedA = CryptoPrimitives.x25519SharedSecret(aliceDh.privateKeyBytes, bobDh.publicKeyBytes)
            sharedB = CryptoPrimitives.x25519SharedSecret(bobDh.privateKeyBytes, aliceDh.publicKeyBytes)
            val dhMatch = CryptoPrimitives.constantTimeEquals(sharedA, sharedB)

            key = CryptoPrimitives.hkdfSha256(sharedA, salt = null, info = "DialMesh-v3-Diag".toByteArray())
            val nonce = CryptoPrimitives.buildDeterministicNonce96(epoch = 0, packetSequence = 1L)
            val aad = "AAD-CHECK".toByteArray()
            val ct = CryptoPrimitives.aeadEncrypt(key, nonce, msg, aad)
            val pt = CryptoPrimitives.aeadDecrypt(key, nonce, ct, aad)
            val aeadOk = pt.contentEquals(msg)

            val tamperedCt = ct.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() }
            val tamperRejected = runCatching { CryptoPrimitives.aeadDecrypt(key, nonce, tamperedCt, aad) }.isFailure

            val replay = ReplayWindow()
            val replayOk = replay.canAccept(1L) == ReplayCheckResult.Acceptable && run {
                replay.commitVerified(1L)
                replay.canAccept(1L) is ReplayCheckResult.DuplicateReplay
            }

            if (sigOk && badSigRejected && dhMatch && aeadOk && tamperRejected && replayOk) {
                DiagnosticTestStatus.PASSED to "Ed25519 + X25519 + HKDF-SHA256 + ChaCha20-Poly1305 (rejet altération) + ReplayWindow vérifiés."
            } else {
                DiagnosticTestStatus.FAILED to "Une vérification cryptographique a échoué (sig=$sigOk, dh=$dhMatch, aead=$aeadOk, replay=$replayOk)."
            }
        } finally {
            ed.destroy()
            aliceDh.destroy()
            bobDh.destroy()
            CryptoPrimitives.zeroize(sharedA, sharedB, key)
        }
    }

    private fun testRouting(): Pair<DiagnosticTestStatus, String> {
        val nodeA = NodeId.random()
        val nodeB = NodeId.random()
        val nodeC = NodeId.random()
        val loopRejected = !HopGuard.isLoopFreePath(visitedNodes = listOf(nodeB, nodeA), localNodeId = nodeA)
        val validAccepted = HopGuard.isLoopFreePath(visitedNodes = listOf(nodeB, nodeC), localNodeId = nodeA)

        val dedup = DeduplicationCache(maxSize = 32, ttlMs = 10_000L)
        val firstNew = dedup.markSeenIfNew(nodeA, PacketType.AUDIO, 42L)
        val secondDup = !dedup.markSeenIfNew(nodeA, PacketType.AUDIO, 42L)

        val table = container.meshRouter.routingTable.value
        return if (loopRejected && validAccepted && firstNew && secondDup) {
            DiagnosticTestStatus.PASSED to "HopGuard (anti-boucle) & DeduplicationCache OK • ${table.directNeighbors.size} voisin(s) direct(s), ${table.activeRoutes.size} route(s) active(s)."
        } else {
            DiagnosticTestStatus.FAILED to "Échec de vérification du garde anti-boucle ou de la déduplication."
        }
    }
}
