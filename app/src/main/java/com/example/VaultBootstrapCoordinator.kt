package com.example

import com.example.data.local.EncryptedDatabaseState
import com.example.data.local.PreferencesDataStore
import com.example.data.repository.UserProfileRepository
import com.example.domain.model.AppSettings
import com.example.domain.model.ThemeMode
import com.example.security.EncryptedVaultException
import com.example.security.LocalIdentityManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Lifecycle state of Inner Circle's encrypted local vault bootstrap.
 */
sealed interface VaultBootState {
    data class Loading(val themeMode: ThemeMode = ThemeMode.SYSTEM) : VaultBootState

    data class Ready(
        val container: AppContainer,
        val initialSettings: AppSettings = AppSettings(),
        val initialOnboardingCompleted: Boolean? = null,
        val initialHasLocalIdentity: Boolean? = null,
    ) : VaultBootState

    data class FailedClosed(
        val errorCode: String,
        val userSafeReason: String,
        val themeMode: ThemeMode = ThemeMode.SYSTEM,
    ) : VaultBootState
}

/**
 * Concurrency-safe, idempotent bootstrap coordinator for Inner Circle's local security vault.
 *
 * Guarantees:
 * - Executes all Keystore, local identity consistency, v1->v2 migration, and SQLCipher database
 *   open operations off the main UI thread on [ioDispatcher].
 * - Uses a [Mutex] so concurrent startup or retry calls can never open duplicate Room databases,
 *   race on key generation, or produce conflicting file writes.
 * - Strictly idempotent once [VaultBootState.Ready] is reached.
 * - Verifies consistency across onboarding completion, local identity existence/decryption,
 *   database existence, and Keystore key availability; fails closed without data loss on mismatch.
 */
class VaultBootstrapCoordinator(
    private val preferencesDataStore: PreferencesDataStore,
    private val localIdentityManager: LocalIdentityManager,
    private val allowLocalSandboxOption: Boolean,
    private val openDatabase: (requireExistingDatabase: Boolean) -> EncryptedDatabaseState,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val deviceIdentity: com.example.pairing.DeviceIdentity? = null,
) {

    private val mutex = Mutex()
    private val _bootState = MutableStateFlow<VaultBootState>(VaultBootState.Loading())
    val bootState: StateFlow<VaultBootState> = _bootState.asStateFlow()

    suspend fun ensureInitialized(): VaultBootState = runBootstrap(isRetry = false)

    suspend fun retry(): VaultBootState = runBootstrap(isRetry = true)

    private suspend fun runBootstrap(isRetry: Boolean): VaultBootState = mutex.withLock {
        val current = _bootState.value
        if (current is VaultBootState.Ready) {
            return@withLock current
        }
        if (!isRetry && current is VaultBootState.FailedClosed) {
            return@withLock current
        }

        val initialSettings = runCatching {
            withContext(ioDispatcher) { preferencesDataStore.settingsFlow.first() }
        }.getOrDefault(AppSettings())
        val currentTheme = initialSettings.themeMode

        _bootState.value = VaultBootState.Loading(themeMode = currentTheme)

        val resolved = withContext(ioDispatcher) {
            try {
                val onboardingCompleted = preferencesDataStore.readOnboardingCompleted()

                // 1. Verify onboarding <-> local identity <-> Keystore consistency (migrating v1->v2 if present)
                val existingIdentity = localIdentityManager.verifyConsistencyAndRead(
                    onboardingCompleted = onboardingCompleted,
                )

                // 2. Open and verify encrypted SQLCipher Room database (migrating v1->v2 passphrase if present)
                // The database opens before onboarding can write the first identity.
                when (val dbState = openDatabase(onboardingCompleted || existingIdentity != null)) {
                    is EncryptedDatabaseState.FailedClosed -> {
                        VaultBootState.FailedClosed(
                            errorCode = dbState.errorCode,
                            userSafeReason = dbState.userSafeReason,
                            themeMode = currentTheme,
                        )
                    }
                    is EncryptedDatabaseState.Ready -> {
                        val profileRepository = UserProfileRepository(
                            preferencesDataStore = preferencesDataStore,
                            localIdentityManager = localIdentityManager,
                            ioDispatcher = ioDispatcher,
                        )
                        val container = AppContainer(
                            preferencesDataStore = preferencesDataStore,
                            localIdentityManager = localIdentityManager,
                            userProfileRepository = profileRepository,
                            databaseState = dbState,
                            deviceIdentity = deviceIdentity,
                            allowLocalSandboxOption = allowLocalSandboxOption,
                        )
                        if (onboardingCompleted) {
                            try {
                                container.pairing?.snapshot()
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                // A failed device check blocks pairing independently of local access.
                            }
                        }
                        VaultBootState.Ready(
                            container = container,
                            initialSettings = initialSettings,
                            initialOnboardingCompleted = onboardingCompleted,
                            initialHasLocalIdentity = existingIdentity != null,
                        )
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: EncryptedVaultException) {
                VaultBootState.FailedClosed(
                    errorCode = e.code,
                    userSafeReason = e.message ?: "Encrypted local vault failed closed.",
                    themeMode = currentTheme,
                )
            } catch (_: Exception) {
                VaultBootState.FailedClosed(
                    errorCode = "VAULT_BOOTSTRAP_FAILED",
                    userSafeReason = "Encrypted storage could not be verified safely. Existing data was preserved untouched.",
                    themeMode = currentTheme,
                )
            }
        }

        _bootState.value = resolved
        resolved
    }
}
