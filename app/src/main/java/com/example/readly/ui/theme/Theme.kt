package com.example.readly.ui.theme

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import com.example.readly.data.library.AppThemeStore

private val LocalReaderPalette = staticCompositionLocalOf { ReaderPalette.PAPER }

object ReadlyTheme {
    val readerPalette: ReaderPalette
        @Composable
        @ReadOnlyComposable
        get() = LocalReaderPalette.current
}

@Composable
fun ReadlyTheme(
    settings: AppThemeSettings? = null,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val resolved = if (settings != null) {
        settings
    } else {
        val stored by AppThemeStore.observe(context).collectAsState()
        stored
    }
    val systemDark = isSystemInDarkTheme()
    val dark = resolved.isDark(systemDark)
    val scheme = remember(resolved, systemDark) { resolved.colorScheme(systemDark) }
    SyncSystemBars(isDark = dark)
    MaterialTheme(
        colorScheme = scheme,
        typography = ReadlyTypography,
        shapes = ReadlyShapes,
        content = content,
    )
}

/** Изолированная тема для экрана чтения EPUB: не зависит от темы приложения. */
@Composable
fun ReaderTheme(
    palette: ReaderPalette,
    content: @Composable () -> Unit,
) {
    val scheme = remember(palette) { readerColorScheme(palette) }
    SyncSystemBars(isDark = palette.isDark)
    CompositionLocalProvider(LocalReaderPalette provides palette) {
        MaterialTheme(
            colorScheme = scheme,
            typography = ReadlyTypography,
            shapes = ReadlyShapes,
            content = content,
        )
    }
}

@Composable
fun SyncSystemBars(isDark: Boolean) {
    val activity = LocalContext.current.findComponentActivity() ?: return
    DisposableEffect(activity, isDark) {
        val style = if (isDark) {
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        } else {
            SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        }
        activity.enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        onDispose {}
    }
}

private tailrec fun Context.findComponentActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.findComponentActivity()
    else -> null
}
