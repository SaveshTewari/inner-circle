package com.example.security

import com.example.data.local.SignalState
import com.example.pairing.peerId
import com.example.pairing.publicKey
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.security.KeyPair
import java.security.Signature
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.kem.KEMPublicKey
import org.signal.libsignal.protocol.state.*
import org.signal.libsignal.protocol.util.KeyHelper

// The Stage 2 inviter initiates PQXDH. Only the responder publishes one-time keys.
// The device signature certifies the public libsignal material for this pairing.
internal class SignalBundle(val registration: Int, val identity: IdentityKey, val preKeys: PreKeyBundle?) {
    companion object {
        private val domain = "inner-circle:signal:v1\u0000".encodeToByteArray()

        fun fresh(peer: String, transcript: String, initiator: Boolean, old: SignalState?): SignalState {
            val id = old?.let { IdentityKeyPair(it.identity) } ?: IdentityKeyPair.generate()
            val next = Math.addExact(old?.generation ?: 0, 1)
            val state = SignalState(peer, transcript, next,
                old?.registration ?: KeyHelper.generateRegistrationId(false), id.serialize(),
                null, null, null, old?.remoteIdentity, null, null, old?.verified ?: false)
            if (initiator) return state
            val signed = ECKeyPair.generate()
            val pq = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
            val now = System.currentTimeMillis()
            return state.copy(
                oneTime = PreKeyRecord(next, ECKeyPair.generate()).serialize(),
                signed = SignedPreKeyRecord(next, now, signed,
                    id.privateKey.calculateSignature(signed.publicKey.serialize())).serialize(),
                kyber = KyberPreKeyRecord(next, now, pq,
                    id.privateKey.calculateSignature(pq.publicKey.serialize())).serialize(),
            )
        }

        private fun prefix(sender: String, recipient: String, state: SignalState) =
            domain + sender.hexToByteArray() + recipient.hexToByteArray() + state.transcript.hexToByteArray() +
                ByteBuffer.allocate(4).putInt(state.generation).array()

        fun export(device: KeyPair, state: SignalState, initiator: Boolean): ByteArray {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { out ->
                out.write(prefix(peerId(device.public.encoded), state.peer, state))
                out.writeInt(state.registration)
                out.write(IdentityKeyPair(state.identity).publicKey.serialize())
                if (!initiator) {
                    val signed = SignedPreKeyRecord(requireNotNull(state.signed))
                    val pq = KyberPreKeyRecord(requireNotNull(state.kyber))
                    out.write(PreKeyRecord(requireNotNull(state.oneTime)).keyPair.publicKey.serialize())
                    out.write(signed.keyPair.publicKey.serialize())
                    out.write(signed.signature)
                    out.write(pq.keyPair.publicKey.serialize())
                    out.write(pq.signature)
                }
            }
            val body = bytes.toByteArray()
            return body + Signature.getInstance("SHA256withECDSA").run {
                initSign(device.private)
                update(body)
                sign()
            }
        }

        fun verify(input: ByteArray, deviceId: String, peerKey: ByteArray, state: SignalState,
                   initiator: Boolean): SignalBundle {
            val expected = prefix(state.peer, deviceId, state)
            val bodyLength = expected.size + 4 + 33 + if (initiator) 33 + 33 + 64 + 1569 + 64 else 0
            require(input.size - bodyLength in 8..72)
            val bytes = input.copyOf()
            require(Signature.getInstance("SHA256withECDSA").run {
                initVerify(publicKey(peerKey))
                update(bytes, 0, bodyLength)
                verify(bytes, bodyLength, bytes.size - bodyLength)
            })
            val buffer = ByteBuffer.wrap(bytes, 0, bodyLength)
            fun read(count: Int) = ByteArray(count).also { buffer.get(it) }
            require(read(expected.size).contentEquals(expected))
            val registration = buffer.int.also { require(it in 1..16383) }
            val identity = IdentityKey(read(33))
            state.remoteIdentity?.let { require(identity == IdentityKey(it)) }
            val n = state.generation
            val keys = if (initiator) PreKeyBundle(registration, 1, n, ECPublicKey(read(33)), n,
                ECPublicKey(read(33)), read(64), identity, n, KEMPublicKey(read(1569)), read(64)) else null
            require(!buffer.hasRemaining())
            return SignalBundle(registration, identity, keys)
        }
    }
}
