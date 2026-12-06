package com.dialmesh.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.experimental.and
import kotlin.experimental.or

enum class ProtocolValidationErrorCode {
    FRAME_TOO_SHORT,
    FRAME_TOO_LARGE,
    INVALID_MAGIC,
    UNSUPPORTED_VERSION,
    UNKNOWN_PACKET_TYPE,
    INVALID_FLAGS,
    INVALID_TTL,
    INVALID_ORIGIN,
    INVALID_DESTINATION,
    NEGATIVE_SEQUENCE,
    PAYLOAD_LENGTH_MISMATCH,
    PAYLOAD_TOO_LARGE,
    CRC_MISMATCH,
    MALFORMED_PAYLOAD,
}

class ProtocolValidationException(
    val code: ProtocolValidationErrorCode,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

data class PacketHeader(
    val version: Byte = ProtocolConstants.PROTOCOL_VERSION,
    val type: PacketType,
    val flags: Byte = PacketFlags.NONE,
    val ttl: Int = ProtocolConstants.DEFAULT_TTL_HOPS,
    val sessionId: SessionId = SessionId.NONE,
    val origin: NodeId,
    val destination: NodeId,
    val sequenceNumber: Long,
    val payloadLength: Int,
) {
    val isEncrypted: Boolean
        get() = (flags and PacketFlags.ENCRYPTED) != 0.toByte()

    val isAckRequested: Boolean
        get() = (flags and PacketFlags.ACK_REQUESTED) != 0.toByte()

    val isRelayed: Boolean
        get() = (flags and PacketFlags.RELAYED) != 0.toByte()

    /**
     * Canonical 58-byte End-to-End Associated Authenticated Data (AAD):
     * `(version, type.wireCode, sessionId, origin, destination, sequenceNumber)`.
     * Intentionally omits hop-mutable fields (`ttl` and `FLAG_RELAYED`) so multi-hop relays can forward
     * packets without breaking endpoint AEAD tag verification.
     */
    fun toAadBytes(): ByteArray {
        val buf = ByteBuffer.allocate(58).order(ByteOrder.BIG_ENDIAN)
        buf.put(version)
        buf.put(type.wireCode)
        buf.put(sessionId.bytes)
        buf.put(origin.bytes)
        buf.put(destination.bytes)
        buf.putLong(sequenceNumber)
        return buf.array()
    }
}

class WirePacket(
    val header: PacketHeader,
    payload: ByteArray,
    val crc32: Int = PacketCodec.computeCrc32(header, payload),
) {
    val payload: ByteArray = payload.copyOf()

    fun toAadBytes(): ByteArray = header.toAadBytes()

    fun withRelayedHop(newTtl: Int): WirePacket {
        val updatedHeader = header.copy(
            ttl = newTtl,
            flags = header.flags or PacketFlags.RELAYED,
        )
        return WirePacket(
            header = updatedHeader,
            payload = payload,
            crc32 = PacketCodec.computeCrc32(updatedHeader, payload),
        )
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WirePacket) return false
        return header == other.header &&
            crc32 == other.crc32 &&
            payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = header.hashCode()
        result = 31 * result + payload.contentHashCode()
        result = 31 * result + crc32
        return result
    }

    override fun toString(): String =
        "WirePacket(type=${header.type}, seq=${header.sequenceNumber}, " +
            "src=${header.origin}, dst=${header.destination}, ttl=${header.ttl}, len=${payload.size})"

    companion object {
        fun create(
            type: PacketType,
            origin: NodeId,
            destination: NodeId,
            sequenceNumber: Long,
            payload: ByteArray = ByteArray(0),
            sessionId: SessionId = SessionId.NONE,
            ttl: Int = ProtocolConstants.DEFAULT_TTL_HOPS,
            flags: Byte = PacketFlags.NONE,
            version: Byte = ProtocolConstants.PROTOCOL_VERSION,
        ): WirePacket {
            val header = PacketHeader(
                version = version,
                type = type,
                flags = flags,
                ttl = ttl,
                sessionId = sessionId,
                origin = origin,
                destination = destination,
                sequenceNumber = sequenceNumber,
                payloadLength = payload.size,
            )
            return WirePacket(
                header = header,
                payload = payload,
                crc32 = PacketCodec.computeCrc32(header, payload),
            )
        }
    }
}

object PacketCodec {

    fun encode(packet: WirePacket): ByteArray {
        validateHeaderAndPayload(packet.header, packet.payload)
        val totalLen = ProtocolConstants.HEADER_BYTES + packet.payload.size + ProtocolConstants.CRC32_BYTES
        val buffer = ByteBuffer.allocate(totalLen).order(ByteOrder.BIG_ENDIAN)
        writeHeaderToBuffer(buffer, packet.header)
        buffer.put(packet.payload)
        val crc = computeCrc32FromPrefix(buffer.array(), ProtocolConstants.HEADER_BYTES + packet.payload.size)
        buffer.putInt(crc)
        return buffer.array()
    }

    fun decode(frame: ByteArray): Result<WirePacket> = runCatching {
        if (frame.size < ProtocolConstants.MIN_FRAME_BYTES) {
            throw ProtocolValidationException(
                ProtocolValidationErrorCode.FRAME_TOO_SHORT,
                "Frame size ${frame.size} < minimum ${ProtocolConstants.MIN_FRAME_BYTES}",
            )
        }
        if (frame.size > ProtocolConstants.MAX_FRAME_BYTES) {
            throw ProtocolValidationException(
                ProtocolValidationErrorCode.FRAME_TOO_LARGE,
                "Frame size ${frame.size} exceeds max ${ProtocolConstants.MAX_FRAME_BYTES}",
            )
        }

        val buffer = ByteBuffer.wrap(frame).order(ByteOrder.BIG_ENDIAN)
        val magic = buffer.short
        if (magic != ProtocolConstants.MAGIC_SHORT) {
            throw ProtocolValidationException(
                ProtocolValidationErrorCode.INVALID_MAGIC,
                "Invalid frame magic 0x${(magic.toInt() and 0xFFFF).toString(16)}",
            )
        }

        val version = buffer.get()
        if (version != ProtocolConstants.PROTOCOL_VERSION) {
            throw ProtocolValidationException(
                ProtocolValidationErrorCode.UNSUPPORTED_VERSION,
                "Unsupported protocol version $version (expected ${ProtocolConstants.PROTOCOL_VERSION})",
            )
        }

        val typeByte = buffer.get()
        val packetType = PacketType.fromWireCode(typeByte)
            ?: throw ProtocolValidationException(
                ProtocolValidationErrorCode.UNKNOWN_PACKET_TYPE,
                "Unknown packet type 0x${(typeByte.toInt() and 0xFF).toString(16)}",
            )

        val flags = buffer.get()
        val unknownBits = (flags.toInt() and 0xFF) and PacketFlags.KNOWN_BITS_MASK.inv()
        if (unknownBits != 0) {
            throw ProtocolValidationException(
                ProtocolValidationErrorCode.INVALID_FLAGS,
                "Unsupported flag bits set: 0x${unknownBits.toString(16)}",
            )
        }

        val ttl = buffer.get().toInt() and 0xFF
        if (ttl > ProtocolConstants.MAX_TTL_HOPS) {
            throw ProtocolValidationException(
                ProtocolValidationErrorCode.INVALID_TTL,
                "TTL $ttl exceeds MAX_TTL_HOPS (${ProtocolConstants.MAX_TTL_HOPS})",
            )
        }

        val sessionBytes = ByteArray(ProtocolConstants.SESSION_ID_BYTES)
        buffer.get(sessionBytes)
        val originBytes = ByteArray(ProtocolConstants.NODE_ID_BYTES)
        buffer.get(originBytes)
        val destBytes = ByteArray(ProtocolConstants.NODE_ID_BYTES)
        buffer.get(destBytes)

        val sequenceNumber = buffer.long
        val payloadLength = buffer.short.toInt() and 0xFFFF

        if (payloadLength > ProtocolConstants.MAX_PAYLOAD_BYTES) {
            throw ProtocolValidationException(
                ProtocolValidationErrorCode.PAYLOAD_TOO_LARGE,
                "Payload length $payloadLength exceeds MAX_PAYLOAD_BYTES (${ProtocolConstants.MAX_PAYLOAD_BYTES})",
            )
        }

        val expectedFrameBytes = ProtocolConstants.HEADER_BYTES + payloadLength + ProtocolConstants.CRC32_BYTES
        if (frame.size != expectedFrameBytes) {
            throw ProtocolValidationException(
                ProtocolValidationErrorCode.PAYLOAD_LENGTH_MISMATCH,
                "Frame size ${frame.size} does not match header payloadLength $payloadLength (expected $expectedFrameBytes)",
            )
        }

        val payload = ByteArray(payloadLength)
        buffer.get(payload)
        val receivedCrc = buffer.int
        val computedCrc = computeCrc32FromPrefix(frame, ProtocolConstants.HEADER_BYTES + payloadLength)
        if (receivedCrc != computedCrc) {
            throw ProtocolValidationException(
                ProtocolValidationErrorCode.CRC_MISMATCH,
                "CRC32 mismatch: received=0x${receivedCrc.toUInt().toString(16)}, computed=0x${computedCrc.toUInt().toString(16)}",
            )
        }

        val header = PacketHeader(
            version = version,
            type = packetType,
            flags = flags,
            ttl = ttl,
            sessionId = SessionId(sessionBytes),
            origin = NodeId(originBytes),
            destination = NodeId(destBytes),
            sequenceNumber = sequenceNumber,
            payloadLength = payloadLength,
        )
        validateHeaderAndPayload(header, payload)
        WirePacket(header = header, payload = payload, crc32 = receivedCrc)
    }

    fun computeCrc32(header: PacketHeader, payload: ByteArray): Int {
        val normalizedHeader = if (header.payloadLength == payload.size) {
            header
        } else {
            header.copy(payloadLength = payload.size)
        }
        val headerBuf = ByteBuffer.allocate(ProtocolConstants.HEADER_BYTES).order(ByteOrder.BIG_ENDIAN)
        writeHeaderToBuffer(headerBuf, normalizedHeader)
        val crc = CRC32()
        crc.update(headerBuf.array())
        crc.update(payload)
        return crc.value.toInt()
    }

    private fun computeCrc32FromPrefix(bytes: ByteArray, length: Int): Int {
        val crc = CRC32()
        crc.update(bytes, 0, length)
        return crc.value.toInt()
    }

    private fun writeHeaderToBuffer(buffer: ByteBuffer, header: PacketHeader) {
        buffer.putShort(ProtocolConstants.MAGIC_SHORT)
        buffer.put(header.version)
        buffer.put(header.type.wireCode)
        buffer.put(header.flags)
        buffer.put(header.ttl.toByte())
        buffer.put(header.sessionId.bytes)
        buffer.put(header.origin.bytes)
        buffer.put(header.destination.bytes)
        buffer.putLong(header.sequenceNumber)
        buffer.putShort(header.payloadLength.toShort())
    }

    private fun validateHeaderAndPayload(header: PacketHeader, payload: ByteArray) {
        if (header.version != ProtocolConstants.PROTOCOL_VERSION) {
            throw ProtocolValidationException(
                ProtocolValidationErrorCode.UNSUPPORTED_VERSION,
                "Unsupported version ${header.version}",
            )
        }
        val unknownBits = (header.flags.toInt() and 0xFF) and PacketFlags.KNOWN_BITS_MASK.inv()
        if (unknownBits != 0) {
            throw ProtocolValidationException(
                ProtocolValidationErrorCode.INVALID_FLAGS,
                "Unknown flag bits 0x${unknownBits.toString(16)}",
            )
        }
        if (header.ttl !in 0..ProtocolConstants.MAX_TTL_HOPS) {
            throw ProtocolValidationException(
                ProtocolValidationErrorCode.INVALID_TTL,
                "Invalid TTL ${header.ttl}",
            )
        }
        if (header.origin.isZero || header.origin.isBroadcast) {
            throw ProtocolValidationException(
                ProtocolValidationErrorCode.INVALID_ORIGIN,
                "Origin NodeId cannot be ZERO or BROADCAST",
            )
        }
        if (header.destination.isZero) {
            throw ProtocolValidationException(
                ProtocolValidationErrorCode.INVALID_DESTINATION,
                "Destination NodeId cannot be ZERO",
            )
        }
        if (header.sequenceNumber < 0L) {
            throw ProtocolValidationException(
                ProtocolValidationErrorCode.NEGATIVE_SEQUENCE,
                "Sequence number must be non-negative (got ${header.sequenceNumber})",
            )
        }
        if (payload.size > ProtocolConstants.MAX_PAYLOAD_BYTES) {
            throw ProtocolValidationException(
                ProtocolValidationErrorCode.PAYLOAD_TOO_LARGE,
                "Payload size ${payload.size} exceeds MAX_PAYLOAD_BYTES (${ProtocolConstants.MAX_PAYLOAD_BYTES})",
            )
        }
        if (header.payloadLength != payload.size) {
            throw ProtocolValidationException(
                ProtocolValidationErrorCode.PAYLOAD_LENGTH_MISMATCH,
                "Header payloadLength ${header.payloadLength} != actual payload size ${payload.size}",
            )
        }
    }
}
