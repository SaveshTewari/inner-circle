package com.example.security

import java.security.SecureRandom

/**
 * Concurrency-safe manager for the Stage 1 cryptographically random local application identity.
 *
 * Security notes:
 * - Uses 256 bits of CSPRNG entropy (`SecureRandom`) formatted as lowercase hex.
 * - Protected at rest using Android Keystore AES-256-GCM (v2 AAD-bound) in no-backup storage.
 * - Supports controlled authenticated migration from legacy Stage 1 v1 blobs to v2 AAD-bound blobs
 *   without regenerating the user's identity.
 * - Explicitly NOT a verified remote cryptographic identity (Stage 2 introduces asymmetric
 *   device identity keypairs and authenticated peer pairing).
 */
class LocalIdentityManager(
    private val masterKeyProvider: MasterKeyProvider,
    private val blobStore: SecretBlobStore,
    private val secureRandom: SecureRandom = SecureRandom(),
) {

    private val identityLock = Any()

    fun hasLocalIdentity(): Boolean = synchronized(identityLock) {
        blobStore.exists(IDENTITY_BLOB_NAME)
    }

    /**
     * Verifies consistency between [onboardingCompleted] and the stored local identity blob.
     * - If onboarding was completed but the identity blob is missing -> fails closed.
     * - If an identity blob exists -> verifies decryption (and migrates v1->v2 if applicable);
     *   fails closed if unreadable or corrupted.
     * - If fresh install (not onboarded and no blob) -> returns null cleanly.
     */
    fun verifyConsistencyAndRead(onboardingCompleted: Boolean): String? = synchronized(identityLock) {
        val hasBlob = blobStore.exists(IDENTITY_BLOB_NAME)
        if (!hasBlob) {
            if (onboardingCompleted) {
                throw EncryptedVaultException.MissingIdentityAfterOnboarding(
                    "Onboarding was previously completed, but the local identity vault blob is missing. " +
                        "Refusing to reset identity or recreate silently.",
                )
            }
            return@synchronized null
        }
        return@synchronized readAndMigrateExistingIdentityLocked()
    }

    /**
     * Reads the existing local identity if present (migrating v1->v2 if applicable), or generates
     * and wraps a new 256-bit random local identity on first launch. Fails closed on corruption.
     */
    fun getOrCreateLocalIdentity(onboardingCompleted: Boolean = false): String = synchronized(identityLock) {
        val existing = verifyConsistencyAndRead(onboardingCompleted)
        if (existing != null) return@synchronized existing

        masterKeyProvider.createKeyIfAbsent(IDENTITY_MASTER_KEY_ALIAS)
        val raw = ByteArray(IDENTITY_ENTROPY_BYTES)
        secureRandom.nextBytes(raw)
        val idHex = raw.toHexString()
        raw.fill(0)

        val plaintextBytes = idHex.encodeToByteArray()
        return@synchronized try {
            val wrapped = masterKeyProvider.wrap(IDENTITY_MASTER_KEY_ALIAS, plaintextBytes)
            blobStore.writeAtomically(IDENTITY_BLOB_NAME, wrapped)
            idHex
        } finally {
            plaintextBytes.fill(0)
        }
    }

    fun getExistingLocalIdentityOrNull(): String? = synchronized(identityLock) {
        if (!blobStore.exists(IDENTITY_BLOB_NAME)) return@synchronized null
        readAndMigrateExistingIdentityLocked()
    }

    private fun readAndMigrateExistingIdentityLocked(): String {
        val existingBlob = blobStore.read(IDENTITY_BLOB_NAME)
            ?: throw EncryptedVaultException.CorruptedOrUnreadableKey(
                "Local identity blob could not be read.",
            )
        if (!masterKeyProvider.hasKey(IDENTITY_MASTER_KEY_ALIAS)) {
            throw EncryptedVaultException.CorruptedOrUnreadableKey(
                "Local identity exists, but its Android Keystore key is missing.",
            )
        }
        val result = masterKeyProvider.unwrapWithFormat(IDENTITY_MASTER_KEY_ALIAS, existingBlob)
        val unwrapped = result.plaintext
        return try {
            val id = unwrapped.decodeToString()
            if (!id.matches(VALID_IDENTITY_REGEX)) {
                throw EncryptedVaultException.CorruptedOrUnreadableKey(
                    "Unwrapped local identity format is invalid.",
                )
            }
            // Controlled authenticated migration: upgrade verified Stage 1 v1 blob -> v2 AAD-bound blob.
            if (result.formatVersion == WrappedBlobFormat.FORMAT_V1_LEGACY) {
                val upgradedBlob = masterKeyProvider.wrap(IDENTITY_MASTER_KEY_ALIAS, unwrapped)
                blobStore.writeAtomically(IDENTITY_BLOB_NAME, upgradedBlob)
            }
            id
        } finally {
            unwrapped.fill(0)
        }
    }

    companion object {
        const val IDENTITY_MASTER_KEY_ALIAS = "inner_circle_identity_master_key_v1"
        const val IDENTITY_BLOB_NAME = "ic_local_identity_v1.bin"
        private const val IDENTITY_ENTROPY_BYTES = 32
        private val VALID_IDENTITY_REGEX = Regex("^[0-9a-f]{64}$")
    }
}
