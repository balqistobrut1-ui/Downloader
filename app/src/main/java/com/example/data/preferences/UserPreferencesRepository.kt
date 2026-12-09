package com.example.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.MediaFormat
import com.example.data.model.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "clipfetch_prefs")

data class UserSettings(
    val defaultFormat: MediaFormat = MediaFormat.MP4,
    val preferHdNoWatermark: Boolean = true,
    val multiThreadFastDownload: Boolean = true,
    val threadCount: Int = 4,
    val autoPasteClipboard: Boolean = true,
    val customCobaltUrl: String = "",
    val themeMode: ThemeMode = ThemeMode.DARK
)

class UserPreferencesRepository(private val context: Context) {

    private object Keys {
        val DEFAULT_FORMAT = stringPreferencesKey("default_format")
        val PREFER_HD_NO_WM = booleanPreferencesKey("prefer_hd_no_wm")
        val MULTI_THREAD = booleanPreferencesKey("multi_thread")
        val THREAD_COUNT = intPreferencesKey("thread_count")
        val AUTO_PASTE = booleanPreferencesKey("auto_paste")
        val CUSTOM_COBALT_URL = stringPreferencesKey("custom_cobalt_url")
        val THEME_MODE = stringPreferencesKey("theme_mode")
    }

    val settingsFlow: Flow<UserSettings> = context.dataStore.data.map { prefs ->
        val format = prefs[Keys.DEFAULT_FORMAT]?.let {
            runCatching { MediaFormat.valueOf(it) }.getOrNull()
        } ?: MediaFormat.MP4
        val theme = prefs[Keys.THEME_MODE]?.let {
            runCatching { ThemeMode.valueOf(it) }.getOrNull()
        } ?: ThemeMode.DARK

        UserSettings(
            defaultFormat = format,
            preferHdNoWatermark = prefs[Keys.PREFER_HD_NO_WM] ?: true,
            multiThreadFastDownload = prefs[Keys.MULTI_THREAD] ?: true,
            threadCount = (prefs[Keys.THREAD_COUNT] ?: 4).coerceIn(2, 6),
            autoPasteClipboard = prefs[Keys.AUTO_PASTE] ?: true,
            customCobaltUrl = prefs[Keys.CUSTOM_COBALT_URL] ?: "",
            themeMode = theme
        )
    }

    suspend fun setDefaultFormat(format: MediaFormat) {
        context.dataStore.edit { it[Keys.DEFAULT_FORMAT] = format.name }
    }

    suspend fun setPreferHdNoWatermark(enabled: Boolean) {
        context.dataStore.edit { it[Keys.PREFER_HD_NO_WM] = enabled }
    }

    suspend fun setMultiThreadFastDownload(enabled: Boolean) {
        context.dataStore.edit { it[Keys.MULTI_THREAD] = enabled }
    }

    suspend fun setThreadCount(count: Int) {
        context.dataStore.edit { it[Keys.THREAD_COUNT] = count.coerceIn(2, 6) }
    }

    suspend fun setAutoPasteClipboard(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_PASTE] = enabled }
    }

    suspend fun setCustomCobaltUrl(url: String) {
        context.dataStore.edit { it[Keys.CUSTOM_COBALT_URL] = url.trim() }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.dataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }
}
