package com.example

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.example.data.local.EncryptedDatabaseState
import com.example.data.local.InnerCircleDatabase
import com.example.data.local.PreferencesDataStore
import com.example.data.repository.ConversationRepository
import com.example.data.repository.DatabaseTransactionRunner
import com.example.data.repository.SettingsRepository
import com.example.data.repository.UserProfileRepository
import com.example.networking.Stage1DisabledTransport
import com.example.notifications.Stage1DisabledNotificationBridge
import com.example.security.LocalIdentityManager
import com.example.security.MasterKeyProvider
import com.example.security.SecretBlobStore

/**
 * Simple, lightweight constructor-injection container for Inner Circle Stage 1.
 * Avoids heavy DI frameworks while supporting full test injection.
 * Production instances are created asynchronously off the main thread by [VaultBootstrapCoordinator].
 */
class AppContainer(
    val preferencesDataStore: PreferencesDataStore,
    val localIdentityManager: LocalIdentityManager,
    val userProfileRepository: UserProfileRepository,
    val databaseState: EncryptedDatabaseState,
    val allowLocalSandboxOption: Boolean,
    val networkTransport: Stage1DisabledTransport = Stage1DisabledTransport(),
    val notificationBridge: Stage1DisabledNotificationBridge = Stage1DisabledNotificationBridge(),
    deviceIdentity: com.example.pairing.DeviceIdentity? = null,
) {

    internal val pairing = if (databaseState is EncryptedDatabaseState.Ready && deviceIdentity != null) {
        com.example.pairing.PairingCoordinator(databaseState.database, deviceIdentity)
    } else null

    internal fun canQueue(route: String) =
        if (pairing != null && databaseState is EncryptedDatabaseState.Ready)
            databaseState.database.deliveryDao().canCompose(route)
        else kotlinx.coroutines.flow.flowOf(false)

    internal fun encryption(peerIdentityId: String) = pairing?.encryption(peerIdentityId)

    private val conversationRepositoryOrNull: ConversationRepository? =
        when (databaseState) {
            is EncryptedDatabaseState.Ready -> ConversationRepository(
                conversationDao = databaseState.database.conversationDao(),
                messageDao = databaseState.database.messageDao(),
                allowLocalSandboxFeature = allowLocalSandboxOption,
                transactionRunner = DatabaseTransactionRunner.forRoom(databaseState.database),
            )
            is EncryptedDatabaseState.FailedClosed -> null
        }

    val sqlCipherVersion: String = when (databaseState) {
        is EncryptedDatabaseState.Ready -> databaseState.sqlCipherVersion
        is EncryptedDatabaseState.FailedClosed -> ""
    }

    val settingsRepository: SettingsRepository = SettingsRepository(
        preferencesDataStore = preferencesDataStore,
        conversationRepository = conversationRepositoryOrNull,
    )

    fun requireConversationRepository(): ConversationRepository =
        requireNotNull(conversationRepositoryOrNull) {
            "ConversationRepository is unavailable because the encrypted vault failed closed."
        }

    companion object {
        fun createForTesting(
            database: InnerCircleDatabase,
            dataStore: DataStore<Preferences>,
            masterKeyProvider: MasterKeyProvider,
            blobStore: SecretBlobStore,
            allowLocalSandboxOption: Boolean = true,
            sqlCipherVersionLabel: String = "in-memory-jvm-test",
        ): AppContainer {
            val preferences = PreferencesDataStore(
                dataStore = dataStore,
                allowLocalSandboxFeature = allowLocalSandboxOption,
            )
            val localIdentityManager = LocalIdentityManager(
                masterKeyProvider = masterKeyProvider,
                blobStore = blobStore,
            )
            val profileRepository = UserProfileRepository(
                preferencesDataStore = preferences,
                localIdentityManager = localIdentityManager,
            )
            return AppContainer(
                preferencesDataStore = preferences,
                localIdentityManager = localIdentityManager,
                userProfileRepository = profileRepository,
                databaseState = EncryptedDatabaseState.Ready(
                    database = database,
                    sqlCipherVersion = sqlCipherVersionLabel,
                ),
                allowLocalSandboxOption = allowLocalSandboxOption,
            )
        }
    }
}
