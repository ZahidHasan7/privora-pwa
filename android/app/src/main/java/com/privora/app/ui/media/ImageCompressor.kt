package com.privora.app.ui.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import com.privora.app.data.crypto.CryptoPrimitives
import java.io.ByteArrayInputStream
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
        val orientation = readOrientation(original)
        if (
            type in ALLOWED_MIMES &&
            original.size <= MAX_IMAGE_BYTES &&
            orientation == ExifInterface.ORIENTATION_NORMAL
        ) {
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
        // Bake the camera angle into the pixels. JPEG re-encoding drops the metadata,
        // so the picture would otherwise show sideways for the receiver.
        val upright = applyOrientation(decoded, orientation)
        val initialScale = minOf(1.0, MAX_DIMENSION.toDouble() / max(upright.width, upright.height))
        var width = (upright.width * initialScale).roundToInt().coerceAtLeast(1)
        var height = (upright.height * initialScale).roundToInt().coerceAtLeast(1)
        val qualities = intArrayOf(82, 70, 58, 46, 34)
        try {
            repeat(3) {
                val scaled = if (width == upright.width && height == upright.height) {
                    upright
                } else {
                    Bitmap.createScaledBitmap(upright, width, height, true)
                }
                for (quality in qualities) {
                    val output = ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.JPEG, quality, output)
                    val bytes = output.toByteArray()
                    if (bytes.size <= MAX_IMAGE_BYTES) {
                        if (scaled !== upright) scaled.recycle()
                        return PreparedImage(CryptoPrimitives.base64Encode(bytes), "image/jpeg")
                    }
                }
                if (scaled !== upright) scaled.recycle()
                width = (width * 0.75).roundToInt().coerceAtLeast(1)
                height = (height * 0.75).roundToInt().coerceAtLeast(1)
            }
        } finally {
            upright.recycle()
            if (upright !== decoded) decoded.recycle()
        }
        throw IllegalArgumentException("This picture is too large. Choose a smaller one.")
    }

    /** Decodes picture bytes and turns them upright using the stored camera angle. */
    fun decodeOriented(bytes: ByteArray): Bitmap? {
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val orientation = readOrientation(bytes)
        val upright = applyOrientation(bitmap, orientation)
        if (upright !== bitmap) bitmap.recycle()
        return upright
    }

    private fun readOrientation(bytes: ByteArray): Int = runCatching {
        ExifInterface(ByteArrayInputStream(bytes))
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun applyOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                matrix.setRotate(180f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }
}
