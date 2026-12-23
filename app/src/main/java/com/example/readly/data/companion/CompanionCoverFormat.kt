package com.example.readly.data.companion

import java.io.IOException
import java.io.InputStream

internal const val MAX_COMPANION_COVER_BYTES = 1_048_576
internal const val MAX_COMPANION_COVER_WIDTH = 192
internal const val MAX_COMPANION_COVER_HEIGHT = 288
internal const val MAX_COMPANION_COVER_SOURCE_SIDE = 16_384
internal const val MAX_COMPANION_COVER_SOURCE_PIXELS = 64_000_000L
internal const val COMPANION_COVER_CACHE_ENTRIES = 16
internal const val COMPANION_COVER_PARALLEL_LOADS = 3

internal fun isCompanionCoverContentType(header: String?): Boolean {
    val type = header?.substringBefore(';')?.trim()?.lowercase()
    return type == "image/jpeg" || type == "image/png"
}

/** Smallest power-of-two sample factor that keeps the decoded size within the requested bounds. */
internal fun companionCoverSampleSize(width: Int, height: Int, maxWidth: Int, maxHeight: Int): Int {
    require(width > 0 && height > 0 && maxWidth > 0 && maxHeight > 0)
    var sample = 1L
    while (width.toLong() / sample > maxWidth || height.toLong() / sample > maxHeight) {
        sample *= 2
        if (sample > (1L shl 30)) return 1 shl 30
    }
    return sample.toInt()
}

/** Reads a cover body, rejecting empty, truncated, oversized or mismatched responses. */
internal fun readCompanionCover(input: InputStream, declaredLength: Long = -1L): ByteArray {
    if (declaredLength > MAX_COMPANION_COVER_BYTES) throw IOException()
    val bytes = input.readNBytes(MAX_COMPANION_COVER_BYTES + 1)
    if (bytes.isEmpty() || bytes.size > MAX_COMPANION_COVER_BYTES) throw IOException()
    if (declaredLength >= 0 && declaredLength != bytes.size.toLong()) throw IOException()
    return bytes
}
