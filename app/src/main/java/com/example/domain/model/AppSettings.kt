package com.example.domain.model

enum class ThemeMode {
    SYSTEM,
    DARK,
    LIGHT,
    AMOLED_DARK,
}

enum class NotificationPreviewMode {
    /** Private default: displays only a generic "New message." text. */
    GENERIC_PRIVATE,

    /** Legacy preference. Always rendered as generic private text. */
    SENDER_ONLY,
}

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val notificationsEnabled: Boolean = true,
    val notificationSoundEnabled: Boolean = true,
    val notificationPreviewMode: NotificationPreviewMode = NotificationPreviewMode.GENERIC_PRIVATE,
    val localSandboxEnabled: Boolean = false,
)

enum class SecurityControlStatus {
    IMPLEMENTED_STAGE_1,
    IMPLEMENTED_UNVERIFIED_ON_DEVICE,
    PLANNED_FUTURE_STAGE,
}

data class SecurityControlItem(
    val title: String,
    val summary: String,
    val status: SecurityControlStatus,
    val stageLabel: String,
)
