package com.dialmesh.app.media

import android.content.Context
import android.util.Base64
import com.dialmesh.messaging.ChatMessage
import java.io.File
import java.util.UUID

enum class MediaKind(val code: String, val extension: String) {
    AUDIO("A", "m4a"),
    IMAGE("I", "webp"),
    ;

    companion object {
        fun fromCode(code: String): MediaKind? = entries.firstOrNull { it.code == code }
    }
}

data class MediaChunkHeader(
    val kind: MediaKind,
    val mediaId: String,
    val index: Int,
    val total: Int,
    val meta: String, // durationSeconds for AUDIO, "WxH" for IMAGE
    val dataBase64: String,
)

data class ResolvedMediaAttachment(
    val kind: MediaKind,
    val mediaId: String,
    val file: File?,
    val receivedChunks: Int,
    val totalChunks: Int,
    val meta: String,
) {
    val isComplete: Boolean get() = file != null && receivedChunks >= totalChunks
    val durationSeconds: Int get() = meta.toIntOrNull() ?: 0
}

/**
 * Encodes & reassembles compact E2EE media (voice notes & compressed images)
 * over DialMesh's existing RFCOMM encrypted messaging pipeline without breaking
 * protocol packet size limits (<= 1,100 bytes per chunk).
 */
object MediaMessageCodec {
    private const val PREFIX = "DM_MEDIA|v1|"
    private const val RAW_CHUNK_BYTES = 720 // ~960 chars Base64 + ~50 chars header <= 1,050 bytes
    const val MAX_MEDIA_BYTES = 48 * 1024 // 48 KB cap (~20s voice note or compressed 640px WebP photo)

    fun isMediaChunk(text: String): Boolean = text.startsWith(PREFIX)

    fun parseChunk(text: String): MediaChunkHeader? {
        if (!text.startsWith(PREFIX)) return null
        val parts = text.split("|", limit = 7)
        if (parts.size < 7) return null
        val kind = MediaKind.fromCode(parts[2]) ?: return null
        val mediaId = parts[3]
        if (mediaId.isEmpty() || mediaId.length > 32 || !mediaId.all { it.isLetterOrDigit() || it == '_' || it == '-' }) {
            return null
        }
        val idxTotal = parts[4].split("/")
        if (idxTotal.size != 2) return null
        val idx = idxTotal[0].toIntOrNull() ?: return null
        val total = idxTotal[1].toIntOrNull() ?: return null
        if (total <= 0 || total > 100 || idx < 0 || idx >= total) return null
        return MediaChunkHeader(
            kind = kind,
            mediaId = mediaId,
            index = idx,
            total = total,
            meta = parts[5],
            dataBase64 = parts[6],
        )
    }

    fun encodeToChunks(
        kind: MediaKind,
        bytes: ByteArray,
        meta: String,
        mediaId: String = UUID.randomUUID().toString().replace("-", "").take(12),
    ): List<String> {
        require(bytes.isNotEmpty()) { "Media payload is empty" }
        require(bytes.size <= MAX_MEDIA_BYTES) { "Media payload exceeds ${MAX_MEDIA_BYTES / 1024} KB" }
        val total = (bytes.size + RAW_CHUNK_BYTES - 1) / RAW_CHUNK_BYTES
        val chunks = ArrayList<String>(total)
        for (i in 0 until total) {
            val start = i * RAW_CHUNK_BYTES
            val end = minOf(start + RAW_CHUNK_BYTES, bytes.size)
            val slice = bytes.copyOfRange(start, end)
            val b64 = Base64.encodeToString(slice, Base64.NO_WRAP)
            chunks.add("$PREFIX${kind.code}|$mediaId|$i/$total|$meta|$b64")
        }
        return chunks
    }

    fun friendlyPreview(text: String): String {
        val chunk = parseChunk(text) ?: return text
        return when (chunk.kind) {
            MediaKind.AUDIO -> {
                val secs = chunk.meta.toIntOrNull() ?: 0
                "🎤 Voice note (${secs}s)"
            }
            MediaKind.IMAGE -> "📷 Photo"
        }
    }

    /**
     * Groups raw [ChatMessage] chunks belonging to the same mediaId into a single
     * displayable entry, writing completed media bytes to `context.filesDir/dialmesh_media/`.
     */
    fun collapseAndResolve(
        context: Context,
        messages: List<ChatMessage>,
    ): List<Pair<ChatMessage, ResolvedMediaAttachment?>> {
        val mediaDir = File(context.filesDir, "dialmesh_media").apply { mkdirs() }
        val chunksByMediaId = LinkedHashMap<String, MutableList<Pair<ChatMessage, MediaChunkHeader>>>()
        val result = ArrayList<Pair<ChatMessage, ResolvedMediaAttachment?>>()
        val emittedMediaIds = HashSet<String>()

        for (msg in messages) {
            val parsed = parseChunk(msg.bodyText)
            if (parsed != null) {
                chunksByMediaId.getOrPut(parsed.mediaId) { mutableListOf() }.add(msg to parsed)
            }
        }

        for (msg in messages) {
            val parsed = parseChunk(msg.bodyText)
            if (parsed == null) {
                result.add(msg to null)
                continue
            }
            if (!emittedMediaIds.add(parsed.mediaId)) {
                continue
            }
            val group = chunksByMediaId[parsed.mediaId].orEmpty()
            val representative = group.last().first
            val distinctByIdx = group.associate { it.second.index to it.second }
            val targetFile = File(mediaDir, "${parsed.mediaId}.${parsed.kind.extension}")

            val resolvedFile = if (targetFile.exists() && targetFile.length() > 0L) {
                targetFile
            } else if (distinctByIdx.size >= parsed.total) {
                runCatching {
                    val outBytes = java.io.ByteArrayOutputStream()
                    for (i in 0 until parsed.total) {
                        val b64 = distinctByIdx[i]?.dataBase64 ?: error("Missing chunk $i")
                        outBytes.write(Base64.decode(b64, Base64.DEFAULT))
                    }
                    targetFile.writeBytes(outBytes.toByteArray())
                    targetFile
                }.getOrNull()
            } else {
                null
            }

            result.add(
                representative to ResolvedMediaAttachment(
                    kind = parsed.kind,
                    mediaId = parsed.mediaId,
                    file = resolvedFile,
                    receivedChunks = distinctByIdx.size,
                    totalChunks = parsed.total,
                    meta = parsed.meta,
                ),
            )
        }
        return result
    }
}
