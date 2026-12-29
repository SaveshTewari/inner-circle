package com.example.ui.connections

import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.pairing.*
import com.example.messaging.DeliveryAccount
import com.example.messaging.Membership
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal class ConnectionsViewModel(
    private val pairing: PairingCoordinator?,
    private val displayName: Flow<String>,
    val account: DeliveryAccount? = null,
    val wake: () -> Unit = {},

) : ViewModel() {
    var snapshot by mutableStateOf<PairingSnapshot?>(null)
        private set
    var review by mutableStateOf<Review?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var notice by mutableStateOf<String?>(null)
    var readouts by mutableStateOf<Map<String, PeerReadout>>(emptyMap())
        private set
    var input by mutableStateOf("")
    var enrolled by mutableStateOf<Boolean?>(null)
        private set
    var memberships by mutableStateOf<Map<String, Membership>>(emptyMap())
        private set

    private suspend fun refreshAccount() {
        val delivery = account ?: return
        try {
            enrolled = delivery.enrolled()
            memberships = if (enrolled == true) readouts.filterValues { it.verified && it.number != null }
                .mapValues { delivery.membership(it.key) } else emptyMap()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            enrolled = null
            memberships = emptyMap()
            notice = "Delivery credentials unavailable. Keep your app data. No replacement account was created."
        }
    }

    fun accountAction(action: suspend DeliveryAccount.() -> Unit) = perform {
        try {
            requireNotNull(account).action()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            notice = "Delivery action failed. Check connectivity, account code and quota before retrying."
        }
    }

    fun perform(keepNotice: Boolean = false, operation: suspend PairingCoordinator.() -> Unit = {}) {
        if (busy) return
        busy = true
        if (!keepNotice) notice = null
        review = null
        viewModelScope.launch {
            try {
                val service = pairing ?: throw HardwareUnavailable()
                service.operation()
                val latest = service.snapshot()
                readouts = service.peerReadouts(latest.contacts)
                snapshot = latest
                refreshAccount()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                review = null
                notice = when (e) {
                    is InvalidDisplayName -> "Update your display name in Settings. Use up to 40 characters without control or direction marks."
                    is ClockRollback -> "Check the device clock before pairing."
                    is IdentityInvalid -> "Established identity unavailable. Pairing is locked. Keep your app data."
                    is HardwareUnavailable -> "Verified hardware keys unavailable. Pairing is locked."
                    else -> "Could not verify this action. Check the code, time and pairing step, then retry."
                }
                snapshot = null
            } finally {
                busy = false
            }
        }
    }

    private suspend fun pairingName(): String {
        val name = displayName.first()
        if (!validName(name)) throw InvalidDisplayName()
        return name
    }

    private class InvalidDisplayName : Exception()

    fun create(hour: Boolean) = perform { invite(pairingName(), hour) }

    fun read(code: String, approved: Review? = null) = perform {
        review = scan(code, approved, if (approved?.step == 1) pairingName() else "")
        input = ""
    }

    fun dismissReview() { review = null }
}
