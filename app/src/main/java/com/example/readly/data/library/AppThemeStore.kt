package com.example.readly.data.library

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.example.readly.ui.theme.AppPalette
import com.example.readly.ui.theme.AppThemeMode
import com.example.readly.ui.theme.AppThemeSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Локальное реактивное хранилище темы приложения.
 * Использует отдельные ключи в `SharedPreferences("readly")`, не затрагивая настройки читалки.
 */
object AppThemeStore {
    private const val PREFS_NAME = "readly"
    private const val KEY_MODE = "appThemeMode"
    private const val KEY_PALETTE = "appThemePalette"

    @Volatile
    private var prefs: SharedPreferences? = null
    private val state = MutableStateFlow(AppThemeSettings())

    // Держим сильную ссылку: SharedPreferences хранит слушателей в WeakHashMap.
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { shared, key ->
        if (key == null || key == KEY_MODE || key == KEY_PALETTE) {
            state.value = read(shared)
        }
    }

    private fun ensureInitialized(context: Context): SharedPreferences {
        prefs?.let { return it }
        return synchronized(this) {
            prefs?.let { return@synchronized it }
            val appPrefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            state.value = read(appPrefs)
            appPrefs.registerOnSharedPreferenceChangeListener(listener)
            prefs = appPrefs
            appPrefs
        }
    }

    fun observe(context: Context): StateFlow<AppThemeSettings> {
        ensureInitialized(context)
        return state.asStateFlow()
    }

    fun current(context: Context): AppThemeSettings {
        ensureInitialized(context)
        return state.value
    }

    fun update(context: Context, settings: AppThemeSettings) {
        val appPrefs = ensureInitialized(context)
        state.value = settings
        appPrefs.edit {
            putString(KEY_MODE, settings.mode.name)
            putString(KEY_PALETTE, settings.palette.name)
        }
    }

    private fun read(shared: SharedPreferences): AppThemeSettings {
        val mode = AppThemeMode.entries.find { it.name == shared.getString(KEY_MODE, null) } ?: AppThemeMode.SYSTEM
        val palette = AppPalette.entries.find { it.name == shared.getString(KEY_PALETTE, null) } ?: AppPalette.LIBRARY
        return AppThemeSettings(mode = mode, palette = palette)
    }
}
