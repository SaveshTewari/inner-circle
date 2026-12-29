package com.example.messaging

/** Available only from the application selected by the installed manifest. */
internal interface DeliveryAccount : SyncPass {
    suspend fun enrolled(): Boolean
    suspend fun enrol()
    suspend fun offer(peer: String): String
    suspend fun accept(peer: String, token: String)
    suspend fun membership(peer: String): Membership
}

internal enum class Membership { UNBOUND, PENDING, ACTIVE, REVOKED }
