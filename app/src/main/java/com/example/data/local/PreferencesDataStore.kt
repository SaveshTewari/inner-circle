package com.example.data.local

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.example.domain.model.AppSettings
import com.example.domain.model.NotificationPreviewMode
import com.example.domain.model.ThemeMode
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Lightweight, non-sensitive DataStore preferences.
 *
 * Security rule: NEVER store encryption keys, database passphrases, local cryptographic
 * identities, or message content here. Sensitive material lives strictly in Android Keystore
 * wrapped blobs and the SQLCipher-encrypted Room database.
 */
class PreferencesDataStore(
    private val dataStore: DataStore<Preferences>,
    private val allowLocalSandboxFeature: Boolean,
) {

    val displayNameFlow: Flow<String> = safeData.map { prefs ->
        prefs[KEY_DISPLAY_NAME].orEmpty()
    }

    val onboardingCompletedFlow: Flow<Boolean> = safeData.map { prefs ->
        prefs[KEY_ONBOARDING_COMPLETED] ?: false
    }

    // Startup and credential creation need the persisted flag or an I/O failure.
    suspend fun readOnboardingCompleted(): Boolean =
        dataStore.data.first()[KEY_ONBOARDING_COMPLETED] ?: false

    val settingsFlow: Flow<AppSettings> = safeData.map(::settings)

    // Notification dispatch must not fall back to enabled after a failed preference read.
    suspend fun notificationSettings(): AppSettings = settings(dataStore.data.first())

    private fun settings(prefs: Preferences): AppSettings {
        val theme = prefs[KEY_THEME_MODE]
            ?.let { raw -> ThemeMode.entries.firstOrNull { it.name == raw } }
            ?: ThemeMode.SYSTEM
        val preview = prefs[KEY_NOTIFICATION_PREVIEW]
            ?.let { raw -> NotificationPreviewMode.entries.firstOrNull { it.name == raw } }
            ?: NotificationPreviewMode.GENERIC_PRIVATE
        val sandboxFlag = if (allowLocalSandboxFeature) {
            prefs[KEY_LOCAL_SANDBOX_ENABLED] ?: false
        } else {
            false
        }
        return AppSettings(
            themeMode = theme,
            notificationsEnabled = prefs[KEY_NOTIFICATIONS_ENABLED] ?: true,
            notificationSoundEnabled = prefs[KEY_NOTIFICATION_SOUND_ENABLED] ?: true,
            notificationPreviewMode = preview,
            localSandboxEnabled = sandboxFlag,
        )
    }

    private val safeData: Flow<Preferences>
        get() = dataStore.data.catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }

    suspend fun saveProfileDisplayName(name: String, markOnboardingCompleted: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_DISPLAY_NAME] = name
            if (markOnboardingCompleted) {
                prefs[KEY_ONBOARDING_COMPLETED] = true
            }
        }
    }

    suspend fun setThemeMode(themeMode: ThemeMode) {
        dataStore.edit { prefs ->
            prefs[KEY_THEME_MODE] = themeMode.name
        }
    }

    suspend fun setNotificationsEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_NOTIFICATIONS_ENABLED] = enabled
        }
    }

    suspend fun setNotificationSoundEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_NOTIFICATION_SOUND_ENABLED] = enabled
        }
    }

    suspend fun setNotificationPreviewMode(mode: NotificationPreviewMode) {
        dataStore.edit { prefs ->
            prefs[KEY_NOTIFICATION_PREVIEW] = mode.name
        }
    }

    suspend fun setLocalSandboxEnabled(enabled: Boolean) {
        if (!allowLocalSandboxFeature) return
        dataStore.edit { prefs ->
            prefs[KEY_LOCAL_SANDBOX_ENABLED] = enabled
        }
    }

    companion object {
        const val DATASTORE_FILE_NAME = "inner_circle_prefs.preferences_pb"
        private val KEY_DISPLAY_NAME = stringPreferencesKey("display_name")
        private val KEY_ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        private val KEY_NOTIFICATIONS_ENABLED = booleanPreferencesKey("notifications_enabled")
        private val KEY_NOTIFICATION_SOUND_ENABLED = booleanPreferencesKey("notification_sound_enabled")
        private val KEY_NOTIFICATION_PREVIEW = stringPreferencesKey("notification_preview_mode")
        private val KEY_LOCAL_SANDBOX_ENABLED = booleanPreferencesKey("local_sandbox_enabled")
    }
}
