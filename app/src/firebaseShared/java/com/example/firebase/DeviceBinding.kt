package com.example.firebase

import com.example.data.local.InnerCircleDatabase
import com.example.pairing.PairingCoordinator
import com.example.pairing.digest
import com.example.pairing.publicKey
import com.example.pairing.url
import com.example.security.SecurityOperationResult
import java.security.KeyPair
import java.security.Signature
import kotlin.io.encoding.Base64
import org.json.JSONObject

internal fun other(side: String) = when (side) {
    "1" -> "2"
    "2" -> "1"
    else -> error("Unknown side")
}

internal class Mailbox(val id: String, val data: JSONObject) {
    val peer = data.getString("peer")
    val route = data.getString("route")
    val generation = data.getInt("generation")
    val side = data.getString("side")
    val path = "/accounts/${data.getString("one")}/peers/${data.getString("two")}/pairs/$id"
    val state get() = data.getString("state")
    fun inbox(recipient: String) = "$path/inboxes/$recipient"
}

// A claim travels through the paired users' manual/QR channel only. Reconstruct the
// signed context from the local, verified pairing. No device key or signature in Firestore.
internal class DeviceBinding(
    private val db: InnerCircleDatabase,
    private val pairing: PairingCoordinator,
    private val session: FirebaseSession,
) {
    private val encoding = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

    private class Context(val route: String, val generation: Int, val side: String, val remote: String) {
        fun claim(role: String, uid: String) =
            "inner-circle:firebase:v1/$PROJECT/$route/$generation/$role/$uid".encodeToByteArray()
    }

    private suspend fun <T> verified(peer: String, block: (Context, KeyPair) -> T): T {
        val route = pairing.withPeer(peer) { _, contact -> contact.pairingTranscriptHash }
        check(pairing.encryption(peer).withDelivery(route) { Unit } is SecurityOperationResult.Success)
        return pairing.withPeer(peer) { keys, contact ->
            val state = requireNotNull(db.signalDao().state(peer))
            check(state.verified && state.remoteRegistration != null && state.transcript == route &&
                contact.pairingTranscriptHash == route)
            val role = if (contact.trustState == "TRUSTED_M4_ACK_VERIFIED") "1" else "2"
            block(Context(route, state.generation, role, contact.publicKeySpkiBase64), keys)
        }
    }

    suspend fun offer(peer: String): String {
        val uid = session.uid()
        return verified(peer) { context, keys ->
            val signature = Signature.getInstance("SHA256withECDSA").run {
                initSign(keys.private)
                update(context.claim(context.side, uid))
                sign()
            }
            "ICF1.$uid.${signature.url()}"
        }
    }

    suspend fun accept(peer: String, token: String) {
        require(token.length <= 240)
        val parts = token.split('.')
        require(parts.size == 3 && parts[0] == "ICF1" && uidPattern.matches(parts[1]))
        val remote = parts[1]
        val uid = session.uid()
        require(remote != uid)
        val box = verified(peer) { context, _ ->
            val signature = encoding.decode(parts[2])
            require(signature.size in 8..72 && signature.url() == parts[2])
            require(Signature.getInstance("SHA256withECDSA").run {
                initVerify(publicKey(encoding.decode(context.remote)))
                update(context.claim(other(context.side), remote))
                verify(signature)
            })
            val one = if (context.side == "1") uid else remote
            val two = if (context.side == "2") uid else remote
            val id = digest("firebase-box:v1", context.claim("1", one) + context.claim("2", two)).toHexString()
            Mailbox(id, json("one" to one, "two" to two, "side" to context.side, "peer" to peer,
                "route" to context.route, "generation" to context.generation, "state" to "pending"))
        }
        // Persist before either account writes approval. Never replace a UID in a generation.
        session.change { routes ->
            for (key in routes.keys()) {
                val saved = Mailbox(key, routes.getJSONObject(key))
                if (saved.route == box.route && saved.generation == box.generation) {
                    check(saved.id == box.id && saved.state != "revoked")
                    return@change
                }
            }
            routes.put(box.id, box.data)
        }
    }
}
