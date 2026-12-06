package com.dialmesh.protocol

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Length-prefixed stream reader for RFCOMM sockets.
 * Enforces `frameLength in MIN_FRAME_BYTES..maxFrameBytes` BEFORE allocating buffer memory,
 * preventing OOM DoS from corrupt or malicious stream bytes.
 */
class PacketStreamReader(
    private val input: InputStream,
    private val maxFrameBytes: Int = ProtocolConstants.MAX_FRAME_BYTES,
) {
    init {
        require(maxFrameBytes in ProtocolConstants.MIN_FRAME_BYTES..ProtocolConstants.MAX_FRAME_BYTES) {
            "maxFrameBytes must be in ${ProtocolConstants.MIN_FRAME_BYTES}..${ProtocolConstants.MAX_FRAME_BYTES}"
        }
    }

    private val prefixBuffer = ByteArray(STREAM_PREFIX_BYTES)

    /**
     * Reads the next length-prefixed [WirePacket] from [input].
     * Returns `null` on clean stream EOF before a frame starts.
     * Returns `Result.failure(ProtocolValidationException)` if framing header or packet content is invalid.
     * Throws [IOException] / [EOFException] if the stream breaks mid-frame.
     */
    fun readNextResult(): Result<WirePacket>? {
        val firstByte = input.read()
        if (firstByte == -1) {
            return null // Clean EOF at frame boundary
        }
        prefixBuffer[0] = firstByte.toByte()
        readFully(prefixBuffer, offset = 1, length = STREAM_PREFIX_BYTES - 1)

        val prefix = ByteBuffer.wrap(prefixBuffer).order(ByteOrder.BIG_ENDIAN)
        val syncMagic = prefix.short
        if (syncMagic != ProtocolConstants.MAGIC_SHORT) {
            return Result.failure(
                ProtocolValidationException(
                    ProtocolValidationErrorCode.INVALID_MAGIC,
                    "Invalid stream sync magic: 0x${(syncMagic.toInt() and 0xFFFF).toString(16)}",
                ),
            )
        }

        val frameLength = prefix.int
        if (frameLength < ProtocolConstants.MIN_FRAME_BYTES) {
            return Result.failure(
                ProtocolValidationException(
                    ProtocolValidationErrorCode.FRAME_TOO_SHORT,
                    "Stream frame length $frameLength < minimum ${ProtocolConstants.MIN_FRAME_BYTES}",
                ),
            )
        }
        if (frameLength > maxFrameBytes) {
            return Result.failure(
                ProtocolValidationException(
                    ProtocolValidationErrorCode.FRAME_TOO_LARGE,
                    "Stream frame length $frameLength exceeds maxFrameBytes ($maxFrameBytes)",
                ),
            )
        }

        val frameBytes = ByteArray(frameLength)
        readFully(frameBytes, offset = 0, length = frameLength)
        return PacketCodec.decode(frameBytes)
    }

    /**
     * Convenience wrapper throwing [ProtocolValidationException] on invalid frame, or returning `null` on clean EOF.
     */
    fun readPacket(): WirePacket? = readNextResult()?.getOrThrow()

    private fun readFully(target: ByteArray, offset: Int, length: Int) {
        var totalRead = 0
        while (totalRead < length) {
            val read = input.read(target, offset + totalRead, length - totalRead)
            if (read < 0) {
                throw EOFException("Unexpected EOF mid-frame after $totalRead/$length bytes")
            }
            totalRead += read
        }
    }

    companion object {
        const val STREAM_PREFIX_BYTES: Int = 6 // 2-byte sync magic + 4-byte frame length
    }
}

/**
 * Thread-safe length-prefixed stream writer for RFCOMM sockets.
 */
class PacketStreamWriter(
    private val output: OutputStream,
    private val maxFrameBytes: Int = ProtocolConstants.MAX_FRAME_BYTES,
) {
    private val writeLock = Any()

    fun writePacket(packet: WirePacket) {
        val encoded = PacketCodec.encode(packet)
        writeRawFrame(encoded)
    }

    fun writeRawFrame(encodedFrame: ByteArray) {
        if (encodedFrame.size < ProtocolConstants.MIN_FRAME_BYTES) {
            throw ProtocolValidationException(
                ProtocolValidationErrorCode.FRAME_TOO_SHORT,
                "Encoded frame ${encodedFrame.size} < minimum ${ProtocolConstants.MIN_FRAME_BYTES}",
            )
        }
        if (encodedFrame.size > maxFrameBytes) {
            throw ProtocolValidationException(
                ProtocolValidationErrorCode.FRAME_TOO_LARGE,
                "Encoded frame ${encodedFrame.size} exceeds maxFrameBytes ($maxFrameBytes)",
            )
        }

        val prefix = ByteBuffer.allocate(PacketStreamReader.STREAM_PREFIX_BYTES)
            .order(ByteOrder.BIG_ENDIAN)
            .putShort(ProtocolConstants.MAGIC_SHORT)
            .putInt(encodedFrame.size)
            .array()

        synchronized(writeLock) {
            output.write(prefix)
            output.write(encodedFrame)
            output.flush()
        }
    }
}
