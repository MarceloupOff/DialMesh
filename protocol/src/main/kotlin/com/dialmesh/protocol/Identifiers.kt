package com.dialmesh.protocol

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

@Serializable(with = NodeIdHexSerializer::class)
class NodeId(bytes: ByteArray) : Comparable<NodeId> {
    val bytes: ByteArray = bytes.copyOf()

    init {
        require(this.bytes.size == ProtocolConstants.NODE_ID_BYTES) {
            "NodeId must be exactly ${ProtocolConstants.NODE_ID_BYTES} bytes (got ${this.bytes.size})"
        }
    }

    val isBroadcast: Boolean
        get() = bytes.all { it == 0xFF.toByte() }

    val isZero: Boolean
        get() = bytes.all { it == 0x00.toByte() }

    fun toByteArray(): ByteArray = bytes.copyOf()

    fun toHex(): String = bytesToLowerHex(bytes)

    fun shortId(): String = toHex().substring(0, 8).uppercase(Locale.ROOT)

    fun formattedShortId(): String {
        val s = shortId()
        return "${s.substring(0, 4)}-${s.substring(4, 8)}"
    }

    override fun compareTo(other: NodeId): Int {
        for (i in 0 until ProtocolConstants.NODE_ID_BYTES) {
            val a = bytes[i].toInt() and 0xFF
            val b = other.bytes[i].toInt() and 0xFF
            if (a != b) return a.compareTo(b)
        }
        return 0
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is NodeId && bytes.contentEquals(other.bytes))

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun toString(): String = shortId()

    companion object {
        private val secureRandom = SecureRandom()

        val BROADCAST: NodeId = NodeId(ByteArray(ProtocolConstants.NODE_ID_BYTES) { 0xFF.toByte() })
        val ZERO: NodeId = NodeId(ByteArray(ProtocolConstants.NODE_ID_BYTES) { 0x00.toByte() })

        fun fromHex(hex: String): NodeId {
            val cleaned = hex.trim().replace(":", "").replace("-", "")
            require(cleaned.length == ProtocolConstants.NODE_ID_BYTES * 2) {
                "NodeId hex must be ${ProtocolConstants.NODE_ID_BYTES * 2} hex characters"
            }
            return NodeId(hexToBytes(cleaned))
        }

        /**
         * Derives deterministic 128-bit NodeId from the first 16 bytes of SHA-256(identitySigningPublicKey).
         */
        fun fromPublicKeyBytes(publicKeyBytes: ByteArray): NodeId {
            require(publicKeyBytes.isNotEmpty()) { "Public key bytes must not be empty" }
            val digest = MessageDigest.getInstance("SHA-256").digest(publicKeyBytes)
            return NodeId(digest.copyOfRange(0, ProtocolConstants.NODE_ID_BYTES))
        }

        fun random(): NodeId {
            val buf = ByteArray(ProtocolConstants.NODE_ID_BYTES)
            do {
                secureRandom.nextBytes(buf)
            } while (buf.all { it == 0.toByte() } || buf.all { it == 0xFF.toByte() })
            return NodeId(buf)
        }
    }
}

@Serializable(with = SessionIdHexSerializer::class)
class SessionId(bytes: ByteArray) {
    val bytes: ByteArray = bytes.copyOf()

    init {
        require(this.bytes.size == ProtocolConstants.SESSION_ID_BYTES) {
            "SessionId must be exactly ${ProtocolConstants.SESSION_ID_BYTES} bytes (got ${this.bytes.size})"
        }
    }

    val isNone: Boolean
        get() = bytes.all { it == 0x00.toByte() }

    fun toByteArray(): ByteArray = bytes.copyOf()

    fun toHex(): String = bytesToLowerHex(bytes)

    fun shortId(): String = toHex().substring(0, 8).uppercase(Locale.ROOT)

    override fun equals(other: Any?): Boolean =
        this === other || (other is SessionId && bytes.contentEquals(other.bytes))

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun toString(): String = shortId()

    companion object {
        private val secureRandom = SecureRandom()

        val NONE: SessionId = SessionId(ByteArray(ProtocolConstants.SESSION_ID_BYTES) { 0x00.toByte() })

        fun random(): SessionId {
            val buf = ByteArray(ProtocolConstants.SESSION_ID_BYTES)
            do {
                secureRandom.nextBytes(buf)
            } while (buf.all { it == 0.toByte() })
            return SessionId(buf)
        }

        fun fromHex(hex: String): SessionId {
            val cleaned = hex.trim().replace(":", "").replace("-", "")
            require(cleaned.length == ProtocolConstants.SESSION_ID_BYTES * 2) {
                "SessionId hex must be ${ProtocolConstants.SESSION_ID_BYTES * 2} hex characters"
            }
            return SessionId(hexToBytes(cleaned))
        }
    }
}

object NodeIdHexSerializer : KSerializer<NodeId> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("com.dialmesh.protocol.NodeId", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: NodeId) {
        encoder.encodeString(value.toHex())
    }

    override fun deserialize(decoder: Decoder): NodeId = NodeId.fromHex(decoder.decodeString())
}

object SessionIdHexSerializer : KSerializer<SessionId> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("com.dialmesh.protocol.SessionId", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: SessionId) {
        encoder.encodeString(value.toHex())
    }

    override fun deserialize(decoder: Decoder): SessionId = SessionId.fromHex(decoder.decodeString())
}

private val HEX_CHARS = "0123456789abcdef".toCharArray()

internal fun bytesToLowerHex(bytes: ByteArray): String {
    val out = CharArray(bytes.size * 2)
    for (i in bytes.indices) {
        val v = bytes[i].toInt() and 0xFF
        out[i * 2] = HEX_CHARS[v ushr 4]
        out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
    }
    return String(out)
}

internal fun hexToBytes(hex: String): ByteArray {
    require(hex.length % 2 == 0) { "Hex string must have even length" }
    val out = ByteArray(hex.length / 2)
    for (i in out.indices) {
        val hi = Character.digit(hex[i * 2], 16)
        val lo = Character.digit(hex[i * 2 + 1], 16)
        require(hi >= 0 && lo >= 0) { "Invalid hex character at index ${i * 2}" }
        out[i] = ((hi shl 4) or lo).toByte()
    }
    return out
}
