package com.dialmesh.protocol

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.FilterInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolModuleTest {

    @Test
    fun nodeIdAndSessionIdDerivationAndHexRoundTrip() {
        val pubKey = ByteArray(32) { (it * 7 + 3).toByte() }
        val nodeA = NodeId.fromPublicKeyBytes(pubKey)
        val nodeA2 = NodeId.fromPublicKeyBytes(pubKey)
        assertEquals(nodeA, nodeA2)
        assertEquals(nodeA.hashCode(), nodeA2.hashCode())
        assertEquals(nodeA, NodeId.fromHex(nodeA.toHex()))
        assertEquals(9, nodeA.formattedShortId().length)
        assertFalse(nodeA.isZero)
        assertFalse(nodeA.isBroadcast)
        assertTrue(NodeId.BROADCAST.isBroadcast)
        assertTrue(NodeId.ZERO.isZero)

        val session = SessionId.random()
        assertFalse(session.isNone)
        assertTrue(SessionId.NONE.isNone)
        assertEquals(session, SessionId.fromHex(session.toHex()))
    }

    @Test
    fun packetCodecRoundTripsAllTypesAndPreservesEndpointAadAcrossRelayHop() {
        val origin = NodeId.random()
        val dest = NodeId.random()
        val session = SessionId.random()

        for (type in PacketType.entries) {
            val payload = ByteArray(48) { (it xor type.wireCode.toInt()).toByte() }
            val pkt = WirePacket.create(
                type = type,
                origin = origin,
                destination = dest,
                sequenceNumber = 42L + type.ordinal,
                payload = payload,
                sessionId = session,
                ttl = 4,
                flags = PacketFlags.ENCRYPTED,
            )

            val encoded = PacketCodec.encode(pkt)
            val decoded = PacketCodec.decode(encoded).getOrThrow()
            assertEquals(pkt, decoded)
            assertArrayEquals(payload, decoded.payload)
        }

        // Verify AAD stays byte-for-byte identical after relay decrements TTL and sets FLAG_RELAYED
        val originalVoice = WirePacket.create(
            type = PacketType.AUDIO,
            origin = origin,
            destination = dest,
            sequenceNumber = 1001L,
            payload = byteArrayOf(1, 2, 3, 4, 5),
            sessionId = session,
            ttl = 3,
            flags = PacketFlags.ENCRYPTED,
        )
        val relayedVoice = HopGuard.decrementOrDrop(originalVoice, localNodeId = NodeId.random())
        assertNotNull(relayedVoice)
        assertEquals(2, relayedVoice!!.header.ttl)
        assertTrue(relayedVoice.header.isRelayed)
        assertArrayEquals(originalVoice.toAadBytes(), relayedVoice.toAadBytes())

        // Re-encoding and decoding relayed packet succeeds CRC check
        val decodedRelayed = PacketCodec.decode(PacketCodec.encode(relayedVoice)).getOrThrow()
        assertEquals(relayedVoice, decodedRelayed)
    }

    @Test
    fun packetCodecRejectsMalformedCorruptedOversizedAndSpoofedFramesWithoutCrashing() {
        val origin = NodeId.random()
        val dest = NodeId.random()
        val validPacket = WirePacket.create(
            type = PacketType.PING,
            origin = origin,
            destination = dest,
            sequenceNumber = 7L,
            payload = ControlPayloadCodec.encode(PingPayload(pingId = 99L, originTimestampNano = 123456L)),
        )
        val validBytes = PacketCodec.encode(validPacket)

        // 1. Too short
        val shortRes = PacketCodec.decode(ByteArray(12))
        assertEquals(
            ProtocolValidationErrorCode.FRAME_TOO_SHORT,
            (shortRes.exceptionOrNull() as ProtocolValidationException).code,
        )

        // 2. Too large
        val hugeRes = PacketCodec.decode(ByteArray(ProtocolConstants.MAX_FRAME_BYTES + 1))
        assertEquals(
            ProtocolValidationErrorCode.FRAME_TOO_LARGE,
            (hugeRes.exceptionOrNull() as ProtocolValidationException).code,
        )

        // 3. Bad magic
        val badMagic = validBytes.copyOf().also { it[0] = 0x00 }
        assertEquals(
            ProtocolValidationErrorCode.INVALID_MAGIC,
            (PacketCodec.decode(badMagic).exceptionOrNull() as ProtocolValidationException).code,
        )

        // 4. Unsupported version
        val badVer = validBytes.copyOf().also { it[2] = 0x09 }
        assertEquals(
            ProtocolValidationErrorCode.UNSUPPORTED_VERSION,
            (PacketCodec.decode(badVer).exceptionOrNull() as ProtocolValidationException).code,
        )

        // 5. Unknown packet type
        val badType = validBytes.copyOf().also { it[3] = 0x7E }
        assertEquals(
            ProtocolValidationErrorCode.UNKNOWN_PACKET_TYPE,
            (PacketCodec.decode(badType).exceptionOrNull() as ProtocolValidationException).code,
        )

        // 6. Unknown flags
        val badFlags = validBytes.copyOf().also { it[4] = 0x40 }
        assertEquals(
            ProtocolValidationErrorCode.INVALID_FLAGS,
            (PacketCodec.decode(badFlags).exceptionOrNull() as ProtocolValidationException).code,
        )

        // 7. Excessive TTL
        val badTtl = validBytes.copyOf().also { it[5] = 99 }
        assertEquals(
            ProtocolValidationErrorCode.INVALID_TTL,
            (PacketCodec.decode(badTtl).exceptionOrNull() as ProtocolValidationException).code,
        )

        // 8. Corrupted payload byte -> CRC mismatch
        val bitFlip = validBytes.copyOf().also { it[ProtocolConstants.HEADER_BYTES] = (it[ProtocolConstants.HEADER_BYTES].toInt() xor 0xFF).toByte() }
        assertEquals(
            ProtocolValidationErrorCode.CRC_MISMATCH,
            (PacketCodec.decode(bitFlip).exceptionOrNull() as ProtocolValidationException).code,
        )

        // 9. Broadcast origin forbidden
        val broadcastOriginAttempt = runCatching {
            PacketCodec.encode(
                WirePacket.create(
                    type = PacketType.HELLO,
                    origin = NodeId.BROADCAST,
                    destination = dest,
                    sequenceNumber = 1L,
                ),
            )
        }
        assertEquals(
            ProtocolValidationErrorCode.INVALID_ORIGIN,
            (broadcastOriginAttempt.exceptionOrNull() as ProtocolValidationException).code,
        )
    }

    @Test
    fun streamFramingHandlesSingleByteReadsAndRejectsOversizedLengthPrefixBeforeAllocation() {
        val out = ByteArrayOutputStream()
        val writer = PacketStreamWriter(out)
        val p1 = WirePacket.create(
            type = PacketType.HELLO,
            origin = NodeId.random(),
            destination = NodeId.BROADCAST,
            sequenceNumber = 1L,
            payload = ControlPayloadCodec.encode(
                HelloPayload(
                    nodeId = NodeId.random(),
                    displayName = "MODEM-A",
                    relayAvailable = true,
                    activeConnections = 1,
                    maxConnections = 3,
                    timestampMs = 5000L,
                ),
            ),
        )
        val p2 = WirePacket.create(
            type = PacketType.KEEPALIVE,
            origin = NodeId.random(),
            destination = NodeId.random(),
            sequenceNumber = 2L,
        )
        writer.writePacket(p1)
        writer.writePacket(p2)

        // Trickle 1 byte per read() call to simulate fragmented RFCOMM stream chunks
        val trickleStream: InputStream = object : FilterInputStream(ByteArrayInputStream(out.toByteArray())) {
            override fun read(b: ByteArray, off: Int, len: Int): Int =
                super.read(b, off, minOf(len, 1))
        }
        val reader = PacketStreamReader(trickleStream)
        assertEquals(p1, reader.readPacket())
        assertEquals(p2, reader.readPacket())
        assertNull(reader.readPacket()) // Clean EOF

        // Malicious stream claiming 1 GB frame length -> rejected immediately with FRAME_TOO_LARGE (no OOM!)
        val maliciousPrefix = ByteBuffer.allocate(6).order(ByteOrder.BIG_ENDIAN)
            .putShort(ProtocolConstants.MAGIC_SHORT)
            .putInt(1_000_000_000)
            .array()
        val malReader = PacketStreamReader(ByteArrayInputStream(maliciousPrefix))
        val malResult = malReader.readNextResult()
        assertNotNull(malResult)
        assertEquals(
            ProtocolValidationErrorCode.FRAME_TOO_LARGE,
            (malResult!!.exceptionOrNull() as ProtocolValidationException).code,
        )

        // Truncated mid-frame throws EOFException so Bluetooth socket loop detects broken connection
        val validEncoded = out.toByteArray()
        val truncatedMidFrame = validEncoded.copyOfRange(0, 20)
        val truncReader = PacketStreamReader(ByteArrayInputStream(truncatedMidFrame))
        val eofAttempt = runCatching { truncReader.readPacket() }
        assertTrue(eofAttempt.exceptionOrNull() is EOFException)
    }

    @Test
    fun controlPayloadsAndAudioFrameBinaryCodecRoundTripCleanly() {
        val nodeA = NodeId.random()
        val nodeB = NodeId.random()
        val nodeC = NodeId.random()

        val hs = HandshakePayload(
            step = HandshakeStep.INIT,
            identitySigningPubKey = ByteArray(32) { 1 },
            identityDhPubKey = ByteArray(32) { 2 },
            ephemeralDhPubKey = ByteArray(32) { 3 },
            nonce = ByteArray(32) { 4 },
            signature = ByteArray(64) { 5 },
            timestampMs = 123_456L,
        )
        assertEquals(hs, ControlPayloadCodec.decode<HandshakePayload>(ControlPayloadCodec.encode(hs)).getOrThrow())

        val routeReq = RouteRequestPayload(
            requestId = 88L,
            originNodeId = nodeA,
            targetNodeId = nodeC,
            visitedNodes = listOf(nodeA, nodeB),
            timestampMs = 999L,
        )
        assertEquals(
            routeReq,
            ControlPayloadCodec.decode<RouteRequestPayload>(ControlPayloadCodec.encode(routeReq)).getOrThrow(),
        )

        val routeResp = RouteResponsePayload(
            requestId = 88L,
            targetNodeId = nodeC,
            routePath = listOf(nodeA, nodeB, nodeC),
            estimatedRttMs = 62.5,
            hopCount = 2,
            signature = byteArrayOf(9, 8, 7),
            timestampMs = 1005L,
        )
        assertEquals(
            routeResp,
            ControlPayloadCodec.decode<RouteResponsePayload>(ControlPayloadCodec.encode(routeResp)).getOrThrow(),
        )

        val audioHeader = AudioFrameHeader(
            frameSeq = 505L,
            codecRateHz = 16_000,
            bitrateBps = 20_000,
            flags = AudioFrameHeader.FLAG_INBAND_FEC,
            encryptedOpusPayload = ByteArray(64) { (it * 3).toByte() },
        )
        val decodedAudio = AudioFrameHeader.decodeBinary(audioHeader.encodeBinary()).getOrThrow()
        assertEquals(audioHeader, decodedAudio)

        val badJson = ControlPayloadCodec.decode<CallRequestPayload>("{not-valid-json".toByteArray())
        assertEquals(
            ProtocolValidationErrorCode.MALFORMED_PAYLOAD,
            (badJson.exceptionOrNull() as ProtocolValidationException).code,
        )
    }

    @Test
    fun deduplicationCacheAndHopGuardPreventLoopsAndRelayViolations() {
        var now = 10_000L
        val cache = DeduplicationCache(maxSize = 32, ttlMs = 5_000L, clockMs = { now })
        val origin = NodeId.random()
        val relay = NodeId.random()
        val dest = NodeId.random()

        val pkt = WirePacket.create(
            type = PacketType.CALL_REQUEST,
            origin = origin,
            destination = dest,
            sequenceNumber = 55L,
            ttl = 2,
        )

        assertTrue(cache.markSeenIfNew(pkt))
        assertFalse("Duplicate within TTL must be rejected", cache.markSeenIfNew(pkt))

        now += 6_000L
        assertTrue("Entry past TTL must be accepted again", cache.markSeenIfNew(pkt))

        // HopGuard: ttl=2 -> ttl=1 -> null (exhausted)
        val hop1 = HopGuard.decrementOrDrop(pkt, localNodeId = relay)
        assertNotNull(hop1)
        assertEquals(1, hop1!!.header.ttl)
        assertNull("TTL=1 cannot be forwarded further", HopGuard.decrementOrDrop(hop1, localNodeId = NodeId.random()))

        // Self-loop rejected
        assertNull("Origin node must never relay its own packet", HopGuard.decrementOrDrop(pkt, localNodeId = origin))

        // Non-relayable packet type (HELLO) rejected
        val hello = WirePacket.create(
            type = PacketType.HELLO,
            origin = origin,
            destination = NodeId.BROADCAST,
            sequenceNumber = 1L,
            ttl = 3,
        )
        assertNull(HopGuard.decrementOrDrop(hello, localNodeId = relay))

        // Path-vector loop check
        assertTrue(HopGuard.isLoopFreePath(listOf(origin), localNodeId = relay))
        assertFalse(HopGuard.isLoopFreePath(listOf(origin, relay), localNodeId = relay))
        assertFalse(HopGuard.isLoopFreePath(listOf(origin, origin), localNodeId = relay))
    }
}
