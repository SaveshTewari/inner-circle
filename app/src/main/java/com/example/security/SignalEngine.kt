package com.example.security

import com.example.data.local.*
import com.example.pairing.PairingCoordinator
import com.example.pairing.peerId
import java.security.KeyPair
import kotlin.io.encoding.Base64
import kotlinx.coroutines.CancellationException
import org.signal.libsignal.protocol.*
import org.signal.libsignal.protocol.fingerprint.NumericFingerprintGenerator
import org.signal.libsignal.protocol.message.*
import org.signal.libsignal.protocol.state.*
import org.signal.libsignal.protocol.state.impl.InMemorySignalProtocolStore

/** One paired device per engine. Room commits ratchet changes before returning any output. */
internal class SignalEngine(
    private val pairing: PairingCoordinator,
    private val db: InnerCircleDatabase,
    private val peer: String,
) : MessageCryptoEngine, CryptographicKeyManager, SessionManager, KeyRotationManager, PeerIdentityVerifier {
    override val activeProtocolSuite = E2eeProtocolSuite.SIGNAL_PQXDH_RATCHET
    private val dao = db.signalDao()

    private suspend fun <T> guarded(block: suspend () -> T): SecurityOperationResult<T> = try {
        SecurityOperationResult.Success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        rejected()
    } catch (_: LinkageError) {
        rejected()
    }

    private fun rejected() = SecurityOperationResult.FailedClosed(
        "SIGNAL_REJECTED", "Unable to verify the paired device, keys, session or message.")

    private inner class Context(val device: KeyPair, val contact: TrustedContact) {
        val own = peerId(device.public.encoded)
        val initiator = contact.trustState == "TRUSTED_M4_ACK_VERIFIED"
        var stored = dao.state(peer)
            private set
        val state get() = requireNotNull(stored)
        val remote = SignalProtocolAddress(peer, 1)
        val local = SignalProtocolAddress(own, 1)

        init {
            if (stored == null) check(contact.e2eeCrossSignHook == null)
            else {
                check(state.transcript == contact.pairingTranscriptHash && state.generation > 0)
                check(contact.e2eeCrossSignHook == binding(state))
            }
        }

        private fun binding(value: SignalState): String {
            val id = IdentityKeyPair(value.identity)
            check(id.privateKey.getPublicKey() == id.publicKey.publicKey)
            return listOf("signal-v1", value.generation, id.publicKey.serialize().toHexString(),
                value.remoteIdentity?.toHexString(), value.remoteRegistration, value.session != null).joinToString("/")
        }

        fun save(value: SignalState) {
            val hook = binding(value)
            dao.save(value)
            stored = value
            if (contact.e2eeCrossSignHook != hook) db.pairingDao().save(contact.copy(e2eeCrossSignHook = hook))
        }

        fun conversation(id: String) = require(dao.matches(id, peer))

        fun safety(): String = NumericFingerprintGenerator(5200).createFor(
            2, own.hexToByteArray(), IdentityKeyPair(state.identity).publicKey, peer.hexToByteArray(),
            IdentityKey(requireNotNull(state.remoteIdentity)),
        ).displayableFingerprint.displayText.chunked(5).joinToString(" ")

        // A disposable store isolates the library's callbacks from disk until the entire
        // operation succeeds. Always preload the certified identity before using the store.
        fun store(value: SignalState): InMemorySignalProtocolStore {
            val id = IdentityKeyPair(value.identity)
            val pinned = IdentityKey(requireNotNull(value.remoteIdentity))
            val store = InMemorySignalProtocolStore(id, value.registration)
            store.saveIdentity(remote, pinned)
            value.session?.let {
                val record = SessionRecord(it)
                check(record.localIdentityKey == id.publicKey && record.remoteIdentityKey == pinned)
                check(record.remoteRegistrationId == value.remoteRegistration && record.hasSenderChain())
                store.storeSession(remote, record)
            }
            return store
        }

        fun commit(store: InMemorySignalProtocolStore) {
            val record = requireNotNull(store.loadSession(remote))
            check(record.remoteIdentityKey == IdentityKey(requireNotNull(state.remoteIdentity)))
            check(record.remoteRegistrationId == state.remoteRegistration && record.hasSenderChain())
            save(state.copy(session = record.serialize(), oneTime = null, signed = null, kyber = null))
        }
    }

    private suspend fun <T> applyToPeer(block: Context.() -> T) = guarded {
        pairing.withPeer(peer) { device, contact -> Context(device, contact).block() }
    }

    override suspend fun generatePreKeyBundle() = applyToPeer {
        val keys = stored ?: SignalBundle.fresh(peer, contact.pairingTranscriptHash, initiator, null).also(::save)
        require(initiator || keys.session == null)
        SignalBundle.export(device, keys, initiator)
    }

    override suspend fun establishSession(peerIdentityId: String, signedBundle: ByteArray) = applyToPeer {
        require(peerIdentityId == peer)
        // Either phone may scan first. Persist new local keys only after successful verification.
        val keys = stored ?: SignalBundle.fresh(peer, contact.pairingTranscriptHash, initiator, null)
        require(keys.remoteRegistration == null && keys.session == null)
        val key = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).decode(contact.publicKeySpkiBase64)
        val bundle = SignalBundle.verify(signedBundle, own, key, keys, initiator)
        val accepted = keys.copy(remoteIdentity = bundle.identity.serialize(), remoteRegistration = bundle.registration)
        if (initiator) {
            val store = store(accepted)
            SessionBuilder(store, remote, local).process(requireNotNull(bundle.preKeys))
            save(accepted.copy(session = requireNotNull(store.loadSession(remote)).serialize()))
        } else {
            // The responder establishes its ratchet on the first authenticated PreKeySignalMessage.
            save(accepted)
        }
    }

    override suspend fun hasActiveSession(conversationId: String) = applyToPeer {
        conversation(conversationId)
        check(store(state).containsSession(remote))
    } is SecurityOperationResult.Success

    override suspend fun encryptMessage(conversationId: String, plaintext: ByteArray) = applyToPeer {
        encrypt(conversationId, plaintext)
    }

    private fun Context.encrypt(conversationId: String, plaintext: ByteArray): EncryptedPayload {
        conversation(conversationId)
        val store = store(state)
        check(store.containsSession(remote))
        val message = SessionCipher(store, local, remote).encrypt(plaintext)
        val result = EncryptedPayload(activeProtocolSuite, 1, message.serialize(), own, byteArrayOf(message.type.toByte()))
        commit(store)
        return result
    }

    override suspend fun decryptMessage(conversationId: String, payload: EncryptedPayload) = applyToPeer {
        decrypt(conversationId, payload)
    }

    private fun Context.decrypt(conversationId: String, payload: EncryptedPayload): ByteArray {
        conversation(conversationId)
        require(payload.senderKeyId == peer && payload.protocolSuite == activeProtocolSuite && payload.protocolVersion == 1)
        val store = store(state)
        val cipher = SessionCipher(store, local, remote)
        val clear = when (payload.epochOrRatchetHeader.single().toInt()) {
            CiphertextMessage.PREKEY_TYPE -> {
                require(!initiator && state.remoteRegistration != null)
                val message = PreKeySignalMessage(payload.ciphertext)
                val n = state.generation
                require(message.identityKey == IdentityKey(state.remoteIdentity))
                require(message.registrationId == state.remoteRegistration &&
                    message.preKeyId.orElse(-1) == n && message.signedPreKeyId == n)
                if (state.session == null) {
                    store.storePreKey(n, PreKeyRecord(requireNotNull(state.oneTime)))
                    store.storeSignedPreKey(n, SignedPreKeyRecord(requireNotNull(state.signed)))
                    store.storeKyberPreKey(n, KyberPreKeyRecord(requireNotNull(state.kyber)))
                }
                cipher.decrypt(message)
            }
            CiphertextMessage.WHISPER_TYPE -> {
                require(state.session != null)
                cipher.decrypt(SignalMessage(payload.ciphertext))
            }
            else -> error("Unsupported message")
        }
        commit(store)
        return clear
    }

    // Keep the ratchet, chat, outbox and receipt in the SAME verified Room transaction.
    // The caller has no access to the device key or Signal store.
    internal class Channel(
        val name: String,
        val sender: String,
        val encrypt: (ByteArray) -> EncryptedPayload,
        val decrypt: (EncryptedPayload) -> ByteArray,
    )

    internal suspend fun <T> withDelivery(route: String, block: Channel.() -> T) = applyToPeer {
        require(route == state.transcript && state.verified && state.remoteRegistration != null)
        store(state) // Validate the local record before releasing even a previously sealed envelope.
        val side = if (initiator) "1" else "2"
        Channel(contact.displayName, side, { encrypt(route, it) }, { decrypt(route, it) }).block()
    }

    internal suspend fun readout() = applyToPeer {
        com.example.pairing.PeerReadout(contact.displayName, contact.safetyFingerprint,
            if (stored?.remoteRegistration != null) safety() else null, stored?.verified == true,
            canShareKeys = initiator || stored?.session == null)
    }

    override suspend fun computeSafetyNumber(peerIdentityId: String) = applyToPeer {
        require(peerIdentityId == peer)
        safety()
    }

    override suspend fun markPeerVerified(peerIdentityId: String, expectedFingerprint: String) = applyToPeer {
        require(peerIdentityId == peer && expectedFingerprint == safety())
        save(state.copy(verified = true))
    }

    override suspend fun rotateSignedPreKey() = applyToPeer {
        db.retireDelivery(peer)
        save(SignalBundle.fresh(peer, state.transcript, initiator, state))
    }

    override suspend fun triggerPostCompromiseRekey(conversationId: String) = applyToPeer {
        conversation(conversationId)
        db.retireDelivery(peer)
        save(SignalBundle.fresh(peer, state.transcript, initiator, state))
    }

    override suspend fun destroySessionKeys(conversationId: String) = applyToPeer {
        conversation(conversationId)
        db.retireDelivery(peer)
        dao.remove(peer)
        // Keep a tombstone so a missing state never silently creates a replacement identity.
        db.pairingDao().save(contact.copy(e2eeCrossSignHook = "destroyed"))
    }

    override suspend fun revokeDeviceIdentity() = guarded {
        pairing.revoke(pairing.snapshot().contacts.single { it.peerIdentityId == peer })
    }
}
