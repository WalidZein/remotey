package app.remotey.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

enum class ThemeMode { System, Dark, Light }

data class Settings(
    val welcomed: Boolean = false,
    val theme: ThemeMode = ThemeMode.Dark,
    val swipePad: Boolean = false,
    val volumeButtons: Boolean = true,
    val haptics: Boolean = true,
)

class SettingsRepository(private val store: DataStore<Preferences>) {

    val settings: Flow<Settings> = store.data.map { preferences ->
        val defaults = Settings()
        Settings(
            welcomed = preferences[WELCOMED] ?: defaults.welcomed,
            theme = ThemeMode.entries.find { it.name == preferences[THEME] } ?: defaults.theme,
            swipePad = preferences[SWIPE_PAD] ?: defaults.swipePad,
            volumeButtons = preferences[VOLUME_BUTTONS] ?: defaults.volumeButtons,
            haptics = preferences[HAPTICS] ?: defaults.haptics,
        )
    }.distinctUntilChanged()

    suspend fun setWelcomed() = set(WELCOMED, true)
    suspend fun setTheme(mode: ThemeMode) = set(THEME, mode.name)
    suspend fun setSwipePad(on: Boolean) = set(SWIPE_PAD, on)
    suspend fun setVolumeButtons(on: Boolean) = set(VOLUME_BUTTONS, on)
    suspend fun setHaptics(on: Boolean) = set(HAPTICS, on)

    private suspend fun <T> set(key: Preferences.Key<T>, value: T) {
        store.edit { it[key] = value }
    }

    private companion object {
        val WELCOMED = booleanPreferencesKey("welcomed")
        val THEME = stringPreferencesKey("theme")
        val SWIPE_PAD = booleanPreferencesKey("swipe_pad")
        val VOLUME_BUTTONS = booleanPreferencesKey("volume_buttons")
        val HAPTICS = booleanPreferencesKey("haptics")
    }
}
