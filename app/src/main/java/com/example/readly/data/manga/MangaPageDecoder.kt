package com.example.readly.data.manga

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import java.io.File

internal object MangaPageDecoder {
    private const val MAX_DECODED_PIXELS = 6_000_000L

    fun decodeTile(file: File, tile: MangaTile, targetWidthPx: Int): Bitmap? {
        if (!file.isFile) return null
        val desiredWidth = targetWidthPx.coerceIn(256, 2048)
        val sample = computeSampleSize(tile.pageWidth, tile.tileHeight, desiredWidth)
        return try {
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            if (tile.isFullPage) {
                BitmapFactory.decodeFile(file.path, options)
            } else {
                val decoder = BitmapRegionDecoder.newInstance(file.path)
                try {
                    val rect = Rect(
                        0,
                        tile.top.coerceIn(0, decoder.height),
                        tile.pageWidth.coerceAtMost(decoder.width),
                        tile.bottom.coerceIn(0, decoder.height),
                    )
                    if (rect.width() <= 0 || rect.height() <= 0) null
                    else decoder.decodeRegion(rect, options)
                } finally {
                    decoder.recycle()
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    /** Creates a 2:3-friendly cover bitmap from the top portion of a page (safe for very tall webtoons). */
    fun decodeCover(file: File, width: Int, height: Int, maxDimension: Int = 576): Bitmap? {
        if (!file.isFile || width <= 0 || height <= 0) return null
        return try {
            val cropHeight = minOf(height, (width * 1.5f).toInt().coerceAtLeast(1))
            val sample = computeSampleSize(width, cropHeight, maxDimension)
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            if (cropHeight >= height) {
                BitmapFactory.decodeFile(file.path, options)
            } else {
                val decoder = BitmapRegionDecoder.newInstance(file.path)
                try {
                    decoder.decodeRegion(Rect(0, 0, minOf(width, decoder.width), minOf(cropHeight, decoder.height)), options)
                } finally {
                    decoder.recycle()
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun computeSampleSize(width: Int, height: Int, targetWidth: Int): Int {
        var sample = 1
        while ((width / (sample * 2)) >= targetWidth && sample < 16) {
            sample *= 2
        }
        while ((width / sample).toLong() * (height / sample) > MAX_DECODED_PIXELS && sample < 32) {
            sample *= 2
        }
        return sample
    }
}
