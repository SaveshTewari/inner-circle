package com.example

import com.example.messaging.EnvelopeCodec
import com.example.networking.*
import java.io.IOException
import kotlinx.coroutines.flow.*

/**
 * Test-only store and forward. Links are pre-authorised capabilities, one per member.
 * The relay survives endpoint restarts. No Android permissions or provider SDK.
 */
internal class SimulatedRelay(private val route: String, private val now: () -> Long) {
    val left = Link("1")
    val right = Link("2")
    private val accepted = mutableMapOf<Pair<String, String>, EncryptedEnvelope>()
    private val mailbox = MutableStateFlow(listOf<EncryptedEnvelope>())
    var writes = 0
        private set
    var reads = 0
        private set
    var deletes = 0
        private set
    var writeLimit = 20_000
    var readLimit = 50_000
    var deleteLimit = 20_000

    inner class Link(private val side: String) : RelayConnection {
        override val connected = MutableStateFlow(true)
        override val isTransmissionEnabled = true
        var interruptAfterAccept = false
        var fail: TransportResult? = null
        val attempts = mutableListOf<EncryptedEnvelope>()

        override suspend fun sendEncryptedEnvelope(envelope: EncryptedEnvelope): TransportResult =
            synchronized(this@SimulatedRelay) {
                check(connected.value)
                attempts.add(envelope)
                fail?.let { return it }
                if (envelope.senderDeviceId != side || envelope.conversationId != route ||
                    runCatching { EnvelopeCodec.validate(envelope) }.isFailure)
                    return TransportResult.PermanentFailure("DENIED", "Wrong membership or schema")
                val key = side to envelope.clientMessageId
                val existing = accepted[key]
                if (existing != null && existing != envelope)
                    return TransportResult.PermanentFailure("CONFLICT", "Immutable message")
                if (existing == null) {
                    if (writes >= writeLimit) return TransportResult.TransientFailure("Quota", 300_000)
                    writes++
                    accepted[key] = envelope
                    mailbox.value = mailbox.value + envelope
                }
                if (interruptAfterAccept) {
                    interruptAfterAccept = false
                    throw IOException("Lost relay confirmation")
                }
                TransportResult.AcceptedByService(now())
            }

        override fun observeIncomingEnvelopes(conversationId: String) = flow {
            require(conversationId == route)
            val seen = mutableSetOf<String>()
            mailbox.collect { items ->
                for (item in items) {
                    if (!connected.value || item.senderDeviceId == side || !seen.add(item.clientMessageId)) continue
                    val allowed = synchronized(this@SimulatedRelay) {
                        if (reads >= readLimit) false else { reads++; true }
                    }
                    if (allowed) emit(item)
                }
            }
        }

        override suspend fun pending(conversationId: String, limit: Int) = synchronized(this@SimulatedRelay) {
            require(conversationId == route)
            val page = mailbox.value.asSequence().filter { it.senderDeviceId != side }.take(limit).toList()
            if (!connected.value || reads + page.size > readLimit) throw IOException()
            reads += page.size
            page
        }

        override suspend fun consumed(envelope: EncryptedEnvelope) {
            synchronized(this@SimulatedRelay) {
                require(envelope.senderDeviceId != side && envelope.conversationId == route)
                if (connected.value && envelope in mailbox.value && deletes < deleteLimit) {
                    deletes++
                    mailbox.value = mailbox.value - envelope
                }
            }
        }
    }
}
