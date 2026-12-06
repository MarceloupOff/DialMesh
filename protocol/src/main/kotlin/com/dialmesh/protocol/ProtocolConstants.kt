package com.dialmesh.protocol

object ProtocolConstants {
    const val PROTOCOL_VERSION: Byte = 1
    const val MAGIC_SHORT: Short = 0x444D // "DM"
    const val NODE_ID_BYTES: Int = 16
    const val SESSION_ID_BYTES: Int = 16
    const val HEADER_BYTES: Int = 64
    const val CRC32_BYTES: Int = 4
    const val MIN_FRAME_BYTES: Int = HEADER_BYTES + CRC32_BYTES
    const val MAX_PAYLOAD_BYTES: Int = 2048
    const val MAX_FRAME_BYTES: Int = 2200
    const val MAX_TTL_HOPS: Int = 5
    const val DEFAULT_TTL_HOPS: Int = 4
}

object PacketFlags {
    const val NONE: Byte = 0x00
    const val ENCRYPTED: Byte = 0x01
    const val ACK_REQUESTED: Byte = 0x02
    const val RELAYED: Byte = 0x04
    const val KNOWN_BITS_MASK: Int = 0x07
}

enum class PacketType(
    val wireCode: Byte,
    val isRelayable: Boolean,
) {
    HELLO(0x01, isRelayable = false),
    HANDSHAKE(0x02, isRelayable = true),
    PING(0x03, isRelayable = true),
    PONG(0x04, isRelayable = true),
    CALL_REQUEST(0x05, isRelayable = true),
    CALL_ACCEPT(0x06, isRelayable = true),
    CALL_REJECT(0x07, isRelayable = true),
    CALL_END(0x08, isRelayable = true),
    AUDIO(0x09, isRelayable = true),
    ROUTE_ADVERTISEMENT(0x0A, isRelayable = false),
    ROUTE_REQUEST(0x0B, isRelayable = true),
    ROUTE_RESPONSE(0x0C, isRelayable = true),
    RELAY_STATUS(0x0D, isRelayable = false),
    KEEPALIVE(0x0E, isRelayable = false),
    ERROR(0x0F, isRelayable = false),
    TEXT_MESSAGE(0x10, isRelayable = true),
    MESSAGE_ACK(0x11, isRelayable = true),
    MESSAGE_KEY_EXCHANGE(0x12, isRelayable = true),
    ;

    companion object {
        private val byCode: Map<Byte, PacketType> = entries.associateBy { it.wireCode }

        fun fromWireCode(code: Byte): PacketType? = byCode[code]
    }
}
