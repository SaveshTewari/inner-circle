package com.example

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.InnerCircleDatabase
import com.example.data.local.PreferencesDataStore
import com.example.data.repository.ConversationRepository
import com.example.data.repository.SettingsRepository
import com.example.data.repository.UserProfileRepository
import com.example.domain.model.IdentityTrustState
import com.example.domain.model.MessageDeliveryState
import com.example.domain.model.ThemeMode
import com.example.security.FileSecretBlobStore
import com.example.security.LocalIdentityManager
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Local persistence, DAO, repository, and DataStore verification tests running on JVM/Robolectric.
 * NOTE: These tests verify application logic and Room persistence semantics; they do NOT replace
 * on-device SQLCipher/Android Keystore cryptographic verification.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocalPersistenceAndRepositoryTest {

    private lateinit var context: Context
    private lateinit var tempDir: File
    private lateinit var db: InnerCircleDatabase
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var keyProvider: JvmAesGcmTestMasterKeyProvider
    private lateinit var blobStore: FileSecretBlobStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = Files.createTempDirectory("ic_repo_test").toFile()
        db = Room.inMemoryDatabaseBuilder(context, InnerCircleDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dataStoreScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        keyProvider = JvmAesGcmTestMasterKeyProvider()
        blobStore = FileSecretBlobStore(File(tempDir, "vault"))
    }

    @After
    fun tearDown() {
        db.close()
        dataStoreScope.cancel()
    }

    private fun createPreferences(allowSandbox: Boolean = true): PreferencesDataStore {
        val ds = PreferenceDataStoreFactory.create(
            scope = dataStoreScope,
            produceFile = { File(tempDir, "test_prefs_${System.nanoTime()}.preferences_pb") },
        )
        return PreferencesDataStore(ds, allowLocalSandboxFeature = allowSandbox)
    }

    @Test
    fun `profile onboarding validates inputs and persists display name and local identity across restart`() = runTest {
        val prefsFile = File(tempDir, "restart_prefs.preferences_pb")
        val job1 = SupervisorJob()
        val scope1 = CoroutineScope(Dispatchers.IO + job1)
        val ds1 = PreferenceDataStoreFactory.create(
            scope = scope1,
            produceFile = { prefsFile },
        )
        val identityManager1 = LocalIdentityManager(keyProvider, blobStore)
        val repo1 = UserProfileRepository(
            preferencesDataStore = PreferencesDataStore(ds1, allowLocalSandboxFeature = true),
            localIdentityManager = identityManager1,
            ioDispatcher = Dispatchers.Unconfined,
        )

        // Reject invalid inputs
        assertTrue(repo1.completeOnboarding("").isFailure)
        assertTrue(repo1.completeOnboarding("     ").isFailure)
        assertTrue(repo1.completeOnboarding("A".repeat(41)).isFailure)

        val created = repo1.completeOnboarding("  Maya   Patel  ").getOrThrow()
        assertEquals("Maya Patel", created.displayName)
        assertEquals(IdentityTrustState.UNVERIFIED_LOCAL, created.identityTrustState)
        assertTrue(created.onboardingCompleted)
        assertEquals(64, created.localIdentityId.length)

        // Cleanly shut down first DataStore instance before reopening same file (simulates process restart)
        scope1.cancel()
        job1.join()

        val job2 = SupervisorJob()
        val scope2 = CoroutineScope(Dispatchers.IO + job2)
        val ds2 = PreferenceDataStoreFactory.create(
            scope = scope2,
            produceFile = { prefsFile },
        )
        val repo2 = UserProfileRepository(
            preferencesDataStore = PreferencesDataStore(ds2, allowLocalSandboxFeature = true),
            localIdentityManager = LocalIdentityManager(keyProvider, blobStore),
            ioDispatcher = Dispatchers.Unconfined,
        )
        val restored = repo2.userProfileFlow.first()
        assertEquals("Maya Patel", restored.displayName)
        assertEquals(created.localIdentityId, restored.localIdentityId)
        assertTrue(restored.onboardingCompleted)

        scope2.cancel()
        job2.join()
    }

    @Test
    fun `messages persist across database reopen with long text unicode emojis and accurate deletion`() = runTest {
        val dbName = "restart_persist_${System.nanoTime()}.db"
        val fileDb1 = Room.databaseBuilder(context, InnerCircleDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        val repo1 = ConversationRepository(
            conversationDao = fileDb1.conversationDao(),
            messageDao = fileDb1.messageDao(),
            allowLocalSandboxFeature = true,
            ioDispatcher = Dispatchers.Unconfined,
        )

        // Default launch starts empty
        assertTrue(repo1.conversationsFlow.first().isEmpty())

        // Create isolated test thread
        val conv = repo1.createLocalConversation("Amina Chen").getOrThrow()
        assertEquals("AC", conv.contactInitials)

        // Reject invalid messages
        assertTrue(repo1.sendLocalMessage(conv.id, "   ").isFailure)
        assertTrue(repo1.sendLocalMessage(conv.id, "x".repeat(10_001)).isFailure)
        assertTrue(repo1.sendLocalMessage("nonexistent", "hello").isFailure)

        // Long message + Unicode/Emoji/RTL/CJK
        val longText = "Inner Circle calm test ".repeat(220).trim()
        val unicodeText = "Safe note 🔐 👨‍👩‍👧‍👦 مرحبا بالعالم こんにちは — Café naïve"

        val msg1 = repo1.sendLocalMessage(conv.id, longText, timestampOverrideEpochMillis = 1_000L).getOrThrow()
        val msg2 = repo1.sendLocalMessage(conv.id, unicodeText, timestampOverrideEpochMillis = 2_000L).getOrThrow()

        assertEquals(MessageDeliveryState.LOCAL_ONLY, msg1.deliveryState)
        assertFalse(msg1.isTransmittedRemotely)
        fileDb1.close()

        // Reopen database to verify persistence across restart
        val fileDb2 = Room.databaseBuilder(context, InnerCircleDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        val repo2 = ConversationRepository(
            conversationDao = fileDb2.conversationDao(),
            messageDao = fileDb2.messageDao(),
            allowLocalSandboxFeature = true,
            ioDispatcher = Dispatchers.Unconfined,
        )
        val restoredMessages = repo2.observeMessages(conv.id).first()
        assertEquals(2, restoredMessages.size)
        assertEquals(longText, restoredMessages[0].body)
        assertEquals(unicodeText, restoredMessages[1].body)

        // Delete latest message -> preview falls back to earlier message
        repo2.deleteLocalMessage(conv.id, msg2.id)
        val afterDelete = repo2.observeMessages(conv.id).first()
        assertEquals(1, afterDelete.size)
        val updatedConv = repo2.observeConversation(conv.id).first()!!
        assertTrue(updatedConv.lastMessagePreview!!.startsWith("Inner Circle calm test"))

        // Delete remaining message -> preview becomes null
        repo2.deleteLocalMessage(conv.id, msg1.id)
        assertNull(repo2.observeConversation(conv.id).first()!!.lastMessagePreview)

        fileDb2.close()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `sandbox mode is disabled by default isolated from regular threads and gated by build flag`() = runTest {
        val repo = ConversationRepository(
            conversationDao = db.conversationDao(),
            messageDao = db.messageDao(),
            allowLocalSandboxFeature = true,
            ioDispatcher = Dispatchers.Unconfined,
        )
        val prefs = createPreferences(allowSandbox = true)
        val settingsRepo = SettingsRepository(prefs, repo)

        assertFalse(settingsRepo.settingsFlow.first().localSandboxEnabled)
        assertTrue(repo.conversationsFlow.first().isEmpty())

        // Create a non-sandbox thread and enable sandbox
        val realThread = repo.createLocalConversation("Family Member", isSandbox = false).getOrThrow()
        settingsRepo.setLocalSandboxEnabled(true)

        val both = repo.conversationsFlow.first()
        assertEquals(2, both.size)
        assertTrue(both.any { it.isSandbox })

        // Disabling sandbox removes ONLY sandbox threads
        settingsRepo.setLocalSandboxEnabled(false)
        val remaining = repo.conversationsFlow.first()
        assertEquals(1, remaining.size)
        assertEquals(realThread.id, remaining.first().id)

        // Release build configuration (allowLocalSandboxFeature = false) must block sandbox creation
        val releaseRepo = ConversationRepository(
            conversationDao = db.conversationDao(),
            messageDao = db.messageDao(),
            allowLocalSandboxFeature = false,
            ioDispatcher = Dispatchers.Unconfined,
        )
        releaseRepo.setLocalSandboxActive(true)
        assertFalse(releaseRepo.conversationsFlow.first().any { it.isSandbox })
    }

    @Test
    fun `theme switching persists across reads and clearing conversations wipes database cleanly`() = runTest {
        val repo = ConversationRepository(
            conversationDao = db.conversationDao(),
            messageDao = db.messageDao(),
            allowLocalSandboxFeature = true,
            ioDispatcher = Dispatchers.Unconfined,
        )
        val prefs = createPreferences(allowSandbox = true)
        val settingsRepo = SettingsRepository(prefs, repo)

        assertEquals(ThemeMode.SYSTEM, settingsRepo.settingsFlow.first().themeMode)
        settingsRepo.setThemeMode(ThemeMode.AMOLED_DARK)
        assertEquals(ThemeMode.AMOLED_DARK, settingsRepo.settingsFlow.first().themeMode)
        settingsRepo.setThemeMode(ThemeMode.LIGHT)
        assertEquals(ThemeMode.LIGHT, settingsRepo.settingsFlow.first().themeMode)

        val conv = repo.createLocalConversation("David").getOrThrow()
        repo.sendLocalMessage(conv.id, "Check-in")
        assertEquals(1, repo.conversationsFlow.first().size)

        repo.clearAllLocalConversations()
        assertTrue(repo.conversationsFlow.first().isEmpty())
        assertEquals(0, db.messageDao().countMessages(conv.id))
    }

    @Test
    fun deletionCannotCrossConversations() = runTest {
        val repo = ConversationRepository(db.conversationDao(), db.messageDao(), true)
        val first = repo.createLocalConversation("One").getOrThrow()
        val second = repo.createLocalConversation("Two").getOrThrow()
        val message = repo.sendLocalMessage(first.id, "keep").getOrThrow()
        assertTrue(runCatching { repo.deleteLocalMessage(second.id, message.id) }.isFailure)
        assertEquals(message.id, db.messageDao().getLatestMessage(first.id)?.id)
        assertEquals("keep", db.conversationDao().getConversationById(first.id)?.lastMessagePreview)
    }

    @Test
    fun sandboxSwitchReflectsCommittedHistoryAfterInterruptedPreferenceWrite() = runTest {
        val repo = ConversationRepository(db.conversationDao(), db.messageDao(), true)
        val prefs = createPreferences()
        repo.setLocalSandboxActive(true)
        val id = ConversationRepository.SANDBOX_CONVERSATION_ID
        repo.sendLocalMessage(id, "keep across restart").getOrThrow()
        assertTrue(SettingsRepository(prefs, repo).settingsFlow.first().localSandboxEnabled)
        val release = ConversationRepository(db.conversationDao(), db.messageDao(), false)
        release.setLocalSandboxActive(false)
        assertTrue(release.conversationsFlow.first().isEmpty())
        assertEquals("keep across restart", db.messageDao().getLatestMessage(id)?.body)
        prefs.setLocalSandboxEnabled(true)
        repo.setLocalSandboxActive(false)
        assertFalse(SettingsRepository(prefs, repo).settingsFlow.first().localSandboxEnabled)
    }
}
