package com.example

import com.example.security.EncryptedVaultException
import com.example.security.MasterKeyProvider
import com.example.security.UnwrapResult
import com.example.security.WrappedBlobFormat
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Real JVM AES-256-GCM MasterKeyProvider used strictly in host JVM / Robolectric unit tests
 * where hardware Android Keystore is unavailable. Executes real authenticated encryption
 * (AES-256-GCM) with Format v2 AAD binding and controlled legacy Format v1 support so tampering,
 * alias-swap attacks, missing keys, v1->v2 migration, and fail-closed paths are genuinely exercised.
 */
class JvmAesGcmTestMasterKeyProvider : MasterKeyProvider {
    private val keys = ConcurrentHashMap<String, SecretKey>()
    private val random = SecureRandom()

    override fun hasKey(alias: String): Boolean = keys.containsKey(alias)

    override fun createKeyIfAbsent(alias: String) {
        keys.computeIfAbsent(alias) {
            val gen = KeyGenerator.getInstance("AES")
            gen.init(256, random)
            gen.generateKey()
        }
    }

    fun deleteKeyForTesting(alias: String) {
        keys.remove(alias)
    }

    /**
     * Produces an authentic Stage 1 Format v1 blob (12-byte GCM IV, no AAD) for migration tests.
     */
    fun wrapLegacyV1ForTesting(alias: String, plaintext: ByteArray): ByteArray {
        val key = keys[alias]
            ?: throw EncryptedVaultException.CorruptedOrUnreadableKey("Key missing: $alias")
        val iv = ByteArray(WrappedBlobFormat.GCM_IV_LENGTH_BYTES).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(WrappedBlobFormat.GCM_TAG_BITS, iv))
        val ciphertext = cipher.doFinal(plaintext)
        return WrappedBlobFormat.encodeLegacyV1ForTesting(iv, ciphertext)
    }

    override fun wrap(alias: String, plaintext: ByteArray): ByteArray {
        val key = keys[alias]
            ?: throw EncryptedVaultException.CorruptedOrUnreadableKey("Key missing: $alias")
        val iv = ByteArray(WrappedBlobFormat.GCM_IV_LENGTH_BYTES).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(WrappedBlobFormat.GCM_TAG_BITS, iv))
        cipher.updateAAD(WrappedBlobFormat.aadForAlias(alias))
        val ciphertext = cipher.doFinal(plaintext)
        return WrappedBlobFormat.encodeV2(iv, ciphertext)
    }

    override fun unwrapWithFormat(alias: String, wrappedBlob: ByteArray): UnwrapResult {
        val envelope = WrappedBlobFormat.parse(wrappedBlob)
        val key = keys[alias]
            ?: throw EncryptedVaultException.CorruptedOrUnreadableKey("Key missing: $alias")
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                key,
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
            throw EncryptedVaultException.CorruptedOrUnreadableKey("AEAD decrypt failed", e)
        }
    }
}
