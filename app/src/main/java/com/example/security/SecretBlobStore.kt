package com.example.security

import android.os.Build
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Typed fail-closed exceptions for Inner Circle's local encrypted storage and identity vault.
 * None of these errors ever trigger silent fallback to unencrypted storage or destructive reset.
 */
sealed class EncryptedVaultException(
    val code: String,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {

    class NativeLibraryLoadFailed(message: String, cause: Throwable? = null) :
        EncryptedVaultException("VAULT_NATIVE_LOAD_FAILED", message, cause)

    class KeystoreUnavailable(message: String, cause: Throwable? = null) :
        EncryptedVaultException("VAULT_KEYSTORE_UNAVAILABLE", message, cause)

    class MissingKeyForExistingDatabase(message: String) :
        EncryptedVaultException("VAULT_MISSING_KEY_EXISTING_DB", message)

    class MissingIdentityAfterOnboarding(message: String) :
        EncryptedVaultException("VAULT_MISSING_IDENTITY_AFTER_ONBOARDING", message)

    class CorruptedOrUnreadableKey(message: String, cause: Throwable? = null) :
        EncryptedVaultException("VAULT_CORRUPTED_KEY", message, cause)

    class DatabaseDecryptionFailed(message: String, cause: Throwable? = null) :
        EncryptedVaultException("VAULT_DB_DECRYPTION_FAILED", message, cause)

    class BlobStorageFailed(message: String, cause: Throwable? = null) :
        EncryptedVaultException("VAULT_BLOB_IO_FAILED", message, cause)
}

/**
 * Persists opaque Keystore-wrapped blobs in no-backup storage.
 */
interface SecretBlobStore {
    /** Reports artifact presence even when the contents are malformed. */
    fun exists(name: String): Boolean
    fun read(name: String): ByteArray?
    fun writeAtomically(name: String, data: ByteArray)
}

/**
 * Concurrency-safe, crash-resilient file store for Keystore-wrapped secret blobs.
 *
 * Atomicity guarantees & platform limitations:
 * - Writes to a sibling `.tmp` file, flushes and fsyncs the file descriptor (`fd.sync()`),
 *   applies owner-only permissions, and replaces the target file using `Files.move(..., ATOMIC_MOVE, REPLACE_EXISTING)`
 *   on Android 8.0+ (API 26+) or `File.renameTo` on API 24–25.
 * - Never truncates or overwrites the existing target file in place: if a write or move fails
 *   mid-operation, the prior valid blob remains intact and the temporary file is removed.
 * - Platform limitation: Java's `File`/NIO APIs do not expose directory-level `fsync()` on the
 *   parent folder, and certain emulated/FUSE filesystems may throw `AtomicMoveNotSupportedException`
 *   (falling back cleanly to `REPLACE_EXISTING` rename on API 26+). App-private `noBackupFilesDir`
 *   on standard Android ext4/f2fs internal storage supports atomic POSIX rename.
 */
class FileSecretBlobStore(private val baseDir: File) : SecretBlobStore {

    private val ioLock = Any()

    private fun resolveSafeFile(name: String): File {
        require(name.matches(SAFE_NAME_REGEX)) { "Invalid secret blob name." }
        val target = File(baseDir, name).canonicalFile
        val root = baseDir.canonicalFile
        require(target.path.startsWith(root.path + File.separator)) {
            "Secret blob path escaped base directory."
        }
        return target
    }

    override fun exists(name: String): Boolean = synchronized(ioLock) {
        resolveSafeFile(name).exists()
    }

    override fun read(name: String): ByteArray? = synchronized(ioLock) {
        val file = resolveSafeFile(name)
        if (!file.exists()) return@synchronized null
        if (!file.isFile) {
            throw EncryptedVaultException.BlobStorageFailed("Encrypted vault blob is not a regular file.")
        }
        try {
            file.readBytes()
        } catch (e: IOException) {
            throw EncryptedVaultException.BlobStorageFailed(
                "Unable to read encrypted vault blob.",
                e,
            )
        }
    }

    override fun writeAtomically(name: String, data: ByteArray) = synchronized(ioLock) {
        val target = resolveSafeFile(name)
        val tmp = File(target.parentFile, "$name.tmp")
        try {
            if (!baseDir.exists() && !baseDir.mkdirs()) {
                throw IOException("Could not create vault storage directory.")
            }
            FileOutputStream(tmp).use { fos ->
                fos.write(data)
                fos.flush()
                fos.fd.sync()
            }
            applyOwnerOnlyPermissions(tmp)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try {
                    Files.move(
                        tmp.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE,
                    )
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(
                        tmp.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                }
            } else {
                // On API 24-25, POSIX renameTo atomically replaces target on ext4/f2fs.
                // Never overwrite target in-place if rename fails, preserving existing valid blob.
                if (!tmp.renameTo(target)) {
                    throw IOException("Atomic rename failed on API < 26 without altering existing blob.")
                }
            }
            applyOwnerOnlyPermissions(target)
        } catch (e: Exception) {
            runCatching { if (tmp.exists()) tmp.delete() }
            if (e is EncryptedVaultException) throw e
            throw EncryptedVaultException.BlobStorageFailed(
                "Unable to atomically persist encrypted vault blob.",
                e,
            )
        }
    }

    private fun applyOwnerOnlyPermissions(file: File) {
        runCatching {
            file.setReadable(false, false)
            file.setReadable(true, true)
            file.setWritable(false, false)
            file.setWritable(true, true)
        }
    }

    companion object {
        private val SAFE_NAME_REGEX = Regex("^[a-zA-Z0-9._-]+$")
    }
}
