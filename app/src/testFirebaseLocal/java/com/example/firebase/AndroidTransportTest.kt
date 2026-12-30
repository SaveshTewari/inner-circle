package com.example.firebase

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.*
import com.example.data.local.*
import com.example.domain.model.AppSettings
import com.example.domain.model.MessageDeliveryState.DELIVERED
import com.example.messaging.*
import com.example.pairing.PairingCoordinator
import com.example.pairing.peerId
import com.example.security.FileSecretBlobStore
import com.example.security.LocalIdentityManager
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

// Replace only device storage and identity. Keep the real application factory, listener,
// bootstrap path, WorkManager entry point, HTTP client and Android notification sink.
class VaultFixtureApp : LocalTransportApplication() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val device by lazy { testPair() }
    override val masterKeyProvider = JvmAesGcmTestMasterKeyProvider()
    val db by lazy { Room.databaseBuilder(this, InnerCircleDatabase::class.java, "fixture").build() }
    override val vaultBootstrapCoordinator by lazy {
        val store = PreferenceDataStoreFactory.create(scope = scope) { File(filesDir, "test.preferences_pb") }
        VaultBootstrapCoordinator(PreferencesDataStore(store, false),
            LocalIdentityManager(masterKeyProvider, blobStore), false,
            { EncryptedDatabaseState.Ready(db, "JVM") }, deviceIdentity = { device })
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidTransportTest {
    @Test fun installedManifestChoosesLocalOnlyProvider() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertEquals(LocalTransportApplication::class.java, app.javaClass)
        assertTrue(app.packageName.endsWith(".firebaselocal"))
        assertTrue(Manifest.permission.INTERNET in app.packageManager
            .getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions!!)
        assertFalse(BuildConfig.ENABLE_LOCAL_SANDBOX)
        assertNull((app as LocalTransportApplication).deliveryAccount)
        assertNotNull(app.transportFactory)
    }

    @Test fun resolverPinsBothPortsAndRejectsOverrides() {
        for (path in listOf(SIGNUP, REFRESH, "/v1/$ROOT:commit", "/v1/$ROOT/accounts/a/peers/b/pairs/c")) {
            val url = endpoint(path)
            assertEquals("http", url.protocol)
            assertEquals("127.0.0.1", url.host)
            assertEquals(if (path.startsWith("/v1/")) 18080 else 19099, url.port)
            assertNull(url.userInfo)
        }
        for (path in listOf("https://firestore.googleapis.com", "//example.invalid", "$SIGNUP&key=live",
            "/v1/projects/live/databases/(default)/documents:commit", "/v1/$ROOT/accounts/../foo",
            "/v1/$ROOT/accounts/@example.invalid", "/v1/$ROOT/accounts/u?url=https://example.invalid")) {
            assertThrows(IllegalStateException::class.java) { endpoint(path) }
        }
    }

    @Config(application = VaultFixtureApp::class)
    @Test fun coldWorkerOnboardingListenerAndPrivateRoundTrip() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<VaultFixtureApp>()
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        val remoteDb = Room.inMemoryDatabaseBuilder(app, InnerCircleDatabase::class.java).build()
        val manager = app.getSystemService(ConnectivityManager::class.java)
        val network = shadowOf(manager)
        val listener = launch(Dispatchers.IO) { app.listenWhileStarted() }
        try {
            suspend fun worker() = TestListenableWorkerBuilder<SyncWorker>(app).build().doWork()
            assertEquals(ListenableWorker.Result.success(), worker())
            val container = (app.vaultBootState.value as VaultBootState.Ready).container
            val account = requireNotNull(app.deliveryAccount)
            assertTrue(account is AndroidFirebase)
            val relay = account as AndroidFirebase
            assertTrue(runCatching { account.enrol() }.isFailure)
            assertNull(app.backgroundSync())
            val before = network.networkCallbacks.toSet()
            container.userProfileRepository.completeOnboarding("Test").getOrThrow()
            withTimeout(10000) { while ((network.networkCallbacks - before).isEmpty()) delay(25) }
            val callback = (network.networkCallbacks - before).single()
            assertFalse(account.enrolled())
            assertNull(app.backgroundSync())
            account.enrol()
            assertSame(account, app.backgroundSync())
            assertEquals(0, relay.activePeerCount())
            val job = WorkManager.getInstance(app).getWorkInfosForUniqueWork(SyncWork.EVENT).get().first()
            assertEquals(NetworkType.CONNECTED, job.constraints.requiredNetworkType)
            assertEquals(setOf(SyncWorker::class.java.name), job.tags)

            val remoteKeys = testPair()
            val peer = peerId(remoteKeys.public.encoded)
            val mine = peerId(app.device.public.encoded)
            val pairing = requireNotNull(container.pairing)
            val remote = PairingCoordinator(remoteDb, { remoteKeys })
            val route = pairForDelivery(remote, pairing)
            val session = FirebaseSession(JvmAesGcmTestMasterKeyProvider(),
                FileSecretBlobStore(File(app.noBackupFilesDir, "remote")))
            session.enrol()
            val binding = DeviceBinding(remoteDb, remote, session)
            val sync = FirebaseSync(remoteDb, remote, session, MutableStateFlow(true), { AppSettings() }, {})
            val proof = binding.offer(mine)
            binding.accept(mine, account.offer(peer))
            account.accept(peer, proof)
            assertEquals(Membership.PENDING, account.membership(peer))
            sync.run()
            assertEquals(ListenableWorker.Result.success(), worker())
            assertEquals(Membership.ACTIVE, account.membership(peer))
            assertEquals(1, relay.activePeerCount())
            val restored = app.transportFactory(container)
            assertTrue(restored.enrolled())
            assertEquals(Membership.ACTIVE, restored.membership(peer))
            assertFalse(restored.run().interrupted)

            val sender = remote.messaging(mine, route)
            sender.send("synthetic private text").accepted()
            sync.run()
            shadowOf(app as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            val notifications = app.getSystemService(NotificationManager::class.java)
            val info = manager.activeNetworkInfo
            network.setActiveNetworkInfo(null)
            assertEquals(0, relay.activePeerCount())
            assertEquals(ListenableWorker.Result.retry(), worker())
            assertTrue(notifications.activeNotifications.isEmpty())
            network.setActiveNetworkInfo(info)
            callback.onAvailable(requireNotNull(manager.activeNetwork))
            listener.cancelAndJoin()
            assertFalse(callback in network.networkCallbacks)
            assertEquals(ListenableWorker.Result.success(), worker())
            val alert = notifications.activeNotifications.single().notification
            assertEquals("New message.", alert.extras.getString(Notification.EXTRA_TEXT))
            assertEquals("messages_v2", alert.channelId)
            val channel = notifications.getNotificationChannel(alert.channelId)
            assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.importance)
            assertTrue(channel.shouldVibrate())
            assertEquals(Notification.VISIBILITY_PRIVATE, alert.visibility)
            val public = requireNotNull(alert.publicVersion)
            assertEquals("Inner Circle", public.extras.getString(Notification.EXTRA_TITLE))
            assertEquals("New message", public.extras.getString(Notification.EXTRA_TEXT))
            assertNull(public.contentIntent)
            for (version in listOf(alert, public)) {
                assertFalse(version.extras.keySet().any {
                    val value = version.extras.get(it).toString()
                    "synthetic private text" in value || route in value || peer in value
                })
            }
            assertNull(shadowOf(alert.contentIntent).savedIntent.extras)
            sync.run()
            assertEquals(DELIVERED, remoteDb.messageDao().observeMessagesForConversation(route).first().single().deliveryState)
            pairing.revoke(pairing.snapshot().contacts.single())
            assertEquals(ListenableWorker.Result.success(), worker())
            assertTrue(runCatching { account.accept(peer, proof) }.isFailure)
            val routes = session.routes()
            val id = routes.keys().next()
            assertEquals("revoked", session.remoteState(Mailbox(id, routes.getJSONObject(id))))
        } finally {
            listener.cancelAndJoin()
            app.scope.cancel()
            remoteDb.close()
            app.db.close()
            WorkManagerTestInitHelper.closeWorkDatabase()
        }
    }
}
