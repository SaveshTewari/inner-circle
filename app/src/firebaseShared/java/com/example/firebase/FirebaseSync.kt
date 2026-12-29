package com.example.firebase

import com.example.data.local.InnerCircleDatabase
import com.example.domain.model.AppSettings
import com.example.messaging.BackgroundSync
import com.example.messaging.SyncOutcome
import com.example.messaging.SyncPass
import com.example.notifications.PrivateNotificationPayload
import com.example.pairing.PairingCoordinator
import com.example.security.SecurityOperationResult
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// Supply from the vault-ready, onboarded worker/application boundary only.
// A local trust change is discovered even if the route disappeared from deliveryDao.routes().
internal class FirebaseSync(
    private val db: InnerCircleDatabase,
    private val pairing: PairingCoordinator,
    private val session: FirebaseSession,
    private val online: StateFlow<Boolean>,
    private val settings: suspend () -> AppSettings,
    private val notify: (PrivateNotificationPayload) -> Unit,
) : SyncPass {
    private val lock = Mutex()

    override suspend fun listen(wake: suspend () -> Unit) {
        combine(online, db.deliveryDao().routes().distinctUntilChanged()) { connected, _ -> connected }
            .collect { if (it) wake() }
    }

    private fun current(box: Mailbox): Boolean {
        val contact = db.pairingDao().contacts().singleOrNull { it.peerIdentityId == box.peer } ?: return false
        val state = db.signalDao().state(box.peer) ?: return false
        return contact.revokedAtEpochMillis == null && contact.pairingTranscriptHash == box.route &&
            state.transcript == box.route && state.generation == box.generation
    }

    private suspend fun mark(box: Mailbox, state: String) {
        session.change { it.getJSONObject(box.id).put("state", state) }
    }

    private suspend fun approved(box: Mailbox): Boolean {
        if (box.state == "active") return true
        var state = session.remoteState(box)
        if (state == null) {
            try {
                session.transition(box, box.side)
                return false
            } catch (_: Denied) {
                // Both endpoints can see an absent document before either writes.
                // Reconcile once. Only an existing opposite approval can be promoted.
                state = session.remoteState(box)
            }
        }
        when (state) {
            box.side -> return false
            other(box.side) -> session.transition(box, "active")
            "active" -> Unit
            "revoked" -> {
                mark(box, "revoked")
                return false
            }
            else -> throw Denied()
        }
        mark(box, "active")
        return true
    }

    private suspend fun sync(): SyncOutcome {
        val routes = session.routes()
        if (!online.value) return SyncOutcome(null, routes.length() > 0)
        val links = mutableMapOf<String, FirestoreRelay>()
        var interrupted = false
        val boxes = routes.keys().asSequence().map { Mailbox(it, routes.getJSONObject(it)) }
            .filter { it.state != "revoked" }.toList()
        // Retire old grants first, even when a replacement generation isn't verified yet.
        val (active, retired) = boxes.partition { current(it) }
        for (box in retired + active) {
            try {
                if (!current(box)) {
                    session.transition(box, "revoked")
                    mark(box, "revoked")
                    continue
                }
                val engine = pairing.encryption(box.peer)
                val verified = engine.withDelivery(box.route) { sender == box.side }
                if (verified !is SecurityOperationResult.Success || !verified.value) continue
                if (!approved(box)) continue
                links[box.route] = FirestoreRelay(session, box, online, { current(box) }, {
                    if (session.remoteState(box) == "revoked") mark(box, "revoked")
                })
            } catch (_: IOException) {
                interrupted = true
            } catch (_: Denied) {
                // Never grant access on a permission or credential failure.
            }
        }
        val pass = BackgroundSync(db, pairing, links::get, settings, notify).run()
        return pass.copy(interrupted = pass.interrupted || interrupted)
    }

    override suspend fun run(): SyncOutcome = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                sync().also { if (!it.interrupted) session.completedPass() }
            } catch (pause: QuotaPause) {
                SyncOutcome(pause.until, false)
            } catch (_: Denied) {
                SyncOutcome(null, false)
            } catch (_: IOException) {
                SyncOutcome(null, true)
            }
        }
    }
}
