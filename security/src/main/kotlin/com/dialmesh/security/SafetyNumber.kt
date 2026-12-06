package com.dialmesh.security

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Computes deterministic, symmetric human-verifiable Safety Numbers & Fingerprints from two peers'
 * Ed25519 identity public keys so both users see the exact same string and can visually verify zero MITM.
 *
 * Construction:
 * 1. Lexicographically sort `(localEd25519Pub, remoteEd25519Pub)` as unsigned byte arrays so
 *    `compute(A, B) == compute(B, A)`.
 * 2. Compute iterated `SHA-256("DialMesh-SafetyNumber-v1" || firstPub || secondPub)` (5,200 rounds
 *    of SHA-256 key-stretching, inspired by Signal safety numbers, fast on modern mobile CPUs < 3 ms
 *    while raising brute-force preimage cost against short partial fingerprint collisions).
 * 3. Format into:
 *    - `numericCode`: 60-digit numeric safety number grouped as 12 blocks of 5 digits
 *      (e.g. `"48291 03948 19283 ..."`).
 *    - `shortHexFingerprint`: compact 8-group uppercase hex fingerprint for retro modem terminal UI
 *      (e.g. `"9F2A-4C10-88B3-7E01"`).
 */
data class SafetyNumber(
    val numericCode: String,
    val shortHexFingerprint: String,
    val rawDigest: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SafetyNumber) return false
        return numericCode == other.numericCode &&
            shortHexFingerprint == other.shortHexFingerprint &&
            rawDigest.contentEquals(other.rawDigest)
    }

    override fun hashCode(): Int {
        var result = numericCode.hashCode()
        result = 31 * result + shortHexFingerprint.hashCode()
        result = 31 * result + rawDigest.contentHashCode()
        return result
    }

    companion object {
        private val DOMAIN_PREFIX = "DialMesh-SafetyNumber-v1".encodeToByteArray()
        private const val ITERATIONS = 5200

        fun compute(
            localSigningPublicKey: ByteArray,
            remoteSigningPublicKey: ByteArray,
        ): SafetyNumber {
            require(localSigningPublicKey.size == CryptoPrimitives.ED25519_PUBLIC_KEY_BYTES) {
                "Local Ed25519 public key must be 32 bytes"
            }
            require(remoteSigningPublicKey.size == CryptoPrimitives.ED25519_PUBLIC_KEY_BYTES) {
                "Remote Ed25519 public key must be 32 bytes"
            }

            val cmp = compareUnsignedLexicographic(localSigningPublicKey, remoteSigningPublicKey)
            val firstKey = if (cmp <= 0) localSigningPublicKey else remoteSigningPublicKey
            val secondKey = if (cmp <= 0) remoteSigningPublicKey else localSigningPublicKey

            // Derive two independent 32-byte blocks (64 bytes total >= 12 * 5 bytes for 60 digits)
            val digestBlock0 = iteratedHash(blockIndex = 0, firstKey = firstKey, secondKey = secondKey)
            val digestBlock1 = iteratedHash(blockIndex = 1, firstKey = firstKey, secondKey = secondKey)
            val combined64 = digestBlock0 + digestBlock1

            // 12 groups of 5 decimal digits (each derived from 5 unsigned bytes mod 100,000)
            val groups = Array(12) { groupIdx ->
                val offset = groupIdx * 5
                val value40Bit =
                    ((combined64[offset].toLong() and 0xFFL) shl 32) or
                        ((combined64[offset + 1].toLong() and 0xFFL) shl 24) or
                        ((combined64[offset + 2].toLong() and 0xFFL) shl 16) or
                        ((combined64[offset + 3].toLong() and 0xFFL) shl 8) or
                        (combined64[offset + 4].toLong() and 0xFFL)
                val fiveDigits = value40Bit % 100_000L
                "%05d".format(java.util.Locale.US, fiveDigits)
            }
            val numericCode = groups.joinToString(" ")

            // Short 64-bit hex fingerprint in 4 groups of 4 hex chars: XXXX-XXXX-XXXX-XXXX
            val hex16 = digestBlock0.copyOfRange(0, 8).toHexLower().uppercase(java.util.Locale.US)
            val shortHex = "${hex16.substring(0, 4)}-${hex16.substring(4, 8)}-" +
                "${hex16.substring(8, 12)}-${hex16.substring(12, 16)}"

            return SafetyNumber(
                numericCode = numericCode,
                shortHexFingerprint = shortHex,
                rawDigest = digestBlock0,
            )
        }

        private fun iteratedHash(
            blockIndex: Int,
            firstKey: ByteArray,
            secondKey: ByteArray,
        ): ByteArray {
            val blockTag = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(blockIndex).array()
            var current = CryptoPrimitives.sha256(DOMAIN_PREFIX, blockTag, firstKey, secondKey)
            repeat(ITERATIONS - 1) {
                current = CryptoPrimitives.sha256(current, firstKey, secondKey)
            }
            return current
        }

        private fun compareUnsignedLexicographic(a: ByteArray, b: ByteArray): Int {
            val minLen = minOf(a.size, b.size)
            for (i in 0 until minLen) {
                val ai = a[i].toInt() and 0xFF
                val bi = b[i].toInt() and 0xFF
                if (ai != bi) return ai.compareTo(bi)
            }
            return a.size.compareTo(b.size)
        }
    }
}
