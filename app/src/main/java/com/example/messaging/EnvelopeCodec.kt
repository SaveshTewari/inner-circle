package com.example.messaging

import com.example.networking.EncryptedEnvelope

import com.example.data.repository.ConversationRepository
import com.example.security.E2eeProtocolSuite
import com.example.security.EncryptedPayload
import java.nio.ByteBuffer
import java.util.UUID
import kotlin.io.encoding.Base64

// Only the pair-scoped route, side, random id, time, version and typed ciphertext leave the vault.
// Repeat id and time inside Signal. The paired session authenticates route and direction.
internal object EnvelopeCodec {
    private const val TEXT = 1
    private const val RECEIPT = 2
    private val routePattern = Regex("[0-9a-f]{64}")

    fun validate(e: EncryptedEnvelope) {
        require(e.protocolVersion == 1 && e.createdAtEpochMillis > 0 && e.createdAtEpochMillis < Long.MAX_VALUE)
        require(routePattern.matches(e.conversationId) && e.senderDeviceId in setOf("1", "2"))
        require(e.clientMessageId.length == 36 && UUID.fromString(e.clientMessageId).toString() == e.clientMessageId)
        // 10,000 UTF-16 code units, Signal prekey overhead and Base64 expansion.
        require(e.ciphertextBase64.length in 4..65536)
        val bytes = Base64.decode(e.ciphertextBase64)
        require(bytes.size > 1 && Base64.encode(bytes) == e.ciphertextBase64)
    }

    fun frame(id: String, time: Long, body: String, receipt: Boolean): ByteArray {
        val uuid = UUID.fromString(id)
        val bytes = body.encodeToByteArray(throwOnInvalidSequence = true)
        return ByteBuffer.allocate(25 + bytes.size)
            .putLong(uuid.mostSignificantBits).putLong(uuid.leastSignificantBits).putLong(time)
            .put((if (receipt) RECEIPT else TEXT).toByte()).put(bytes).array()
    }

    fun pack(route: String, side: String, id: String, time: Long, payload: EncryptedPayload) =
        EncryptedEnvelope(id, route, side, payload.protocolVersion,
            Base64.encode(payload.epochOrRatchetHeader + payload.ciphertext), time)

    fun payload(e: EncryptedEnvelope, peer: String): EncryptedPayload {
        val bytes = Base64.decode(e.ciphertextBase64)
        return EncryptedPayload(E2eeProtocolSuite.SIGNAL_PQXDH_RATCHET, e.protocolVersion,
            bytes.copyOfRange(1, bytes.size), peer, byteArrayOf(bytes.first()))
    }

    fun read(e: EncryptedEnvelope, clear: ByteArray, text: (String) -> Unit, receipt: (String) -> Unit) {
        val frame = ByteBuffer.wrap(clear)
        require(UUID(frame.long, frame.long).toString() == e.clientMessageId && frame.long == e.createdAtEpochMillis)
        val kind = frame.get().toInt()
        val body = clear.decodeToString(frame.position(), throwOnInvalidSequence = true)
        when (kind) {
            TEXT -> {
                require(body.isNotBlank() && body.length <= ConversationRepository.MAX_MESSAGE_LENGTH)
                text(body)
            }
            RECEIPT -> {
                require(body.length == 36 && UUID.fromString(body).toString() == body)
                receipt(body)
            }
            else -> error("Invalid message type")
        }
    }
}
