package com.example.readly.data.companion

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlin.math.max
import kotlin.math.min

/**
 * Decodes a catalog cover with sampled BitmapFactory decoding. The result never exceeds
 * [maxWidth] x [maxHeight]; files that are not images, exceed the response limit or declare
 * implausible dimensions are rejected so a bad cover only falls back to the file icon.
 */
internal fun decodeCompanionCover(
    bytes: ByteArray,
    maxWidth: Int = MAX_COMPANION_COVER_WIDTH,
    maxHeight: Int = MAX_COMPANION_COVER_HEIGHT,
): Bitmap? {
    if (bytes.isEmpty() || bytes.size > MAX_COMPANION_COVER_BYTES) return null
    if (maxWidth <= 0 || maxHeight <= 0) return null
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) return null
        if (width > MAX_COMPANION_COVER_SOURCE_SIDE || height > MAX_COMPANION_COVER_SOURCE_SIDE) return null
        if (width.toLong() * height.toLong() > MAX_COMPANION_COVER_SOURCE_PIXELS) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = companionCoverSampleSize(width, height, maxWidth, maxHeight)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        if (bitmap.width <= maxWidth && bitmap.height <= maxHeight) return bitmap
        val scale = min(maxWidth.toFloat() / bitmap.width, maxHeight.toFloat() / bitmap.height)
        val scaledWidth = max(1, (bitmap.width * scale).toInt())
        val scaledHeight = max(1, (bitmap.height * scale).toInt())
        val scaled = Bitmap.createScaledBitmap(bitmap, scaledWidth, scaledHeight, true)
        if (scaled !== bitmap) bitmap.recycle()
        scaled
    } catch (_: RuntimeException) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }
}
