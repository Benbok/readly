package com.example.readly.feature.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import kotlin.math.abs

internal const val COMIC_ZOOM_SCALE = 2.5f
internal const val COMIC_MAX_ZOOM_SCALE = 4f

/** Geometry in viewport pixels, with translation measured from the centered fit image. */
internal class ComicZoomGeometry(private val viewport: Size, source: Size) {
    private val fit = minOf(viewport.width / source.width, viewport.height / source.height)
    private val image = source * fit
    val center = Offset(viewport.width / 2f, viewport.height / 2f)

    fun contains(point: Offset): Boolean =
        abs(point.x - center.x) <= image.width / 2f && abs(point.y - center.y) <= image.height / 2f

    fun fitWidthScale(): Float = (viewport.width / image.width).coerceIn(1f, COMIC_MAX_ZOOM_SCALE)

    fun fillScreenScale(): Float =
        maxOf(viewport.width / image.width, viewport.height / image.height)
            .coerceIn(1f, COMIC_MAX_ZOOM_SCALE)

    fun focus(point: Offset, scale: Float = COMIC_ZOOM_SCALE): Offset =
        clamp((center - point) * scale, scale)

    /** Keeps the image point under [centroid] anchored while scaling and panning simultaneously. */
    fun pinchOffset(
        currentOffset: Offset,
        currentScale: Float,
        targetScale: Float,
        centroid: Offset,
        panChange: Offset,
    ): Offset {
        if (currentScale <= 0f) return clamp(currentOffset + panChange, targetScale)
        val factor = targetScale / currentScale
        val relative = centroid - center
        return clamp(currentOffset * factor + relative * (1f - factor) + panChange, targetScale)
    }

    fun maxOffset(scale: Float): Offset = Offset(
        x = ((image.width * scale - viewport.width) / 2f).coerceAtLeast(0f),
        y = ((image.height * scale - viewport.height) / 2f).coerceAtLeast(0f),
    )

    fun clamp(offset: Offset, scale: Float): Offset {
        val limit = maxOffset(scale)
        return Offset(
            if (limit.x == 0f) 0f else offset.x.coerceIn(-limit.x, limit.x),
            if (limit.y == 0f) 0f else offset.y.coerceIn(-limit.y, limit.y),
        )
    }
}
