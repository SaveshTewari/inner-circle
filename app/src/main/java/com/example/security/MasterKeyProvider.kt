package com.example.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Result of authenticating and decrypting a Keystore-wrapped secret blob.
 * [formatVersion] distinguishes legacy Stage 1 v1 blobs (no AAD) from Stage 1A v2 AAD-bound blobs
 * so callers can perform a controlled, authenticated in-place migration without ever regenerating keys.
 */
data class UnwrapResult(
    val plaintext: ByteArray,
    val formatVersion: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is UnwrapResult) return false
        return formatVersion == other.formatVersion && plaintext.contentEquals(other.plaintext)
    }

    override fun hashCode(): Int = 31 * plaintext.contentHashCode() + formatVersion
}

/**
 * Shared ciphertext envelope format helpers for Inner Circle local secret wrapping.
 *
 * - Format v1 (legacy Stage 1): `[ivLen=12(1B)] || [iv(12B)] || [AES-GCM ciphertext+tag]` (no AAD)
 * - Format v2 (Stage 1A+):      `['I','C'(2B)] || [ver=2(1B)] || [ivLen=12(1B)] || [iv(12B)] || [AES-GCM ciphertext+tag]`
 *                                with AAD = `"inner-circle:v2:<alias>"`
 */
object WrappedBlobFormat {
    const val FORMAT_V1_LEGACY = 1
    const val FORMAT_V2_AAD = 2
    const val GCM_IV_LENGTH_BYTES = 12
    const val GCM_TAG_BITS = 128
    const val GCM_TAG_LENGTH_BYTES = 16

    private const val MAGIC_0: Byte = 0x49 // 'I'
    private const val MAGIC_1: Byte = 0x43 // 'C'
    private const val VERSION_2_BYTE: Byte = 0x02

    fun aadForAlias(alias: String): ByteArray = "inner-circle:v2:$alias".encodeToByteArray()

    fun encodeV2(iv: ByteArray, ciphertextWithTag: ByteArray): ByteArray {
        require(iv.size == GCM_IV_LENGTH_BYTES) { "Unexpected GCM IV length." }
        return ByteArray(4 + iv.size + ciphertextWithTag.size).apply {
            this[0] = MAGIC_0
            this[1] = MAGIC_1
            this[2] = VERSION_2_BYTE
            this[3] = iv.size.toByte()
            System.arraycopy(iv, 0, this, 4, iv.size)
            System.arraycopy(ciphertextWithTag, 0, this, 4 + iv.size, ciphertextWithTag.size)
        }
    }

    fun encodeLegacyV1ForTesting(iv: ByteArray, ciphertextWithTag: ByteArray): ByteArray {
        require(iv.size == GCM_IV_LENGTH_BYTES) { "Unexpected GCM IV length." }
        return ByteArray(1 + iv.size + ciphertextWithTag.size).apply {
            this[0] = iv.size.toByte()
            System.arraycopy(iv, 0, this, 1, iv.size)
            System.arraycopy(ciphertextWithTag, 0, this, 1 + iv.size, ciphertextWithTag.size)
        }
    }

    data class ParsedEnvelope(
        val formatVersion: Int,
        val iv: ByteArray,
        val ciphertextWithTag: ByteArray,
    )

    fun parse(wrappedBlob: ByteArray): ParsedEnvelope {
        if (wrappedBlob.size >= 4 && wrappedBlob[0] == MAGIC_0 && wrappedBlob[1] == MAGIC_1) {
            val version = wrappedBlob[2].toInt() and 0xFF
            if (version != FORMAT_V2_AAD) {
                throw EncryptedVaultException.CorruptedOrUnreadableKey(
                    "Unsupported wrapped secret format version.",
                )
            }
            val ivLen = wrappedBlob[3].toInt() and 0xFF
            if (ivLen != GCM_IV_LENGTH_BYTES || wrappedBlob.size < 4 + ivLen + GCM_TAG_LENGTH_BYTES) {
                throw EncryptedVaultException.CorruptedOrUnreadableKey(
                    "Malformed v2 wrapped secret envelope.",
                )
            }
            return ParsedEnvelope(
                formatVersion = FORMAT_V2_AAD,
                iv = wrappedBlob.copyOfRange(4, 4 + ivLen),
                ciphertextWithTag = wrappedBlob.copyOfRange(4 + ivLen, wrappedBlob.size),
            )
        }

        // Legacy Stage 1 v1 format starts strictly with ivLen == 12 (0x0C)
        if (wrappedBlob.size >= 1 + GCM_IV_LENGTH_BYTES + GCM_TAG_LENGTH_BYTES &&
            (wrappedBlob[0].toInt() and 0xFF) == GCM_IV_LENGTH_BYTES
        ) {
            return ParsedEnvelope(
                formatVersion = FORMAT_V1_LEGACY,
                iv = wrappedBlob.copyOfRange(1, 1 + GCM_IV_LENGTH_BYTES),
                ciphertextWithTag = wrappedBlob.copyOfRange(1 + GCM_IV_LENGTH_BYTES, wrappedBlob.size),
            )
        }

        throw EncryptedVaultException.CorruptedOrUnreadableKey(
            "Wrapped secret blob header is unrecognized or truncated.",
        )
    }
}

/**
 * Abstraction for wrapping and unwrapping sensitive local secrets using AES-256-GCM.
 * Production uses Android Keystore; unit tests may inject a real JVM AES-256-GCM implementation
 * to test cryptographic wrapping, unique nonces, AAD binding, v1->v2 migration, and fail-closed paths.
 */
interface MasterKeyProvider {
    fun hasKey(alias: String): Boolean

    /** Creates a new AES-256-GCM key only if absent. Throws if creation fails. */
    fun createKeyIfAbsent(alias: String)

    /**
     * Encrypts [plaintext] using an existing key for [alias] in Format v2 (AAD-bound to [alias])
     * with a freshly generated 96-bit GCM nonce. Fails closed if key is missing or encryption fails.
     */
    fun wrap(alias: String, plaintext: ByteArray): ByteArray

    /**
     * Authenticates and decrypts [wrappedBlob] using the existing key for [alias], supporting
     * Format v2 (AAD-bound) and controlled reading of legacy Stage 1 Format v1 (authenticated GCM).
     * Never falls back to unauthenticated or plaintext decoding.
     */
    fun unwrapWithFormat(alias: String, wrappedBlob: ByteArray): UnwrapResult

    fun unwrap(alias: String, wrappedBlob: ByteArray): ByteArray =
        unwrapWithFormat(alias, wrappedBlob).plaintext
}

class AndroidKeyStoreMasterKeyProvider : MasterKeyProvider {

    private fun loadKeyStore(): KeyStore =
        KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER).apply { load(null) }

    override fun hasKey(alias: String): Boolean {
        return try {
            loadKeyStore().containsAlias(alias)
        } catch (e: GeneralSecurityException) {
            throw EncryptedVaultException.KeystoreUnavailable(
                "Unable to inspect Android Keystore state.",
                e,
            )
        }
    }

    override fun createKeyIfAbsent(alias: String) {
        synchronized(KEYGEN_LOCK) {
            try {
                val keyStore = loadKeyStore()
                if (keyStore.containsAlias(alias)) return

                val keyGenerator = KeyGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_AES,
                    ANDROID_KEYSTORE_PROVIDER,
                )
                val spec = KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(AES_KEY_BITS)
                    .setRandomizedEncryptionRequired(true)
                    .build()

                keyGenerator.init(spec)
                keyGenerator.generateKey()
            } catch (e: Exception) {
                throw EncryptedVaultException.KeystoreUnavailable(
                    "Failed to provision Android Keystore AES-256-GCM key.",
                    e,
                )
            }
        }
    }

    override fun wrap(alias: String, plaintext: ByteArray): ByteArray {
        val secretKey = getExistingKey(alias)
        return try {
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            // No caller-supplied IV: Android Keystore generates a fresh CSPRNG 96-bit GCM nonce
            // enforced by setRandomizedEncryptionRequired(true).
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            cipher.updateAAD(WrappedBlobFormat.aadForAlias(alias))
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plaintext)
            WrappedBlobFormat.encodeV2(iv, ciphertext)
        } catch (e: Exception) {
            throw EncryptedVaultException.CorruptedOrUnreadableKey(
                "Failed to encrypt secret with Android Keystore key.",
                e,
            )
        }
    }

    override fun unwrapWithFormat(alias: String, wrappedBlob: ByteArray): UnwrapResult {
        val envelope = WrappedBlobFormat.parse(wrappedBlob)
        val secretKey = getExistingKey(alias)
        return try {
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                secretKey,
                GCMParameterSpec(WrappedBlobFormat.GCM_TAG_BITS, envelope.iv),
            )
            if (envelope.formatVersion == WrappedBlobFormat.FORMAT_V2_AAD) {
                cipher.updateAAD(WrappedBlobFormat.aadForAlias(alias))
            }
            val plaintext = cipher.doFinal(envelope.ciphertextWithTag)
            UnwrapResult(plaintext = plaintext, formatVersion = envelope.formatVersion)
        } catch (e: EncryptedVaultException) {
            throw e
        } catch (e: Exception) {
            throw EncryptedVaultException.CorruptedOrUnreadableKey(
                "Failed to authenticate or decrypt wrapped secret using Android Keystore.",
                e,
            )
        }
    }

    private fun getExistingKey(alias: String): SecretKey {
        val keyStore = try {
            loadKeyStore()
        } catch (e: Exception) {
            throw EncryptedVaultException.KeystoreUnavailable(
                "Android Keystore could not be loaded.",
                e,
            )
        }
        val entry = try {
            keyStore.getEntry(alias, null) as? KeyStore.SecretKeyEntry
        } catch (e: Exception) {
            throw EncryptedVaultException.CorruptedOrUnreadableKey(
                "Unable to retrieve Android Keystore entry.",
                e,
            )
        }
        return entry?.secretKey ?: throw EncryptedVaultException.CorruptedOrUnreadableKey(
            "Expected Android Keystore master key is missing.",
        )
    }

    companion object {
        private val KEYGEN_LOCK = Any()
        private const val ANDROID_KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val AES_KEY_BITS = 256
    }
}
