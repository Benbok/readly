package com.example.readly.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class ThemeContrastTest {
    private fun relativeLuminance(color: Color): Double {
        fun channel(v: Float): Double {
            val d = v.toDouble()
            return if (d <= 0.03928) d / 12.92 else ((d + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
    }

    private fun contrastRatio(first: Color, second: Color): Double {
        val l1 = relativeLuminance(first)
        val l2 = relativeLuminance(second)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    private fun assertAA(label: String, foreground: Color, background: Color, minRatio: Double = 4.5) {
        val ratio = contrastRatio(foreground, background)
        assertTrue("$label contrast is ${"%.2f".format(ratio)} < $minRatio", ratio >= minRatio)
    }

    @Test
    fun appPalettesMeetWcagAA() {
        for (palette in AppPalette.entries) {
            for (mode in listOf(AppThemeMode.LIGHT, AppThemeMode.DARK, AppThemeMode.BLACK)) {
                val scheme = AppThemeSettings(mode, palette).colorScheme(systemInDarkTheme = false)
                val prefix = "${palette.name}/${mode.name}"
                assertAA("$prefix onBackground/background", scheme.onBackground, scheme.background)
                assertAA("$prefix onSurface/surface", scheme.onSurface, scheme.surface)
                assertAA("$prefix onSurfaceVariant/background", scheme.onSurfaceVariant, scheme.background)
                assertAA("$prefix primary/background", scheme.primary, scheme.background)
                assertAA("$prefix onPrimary/primary", scheme.onPrimary, scheme.primary)
                assertAA("$prefix onPrimaryContainer/primaryContainer", scheme.onPrimaryContainer, scheme.primaryContainer)
                assertAA("$prefix tertiary/background", scheme.tertiary, scheme.background)
                assertAA("$prefix onTertiary/tertiary", scheme.onTertiary, scheme.tertiary)
                assertAA("$prefix error/background", scheme.error, scheme.background)
                assertAA("$prefix onError/error", scheme.onError, scheme.error)
                assertAA("$prefix inverseOnSurface/inverseSurface", scheme.inverseOnSurface, scheme.inverseSurface)
            }
        }
    }

    @Test
    fun readerPalettesMeetWcagAA() {
        for (palette in ReaderPalette.entries) {
            val prefix = "READER/${palette.name}"
            assertAA("$prefix ink/background", palette.ink, palette.background, minRatio = 9.0)
            assertAA("$prefix mutedInk/background", palette.mutedInk, palette.background, minRatio = 4.5)
            assertAA("$prefix accent/background", palette.accent, palette.background, minRatio = 4.0)
            val scheme = readerColorScheme(palette)
            assertAA("$prefix onPrimary/primary", scheme.onPrimary, scheme.primary, minRatio = 4.0)
            assertAA("$prefix onSurfaceVariant/surface", scheme.onSurfaceVariant, scheme.surface, minRatio = 4.5)
        }
    }
}
