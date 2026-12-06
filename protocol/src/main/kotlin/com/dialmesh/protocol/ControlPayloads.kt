package com.dialmesh.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encodeToString
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json

object Base64ByteArraySerializer : KSerializer<ByteArray> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("com.dialmesh.protocol.Base64ByteArray", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: ByteArray) {
        encoder.encodeString(Base64.getEncoder().encodeToString(value))
    }

    override fun deserialize(decoder: Decoder): ByteArray =
        Base64.getDecoder().decode(decoder.decodeString())
}

@Serializable
data class HelloPayload(
    val nodeId: NodeId,
    val displayName: String,
    val protocolVersion: Int = ProtocolConstants.PROTOCOL_VERSION.toInt(),
    val relayAvailable: Boolean = false,
    val activeConnections: Int = 0,
    val maxConnections: Int = 3,
    val capabilitiesBitmask: Int = 0,
    val timestampMs: Long,
)

@Serializable
enum class HandshakeStep {
    INIT,
    RESPONSE,
    CONFIRM,
}

@Serializable
data class HandshakePayload(
    val step: HandshakeStep,
    @Serializable(with = Base64ByteArraySerializer::class)
    val identitySigningPubKey: ByteArray,
    @Serializable(with = Base64ByteArraySerializer::class)
    val identityDhPubKey: ByteArray = ByteArray(0),
    @Serializable(with = Base64ByteArraySerializer::class)
    val ephemeralDhPubKey: ByteArray = ByteArray(0),
    @Serializable(with = Base64ByteArraySerializer::class)
    val nonce: ByteArray = ByteArray(0),
    @Serializable(with = Base64ByteArraySerializer::class)
    val signature: ByteArray = ByteArray(0),
    val timestampMs: Long,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HandshakePayload) return false
        return step == other.step &&
            timestampMs == other.timestampMs &&
            identitySigningPubKey.contentEquals(other.identitySigningPubKey) &&
            identityDhPubKey.contentEquals(other.identityDhPubKey) &&
            ephemeralDhPubKey.contentEquals(other.ephemeralDhPubKey) &&
            nonce.contentEquals(other.nonce) &&
            signature.contentEquals(other.signature)
    }

    override fun hashCode(): Int {
        var result = step.hashCode()
        result = 31 * result + identitySigningPubKey.contentHashCode()
        result = 31 * result + identityDhPubKey.contentHashCode()
        result = 31 * result + ephemeralDhPubKey.contentHashCode()
        result = 31 * result + nonce.contentHashCode()
        result = 31 * result + signature.contentHashCode()
        result = 31 * result + timestampMs.hashCode()
        return result
    }
}

@Serializable
data class PingPayload(
    val pingId: Long,
    val originTimestampNano: Long,
)

@Serializable
data class PongPayload(
    val pingId: Long,
    val originTimestampNano: Long,
    val echoedTimestampNano: Long,
)

@Serializable
data class CallRequestPayload(
    val callId: String,
    val callerDisplayName: String,
    val preferredSampleRateHz: Int = 16_000,
    val preferredBitrateBps: Int = 20_000,
    val timestampMs: Long,
)

@Serializable
data class CallAcceptPayload(
    val callId: String,
    val responderDisplayName: String,
    val negotiatedSampleRateHz: Int = 16_000,
    val negotiatedBitrateBps: Int = 20_000,
    val timestampMs: Long,
)

@Serializable
data class CallRejectPayload(
    val callId: String,
    val reason: String,
    val timestampMs: Long,
)

@Serializable
data class CallEndPayload(
    val callId: String,
    val reason: String,
    val durationMs: Long = 0L,
    val timestampMs: Long,
)

/**
 * Compact binary voice frame wrapper (`17` bytes fixed header + AEAD-encrypted Opus bytes)
 * to keep 20ms VoIP overhead minimal over Bluetooth Classic RFCOMM.
 */
class AudioFrameHeader(
    val frameSeq: Long,
    val codecRateHz: Int,
    val bitrateBps: Int,
    val flags: Byte = 0,
    encryptedOpusPayload: ByteArray,
) {
    val encryptedOpusPayload: ByteArray = encryptedOpusPayload.copyOf()

    fun encodeBinary(): ByteArray {
        require(frameSeq >= 0L) { "frameSeq must be non-negative" }
        require(codecRateHz > 0) { "codecRateHz must be positive" }
        require(bitrateBps >= 0) { "bitrateBps must be non-negative" }
        require(encryptedOpusPayload.size <= ProtocolConstants.MAX_PAYLOAD_BYTES - BINARY_HEADER_BYTES) {
            "Encrypted Opus payload too large (${encryptedOpusPayload.size} bytes)"
        }
        val buf = ByteBuffer.allocate(BINARY_HEADER_BYTES + encryptedOpusPayload.size)
            .order(ByteOrder.BIG_ENDIAN)
        buf.putLong(frameSeq)
        buf.putInt(codecRateHz)
        buf.putInt(bitrateBps)
        buf.put(flags)
        buf.put(encryptedOpusPayload)
        return buf.array()
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioFrameHeader) return false
        return frameSeq == other.frameSeq &&
            codecRateHz == other.codecRateHz &&
            bitrateBps == other.bitrateBps &&
            flags == other.flags &&
            encryptedOpusPayload.contentEquals(other.encryptedOpusPayload)
    }

    override fun hashCode(): Int {
        var result = frameSeq.hashCode()
        result = 31 * result + codecRateHz
        result = 31 * result + bitrateBps
        result = 31 * result + flags
        result = 31 * result + encryptedOpusPayload.contentHashCode()
        return result
    }

    companion object {
        const val BINARY_HEADER_BYTES: Int = 17
        const val FLAG_INBAND_FEC: Byte = 0x01

        fun decodeBinary(bytes: ByteArray): Result<AudioFrameHeader> = runCatching {
            if (bytes.size < BINARY_HEADER_BYTES) {
                throw ProtocolValidationException(
                    ProtocolValidationErrorCode.MALFORMED_PAYLOAD,
                    "AudioFrameHeader requires at least $BINARY_HEADER_BYTES bytes (got ${bytes.size})",
                )
            }
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            val seq = buf.long
            val rate = buf.int
            val bitrate = buf.int
            val flags = buf.get()
            if (seq < 0L || rate <= 0 || bitrate < 0) {
                throw ProtocolValidationException(
                    ProtocolValidationErrorCode.MALFORMED_PAYLOAD,
                    "Invalid AudioFrameHeader fields (seq=$seq, rate=$rate, bitrate=$bitrate)",
                )
            }
            val opusBytes = ByteArray(bytes.size - BINARY_HEADER_BYTES)
            buf.get(opusBytes)
            AudioFrameHeader(
                frameSeq = seq,
                codecRateHz = rate,
                bitrateBps = bitrate,
                flags = flags,
                encryptedOpusPayload = opusBytes,
            )
        }
    }
}

@Serializable
data class RouteEntryDto(
    val destinationNodeId: NodeId,
    val hopCount: Int,
    val estimatedRttMs: Double,
    val packetLossRatio: Double = 0.0,
    val relayAvailable: Boolean = true,
    val sequenceNumber: Long,
)

@Serializable
data class RouteAdvertisementPayload(
    val advertiserNodeId: NodeId,
    val advertisementSeq: Long,
    val relayAvailable: Boolean,
    val availableSlots: Int,
    val routes: List<RouteEntryDto>,
    val visitedNodes: List<NodeId> = emptyList(),
    val timestampMs: Long,
)

@Serializable
data class RouteRequestPayload(
    val requestId: Long,
    val originNodeId: NodeId,
    val targetNodeId: NodeId,
    val visitedNodes: List<NodeId>,
    val maxHops: Int = ProtocolConstants.DEFAULT_TTL_HOPS,
    val timestampMs: Long,
)

@Serializable
data class RouteResponsePayload(
    val requestId: Long,
    val targetNodeId: NodeId,
    val routePath: List<NodeId>,
    val estimatedRttMs: Double,
    val hopCount: Int,
    @Serializable(with = Base64ByteArraySerializer::class)
    val signature: ByteArray = ByteArray(0),
    val timestampMs: Long,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RouteResponsePayload) return false
        return requestId == other.requestId &&
            targetNodeId == other.targetNodeId &&
            routePath == other.routePath &&
            estimatedRttMs == other.estimatedRttMs &&
            hopCount == other.hopCount &&
            timestampMs == other.timestampMs &&
            signature.contentEquals(other.signature)
    }

    override fun hashCode(): Int {
        var result = requestId.hashCode()
        result = 31 * result + targetNodeId.hashCode()
        result = 31 * result + routePath.hashCode()
        result = 31 * result + estimatedRttMs.hashCode()
        result = 31 * result + hopCount
        result = 31 * result + signature.contentHashCode()
        result = 31 * result + timestampMs.hashCode()
        return result
    }
}

@Serializable
data class RelayStatusPayload(
    val relayEnabled: Boolean,
    val activeRelayedSessions: Int,
    val connectedPeersCount: Int,
    val maxPeers: Int,
    val batteryPercent: Int,
    val timestampMs: Long = 0L,
)

@Serializable
data class ErrorPayload(
    val code: Int,
    val reason: String,
    val relatedPacketType: Byte? = null,
    val timestampMs: Long = 0L,
)

object ControlPayloadCodec {
    @PublishedApi
    internal val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    inline fun <reified T> encode(payload: T): ByteArray {
        val bytes = json.encodeToString(payload).toByteArray(Charsets.UTF_8)
        if (bytes.size > ProtocolConstants.MAX_PAYLOAD_BYTES) {
            throw ProtocolValidationException(
                ProtocolValidationErrorCode.PAYLOAD_TOO_LARGE,
                "Serialized control payload (${bytes.size}B) exceeds MAX_PAYLOAD_BYTES",
            )
        }
        return bytes
    }

    inline fun <reified T> decode(bytes: ByteArray): Result<T> = runCatching {
        if (bytes.size > ProtocolConstants.MAX_PAYLOAD_BYTES) {
            throw ProtocolValidationException(
                ProtocolValidationErrorCode.PAYLOAD_TOO_LARGE,
                "Control payload (${bytes.size}B) exceeds MAX_PAYLOAD_BYTES",
            )
        }
        try {
            json.decodeFromString<T>(bytes.toString(Charsets.UTF_8))
        } catch (e: Exception) {
            throw ProtocolValidationException(
                ProtocolValidationErrorCode.MALFORMED_PAYLOAD,
                "Malformed control payload for ${T::class.simpleName}: ${e.message}",
                e,
            )
        }
    }
}
