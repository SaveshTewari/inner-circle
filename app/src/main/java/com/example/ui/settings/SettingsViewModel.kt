package com.example.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.repository.ConversationRepository
import com.example.data.repository.SettingsRepository
import com.example.data.repository.UserProfileRepository
import com.example.domain.model.AppSettings
import com.example.domain.model.SecurityControlItem
import com.example.domain.model.SecurityControlStatus
import com.example.domain.model.ThemeMode
import com.example.domain.model.UserProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsUiState(
    val profile: UserProfile = UserProfile(displayName = "", localIdentityId = ""),
    val settings: AppSettings = AppSettings(),
    val showLocalSandboxOption: Boolean = false,
    val sqlCipherVersion: String = "",
    val securityControls: List<SecurityControlItem> = emptyList(),
    val showClearDialog: Boolean = false,
    val showEditNameDialog: Boolean = false,
    val editNameDraft: String = "",
    val editNameError: String? = null,
    val actionErrorMessage: String? = null,
)

class SettingsViewModel(
    private val userProfileRepository: UserProfileRepository,
    private val settingsRepository: SettingsRepository,
    private val conversationRepository: ConversationRepository,
    private val allowLocalSandboxOption: Boolean,
    private val sqlCipherVersion: String,
) : ViewModel() {

    private val dialogState = MutableStateFlow(DialogState())

    private val production = com.example.BuildConfig.BUILD_TYPE == "production"
    private val localTransport = com.example.BuildConfig.BUILD_TYPE == "firebaseLocal"
    private val securityItems = listOf(
        SecurityControlItem(
            title = if (production) "Firebase delivery" else if (localTransport) "Local emulator access" else "Offline access",
            summary = if (production) "Anonymous enrolment and encrypted delivery over HTTPS. No contacts or location access."
                else if (localTransport) "Internet permission for local emulator testing only. No production service."
                else "Optional camera and notification access. No internet, contacts or location permissions.",
            status = SecurityControlStatus.IMPLEMENTED_STAGE_1,
            stageLabel = "Implemented · Stage 1",
        ),
        SecurityControlItem(
            title = "Cloud Backup & Transfer Exclusion",
            summary = "android:allowBackup=false plus explicit API 24–36 backup and device-transfer exclusions.",
            status = SecurityControlStatus.IMPLEMENTED_STAGE_1,
            stageLabel = "Implemented · Stage 1",
        ),
        SecurityControlItem(
            title = "SQLCipher Local Database & Keystore Key Wrapping",
            summary = "Room database configured with net.zetetic:sqlcipher-android and Android Keystore AES-256-GCM key wrapping (fail-closed). Physical-device encryption verification required before distribution.",
            status = SecurityControlStatus.IMPLEMENTED_UNVERIFIED_ON_DEVICE,
            stageLabel = "Configured · Device Check Pending",
        ),
        SecurityControlItem(
            title = "Sensitive Clipboard Flag",
            summary = "Copied message text is flagged with EXTRA_IS_SENSITIVE on Android 13+.",
            status = SecurityControlStatus.IMPLEMENTED_STAGE_1,
            stageLabel = "Implemented · Stage 1",
        ),
        SecurityControlItem(
            title = "Cryptographic Device Pairing & Invitations",
            summary = "Asymmetric device identity keys and expiring single-use anti-replay invitations.",
            status = SecurityControlStatus.IMPLEMENTED_UNVERIFIED_ON_DEVICE,
            stageLabel = "Stage 2 · Device check pending",
        ),
        SecurityControlItem(
            title = "End-to-End Encryption (E2EE)",
            summary = if (production) "Compare all safety number groups with your contact in person before messaging." else "Offline libsignal sessions. Compare safety numbers with your contacts in person. Device checks and independent review are pending.",
            status = SecurityControlStatus.IMPLEMENTED_UNVERIFIED_ON_DEVICE,
            stageLabel = if (production) "Version 1" else "Stage 3 · Offline",
        ),
        SecurityControlItem(
            title = if (production) "Encrypted Internet Messaging" else "Encrypted Internet Messaging & Push",
            summary = if (production) "Both contacts must bind signed account codes. Sync or reopen to receive messages. No push."
                else if (localTransport) "Signed account codes enable encrypted test delivery. Sync on activity or reopen. No push."
                else "Verified pairs can queue encrypted messages locally. Internet delivery and push are disabled.",
            status = if (production || localTransport) SecurityControlStatus.IMPLEMENTED_UNVERIFIED_ON_DEVICE else SecurityControlStatus.PLANNED_FUTURE_STAGE,
            stageLabel = if (production) "Version 1" else if (localTransport) "Local test · Version 1" else "Offline candidate · Version 1",
        ),
    )

    val uiState: StateFlow<SettingsUiState> = combine(
        userProfileRepository.userProfileFlow,
        settingsRepository.settingsFlow,
        dialogState,
    ) { profile, settings, dialogs ->
        SettingsUiState(
            profile = profile,
            settings = settings,
            showLocalSandboxOption = allowLocalSandboxOption,
            sqlCipherVersion = sqlCipherVersion,
            securityControls = securityItems,
            showClearDialog = dialogs.showClearDialog,
            showEditNameDialog = dialogs.showEditNameDialog,
            editNameDraft = dialogs.editNameDraft,
            editNameError = dialogs.editNameError,
            actionErrorMessage = dialogs.actionErrorMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SettingsUiState(
            showLocalSandboxOption = allowLocalSandboxOption,
            sqlCipherVersion = sqlCipherVersion,
            securityControls = securityItems,
        ),
    )

    fun clearActionError() {
        dialogState.update { it.copy(actionErrorMessage = null) }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settingsRepository.setThemeMode(mode) }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setNotificationsEnabled(enabled) }
    }

    fun setNotificationSoundEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setNotificationSoundEnabled(enabled) }
    }


    fun setLocalSandboxEnabled(enabled: Boolean) {
        if (!allowLocalSandboxOption) return
        viewModelScope.launch {
            try {
                settingsRepository.setLocalSandboxEnabled(enabled)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                dialogState.update {
                    it.copy(actionErrorMessage = "Unable to update local sandbox state safely.")
                }
            }
        }
    }

    fun openEditNameDialog(currentName: String) {
        dialogState.update {
            it.copy(showEditNameDialog = true, editNameDraft = currentName, editNameError = null)
        }
    }

    fun onEditNameDraftChanged(draft: String) {
        dialogState.update { it.copy(editNameDraft = draft, editNameError = null) }
    }

    fun dismissEditNameDialog() {
        dialogState.update { it.copy(showEditNameDialog = false, editNameError = null) }
    }

    fun saveDisplayName() {
        val draft = dialogState.value.editNameDraft
        viewModelScope.launch {
            val result = userProfileRepository.updateDisplayName(draft)
            if (result.isSuccess) {
                dialogState.update { it.copy(showEditNameDialog = false, editNameError = null) }
            } else {
                dialogState.update {
                    it.copy(editNameError = result.exceptionOrNull()?.message ?: "Invalid name.")
                }
            }
        }
    }

    fun requestClearConversations() {
        dialogState.update { it.copy(showClearDialog = true) }
    }

    fun dismissClearConversations() {
        dialogState.update { it.copy(showClearDialog = false) }
    }

    fun confirmClearConversations(onCleared: () -> Unit) {
        dialogState.update { it.copy(showClearDialog = false) }
        viewModelScope.launch {
            try {
                conversationRepository.clearAllLocalConversations()
                if (allowLocalSandboxOption) {
                    settingsRepository.setLocalSandboxEnabled(false)
                }
                onCleared()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                dialogState.update {
                    it.copy(actionErrorMessage = "Unable to clear local conversations safely.")
                }
            }
        }
    }

    private data class DialogState(
        val showClearDialog: Boolean = false,
        val showEditNameDialog: Boolean = false,
        val editNameDraft: String = "",
        val editNameError: String? = null,
        val actionErrorMessage: String? = null,
    )
}
