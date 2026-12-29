package com.example.security

/**
 * Result wrapper enforcing explicit fail-closed semantics for security operations.
 */
sealed interface SecurityOperationResult<out T> {
    data class Success<T>(val value: T) : SecurityOperationResult<T>
    data class FailedClosed(
        val code: String,
        val reason: String,
    ) : SecurityOperationResult<Nothing>
}

/**
 * Protocol-agnostic descriptors allowing Stage 3 evaluation of modern Signal Protocol
 * (e.g., libsignal X3DH/PQXDH + Double Ratchet) and Messaging Layer Security (MLS / RFC 9420)
 * without locking Stage 1 into any obsolete protocol version.
 */
enum class E2eeProtocolSuite {
    UNASSIGNED_STAGE_1,
    SIGNAL_PQXDH_RATCHET,
    SIGNAL_DOUBLE_RATCHET_CANDIDATE,
    MLS_RFC9420_CANDIDATE,
}

data class EncryptedPayload(
    val protocolSuite: E2eeProtocolSuite,
    val protocolVersion: Int,
    val ciphertext: ByteArray,
    val senderKeyId: String,
    val epochOrRatchetHeader: ByteArray,
)

data class InvitationToken(
    val rawCode: String,
    val expiresAtEpochMillis: Long,
    val singleUseNonce: String,
)

/** Stage 2: Asymmetric cryptographic device identity keypair management. */
interface DeviceIdentityManager {
    suspend fun getPublicIdentityKey(): SecurityOperationResult<ByteArray>
    suspend fun computeIdentityFingerprint(): SecurityOperationResult<String>
}

/** Stage 3: Long-term and ephemeral cryptographic key storage and lifecycle. */
interface CryptographicKeyManager {
    suspend fun generatePreKeyBundle(): SecurityOperationResult<ByteArray>
    suspend fun destroySessionKeys(conversationId: String): SecurityOperationResult<Unit>
}

/** Stage 3: End-to-end message encryption & decryption engine (Double Ratchet or MLS). */
interface MessageCryptoEngine {
    val activeProtocolSuite: E2eeProtocolSuite
    suspend fun encryptMessage(
        conversationId: String,
        plaintext: ByteArray,
    ): SecurityOperationResult<EncryptedPayload>

    suspend fun decryptMessage(
        conversationId: String,
        payload: EncryptedPayload,
    ): SecurityOperationResult<ByteArray>
}

/** Stage 2/3: Out-of-band peer identity verification (safety numbers / QR fingerprints). */
interface PeerIdentityVerifier {
    suspend fun computeSafetyNumber(peerIdentityId: String): SecurityOperationResult<String>
    suspend fun markPeerVerified(
        peerIdentityId: String,
        expectedFingerprint: String,
    ): SecurityOperationResult<Unit>
}

/** Stage 2: Cryptographically secure, expiring, single-use invitation validation & anti-replay. */
interface InvitationValidator {
    suspend fun createSingleUseInvitation(): SecurityOperationResult<InvitationToken>
    suspend fun validateIncomingInvitation(code: String): SecurityOperationResult<InvitationToken>
}

/** Stage 3: Ratchet / MLS epoch session state management. */
interface SessionManager {
    suspend fun hasActiveSession(conversationId: String): Boolean
    suspend fun establishSession(peerIdentityId: String, signedBundle: ByteArray): SecurityOperationResult<Unit>
}

/** Stage 3+: Key rotation, revocation, forward secrecy, and post-compromise security hooks. */
interface KeyRotationManager {
    suspend fun rotateSignedPreKey(): SecurityOperationResult<Unit>
    suspend fun revokeDeviceIdentity(): SecurityOperationResult<Unit>
    suspend fun triggerPostCompromiseRekey(conversationId: String): SecurityOperationResult<Unit>
}

/**
 * Stage 1 Fail-Closed Security Suite.
 * Every unimplemented security capability explicitly refuses to operate rather than silently
 * returning plaintext, fake keys, or simulated verification.
 */
class Stage1FailClosedSecuritySuite :
    DeviceIdentityManager,
    CryptographicKeyManager,
    MessageCryptoEngine,
    PeerIdentityVerifier,
    InvitationValidator,
    SessionManager,
    KeyRotationManager {

    override val activeProtocolSuite: E2eeProtocolSuite = E2eeProtocolSuite.UNASSIGNED_STAGE_1

    private fun failClosed(stage: String, capability: String): SecurityOperationResult.FailedClosed =
        SecurityOperationResult.FailedClosed(
            code = "FAIL_CLOSED_STAGE_1",
            reason = "$capability is not implemented in Stage 1 and fails closed until $stage.",
        )

    override suspend fun getPublicIdentityKey(): SecurityOperationResult<ByteArray> =
        failClosed("Stage 2", "Asymmetric device identity keypair")

    override suspend fun computeIdentityFingerprint(): SecurityOperationResult<String> =
        failClosed("Stage 2/3", "Cryptographic identity fingerprint")

    override suspend fun generatePreKeyBundle(): SecurityOperationResult<ByteArray> =
        failClosed("Stage 3", "Pre-key bundle generation")

    override suspend fun destroySessionKeys(conversationId: String): SecurityOperationResult<Unit> =
        failClosed("Stage 3", "Session key destruction")

    override suspend fun encryptMessage(
        conversationId: String,
        plaintext: ByteArray,
    ): SecurityOperationResult<EncryptedPayload> =
        failClosed("Stage 3", "End-to-end message encryption")

    override suspend fun decryptMessage(
        conversationId: String,
        payload: EncryptedPayload,
    ): SecurityOperationResult<ByteArray> =
        failClosed("Stage 3", "End-to-end message decryption")

    override suspend fun computeSafetyNumber(peerIdentityId: String): SecurityOperationResult<String> =
        failClosed("Stage 2/3", "Peer safety number computation")

    override suspend fun markPeerVerified(
        peerIdentityId: String,
        expectedFingerprint: String,
    ): SecurityOperationResult<Unit> =
        failClosed("Stage 2/3", "Peer identity verification")

    override suspend fun createSingleUseInvitation(): SecurityOperationResult<InvitationToken> =
        failClosed("Stage 2", "Single-use invitation generation")

    override suspend fun validateIncomingInvitation(code: String): SecurityOperationResult<InvitationToken> =
        failClosed("Stage 2", "Invitation code validation")

    override suspend fun hasActiveSession(conversationId: String): Boolean = false

    suspend fun establishSession(peerIdentityId: String) = establishSession(peerIdentityId, byteArrayOf())

    override suspend fun establishSession(peerIdentityId: String, signedBundle: ByteArray): SecurityOperationResult<Unit> =
        failClosed("Stage 3", "E2EE session establishment")

    override suspend fun rotateSignedPreKey(): SecurityOperationResult<Unit> =
        failClosed("Stage 3", "Signed pre-key rotation")

    override suspend fun revokeDeviceIdentity(): SecurityOperationResult<Unit> =
        failClosed("Stage 3", "Device identity revocation")

    override suspend fun triggerPostCompromiseRekey(conversationId: String): SecurityOperationResult<Unit> =
        failClosed("Stage 3", "Post-compromise rekeying")
}
