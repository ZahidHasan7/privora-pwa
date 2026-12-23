package com.privora.app.ui.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.privora.app.data.crypto.CryptoPrimitives
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

internal data class PreparedImage(
    val dataBase64: String,
    val mime: String,
)

/**
 * Reads a picked picture. Small pictures in a supported format are kept as they
 * are. Other pictures are resized and re-encoded as JPEG until they fit the limit.
 */
internal object ImageCompressor {
    private const val MAX_IMAGE_BYTES = 128 * 1024
    private const val MAX_DIMENSION = 1280
    private val ALLOWED_MIMES = setOf("image/jpeg", "image/png", "image/webp", "image/gif")

    fun prepare(context: Context, uri: Uri): PreparedImage {
        val resolver = context.contentResolver
        val type = resolver.getType(uri)?.lowercase().orEmpty()
        val original = resolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalArgumentException("Could not read the picture.")
        if (original.isEmpty()) throw IllegalArgumentException("The picture is empty.")
        if (type in ALLOWED_MIMES && original.size <= MAX_IMAGE_BYTES) {
            return PreparedImage(CryptoPrimitives.base64Encode(original), type)
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(original, 0, original.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalArgumentException("This picture format is not supported.")
        }
        var sampleSize = 1
        val longest = max(bounds.outWidth, bounds.outHeight)
        while (longest / sampleSize > MAX_DIMENSION * 2) sampleSize *= 2
        val decoded = BitmapFactory.decodeByteArray(
            original,
            0,
            original.size,
            BitmapFactory.Options().apply { inSampleSize = sampleSize },
        ) ?: throw IllegalArgumentException("This picture format is not supported.")

        val initialScale = minOf(1.0, MAX_DIMENSION.toDouble() / max(decoded.width, decoded.height))
        var width = (decoded.width * initialScale).roundToInt().coerceAtLeast(1)
        var height = (decoded.height * initialScale).roundToInt().coerceAtLeast(1)
        val qualities = intArrayOf(82, 70, 58, 46, 34)
        try {
            repeat(3) {
                val scaled = if (width == decoded.width && height == decoded.height) {
                    decoded
                } else {
                    Bitmap.createScaledBitmap(decoded, width, height, true)
                }
                for (quality in qualities) {
                    val output = ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.JPEG, quality, output)
                    val bytes = output.toByteArray()
                    if (bytes.size <= MAX_IMAGE_BYTES) {
                        if (scaled !== decoded) scaled.recycle()
                        return PreparedImage(CryptoPrimitives.base64Encode(bytes), "image/jpeg")
                    }
                }
                if (scaled !== decoded) scaled.recycle()
                width = (width * 0.75).roundToInt().coerceAtLeast(1)
                height = (height * 0.75).roundToInt().coerceAtLeast(1)
            }
        } finally {
            decoded.recycle()
        }
        throw IllegalArgumentException("This picture is too large. Choose a smaller one.")
    }
}
