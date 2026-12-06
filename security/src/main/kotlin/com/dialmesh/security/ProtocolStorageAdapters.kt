package com.dialmesh.security

import com.dialmesh.diagnostics.DialMeshLogger
import com.dialmesh.diagnostics.NoOpLogger
import com.dialmesh.protocol.AudioFrameHeader
import com.dialmesh.protocol.ControlPayloadCodec
import com.dialmesh.protocol.NodeId
import com.dialmesh.protocol.PacketFlags
import com.dialmesh.protocol.PacketHeader
import com.dialmesh.protocol.PacketType
import com.dialmesh.protocol.ProtocolConstants
import com.dialmesh.protocol.SessionId
import com.dialmesh.protocol.WirePacket
import com.dialmesh.storage.KeyBlobStore
import com.dialmesh.storage.LocalNodeMetadata
import com.dialmesh.storage.PrivacyAuthPolicy
import com.dialmesh.storage.TrustedPeerRecord
import com.dialmesh.storage.TrustedPeerStore
import java.util.Base64
import kotlin.experimental.or
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** Maps `:storage`'s [PrivacyAuthPolicy] directly to `:security`'s [PeerTrustPolicy]. */
fun PrivacyAuthPolicy.toPeerTrustPolicy(): PeerTrustPolicy = when (this) {
    PrivacyAuthPolicy.TOFU_TRUST_ON_FIRST_USE -> PeerTrustPolicy.TOFU_TRUST_ON_FIRST_USE
    PrivacyAuthPolicy.STRICT_VERIFIED_ONLY -> PeerTrustPolicy.STRICT_VERIFIED_ONLY
}

/** Returns the `:protocol` [NodeId] corresponding to this [LocalIdentity]. */
val LocalIdentity.nodeId: NodeId
    get() = NodeId(nodeIdBytes)

/** Converts a `:protocol` [PacketHeader] into `:security` [PacketAadContext]. */
fun PacketHeader.toAadContext(): PacketAadContext = PacketAadContext(
    protocolVersion = version,
    packetTypeCode = type.wireCode,
    sessionIdBytes = sessionId.bytes,
    originNodeIdBytes = origin.bytes,
    destinationNodeIdBytes = destination.bytes,
    sequenceNumber = sequenceNumber,
)

/**
 * Adapter bridging `:storage`'s suspend [KeyBlobStore] with [EncryptedBlobPersistence]
 * so [IdentityKeyManager] can encrypt/unwrap private identity keys via `AndroidKeyStore`
 * and persist the encrypted ciphertext in [KeyBlobStore].
 */
class KeyBlobStorePersistenceAdapter(
    private val keyBlobStore: KeyBlobStore,
) : EncryptedBlobPersistence {
    override fun read(key: String): ByteArray? = runBlocking {
        keyBlobStore.readBlob(key)
    }

    override fun write(key: String, bytes: ByteArray) {
        runBlocking {
            keyBlobStore.writeBlob(key, bytes)
        }
    }

    override fun delete(key: String) {
        runBlocking {
            keyBlobStore.deleteBlob(key)
        }
    }
}

/**
 * Adapter bridging `:storage`'s [TrustedPeerStore] with [PeerPinningRepository].
 * Reads directly from `trustedPeerStore.peers.value` (lock-free reactive snapshot) and writes
 * updates through to `TrustedPeerStore` so UI screens and storage stay in real-time sync!
 */
class TrustedPeerStorePinningAdapter(
    private val trustedPeerStore: TrustedPeerStore,
    private val persistScope: CoroutineScope? = null,
    private val logger: DialMeshLogger = NoOpLogger,
) : PeerPinningRepository {

    override fun findByNodeIdHex(nodeIdHex: String): PinnedPeerKey? {
        val record = trustedPeerStore.peers.value[nodeIdHex.trim().lowercase()] ?: return null
        return record.toPinnedPeerKeyOrNull()
    }

    override fun findByBluetoothAddress(bluetoothAddress: String): PinnedPeerKey? {
        val norm = bluetoothAddress.trim().uppercase()
        val match = trustedPeerStore.peers.value.values.firstOrNull {
            it.bluetoothAddress?.trim()?.uppercase() == norm
        } ?: return null
        return match.toPinnedPeerKeyOrNull()
    }

    override fun upsert(record: PinnedPeerKey) {
        val storageRecord = record.toTrustedPeerRecord()
        if (persistScope != null) {
            persistScope.launch {
                runCatching { trustedPeerStore.upsertPeer(storageRecord) }
                    .onFailure { logger.e(TAG, "Failed persisting pinned peer ${record.nodeIdHex.take(8)}", it) }
            }
        } else {
            runBlocking {
                trustedPeerStore.upsertPeer(storageRecord)
            }
        }
    }

    override fun remove(nodeIdHex: String) {
        if (persistScope != null) {
            persistScope.launch {
                runCatching { trustedPeerStore.removePeer(nodeIdHex) }
            }
        } else {
            runBlocking {
                trustedPeerStore.removePeer(nodeIdHex)
            }
        }
    }

    override fun listAll(): List<PinnedPeerKey> =
        trustedPeerStore.peers.value.values.mapNotNull { it.toPinnedPeerKeyOrNull() }

    private fun TrustedPeerRecord.toPinnedPeerKeyOrNull(): PinnedPeerKey? = try {
        val signBytes = Base64.getDecoder().decode(signingPublicKeyBase64)
        val dhBytes = if (dhPublicKeyBase64.isNotBlank()) {
            Base64.getDecoder().decode(dhPublicKeyBase64)
        } else {
            ByteArray(CryptoPrimitives.X25519_PUBLIC_KEY_BYTES)
        }
        if (signBytes.size != CryptoPrimitives.ED25519_PUBLIC_KEY_BYTES) {
            null
        } else {
            PinnedPeerKey(
                nodeIdHex = nodeIdHex.lowercase(),
                displayName = displayName,
                signingPublicKeyBytes = signBytes,
                staticDhPublicKeyBytes = dhBytes,
                safetyFingerprint = safetyFingerprint,
                verifiedByUser = verifiedByUser,
                firstSeenEpochMs = firstSeenEpochMs,
                lastSeenEpochMs = lastSeenEpochMs,
                bluetoothAddress = bluetoothAddress,
            )
        }
    } catch (_: Exception) {
        null
    }

    private fun PinnedPeerKey.toTrustedPeerRecord(): TrustedPeerRecord = TrustedPeerRecord(
        nodeIdHex = nodeIdHex.lowercase(),
        displayName = displayName,
        signingPublicKeyBase64 = Base64.getEncoder().encodeToString(signingPublicKeyBytes),
        dhPublicKeyBase64 = Base64.getEncoder().encodeToString(staticDhPublicKeyBytes),
        safetyFingerprint = safetyFingerprint,
        verifiedByUser = verifiedByUser,
        firstSeenEpochMs = firstSeenEpochMs,
        lastSeenEpochMs = lastSeenEpochMs,
        bluetoothAddress = bluetoothAddress,
    )

    companion object {
        private const val TAG = "TrustedPeerAdapter"
    }
}

/**
 * High-level E2EE WirePacket helpers on [E2eeSessionCipher] for `:call` and `:app` modules:
 * - Encrypts/decrypts end-to-end `AUDIO` frames (`AudioFrameHeader` + Opus bytes) and call control signaling
 *   (`CALL_REQUEST`, `CALL_ACCEPT`, `CALL_REJECT`, `CALL_END`, etc.) across direct or multi-hop relay paths!
 */
fun E2eeSessionCipher.encryptWirePacket(
    type: PacketType,
    plaintextPayload: ByteArray,
    ttl: Int = ProtocolConstants.DEFAULT_TTL_HOPS,
    extraFlags: Byte = PacketFlags.NONE,
): WirePacket {
    val encryptedOut = encryptNextPacket(
        protocolVersion = ProtocolConstants.PROTOCOL_VERSION,
        packetTypeCode = type.wireCode,
        plaintext = plaintextPayload,
    )
    return WirePacket.create(
        type = type,
        origin = NodeId(localNodeIdBytes),
        destination = NodeId(peerNodeIdBytes),
        sequenceNumber = encryptedOut.sequenceNumber,
        payload = encryptedOut.encryptedPayload,
        sessionId = SessionId(sessionIdBytes),
        ttl = ttl,
        flags = extraFlags or PacketFlags.ENCRYPTED,
        version = ProtocolConstants.PROTOCOL_VERSION,
    )
}

/**
 * Decrypts and authenticates an incoming `WirePacket` (verifying `PacketFlags.ENCRYPTED`,
 * `PacketHeader.toAadContext()`, anti-replay window, and AEAD tag).
 * Note: Hop-mutable fields (`ttl` and `PacketFlags.RELAYED`) are NOT part of AAD, so multi-hop
 * relays can forward the `WirePacket` via `packet.withRelayedHop(newTtl)` while any relay tampering
 * with `origin`, `destination`, `sessionId`, `type`, `sequenceNumber`, or `payload` is immediately rejected!
 */
fun E2eeSessionCipher.decryptWirePacket(packet: WirePacket): ByteArray {
    if (!packet.header.isEncrypted) {
        throw SecurityException("Rejected unencrypted WirePacket for E2EE session (type=${packet.header.type})")
    }
    return decryptPacket(
        aadContext = packet.header.toAadContext(),
        encryptedPayload = packet.payload,
    )
}

/** Encrypts a typed control signaling payload (e.g. `CallRequestPayload`, `CallAcceptPayload`, `CallEndPayload`) into an E2EE `WirePacket`. */
inline fun <reified T> E2eeSessionCipher.encryptControlPacket(
    type: PacketType,
    controlPayload: T,
    ttl: Int = ProtocolConstants.DEFAULT_TTL_HOPS,
): WirePacket {
    val encodedJson = ControlPayloadCodec.encode(controlPayload)
    return encryptWirePacket(
        type = type,
        plaintextPayload = encodedJson,
        ttl = ttl,
    )
}

/** Decrypts and decodes an E2EE control signaling `WirePacket` into typed payload [T]. */
inline fun <reified T> E2eeSessionCipher.decryptControlPacket(
    packet: WirePacket,
    expectedType: PacketType? = null,
): T {
    if (expectedType != null && packet.header.type != expectedType) {
        throw SecurityException("Unexpected E2EE control packet type ${packet.header.type} (expected $expectedType)")
    }
    val plaintext = decryptWirePacket(packet)
    return ControlPayloadCodec.decode<T>(plaintext).getOrElse { e ->
        throw SecurityException("Failed decoding authenticated control payload: ${e.message}", e)
    }
}

/**
 * Encrypts a 20 ms Opus voice frame into an E2EE `PacketType.AUDIO` `WirePacket`
 * (entire `AudioFrameHeader` + Opus frame is AEAD-encrypted end-to-end so relays cannot even inspect codec metadata or Opus bytes).
 */
fun E2eeSessionCipher.encryptVoiceFramePacket(
    frameSeq: Long,
    codecRateHz: Int,
    bitrateBps: Int,
    opusFrameBytes: ByteArray,
    audioFlags: Byte = 0,
    ttl: Int = ProtocolConstants.DEFAULT_TTL_HOPS,
): WirePacket {
    val clearAudioFrame = AudioFrameHeader(
        frameSeq = frameSeq,
        codecRateHz = codecRateHz,
        bitrateBps = bitrateBps,
        flags = audioFlags,
        encryptedOpusPayload = opusFrameBytes,
    ).encodeBinary()
    return encryptWirePacket(
        type = PacketType.AUDIO,
        plaintextPayload = clearAudioFrame,
        ttl = ttl,
    )
}

/**
 * Decrypts and authenticates an incoming `PacketType.AUDIO` `WirePacket`, returning the verified [AudioFrameHeader]
 * whose `encryptedOpusPayload` contains the decrypted raw Opus frame ready for `:codec`!
 */
fun E2eeSessionCipher.decryptVoiceFramePacket(packet: WirePacket): AudioFrameHeader {
    if (packet.header.type != PacketType.AUDIO) {
        throw SecurityException("Expected PacketType.AUDIO, got ${packet.header.type}")
    }
    val decryptedBytes = decryptWirePacket(packet)
    return AudioFrameHeader.decodeBinary(decryptedBytes).getOrElse { e ->
        throw SecurityException("Malformed decrypted AudioFrameHeader: ${e.message}", e)
    }
}

/**
 * Facade wiring together `IdentityKeyManager`, `TrustedPeerStore`, `PeerTrustVerifier`,
 * `HandshakeRateLimiter`, and `AuthenticatedHandshakeCoordinator` for `:call` and `:app`.
 */
class DialMeshSecurityManager(
    val identityKeyManager: IdentityKeyManager,
    val trustedPeerStore: TrustedPeerStore,
    val logger: DialMeshLogger = NoOpLogger,
    val rateLimiter: HandshakeRateLimiter = HandshakeRateLimiter(),
    cipherSuite: CryptoPrimitives.AeadCipherSuite = CryptoPrimitives.AeadCipherSuite.CHACHA20_POLY1305,
    autoRekeyIntervalPackets: Long = E2eeSessionCipher.DEFAULT_REKEY_INTERVAL_PACKETS,
    clockMs: () -> Long = { System.currentTimeMillis() },
) : AutoCloseable {

    val localIdentity: LocalIdentity = identityKeyManager.getOrCreateIdentity()

    val localNodeId: NodeId
        get() = localIdentity.nodeId

    val trustVerifier: PeerTrustVerifier = PeerTrustVerifier(
        repository = TrustedPeerStorePinningAdapter(
            trustedPeerStore = trustedPeerStore,
            persistScope = null,
            logger = logger,
        ),
        clockMs = clockMs,
    )

    val handshakeCoordinator: AuthenticatedHandshakeCoordinator = AuthenticatedHandshakeCoordinator(
        localIdentity = localIdentity,
        trustVerifier = trustVerifier,
        rateLimiter = rateLimiter,
        cipherSuite = cipherSuite,
        autoRekeyIntervalPackets = autoRekeyIntervalPackets,
        clockMs = clockMs,
    )

    /** Publishes public local identity metadata (`NodeId`, `Ed25519` pubkey, `X25519` pubkey) to [TrustedPeerStore]. */
    suspend fun syncLocalMetadataToStore(clockMs: Long = System.currentTimeMillis()) {
        val existing = trustedPeerStore.getLocalMetadata()
        if (existing == null || existing.nodeIdHex != localIdentity.nodeIdHex) {
            trustedPeerStore.saveLocalMetadata(
                LocalNodeMetadata(
                    nodeIdHex = localIdentity.nodeIdHex,
                    signingPublicKeyBase64 = localIdentity.signingPublicKeyBase64,
                    dhPublicKeyBase64 = localIdentity.staticDhPublicKeyBase64,
                    createdAtEpochMs = clockMs,
                ),
            )
        }
    }

    /** Computes the human-verifiable [SafetyNumber] with a peer's Ed25519 public key. */
    fun computeSafetyNumber(peerSigningPublicKeyBytes: ByteArray): SafetyNumber =
        SafetyNumber.compute(localIdentity.signingPublicKeyBytes, peerSigningPublicKeyBytes)

    override fun close() {
        handshakeCoordinator.close()
    }

    companion object {
        private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun create(
            keyBlobStore: KeyBlobStore,
            trustedPeerStore: TrustedPeerStore,
            logger: DialMeshLogger = NoOpLogger,
            masterKeyWrapper: MasterKeyWrapper = IdentityKeyManager.defaultMasterKeyWrapper(),
        ): DialMeshSecurityManager {
            val idManager = IdentityKeyManager(
                persistence = KeyBlobStorePersistenceAdapter(keyBlobStore),
                masterKeyWrapper = masterKeyWrapper,
            )
            return DialMeshSecurityManager(
                identityKeyManager = idManager,
                trustedPeerStore = trustedPeerStore,
                logger = logger,
            )
        }
    }
}
