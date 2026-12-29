package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabaseCorruptException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.ConversationDao
import com.example.data.local.EncryptedDatabaseProvider
import com.example.data.local.EncryptedDatabaseState
import com.example.data.local.FailClosedDatabaseErrorHandler
import com.example.data.local.FailClosedSqlCipherOpenHelper
import com.example.data.local.FailClosedSqlCipherOpenHelperFactory
import com.example.data.local.InnerCircleDatabase
import com.example.data.local.PreferencesDataStore
import com.example.data.local.RealSqlCipherFactoryProvider
import com.example.data.local.SqlCipherFactoryProvider
import com.example.data.repository.ConversationRepository
import com.example.data.repository.DatabaseTransactionRunner
import com.example.data.repository.SettingsRepository
import com.example.domain.model.ThemeMode
import com.example.security.DatabasePassphraseVault
import com.example.security.FileSecretBlobStore
import com.example.security.LocalIdentityManager
import com.example.security.SecretBlobStore
import com.example.ui.chat.ConversationScreen
import com.example.ui.chat.ConversationScrollAction
import com.example.ui.chat.ConversationViewModel
import com.example.ui.chat.resolveConversationScrollAction
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Targeted regression suite covering Stage 1B defects DEF-01 through DEF-07.
 *
 * Scope note: These tests verify JVM/Robolectric SQLCipher helper wiring, non-destructive error
 * handler behavior, passphrase array zeroization, artifact detection, Room transaction rollback,
 * concurrency serialization, startup bootstrap state, scroll logic, and Compose UI error handling.
 * Real native `libsqlcipher.so` + Android Keystore TEE/StrongBox execution still requires
 * physical-device verification on Android hardware.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Stage1BRemediationRegressionTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var tempDir: File
    private lateinit var db: InnerCircleDatabase
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = Files.createTempDirectory("ic_stage1b_reg").toFile()
        db = Room.inMemoryDatabaseBuilder(context, InnerCircleDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    }

    @After
    fun tearDown() {
        db.close()
        scope.cancel()
        tempDir.deleteRecursively()
    }

    // -------------------------------------------------------------------------
    // DEF-01: Non-destructive SQLCipher failure handling
    // -------------------------------------------------------------------------

    @Test
    fun `def01 fail-closed error handler rethrows corruption and preserves db wal shm and journal files`() {
        val dbFile = File(tempDir, "vault_corrupt_test.db")
        val walFile = File("${dbFile.path}-wal")
        val shmFile = File("${dbFile.path}-shm")
        val journalFile = File("${dbFile.path}-journal")

        val dbSentinel = byteArrayOf(0x11, 0x22, 0x33, 0x44)
        val walSentinel = byteArrayOf(0x55, 0x66, 0x77, 0x88.toByte())
        val shmSentinel = byteArrayOf(0x99.toByte(), 0xAA.toByte())
        val journalSentinel = byteArrayOf(0xBB.toByte(), 0xCC.toByte())

        dbFile.writeBytes(dbSentinel)
        walFile.writeBytes(walSentinel)
        shmFile.writeBytes(shmSentinel)
        journalFile.writeBytes(journalSentinel)

        val handler = FailClosedDatabaseErrorHandler()
        val cause = SQLiteDatabaseCorruptException("file is not a database")

        try {
            handler.onCorruption(null, cause)
            fail("Expected FailClosedDatabaseErrorHandler to rethrow SQLiteDatabaseCorruptException")
        } catch (thrown: SQLiteDatabaseCorruptException) {
            assertEquals("file is not a database", thrown.message)
        }

        // Null exception path must also fail closed with SQLiteDatabaseCorruptException
        try {
            handler.onCorruption(null, null)
            fail("Expected FailClosedDatabaseErrorHandler to throw when exception is null")
        } catch (_: SQLiteDatabaseCorruptException) {
            // Expected
        }

        // All on-disk database artifacts must remain completely untouched
        assertArrayEquals(dbSentinel, dbFile.readBytes())
        assertArrayEquals(walSentinel, walFile.readBytes())
        assertArrayEquals(shmSentinel, shmFile.readBytes())
        assertArrayEquals(journalSentinel, journalFile.readBytes())
    }

    @Test
    fun `def01 real factory provider wires FailClosedDatabaseErrorHandler and non-destructive min version`() {
        val passphrase = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef".encodeToByteArray()
        val factory = RealSqlCipherFactoryProvider().createOpenHelperFactory(passphrase)
        assertTrue(factory is FailClosedSqlCipherOpenHelperFactory)

        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name("inspect_sqlcipher_wiring.db")
            .callback(noopCallback())
            .build()

        val helper = factory.create(config)
        assertTrue(helper is FailClosedSqlCipherOpenHelper)

        // Inspect SQLCipher SQLiteOpenHelper delegate fields to prove mErrorHandler is non-null
        // FailClosedDatabaseErrorHandler (never DefaultDatabaseErrorHandler) and min version == 0.
        val delegateField = FailClosedSqlCipherOpenHelper::class.java.getDeclaredField("delegate")
        delegateField.isAccessible = true
        val sqlCipherOpenHelper = delegateField.get(helper)!!
        val superClass = net.zetetic.database.sqlcipher.SQLiteOpenHelper::class.java

        val errorHandlerField = superClass.getDeclaredField("mErrorHandler").apply { isAccessible = true }
        val installedHandler = errorHandlerField.get(sqlCipherOpenHelper)
        assertTrue(
            "Expected FailClosedDatabaseErrorHandler, got $installedHandler",
            installedHandler is FailClosedDatabaseErrorHandler,
        )

        val minVersionField = superClass.getDeclaredField("mMinimumSupportedVersion").apply { isAccessible = true }
        assertEquals(0, minVersionField.getInt(sqlCipherOpenHelper))

        helper.close()
    }

    // -------------------------------------------------------------------------
    // DEF-03: Cryptographic passphrase ownership & best-effort zeroization
    // -------------------------------------------------------------------------

    @Test
    fun `def03 factory and helper enforce defensive passphrase ownership close-time zeroization and no reuse`() {
        val callerPassphrase = "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789".encodeToByteArray()
        val factory = FailClosedSqlCipherOpenHelperFactory(callerPassphrase)

        // Clearing caller buffer immediately must NOT zero the factory's defensive copy
        callerPassphrase.fill(0)
        assertFalse(factory.isFactoryPassphraseZeroed())

        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name("passphrase_lifecycle.db")
            .callback(noopCallback())
            .build()

        // create() transfers ownership to helper and zeros the factory buffer immediately
        val helper = factory.create(config) as FailClosedSqlCipherOpenHelper
        assertTrue("Factory buffer must be zeroed after transfer", factory.isFactoryPassphraseZeroed())
        assertFalse("Helper buffer must remain intact while database is open", helper.isPassphraseZeroed())

        // Second create() on consumed factory must fail closed rather than issuing a zeroed key
        try {
            factory.create(config)
            fail("Expected IllegalStateException on duplicate factory.create()")
        } catch (_: IllegalStateException) {
            // Expected
        }

        // close() zeros helper-owned passphrase and blocks subsequent DB access on closed helper
        helper.close()
        assertTrue("Helper buffer must be zeroed on close()", helper.isPassphraseZeroed())

        try {
            helper.writableDatabase
            fail("Expected IllegalStateException when accessing writableDatabase after close()")
        } catch (_: IllegalStateException) {
            // Expected
        }
        try {
            helper.readableDatabase
            fail("Expected IllegalStateException when accessing readableDatabase after close()")
        } catch (_: IllegalStateException) {
            // Expected
        }

        // Unconsumed factory cleared on early failure must also zero its buffer
        val unusedFactory = FailClosedSqlCipherOpenHelperFactory("1234567890abcdef".encodeToByteArray())
        assertFalse(unusedFactory.isFactoryPassphraseZeroed())
        unusedFactory.clearPassphrase()
        assertTrue(unusedFactory.isFactoryPassphraseZeroed())
    }

    @Test
    fun `def03 encrypted database provider zeros caller passphrase even when open fails`() {
        val vaultDir = File(tempDir, "vault_zero_test")
        val vault = DatabasePassphraseVault(JvmAesGcmTestMasterKeyProvider(), FileSecretBlobStore(vaultDir))
        var capturedCallerPassphrase: ByteArray? = null

        val spyingProvider = object : SqlCipherFactoryProvider {
            override fun loadNativeLibrary() = Unit
            override fun createOpenHelperFactory(passphrase: ByteArray): SupportSQLiteOpenHelper.Factory {
                capturedCallerPassphrase = passphrase
                assertFalse("Passphrase must be non-zero when passed to factory", passphrase.all { it == 0.toByte() })
                // Unencrypted SQLite fails PRAGMA cipher_version -> forces failure path
                return FrameworkSQLiteOpenHelperFactory()
            }
        }

        val dbName = "zero_on_fail_${System.nanoTime()}.db"
        val provider = EncryptedDatabaseProvider(
            context = context,
            passphraseVault = vault,
            factoryProvider = spyingProvider,
            databaseName = dbName,
        )
        val result = provider.openEncryptedDatabase()
        assertTrue(result is EncryptedDatabaseState.FailedClosed)
        assertNotNull(capturedCallerPassphrase)
        assertTrue(
            "Caller-owned passphrase array must be zeroed in finally block",
            capturedCallerPassphrase!!.all { it == 0.toByte() },
        )
        context.deleteDatabase(dbName)
    }

    // -------------------------------------------------------------------------
    // DEF-07: Conservative .db / -wal / -shm / -journal artifact detection
    // -------------------------------------------------------------------------

    @Test
    fun `def07 orphaned wal shm journal or empty db file without key fails closed and preserves artifacts`() {
        val scenarios = listOf(
            "wal" to { dbFile: File -> File("${dbFile.path}-wal") to byteArrayOf(0x37, 0x7F, 0x06, 0x82.toByte()) },
            "shm" to { dbFile: File -> File("${dbFile.path}-shm") to byteArrayOf(0x01, 0x02, 0x03, 0x04) },
            "journal" to { dbFile: File -> File("${dbFile.path}-journal") to byteArrayOf(0xD9.toByte(), 0xD5.toByte()) },
            "empty_db" to { dbFile: File -> dbFile to ByteArray(0) },
        )

        val noopFactoryProvider = object : SqlCipherFactoryProvider {
            override fun loadNativeLibrary() = Unit
            override fun createOpenHelperFactory(passphrase: ByteArray): SupportSQLiteOpenHelper.Factory =
                FrameworkSQLiteOpenHelperFactory()
        }

        for ((label, buildArtifact) in scenarios) {
            val dbName = "orphan_${label}_${System.nanoTime()}.db"
            val dbFile = context.getDatabasePath(dbName)
            dbFile.parentFile?.mkdirs()

            val (artifactFile, expectedBytes) = buildArtifact(dbFile)
            artifactFile.writeBytes(expectedBytes)

            val blobStore = FileSecretBlobStore(File(tempDir, "vault_orphan_$label"))
            val vault = DatabasePassphraseVault(JvmAesGcmTestMasterKeyProvider(), blobStore)
            val provider = EncryptedDatabaseProvider(
                context = context,
                passphraseVault = vault,
                factoryProvider = noopFactoryProvider,
                databaseName = dbName,
            )

            val state = provider.openEncryptedDatabase()
            assertTrue("Scenario '$label' must fail closed", state is EncryptedDatabaseState.FailedClosed)
            assertEquals(
                "VAULT_MISSING_KEY_EXISTING_DB",
                (state as EncryptedDatabaseState.FailedClosed).errorCode,
            )
            assertFalse(
                "Scenario '$label' must NOT generate a replacement key blob",
                blobStore.exists(DatabasePassphraseVault.DB_KEY_BLOB_NAME),
            )
            assertTrue("Scenario '$label' must preserve artifact file", artifactFile.exists())
            assertArrayEquals(expectedBytes, artifactFile.readBytes())

            artifactFile.delete()
        }
    }

    @Test
    fun `valid wrapped key does not allow replacement of an established missing or empty database`() {
        val databaseName = "verify_existing_primary.db"
        val main = context.getDatabasePath(databaseName)
        val sidecar = File("${main.path}-wal")
        val store = FileSecretBlobStore(File(tempDir, "existing_keys"))
        val vault = DatabasePassphraseVault(JvmAesGcmTestMasterKeyProvider(), store)
        vault.obtainPassphrase(existingDatabaseFilePresent = false).fill(0)
        val wrapped = store.read(DatabasePassphraseVault.DB_KEY_BLOB_NAME)
        val factory = object : SqlCipherFactoryProvider {
            override fun loadNativeLibrary() = Unit
            override fun createOpenHelperFactory(passphrase: ByteArray): SupportSQLiteOpenHelper.Factory =
                throw AssertionError("An incomplete existing database must not reach the writable SQLCipher helper.")
        }
        val provider = EncryptedDatabaseProvider(context, vault, factory, databaseName)

        try {
            val missing = provider.openEncryptedDatabase(requireExistingDatabase = true)
            assertEquals("VAULT_DB_DECRYPTION_FAILED", (missing as EncryptedDatabaseState.FailedClosed).errorCode)
            assertFalse(main.exists())

            sidecar.parentFile?.mkdirs()
            val orphanBytes = byteArrayOf(1, 2, 3)
            sidecar.writeBytes(orphanBytes)
            val orphan = provider.openEncryptedDatabase()
            assertEquals("VAULT_DB_DECRYPTION_FAILED", (orphan as EncryptedDatabaseState.FailedClosed).errorCode)
            assertFalse(main.exists())
            assertArrayEquals(orphanBytes, sidecar.readBytes())

            main.writeBytes(byteArrayOf())
            val empty = provider.openEncryptedDatabase()
            assertEquals("VAULT_DB_DECRYPTION_FAILED", (empty as EncryptedDatabaseState.FailedClosed).errorCode)
            assertTrue(main.isFile)
            assertEquals(0L, main.length())
            assertArrayEquals(orphanBytes, sidecar.readBytes())
            assertArrayEquals(wrapped, store.read(DatabasePassphraseVault.DB_KEY_BLOB_NAME))
        } finally {
            sidecar.delete()
            main.delete()
        }
    }

    // -------------------------------------------------------------------------
    // DEF-02: Transactional writes, concurrent sandbox toggle, cancellation
    // -------------------------------------------------------------------------

    @Test
    fun `def02 concurrent sandbox toggles and clear operations serialize cleanly without crash or duplicates`() = runBlocking {
        val repo = ConversationRepository(
            conversationDao = db.conversationDao(),
            messageDao = db.messageDao(),
            allowLocalSandboxFeature = true,
            transactionRunner = DatabaseTransactionRunner.forRoom(db),
            ioDispatcher = Dispatchers.IO,
        )
        val dataStore = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { File(tempDir, "sandbox_race_${System.nanoTime()}.preferences_pb") },
        )
        val prefs = PreferencesDataStore(dataStore, allowLocalSandboxFeature = true)
        val settingsRepo = SettingsRepository(prefs, repo)

        // 12 concurrent enable calls previously raced on fixed primary key SANDBOX_CONVERSATION_ID
        (1..12).map {
            async(Dispatchers.IO) { settingsRepo.setLocalSandboxEnabled(true) }
        }.awaitAll()

        val afterEnable = repo.conversationsFlow.first()
        assertEquals(1, afterEnable.count { it.isSandbox })
        assertEquals(2, db.messageDao().countMessages(ConversationRepository.SANDBOX_CONVERSATION_ID))
        assertTrue(settingsRepo.settingsFlow.first().localSandboxEnabled)

        // Interleaved rapid enable / disable / clear stress
        (1..10).map { idx ->
            async(Dispatchers.IO) {
                when (idx % 3) {
                    0 -> settingsRepo.setLocalSandboxEnabled(true)
                    1 -> settingsRepo.setLocalSandboxEnabled(false)
                    else -> repo.clearAllLocalConversations()
                }
            }
        }.awaitAll()

        // Final deterministic enable -> exactly 1 clean sandbox thread with 2 messages
        settingsRepo.setLocalSandboxEnabled(true)
        assertEquals(1, repo.conversationsFlow.first().count { it.isSandbox })
        assertEquals(2, db.messageDao().countMessages(ConversationRepository.SANDBOX_CONVERSATION_ID))
        assertTrue(settingsRepo.settingsFlow.first().localSandboxEnabled)

        // Final deterministic disable -> 0 sandbox threads and preference false
        settingsRepo.setLocalSandboxEnabled(false)
        assertEquals(0, repo.conversationsFlow.first().count { it.isSandbox })
        assertFalse(settingsRepo.settingsFlow.first().localSandboxEnabled)
    }

    @Test
    fun `def02 sendLocalMessage rolls back message insert atomically if summary update fails`() = runBlocking {
        val realConvDao = db.conversationDao()
        val realMsgDao = db.messageDao()

        val baseRepo = ConversationRepository(
            conversationDao = realConvDao,
            messageDao = realMsgDao,
            allowLocalSandboxFeature = true,
            transactionRunner = DatabaseTransactionRunner.forRoom(db),
            ioDispatcher = Dispatchers.IO,
        )
        val conv = baseRepo.createLocalConversation("Jordan").getOrThrow()

        // Wrap ConversationDao so updateConversationSummary fails AFTER messageDao.insertMessage
        val failingSummaryDao = object : ConversationDao by realConvDao {
            override suspend fun updateConversationSummary(
                conversationId: String,
                preview: String?,
                timestampEpochMillis: Long?,
            ) {
                throw RuntimeException("SQLITE_IOERR internal details should never leak")
            }
        }
        val failingRepo = ConversationRepository(
            conversationDao = failingSummaryDao,
            messageDao = realMsgDao,
            allowLocalSandboxFeature = true,
            transactionRunner = DatabaseTransactionRunner.forRoom(db),
            ioDispatcher = Dispatchers.IO,
        )

        val result = failingRepo.sendLocalMessage(conv.id, "Must roll back cleanly")
        assertTrue(result.isFailure)
        assertEquals(ConversationRepository.USER_SAFE_SEND_ERROR, result.exceptionOrNull()?.message)
        assertFalse(result.exceptionOrNull()?.message.orEmpty().contains("SQLITE_IOERR"))

        // Room transaction rollback must ensure zero orphaned messages were committed
        assertEquals(0, realMsgDao.countMessages(conv.id))
        assertEquals(null, realConvDao.getConversationById(conv.id)?.lastMessagePreview)
    }

    @Test
    fun `def02 repository preserves coroutine CancellationException instead of swallowing it`() = runBlocking {
        val cancellingRunner = object : DatabaseTransactionRunner {
            override suspend fun <T> runInTransaction(block: suspend () -> T): T {
                throw CancellationException("caller cancelled")
            }
        }
        val repo = ConversationRepository(
            conversationDao = db.conversationDao(),
            messageDao = db.messageDao(),
            allowLocalSandboxFeature = true,
            transactionRunner = cancellingRunner,
            ioDispatcher = Dispatchers.IO,
        )

        try {
            repo.sendLocalMessage("any-id", "hello")
            fail("Expected CancellationException to propagate")
        } catch (ce: CancellationException) {
            assertEquals("caller cancelled", ce.message)
        }
    }

    // -------------------------------------------------------------------------
    // DEF-04: Conversation scroll behavior
    // -------------------------------------------------------------------------

    @Test
    fun `def04 scroll resolver jumps on initial open preserves reading position on keyboard dismiss and scrolls on new message`() {
        // 1. Existing thread first loads (keyboard hidden) -> JUMP_TO_LATEST
        assertEquals(
            ConversationScrollAction.JUMP_TO_LATEST,
            resolveConversationScrollAction(
                currentItemCount = 30,
                previousItemCount = 0,
                hasScrolledInitially = false,
                isImeVisible = false,
                previousImeVisible = false,
                lastVisibleItemIndex = -1,
            ),
        )

        // 2. Keyboard dismissed while reading older messages (index 4 of 30) -> NONE (never yank!)
        assertEquals(
            ConversationScrollAction.NONE,
            resolveConversationScrollAction(
                currentItemCount = 30,
                previousItemCount = 30,
                hasScrolledInitially = true,
                isImeVisible = false,
                previousImeVisible = true,
                lastVisibleItemIndex = 4,
            ),
        )

        // 3. Keyboard opened while reading older messages (index 4 of 30) -> NONE
        assertEquals(
            ConversationScrollAction.NONE,
            resolveConversationScrollAction(
                currentItemCount = 30,
                previousItemCount = 30,
                hasScrolledInitially = true,
                isImeVisible = true,
                previousImeVisible = false,
                lastVisibleItemIndex = 4,
            ),
        )

        // 4. Keyboard opened while already near bottom (index 29 of 30) -> ANIMATE_TO_LATEST
        assertEquals(
            ConversationScrollAction.ANIMATE_TO_LATEST,
            resolveConversationScrollAction(
                currentItemCount = 30,
                previousItemCount = 30,
                hasScrolledInitially = true,
                isImeVisible = true,
                previousImeVisible = false,
                lastVisibleItemIndex = 29,
            ),
        )

        // 5. New message added (30 -> 31) -> ANIMATE_TO_LATEST
        assertEquals(
            ConversationScrollAction.ANIMATE_TO_LATEST,
            resolveConversationScrollAction(
                currentItemCount = 31,
                previousItemCount = 30,
                hasScrolledInitially = true,
                isImeVisible = false,
                previousImeVisible = false,
                lastVisibleItemIndex = 29,
            ),
        )

        // 6. Message deleted (31 -> 30) -> NONE
        assertEquals(
            ConversationScrollAction.NONE,
            resolveConversationScrollAction(
                currentItemCount = 30,
                previousItemCount = 31,
                hasScrolledInitially = true,
                isImeVisible = false,
                previousImeVisible = false,
                lastVisibleItemIndex = 12,
            ),
        )
    }

    @Test
    fun `def04 existing long conversation initially displays latest message on open`() {
        val repo = ConversationRepository(
            conversationDao = db.conversationDao(),
            messageDao = db.messageDao(),
            allowLocalSandboxFeature = true,
            transactionRunner = DatabaseTransactionRunner.forRoom(db),
            ioDispatcher = Dispatchers.IO,
        )
        val convId = runBlocking {
            val conv = repo.createLocalConversation("Priya").getOrThrow()
            repeat(35) { i ->
                repo.sendLocalMessage(
                    conversationId = conv.id,
                    rawBody = "Conversation message #${i + 1}",
                    timestampOverrideEpochMillis = 1_700_000_000_000L + (i * 1_000L),
                ).getOrThrow()
            }
            conv.id
        }
        val viewModel = ConversationViewModel(convId, repo)

        composeTestRule.setContent {
            ConversationScreen(viewModel = viewModel, onNavigateBack = {})
        }

        val latestMatcher = hasText("Conversation message #35") and hasAnyAncestor(hasTestTag("chat_message_list"))
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodes(latestMatcher).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNode(latestMatcher).assertIsDisplayed()
    }

    // -------------------------------------------------------------------------
    // DEF-05: Startup off-main-thread identity check & Dark/AMOLED theme consistency
    // -------------------------------------------------------------------------

    @Test
    fun `def05 bootstrap carries persisted AMOLED theme and identity flag to Ready without main-thread disk check`() {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { File(tempDir, "boot_amoled_${System.nanoTime()}.preferences_pb") },
        )
        val prefs = PreferencesDataStore(dataStore, allowLocalSandboxFeature = true)
        val realBlobStore = FileSecretBlobStore(File(tempDir, "vault_def05"))
        val mainThreadDiskAccess = AtomicBoolean(false)
        val mainThread = Thread.currentThread()

        val trackingBlobStore = object : SecretBlobStore {
            override fun exists(name: String): Boolean {
                if (Thread.currentThread() === mainThread) {
                    mainThreadDiskAccess.set(true)
                }
                return realBlobStore.exists(name)
            }

            override fun read(name: String): ByteArray? = realBlobStore.read(name)

            override fun writeAtomically(name: String, data: ByteArray) =
                realBlobStore.writeAtomically(name, data)
        }

        val keyProvider = JvmAesGcmTestMasterKeyProvider()
        val identityManager = LocalIdentityManager(keyProvider, trackingBlobStore)

        // Seed completed onboarding + AMOLED_DARK off the test/main thread
        val readyState = runBlocking(Dispatchers.IO) {
            identityManager.getOrCreateLocalIdentity()
            prefs.saveProfileDisplayName("Sora", markOnboardingCompleted = true)
            prefs.setThemeMode(ThemeMode.AMOLED_DARK)

            val coordinator = VaultBootstrapCoordinator(
                preferencesDataStore = prefs,
                localIdentityManager = identityManager,
                allowLocalSandboxOption = true,
                openDatabase = { EncryptedDatabaseState.Ready(db, "in-memory-jvm-test") },
                ioDispatcher = Dispatchers.IO,
            )
            coordinator.ensureInitialized()
        }

        assertTrue(readyState is VaultBootState.Ready)
        val ready = readyState as VaultBootState.Ready
        assertEquals(ThemeMode.AMOLED_DARK, ready.initialSettings.themeMode)
        assertEquals(true, ready.initialOnboardingCompleted)
        assertEquals(true, ready.initialHasLocalIdentity)

        mainThreadDiskAccess.set(false)
        composeTestRule.setContent {
            InnerCircleBootstrapHost(bootState = ready, onRetryVault = {})
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Your circle starts here.").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("Your circle starts here.").assertIsDisplayed()
        assertFalse(
            "Composition must NOT perform synchronous disk I/O via hasLocalIdentity() on main thread",
            mainThreadDiskAccess.get(),
        )
    }

    // -------------------------------------------------------------------------
    // DEF-06: Visible send-failure feedback & unsent draft preservation
    // -------------------------------------------------------------------------

    @Test
    fun `def06 failed message send displays visible snackbar and preserves user unsent draft`() {
        val repo = ConversationRepository(
            conversationDao = db.conversationDao(),
            messageDao = db.messageDao(),
            allowLocalSandboxFeature = true,
            transactionRunner = DatabaseTransactionRunner.forRoom(db),
            ioDispatcher = Dispatchers.IO,
        )
        // Non-existent conversation ID causes sendLocalMessage to return Result.failure
        val viewModel = ConversationViewModel("missing-conversation-id", repo)

        composeTestRule.setContent {
            ConversationScreen(viewModel = viewModel, onNavigateBack = {})
        }

        val draft = "Important unsent family draft"
        composeTestRule.onNodeWithTag("chat_message_input").performTextInput(draft)
        composeTestRule.onNodeWithTag("chat_send_button").performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Conversation not found.").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("Conversation not found.").assertIsDisplayed()
        composeTestRule.onNodeWithTag("chat_message_input").assertTextContains(draft)
    }

    private fun noopCallback(): SupportSQLiteOpenHelper.Callback =
        object : SupportSQLiteOpenHelper.Callback(1) {
            override fun onCreate(db: SupportSQLiteDatabase) = Unit
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
}
