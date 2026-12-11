package com.opdapk.core.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
}

/** User preferences that outlive a screen. Defaults match the first-run experience. */
data class Settings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = false,
    val confirmPaidByDefault: Boolean = true,
)

/** The one DataStore handle for the settings file; a second instance per process would throw. */
private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/** Persists [Settings] in the `settings` preferences file and exposes them as one flow. */
class SettingsRepository(context: Context) {

    private val store = context.applicationContext.settingsDataStore

    val settings: Flow<Settings> = store.data
        .map { preferences ->
            Settings(
                themeMode = preferences[Keys.THEME_MODE]?.let(::themeModeOf) ?: ThemeMode.SYSTEM,
                dynamicColor = preferences[Keys.DYNAMIC_COLOR] ?: false,
                confirmPaidByDefault = preferences[Keys.CONFIRM_PAID] ?: true,
            )
        }
        .distinctUntilChanged()

    suspend fun setThemeMode(mode: ThemeMode) {
        store.edit { preferences -> preferences[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        store.edit { preferences -> preferences[Keys.DYNAMIC_COLOR] = enabled }
    }

    suspend fun setConfirmPaidByDefault(enabled: Boolean) {
        store.edit { preferences -> preferences[Keys.CONFIRM_PAID] = enabled }
    }

    private fun themeModeOf(name: String): ThemeMode =
        ThemeMode.entries.firstOrNull { it.name == name } ?: ThemeMode.SYSTEM

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val CONFIRM_PAID = booleanPreferencesKey("confirm_paid_by_default")
    }
}
