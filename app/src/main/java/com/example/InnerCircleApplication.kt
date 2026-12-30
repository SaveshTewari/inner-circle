package com.example

import android.app.Application
import androidx.work.Configuration
import com.example.messaging.DeliveryAccount
import com.example.security.MasterKeyProvider
import com.example.messaging.SyncPass
import com.example.messaging.SyncWork
import com.example.messaging.SyncTiming
import kotlinx.coroutines.CancellationException
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import com.example.data.local.EncryptedDatabaseProvider
import com.example.data.local.PreferencesDataStore
import com.example.security.AndroidKeyStoreMasterKeyProvider
import com.example.security.DatabasePassphraseVault
import com.example.security.FileSecretBlobStore
import com.example.security.LocalIdentityManager
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

open class InnerCircleApplication : Application(), Configuration.Provider {

    override val workManagerConfiguration get() = Configuration.Builder().build()

    // No runtime selector. Offline manifests use this base application.
    internal open val transportFactory: ((AppContainer) -> DeliveryAccount)? = null

    internal val syncTiming = SyncTiming()
    internal open fun startMessaging() = Unit

    internal val deliveryAccount: DeliveryAccount?
        get() = if (transportFactory != null && vaultBootState.value is VaultBootState.Ready) account else null

    private val account: DeliveryAccount? by lazy {
        val factory = transportFactory ?: return@lazy null
        factory((vaultBootState.value as VaultBootState.Ready).container)
    }

    internal suspend fun listenWhileStarted() {
        if (transportFactory == null) return
        vaultBootState.collectLatest { boot ->
            if (boot is VaultBootState.Ready) {
                boot.container.preferencesDataStore.onboardingCompletedFlow.distinctUntilChanged().collectLatest { onboarded ->
                    if (onboarded) deliveryAccount?.listen { requestSync() }
                }
            }
        }
    }

    internal open suspend fun backgroundSync(): SyncPass? {
        if (transportFactory == null) return null
        val ready = vaultBootstrapCoordinator.ensureInitialized() as? VaultBootState.Ready ?: return null
        if (!ready.container.preferencesDataStore.readOnboardingCompleted()) return null
        return deliveryAccount?.takeIf { it.enrolled() }
    }

    internal fun requestSync() {
        if (transportFactory == null) return
        appScope.launch { scheduleSync(poll = false) }
    }

    internal suspend fun scheduleSync(poll: Boolean) {
        try {
            if (poll && deliveryAccount?.enrolled() != true) return
            SyncWork.wake(this, poll)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The next trigger will rediscover the encrypted queue.
        }
    }

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Singleton DataStore per process: prevents duplicate DataStore file lock crashes on vault retry.
    private val preferencesDataStore: PreferencesDataStore by lazy {
        val dataStore: DataStore<Preferences> = PreferenceDataStoreFactory.create(
            scope = appScope,
            produceFile = {
                applicationContext.preferencesDataStoreFile(PreferencesDataStore.DATASTORE_FILE_NAME)
            },
        )
        PreferencesDataStore(
            dataStore = dataStore,
            allowLocalSandboxFeature = BuildConfig.ENABLE_LOCAL_SANDBOX,
        )
    }

    internal open val masterKeyProvider: MasterKeyProvider by lazy { AndroidKeyStoreMasterKeyProvider() }
    internal val blobStore by lazy { FileSecretBlobStore(File(noBackupFilesDir, "inner_circle_vault")) }

    internal open val vaultBootstrapCoordinator: VaultBootstrapCoordinator by lazy {
        val passphraseVault = DatabasePassphraseVault(
            masterKeyProvider = masterKeyProvider,
            blobStore = blobStore,
        )
        val localIdentityManager = LocalIdentityManager(
            masterKeyProvider = masterKeyProvider,
            blobStore = blobStore,
        )
        val databaseProvider = EncryptedDatabaseProvider(
            context = applicationContext,
            passphraseVault = passphraseVault,
        )
        VaultBootstrapCoordinator(
            preferencesDataStore = preferencesDataStore,
            localIdentityManager = localIdentityManager,
            allowLocalSandboxOption = BuildConfig.ENABLE_LOCAL_SANDBOX,
            openDatabase = databaseProvider::openEncryptedDatabase,
            deviceIdentity = com.example.pairing.AnchoredIdentity(
                masterKeyProvider, blobStore, com.example.pairing.AndroidHardware::load,
            ),
        )
    }

    val vaultBootState: StateFlow<VaultBootState>
        get() = vaultBootstrapCoordinator.bootState

    fun ensureVaultInitialized() {
        appScope.launch {
            vaultBootstrapCoordinator.ensureInitialized()
        }
    }

    fun retryVaultInitialization() {
        appScope.launch {
            vaultBootstrapCoordinator.retry()
        }
    }
}
