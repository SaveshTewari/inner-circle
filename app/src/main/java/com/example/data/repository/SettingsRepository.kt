package com.example.data.repository

import com.example.data.local.PreferencesDataStore
import com.example.domain.model.AppSettings
import com.example.domain.model.NotificationPreviewMode
import com.example.domain.model.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class SettingsRepository(
    private val preferencesDataStore: PreferencesDataStore,
    private val conversationRepository: ConversationRepository?,
) {
    private val sandboxToggleMutex = Mutex()

    // Room commits first. A crash before DataStore catches up must never remove history.
    val settingsFlow: Flow<AppSettings> = conversationRepository?.let { repo ->
        preferencesDataStore.settingsFlow.combine(repo.sandboxActive) { settings, active ->
            settings.copy(localSandboxEnabled = active)
        }
    } ?: preferencesDataStore.settingsFlow

    suspend fun setThemeMode(mode: ThemeMode) {
        preferencesDataStore.setThemeMode(mode)
    }

    suspend fun setNotificationsEnabled(enabled: Boolean) {
        preferencesDataStore.setNotificationsEnabled(enabled)
    }

    suspend fun setNotificationSoundEnabled(enabled: Boolean) {
        preferencesDataStore.setNotificationSoundEnabled(enabled)
    }

    suspend fun setNotificationPreviewMode(mode: NotificationPreviewMode) {
        preferencesDataStore.setNotificationPreviewMode(mode)
    }

    suspend fun setLocalSandboxEnabled(enabled: Boolean) {
        sandboxToggleMutex.withLock {
            conversationRepository?.setLocalSandboxActive(enabled)
            preferencesDataStore.setLocalSandboxEnabled(enabled)
        }
    }
}
