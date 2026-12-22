package com.example.readly.feature.reader

internal enum class PageTurnDirection {
    BACKWARD,
    FORWARD,
}

internal const val MIN_HORIZONTAL_EDGE_SIZE_PX = 80.0
internal const val HORIZONTAL_EDGE_THRESHOLD_PERCENT = 0.3

/**
 * Returns the page-turn direction for a tap at [x] in a viewport of [width] pixels,
 * or null when the tap lands in the center zone (used to toggle reader controls).
 */
internal fun edgeTapTurnDirection(
    x: Double,
    width: Double,
    rtl: Boolean,
    minimumEdgeSize: Double = MIN_HORIZONTAL_EDGE_SIZE_PX,
    edgeThresholdPercent: Double = HORIZONTAL_EDGE_THRESHOLD_PERCENT,
): PageTurnDirection? {
    if (width <= 0.0) return null
    val edge = maxOf(minimumEdgeSize, width * edgeThresholdPercent).coerceAtMost(width / 2.0)
    return when {
        x >= (width - edge) -> if (rtl) PageTurnDirection.BACKWARD else PageTurnDirection.FORWARD
        x <= edge -> if (rtl) PageTurnDirection.FORWARD else PageTurnDirection.BACKWARD
        else -> null
    }
}

internal const val SCROLL_FORWARD_JS = """
    (function() {
      try {
        var scroller = document.scrollingElement || document.documentElement;
        if (!scroller) return false;
        var max = scroller.scrollHeight - window.innerHeight;
        if (max <= 2 || scroller.scrollTop >= max - 2) return false;
        var step = Math.max(1, Math.round(window.innerHeight * 0.9));
        scroller.scrollTop = Math.min(max, scroller.scrollTop + step);
        return true;
      } catch (e) {
        return false;
      }
    })();
"""

internal const val SCROLL_BACKWARD_JS = """
    (function() {
      try {
        var scroller = document.scrollingElement || document.documentElement;
        if (!scroller) return false;
        if (scroller.scrollTop <= 2) return false;
        var step = Math.max(1, Math.round(window.innerHeight * 0.9));
        scroller.scrollTop = Math.max(0, scroller.scrollTop - step);
        return true;
      } catch (e) {
        return false;
      }
    })();
"""
