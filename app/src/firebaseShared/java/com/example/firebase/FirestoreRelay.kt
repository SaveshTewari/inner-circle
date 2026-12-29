package com.example.firebase

import com.example.messaging.BackgroundSync
import com.example.messaging.EnvelopeCodec
import com.example.networking.EncryptedEnvelope
import com.example.networking.RelayConnection
import com.example.networking.TransportResult
import java.io.IOException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.json.JSONArray
import org.json.JSONObject

private fun Reply.success(): String {
    if (status != 200) throw IOException("Unexpected Firestore response")
    return body
}

private suspend fun FirebaseSession.commit(write: JSONObject) =
    firestore(":commit", json("writes" to JSONArray().put(write))).success()

private suspend fun FirebaseSession.put(path: String, fields: JSONObject) =
    commit(json("update" to json("name" to ROOT + path, "fields" to fields)))

internal suspend fun FirebaseSession.transition(box: Mailbox, state: String) {
    put(box.path, json("state" to json("stringValue" to state)))
}

internal suspend fun FirebaseSession.remoteState(box: Mailbox): String? {
    val result = firestore(box.path)
    if (result.status == 404) return null
    return JSONObject(result.success()).getJSONObject("fields").getJSONObject("state").getString("stringValue")
}

// One finite worker pass owns this connection and the exact versions it may consume.
internal class FirestoreRelay(
    private val session: FirebaseSession,
    private val box: Mailbox,
    override val connected: StateFlow<Boolean>,
    private val current: suspend () -> Boolean,
    private val denied: suspend () -> Unit,
) : RelayConnection {
    private val versions = mutableMapOf<EncryptedEnvelope, String>()
    private val incoming = box.inbox(box.side)
    override var isTransmissionEnabled = true
        private set

    // Firebase delivery is pull-on-event only. The SyncPass owns the connectivity observer.
    override fun observeIncomingEnvelopes(conversationId: String) = emptyFlow<EncryptedEnvelope>()

    override suspend fun sendEncryptedEnvelope(envelope: EncryptedEnvelope): TransportResult {
        EnvelopeCodec.validate(envelope)
        require(envelope.conversationId == box.route && envelope.senderDeviceId == box.side)
        if (!isTransmissionEnabled || !current()) return TransportResult.Queued
        return try {
            val path = box.inbox(other(box.side)) + "/items/" + envelope.clientMessageId
            val result = session.put(path, json(
                "version" to json("integerValue" to "1"),
                "created" to json("integerValue" to envelope.createdAtEpochMillis.toString()),
                "payload" to json("bytesValue" to envelope.ciphertextBase64)))
            TransportResult.AcceptedByService(java.time.Instant.parse(JSONObject(result).getString("commitTime")).toEpochMilli())
        } catch (_: Denied) {
            isTransmissionEnabled = false
            denied()
            TransportResult.PermanentFailure("DENIED", "Delivery refused")
        }
    }

    override suspend fun pending(conversationId: String, limit: Int): List<EncryptedEnvelope> {
        require(conversationId == box.route && limit in 1..BackgroundSync.PAGE)
        if (!isTransmissionEnabled || !current()) return emptyList()
        val query = json("from" to JSONArray().put(json("collectionId" to "items")),
            "orderBy" to JSONArray().put(json("field" to json("fieldPath" to "created"),
                "direction" to "ASCENDING")), "limit" to limit)
        val result = try {
            session.firestore("$incoming:runQuery", json("structuredQuery" to query)).success()
        } catch (_: Denied) {
            isTransmissionEnabled = false
            denied()
            return emptyList()
        }
        val rows = JSONArray(result)
        check(rows.length() <= limit + 1)
        versions.clear()
        return buildList {
            for (n in 0 until rows.length()) {
                val doc = rows.getJSONObject(n).optJSONObject("document") ?: continue
                val id = doc.getString("name").removePrefix("$ROOT$incoming/items/")
                val fields = doc.getJSONObject("fields")
                check(fields.length() == 3 && size < limit)
                val envelope = EncryptedEnvelope(id, box.route, other(box.side),
                    fields.getJSONObject("version").getInt("integerValue"),
                    fields.getJSONObject("payload").getString("bytesValue"),
                    fields.getJSONObject("created").getLong("integerValue"))
                EnvelopeCodec.validate(envelope)
                versions[envelope] = doc.getString("updateTime")
                add(envelope)
            }
        }
    }

    override suspend fun consumed(envelope: EncryptedEnvelope) {
        val version = requireNotNull(versions.remove(envelope))
        if (!isTransmissionEnabled || !current()) return
        try {
            session.commit(json("delete" to "$ROOT$incoming/items/${envelope.clientMessageId}",
                "currentDocument" to json("updateTime" to version)))
        } catch (_: Denied) {
            isTransmissionEnabled = false
            denied()
        }
    }
}
