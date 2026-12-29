package com.example

import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.data.local.*
import com.example.security.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Disposable v1 data only, guarded by the isolated verification package. */
@RunWith(AndroidJUnit4::class)
class Stage2NativeUpgradeTest {
    @Test fun encryptedUpgradePreservesHistoryAndWrappedSecrets() = runBlocking {
        val context = verificationContext()
        val name = "upgrade-${UUID.randomUUID()}.db"
        val dir = File(context.noBackupFilesDir, name)
        val store = FileSecretBlobStore(dir)
        val master = AndroidKeyStoreMasterKeyProvider()
        val vault = DatabasePassphraseVault(master, store)
        val identity = LocalIdentityManager(master, store)
        val canary = "Upgrade fixture ${UUID.randomUUID()}"
        val factory = RealSqlCipherFactoryProvider()
        try {
            factory.loadNativeLibrary()
            val config = SupportSQLiteOpenHelper.Configuration.builder(context).name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        InstrumentationRegistry.getInstrumentation().context.assets.open("stage1b.sql")
                            .bufferedReader().useLines { lines -> lines.forEach { db.execSQL(it) } }
                        db.execSQL("INSERT INTO conversations VALUES ('c','Test','T',NULL,1,NULL,NULL,0,1)")
                        db.execSQL("INSERT INTO messages VALUES ('m','c',?,1,1,'LOCAL_ONLY',0)", arrayOf(canary))
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                        error("Fixture must start empty")
                }).build()
            val password = vault.obtainPassphrase(false)
            val helper = try { factory.createOpenHelperFactory(password).create(config) }
                finally { password.fill(0) }
            helper.use { assertEquals(1, it.writableDatabase.version) }
            val original = identity.getOrCreateLocalIdentity()
            val keyBlob = store.read(DatabasePassphraseVault.DB_KEY_BLOB_NAME)
            val identityBlob = store.read(LocalIdentityManager.IDENTITY_BLOB_NAME)
            repeat(2) {
                val opened = EncryptedDatabaseProvider(context, vault, databaseName = name)
                    .openEncryptedDatabase(requireExistingDatabase = true) as EncryptedDatabaseState.Ready
                val db = opened.database
                try {
                    assertEquals(3, db.openHelper.writableDatabase.version)
                    assertEquals(canary, db.messageDao().getLatestMessage("c")?.body)
                    assertEquals("Test", db.conversationDao().getConversationById("c")?.contactDisplayName)
                } finally { db.close() }
                assertEquals(original, identity.verifyConsistencyAndRead(true))
                assertArrayEquals(keyBlob, store.read(DatabasePassphraseVault.DB_KEY_BLOB_NAME))
                assertArrayEquals(identityBlob, store.read(LocalIdentityManager.IDENTITY_BLOB_NAME))
                for (suffix in listOf("", "-wal", "-shm", "-journal")) {
                    val file = context.getDatabasePath(name + suffix)
                    if (file.exists()) assertFalse(file.readBytes().decodeToString().contains(canary))
                }
            }
        } finally {
            context.deleteDatabase(name)
            dir.deleteRecursively()
        }
    }
}
