package com.dialmesh.diagnostics

/**
 * Redacts cryptographic secret material and raw audio/binary byte dumps before any log entry
 * is stored in memory or exported in a diagnostic report.
 */
object LogSanitizer {
    private const val MAX_TAG_LENGTH = 48
    private const val MAX_MESSAGE_LENGTH = 512

    private val SECRET_KEY_VALUE_REGEX = Regex(
        pattern = "(?i)(private[_-]?key|secret[_-]?key|shared[_-]?secret|session[_-]?key|master[_-]?key|tx[_-]?key|rx[_-]?key|chain[_-]?key|ephemeral[_-]?priv|seed|passphrase|raw[_-]?audio|pcm[_-]?frame|pcm[_-]?bytes|opus[_-]?frame|opus[_-]?bytes)\\s*([:=])\\s*([^\\s,;\\]\\)\\}]+)",
    )

    private val PEM_BLOCK_REGEX = Regex(
        pattern = "-----BEGIN [A-Z0-9 ]+-----[\\s\\S]*?-----END [A-Z0-9 ]+-----",
    )

    // 64+ contiguous hex characters (256-bit+ raw keys or raw frame dumps; 128-bit NodeId/SessionId is 32 hex chars)
    private val LONG_HEX_BLOB_REGEX = Regex(
        pattern = "\\b[0-9a-fA-F]{64,}\\b",
    )

    // 44+ contiguous base64 characters (32-byte+ encoded key/frame blobs)
    private val LONG_BASE64_BLOB_REGEX = Regex(
        pattern = "(?<![A-Za-z0-9+/=])[A-Za-z0-9+/]{43,}={0,2}(?![A-Za-z0-9+/=])",
    )

    // Byte/Short array dumps like [12, -45, 103, 0, -12, ...]
    private val NUMERIC_ARRAY_DUMP_REGEX = Regex(
        pattern = "\\[\\s*(-?\\d+\\s*,\\s*){7,}-?\\d+\\s*\\]",
    )

    fun sanitizeTag(rawTag: String): String {
        val trimmed = rawTag.trim().ifEmpty { "DialMesh" }
        return if (trimmed.length <= MAX_TAG_LENGTH) trimmed else trimmed.take(MAX_TAG_LENGTH)
    }

    fun sanitizeMessage(rawMessage: String): String {
        var cleaned = rawMessage
        cleaned = PEM_BLOCK_REGEX.replace(cleaned, "[REDACTED_PEM]")
        cleaned = SECRET_KEY_VALUE_REGEX.replace(cleaned) { match ->
            "${match.groupValues[1]}${match.groupValues[2]}[REDACTED]"
        }
        cleaned = NUMERIC_ARRAY_DUMP_REGEX.replace(cleaned, "[REDACTED_SAMPLE_ARRAY]")
        cleaned = LONG_HEX_BLOB_REGEX.replace(cleaned, "[REDACTED_HEX_BLOB]")
        cleaned = LONG_BASE64_BLOB_REGEX.replace(cleaned, "[REDACTED_B64_BLOB]")
        return if (cleaned.length <= MAX_MESSAGE_LENGTH) {
            cleaned
        } else {
            cleaned.take(MAX_MESSAGE_LENGTH) + "...[truncated]"
        }
    }
}
