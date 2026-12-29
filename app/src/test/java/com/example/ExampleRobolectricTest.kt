package com.example

import android.content.ClipDescription
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.EncryptedDatabaseProvider
import com.example.data.local.EncryptedDatabaseState
import com.example.data.local.SqlCipherFactoryProvider
import com.example.security.DatabasePassphraseVault
import com.example.security.EncryptedVaultException
import com.example.security.FileSecretBlobStore
import com.example.ui.components.SensitiveClipboard
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `application name is Inner Circle and cloud backup is disabled`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Inner Circle", context.getString(R.string.app_name))

        val appInfo = context.applicationInfo
        assertEquals(0, appInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
    }

    @Test
    fun `manifest allows optional camera and excludes network contacts and location`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS,
        )
        val requested = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertFalse("INTERNET must remain absent", requested.contains(android.Manifest.permission.INTERNET))
        assertTrue("Offline scanning needs CAMERA", requested.contains(android.Manifest.permission.CAMERA))
        assertFalse("READ_CONTACTS must not be declared", requested.contains(android.Manifest.permission.READ_CONTACTS))
        assertFalse("ACCESS_FINE_LOCATION must not be declared", requested.contains(android.Manifest.permission.ACCESS_FINE_LOCATION))
    }

    @Test
    fun `copied message text is marked sensitive on Android clipboard`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clip = SensitiveClipboard.copySensitiveText(
            context = context,
            label = "Inner Circle message",
            text = "Private family note",
        )
        assertEquals("Private family note", clip.getItemAt(0).text.toString())
        val isSensitive = clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true
        assertTrue("Clipboard clip must carry EXTRA_IS_SENSITIVE=true", isSensitive)
    }

    @Test
    fun `encrypted database provider fails closed when native sqlcipher library cannot load`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = Files.createTempDirectory("ic_provider_fail_load").toFile()
        val vault = DatabasePassphraseVault(JvmAesGcmTestMasterKeyProvider(), FileSecretBlobStore(tempDir))

        val failingProvider = object : SqlCipherFactoryProvider {
            override fun loadNativeLibrary() {
                throw EncryptedVaultException.NativeLibraryLoadFailed("Simulated missing libsqlcipher.so")
            }

            override fun createOpenHelperFactory(passphrase: ByteArray): SupportSQLiteOpenHelper.Factory {
                throw AssertionError("Must not construct factory after native load failure")
            }
        }

        val provider = EncryptedDatabaseProvider(
            context = context,
            passphraseVault = vault,
            factoryProvider = failingProvider,
            databaseName = "fail_load_test.db",
        )
        val state = provider.openEncryptedDatabase()
        assertTrue(state is EncryptedDatabaseState.FailedClosed)
        assertEquals("VAULT_NATIVE_LOAD_FAILED", (state as EncryptedDatabaseState.FailedClosed).errorCode)
    }

    @Test
    fun `encrypted database provider refuses unencrypted sqlite when cipher_version is absent`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = Files.createTempDirectory("ic_provider_no_cipher").toFile()
        val vault = DatabasePassphraseVault(JvmAesGcmTestMasterKeyProvider(), FileSecretBlobStore(tempDir))

        // Inject standard unencrypted FrameworkSQLiteOpenHelperFactory -> PRAGMA cipher_version returns empty -> must fail closed!
        val unencryptedFactoryProvider = object : SqlCipherFactoryProvider {
            override fun loadNativeLibrary() = Unit
            override fun createOpenHelperFactory(passphrase: ByteArray): SupportSQLiteOpenHelper.Factory =
                FrameworkSQLiteOpenHelperFactory()
        }

        val provider = EncryptedDatabaseProvider(
            context = context,
            passphraseVault = vault,
            factoryProvider = unencryptedFactoryProvider,
            databaseName = "refuse_plaintext_test.db",
        )
        val state = provider.openEncryptedDatabase()
        assertTrue("Must refuse to run on unencrypted SQLite", state is EncryptedDatabaseState.FailedClosed)
        assertEquals("VAULT_DB_DECRYPTION_FAILED", (state as EncryptedDatabaseState.FailedClosed).errorCode)
    }

    @Test
    fun `encrypted database provider fails closed when db file exists without key blob`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = Files.createTempDirectory("ic_provider_missing_key").toFile()
        val dbName = "preexisting_encrypted.db"
        val dbFile: File = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        dbFile.writeBytes(byteArrayOf(0x01, 0x02, 0x03, 0x04))

        val vault = DatabasePassphraseVault(JvmAesGcmTestMasterKeyProvider(), FileSecretBlobStore(tempDir))
        val noopFactoryProvider = object : SqlCipherFactoryProvider {
            override fun loadNativeLibrary() = Unit
            override fun createOpenHelperFactory(passphrase: ByteArray): SupportSQLiteOpenHelper.Factory =
                FrameworkSQLiteOpenHelperFactory()
        }

        val provider = EncryptedDatabaseProvider(
            context = context,
            passphraseVault = vault,
            factoryProvider = noopFactoryProvider,
            databaseName = dbName,
        )
        val state = provider.openEncryptedDatabase()
        assertTrue(state is EncryptedDatabaseState.FailedClosed)
        assertEquals("VAULT_MISSING_KEY_EXISTING_DB", (state as EncryptedDatabaseState.FailedClosed).errorCode)
        // Confirm existing DB file was NOT erased or modified
        assertEquals(4L, dbFile.length())
        dbFile.delete()
    }
}
