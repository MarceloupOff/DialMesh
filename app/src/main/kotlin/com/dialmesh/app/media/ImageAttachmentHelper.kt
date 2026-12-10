package com.dialmesh.app.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Compresses a user-selected image into a compact WebP (<= 45 KB, max 640px)
 * suitable for fast E2EE transmission over Bluetooth Classic RFCOMM.
 */
object ImageAttachmentHelper {
    private const val MAX_DIM_PX = 640
    private const val TARGET_MAX_BYTES = 44 * 1024

    fun compressImageUri(context: Context, uri: Uri): Pair<ByteArray, String>? = runCatching {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val maxOrig = max(bounds.outWidth, bounds.outHeight)
        var sampleSize = 1
        while (maxOrig / (sampleSize * 2) >= MAX_DIM_PX) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, decodeOpts) }
            ?: return null

        val scaled = scaleDown(decoded, MAX_DIM_PX)
        if (scaled !== decoded) decoded.recycle()

        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }

        var quality = 70
        var bytes: ByteArray
        do {
            val out = ByteArrayOutputStream()
            scaled.compress(format, quality, out)
            bytes = out.toByteArray()
            quality -= 12
        } while (bytes.size > TARGET_MAX_BYTES && quality >= 22)

        val meta = "${scaled.width}x${scaled.height}"
        scaled.recycle()
        if (bytes.size > MediaMessageCodec.MAX_MEDIA_BYTES) null else (bytes to meta)
    }.getOrNull()

    private fun scaleDown(src: Bitmap, maxDim: Int): Bitmap {
        val longest = max(src.width, src.height)
        if (longest <= maxDim) return src
        val ratio = maxDim.toFloat() / longest.toFloat()
        val w = (src.width * ratio).roundToInt().coerceAtLeast(1)
        val h = (src.height * ratio).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, w, h, true)
    }
}
