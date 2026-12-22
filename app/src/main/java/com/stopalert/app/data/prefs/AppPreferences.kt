package com.stopalert.app.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "stop_alert_prefs")

enum class AppThemeMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark");

    companion object {
        fun fromNameOrDefault(name: String?): AppThemeMode {
            return entries.firstOrNull { it.name == name } ?: SYSTEM
        }
    }
}

enum class AppLanguage(val label: String) {
    SYSTEM("System"),
    HU("Magyar"),
    EN("English");

    companion object {
        fun fromNameOrDefault(name: String?): AppLanguage {
            return entries.firstOrNull { it.name == name } ?: SYSTEM
        }
    }
}

data class UserSettings(
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val language: AppLanguage = AppLanguage.SYSTEM,
    val vibrationOnlyDefault: Boolean = false,
    val dynamicSpeedRadiusEnabled: Boolean = false,
    val snoozeDurationSeconds: Int = 60,
    val backupInnerRadiusMeters: Int = 200,
    val maxAccuracyMeters: Float = 100f,
    val autoCacheOfflineTiles: Boolean = true,
    val onboardingCompleted: Boolean = false,
    val dismissedUpdateTag: String? = null
)

class AppPreferences(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("app_theme_mode")
        val LANGUAGE = stringPreferencesKey("app_language")
        val VIBRATION_ONLY = booleanPreferencesKey("vibration_only_default")
        val DYNAMIC_SPEED_RADIUS = booleanPreferencesKey("dynamic_speed_radius")
        val SNOOZE_SECONDS = intPreferencesKey("snooze_duration_seconds")
        val BACKUP_INNER_RADIUS = intPreferencesKey("backup_inner_radius_meters")
        val MAX_ACCURACY = floatPreferencesKey("max_accuracy_meters")
        val AUTO_CACHE_TILES = booleanPreferencesKey("auto_cache_offline_tiles")
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        val DISMISSED_UPDATE_TAG = stringPreferencesKey("dismissed_update_tag")
    }

    val settingsFlow: Flow<UserSettings> = context.dataStore.data.map { prefs ->
        UserSettings(
            themeMode = AppThemeMode.fromNameOrDefault(prefs[Keys.THEME_MODE]),
            language = AppLanguage.fromNameOrDefault(prefs[Keys.LANGUAGE]),
            vibrationOnlyDefault = prefs[Keys.VIBRATION_ONLY] ?: false,
            dynamicSpeedRadiusEnabled = prefs[Keys.DYNAMIC_SPEED_RADIUS] ?: false,
            snoozeDurationSeconds = prefs[Keys.SNOOZE_SECONDS] ?: 60,
            backupInnerRadiusMeters = prefs[Keys.BACKUP_INNER_RADIUS] ?: 200,
            maxAccuracyMeters = prefs[Keys.MAX_ACCURACY] ?: 100f,
            autoCacheOfflineTiles = prefs[Keys.AUTO_CACHE_TILES] ?: true,
            onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
            dismissedUpdateTag = prefs[Keys.DISMISSED_UPDATE_TAG]
        )
    }

    suspend fun setThemeMode(mode: AppThemeMode) {
        context.dataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setLanguage(language: AppLanguage) {
        context.dataStore.edit { it[Keys.LANGUAGE] = language.name }
    }

    suspend fun setVibrationOnlyDefault(enabled: Boolean) {
        context.dataStore.edit { it[Keys.VIBRATION_ONLY] = enabled }
    }

    suspend fun setDynamicSpeedRadiusEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.DYNAMIC_SPEED_RADIUS] = enabled }
    }

    suspend fun setSnoozeDurationSeconds(seconds: Int) {
        context.dataStore.edit { it[Keys.SNOOZE_SECONDS] = seconds.coerceIn(30, 300) }
    }

    suspend fun setBackupInnerRadiusMeters(meters: Int) {
        context.dataStore.edit { it[Keys.BACKUP_INNER_RADIUS] = meters.coerceIn(100, 500) }
    }

    suspend fun setMaxAccuracyMeters(meters: Float) {
        context.dataStore.edit { it[Keys.MAX_ACCURACY] = meters.coerceIn(30f, 250f) }
    }

    suspend fun setAutoCacheOfflineTiles(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_CACHE_TILES] = enabled }
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.dataStore.edit { it[Keys.ONBOARDING_COMPLETED] = completed }
    }

    suspend fun setDismissedUpdateTag(tag: String) {
        context.dataStore.edit { it[Keys.DISMISSED_UPDATE_TAG] = tag }
    }
}
