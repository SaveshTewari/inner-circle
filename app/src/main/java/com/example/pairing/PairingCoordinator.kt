package com.example.pairing

import androidx.room.withTransaction
import com.example.data.local.*
import java.nio.ByteBuffer
import java.security.KeyPair
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class PairingSnapshot(val sessions: List<PairSession>, val contacts: List<TrustedContact>, val now: Long)
internal data class Review(val token: String, val step: Int, val name: String, val fingerprint: String?,
                           val check: String?, val commitment: String, val expires: Long)

internal class ClockRollback : Exception()

internal class PairingCoordinator(
    private val db: InnerCircleDatabase,
    private val identity: DeviceIdentity,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val dao = db.pairingDao()
    private val mutex = Mutex()

    // Commit elapsed time and expiry separately so an invalid scan cannot undo either.
    private suspend fun <T> action(block: (KeyPair, Long) -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            val keys = db.withTransaction {
                val established = dao.hasLedger() || dao.sessions().isNotEmpty() || dao.contacts().isNotEmpty()
                if (established && dao.watermark() == null) throw IdentityInvalid()
                identity.verified(established || dao.watermark() != null)
            }
            val now = db.withTransaction {
                val wall = clock()
                val high = dao.watermark() ?: 0L
                if (wall <= 0 || high - wall > 300000) throw ClockRollback()
                val current = maxOf(wall, high)
                if (current > high) dao.save(ClockMark(1, current))
                dao.sessions().filter { it.invitationExpiresAtEpochMillis < current }.forEach {
                    spend(sessionMessage(it), "EXPIRED", current)
                    dao.remove(it)
                }
                dao.contacts().filter { (it.cachedAckExpiresAtEpochMillis ?: Long.MAX_VALUE) < current }
                    .forEach { dao.save(it.withoutAck()) }
                current
            }
            db.withTransaction { block(keys, now) }
        }
    }

    fun messaging(peer: String, route: String) = com.example.messaging.PeerMessaging(db, this, peer, route)

    fun encryption(peer: String) = com.example.security.SignalEngine(this, db, peer)

    internal suspend fun <T> withPeer(peer: String, block: (KeyPair, TrustedContact) -> T): T =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                db.withTransaction {
                    val contact = dao.contacts().single { it.peerIdentityId == peer }
                    check(contact.revokedAtEpochMillis == null && contact.trustState in
                        setOf("TRUSTED_M3_VERIFIED", "TRUSTED_M4_ACK_VERIFIED"))
                    val keys = identity.verified(true)
                    val remote = kotlin.io.encoding.Base64.UrlSafe.withPadding(
                        kotlin.io.encoding.Base64.PaddingOption.ABSENT).decode(contact.publicKeySpkiBase64)
                    check(peerId(remote) == peer && fingerprint(keys.public.encoded, remote) == contact.safetyFingerprint)
                    block(keys, contact)
                }
            }
        }

    suspend fun deviceReadout() = withContext(Dispatchers.IO) {
        val local = mutex.withLock { identity.readout() }
        local.copy(peers = peerReadouts(dao.contacts()).values.toList())
    }

    suspend fun peerReadouts(contacts: List<TrustedContact>): Map<String, PeerReadout> = buildMap {
        for (contact in contacts.filter { it.trustState != "REVOKED" }) {
            val result = encryption(contact.peerIdentityId).readout()
            if (result is com.example.security.SecurityOperationResult.Success) put(contact.peerIdentityId, result.value)
        }
    }

    suspend fun snapshot() = action { _, now -> PairingSnapshot(dao.sessions(), dao.contacts(), now) }

    private fun sessionMessage(session: PairSession): PairMessage =
        PairMessage.parse(session.outboundToken, session.invitationExpiresAtEpochMillis).also {
            require(it.id == session.sessionId && it.expires == session.invitationExpiresAtEpochMillis &&
                it.hash.toHexString() == (session.h3DigestHex ?: session.h2DigestHex ?: session.h1DigestHex))
        }

    private fun nonceHash(nonce: ByteArray) = digest("nonce:v2", nonce).toHexString()

    private fun unused(message: PairMessage) {
        require(message.nonces.none { dao.consumed(nonceHash(it)) })
        dao.sessions().filter { it.sessionId != message.id }.forEach { other ->
            val reserved = listOfNotNull(other.inviteNonce, other.responseNonce, other.confirmNonce)
            require(message.nonces.none { it.toHexString() in reserved })
        }
    }

    private fun spend(message: PairMessage, outcome: String, now: Long) {
        val roles = listOf("INVITE", "RESPONSE", "CONFIRM", "ACK")
        message.nonces.forEachIndexed { i, nonce ->
            dao.spend(SpentNonce(nonceHash(nonce), roles[i], outcome, now, message.expires))
        }
    }

    private fun checkCode(h2: ByteArray): String {
        val bits = ByteBuffer.wrap(digest("session-check:v2", h2)).int.toLong() and 0xffffffffL
        return (bits % 1000000).toString().padStart(6, '0')
    }

    private fun savePending(out: PairMessage, incoming: PairMessage? = null, prior: PairSession? = null) {
        unused(out)
        val peer = incoming?.sender
        val h2 = when (out.step) {
            2 -> out.hash
            3 -> out.previous
            else -> null
        }
        dao.save(PairSession(
            out.id, if (out.step == 2) "INVITEE" else "INVITER",
            listOf("OPEN_INVITE", "AWAITING_FINAL_CONFIRMATION", "AWAITING_FINAL_ACK")[out.step - 1],
            out.id, out.nonces.getOrNull(1)?.toHexString(), out.nonces.getOrNull(2)?.toHexString(),
            prior?.h1DigestHex ?: (incoming ?: out).hash.toHexString(), h2?.toHexString(),
            if (out.step == 3) out.hash.toHexString() else null,
            peer?.let(::peerId), incoming?.name, peer?.url(), peer?.let { fingerprint(it, out.sender) },
            h2?.let(::checkCode), out.token, out.start, out.expires,
        ))
    }

    suspend fun invite(name: String, hour: Boolean = false) = action { keys, now ->
        val message = PairMessage.issue(keys, now, name = name, hour = hour)
        require(dao.sessions().none { it.sessionId == message.id })
        savePending(message)
    }

    // Revalidate inside the approval transaction. A tap is bound to one exact displayed scan.
    suspend fun scan(token: String, approval: Review? = null, localName: String = ""): Review? =
        action { keys, now ->
            val msg = PairMessage.parse(token, now)
            val own = keys.public.encoded
            require(!msg.sender.contentEquals(own))
            val peer = peerId(msg.sender)
            val session = dao.sessions().singleOrNull { it.sessionId == msg.id }
            val prior = session?.let(::sessionMessage)
            val contact = dao.contacts().singleOrNull { it.peerIdentityId == peer }
            if (contact != null && contact.trustState != "REVOKED") {
                val cached = contact.cachedAckToken?.let { PairMessage.parse(it, now) }
                require(approval == null && ((cached != null && cached.follows(msg)) ||
                    (msg.step == 4 && contact.pairingTranscriptHash == msg.hash.toHexString())))
                return@action null
            }
            unused(msg)
            if (prior != null && prior.follows(msg)) {
                require(approval == null && prior.sender.contentEquals(own))
                return@action null
            }
            require(dao.sessions().none { it.peerIdentityId == peer && it.sessionId != msg.id })
            if (msg.step == 1) require(session == null)
            else require(prior != null && prior.sender.contentEquals(own) && msg.follows(prior))

            val h2 = when (msg.step) {
                2 -> msg.hash
                3 -> msg.previous
                else -> null
            }
            val review = Review(token, msg.step, requireNotNull(msg.name ?: session?.peerDisplayName),
                h2?.let { fingerprint(own, msg.sender) }, h2?.let(::checkCode), msg.hash.toHexString(), msg.expires)
            if (msg.step < 4 && approval == null) return@action review
            if (msg.step < 4) require(review == approval) else require(approval == null)

            when (msg.step) {
                1 -> savePending(PairMessage.issue(keys, now, msg, localName), msg)
                2 -> savePending(PairMessage.issue(keys, now, msg), msg, session)
                else -> {
                    val pending = requireNotNull(session)
                    require(pending.peerIdentityId == peer)
                    val ack = if (msg.step == 3) PairMessage.issue(keys, now, msg) else msg
                    unused(ack)
                    spend(ack, "COMPLETED", now)
                    dao.remove(pending)
                    val cached = if (msg.step == 3) ack.token else null
                    dao.save(TrustedContact(peer, review.name, msg.sender.url(), "EC_P256_SHA256",
                        fingerprint(own, msg.sender),
                        if (cached != null) "TRUSTED_M3_VERIFIED" else "TRUSTED_M4_ACK_VERIFIED",
                        ack.hash.toHexString(), cached, cached?.let { ack.expires }, now, now, null, null))
                }
            }
            null
        }

    suspend fun cancel(session: PairSession) = action { _, now ->
        require(session in dao.sessions())
        spend(sessionMessage(session), "CANCELLED", now)
        dao.remove(session)
    }

    private fun TrustedContact.withoutAck() = copy(cachedAckToken = null, cachedAckExpiresAtEpochMillis = null)

    suspend fun dismiss(contact: TrustedContact) = action { _, _ ->
        require(contact in dao.contacts())
        dao.save(contact.withoutAck())
    }

    suspend fun revoke(contact: TrustedContact) = action { _, now ->
        require(contact in dao.contacts() && contact.trustState != "REVOKED")
        db.retireDelivery(contact.peerIdentityId)
        db.signalDao().remove(contact.peerIdentityId)
        dao.save(contact.withoutAck().copy(trustState = "REVOKED", revokedAtEpochMillis = now, e2eeCrossSignHook = null))
    }

    suspend fun deleteHistory(contact: TrustedContact) = action { _, _ ->
        require(contact in dao.contacts() && contact.trustState == "REVOKED")
        dao.deleteHistory(contact.peerIdentityId)
    }
}
