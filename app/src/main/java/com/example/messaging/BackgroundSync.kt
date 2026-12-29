package com.example.messaging

import com.example.data.local.DeliveryRoute
import com.example.data.local.InnerCircleDatabase
import com.example.domain.model.AppSettings
import com.example.networking.RelayConnection
import com.example.networking.TransportResult
import com.example.notifications.PrivateNotificationPayload
import com.example.pairing.PairingCoordinator
import java.io.IOException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/** No links exist in the preview. A provider must bind a separate capability to each verified pair. */
internal typealias RelayLookup = (String) -> RelayConnection?

internal data class SyncOutcome(val nextAt: Long?, val interrupted: Boolean)

internal interface SyncPass {
    suspend fun listen(wake: suspend () -> Unit)
    suspend fun run(): SyncOutcome
}

internal class BackgroundSync(
    private val database: InnerCircleDatabase,
    private val pairing: PairingCoordinator,
    private val links: RelayLookup,
    private val settings: suspend () -> AppSettings,
    private val notify: (PrivateNotificationPayload) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) : SyncPass {
    private val dao = database.deliveryDao()

    private fun endpoint(route: DeliveryRoute, link: RelayConnection) =
        PeerMessaging(database, pairing, route.peer, route.transcript, link, clock, settings, notify = notify)

    /** Only hold a subscription while the UI is started. All writes go through the same worker. */
    override suspend fun listen(wake: suspend () -> Unit) {
        dao.routes().distinctUntilChanged().collectLatest { routes ->
            coroutineScope {
                for (route in routes) launch {
                    val link = links(route.transcript) ?: return@launch
                    val peer = endpoint(route, link)
                    link.connected.collectLatest { online ->
                        if (!online || !link.isTransmissionEnabled || !peer.authorized()) return@collectLatest
                        wake()
                        try {
                            link.observeIncomingEnvelopes(route.transcript).collect {
                                if (peer.receive(it) && peer.pendingCount() > 0) wake()
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: IOException) {
                            wake()
                        }
                    }
                }
            }
        }
    }

    /** One finite pass. Never collect an open-ended transport flow inside a worker. */
    override suspend fun run(): SyncOutcome {
        var interrupted = false
        var nextAt: Long? = null
        fun schedule(time: Long) { nextAt = minOf(nextAt ?: time, time) }
        for (route in dao.routes().first()) {
            val link = links(route.transcript) ?: continue
            if (!link.isTransmissionEnabled) continue
            val peer = endpoint(route, link)
            if (!peer.authorized()) continue
            if (!link.connected.value) {
                interrupted = true
                continue
            }
            try {
                val page = link.pending(route.transcript, PAGE)
                require(page.size <= PAGE)
                var progressed = false
                for (item in page) if (peer.receive(item)) progressed = true
                if (page.size == PAGE && progressed) schedule(0L)
            } catch (_: IOException) {
                interrupted = true
            }
            val result = peer.flushBatch(PAGE)
            if (result is TransportResult.PermanentFailure && result.code == "LOCKED") continue
            val due = dao.nextDue(route.transcript).first() ?: continue
            if (!peer.isSyncActive || result is TransportResult.DisabledInStage1 ||
                result == TransportResult.Queued || (result == TransportResult.Idle && due <= clock())) {
                interrupted = true
            } else schedule(due)
        }
        return SyncOutcome(nextAt, interrupted)
    }

    companion object {
        // Limit each fetch and flush so a busy peer cannot monopolise a pass.
        const val PAGE = 16
    }
}
