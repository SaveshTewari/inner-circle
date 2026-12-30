package com.example.firebase

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import com.example.AppContainer
import com.example.data.local.EncryptedDatabaseState
import com.example.messaging.SyncOutcome
import com.example.messaging.DeliveryAccount
import com.example.messaging.Membership
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.example.messaging.SyncWork
import com.example.notifications.AndroidNotifications
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

internal class AndroidFirebase(
    context: Context,
    container: AppContainer,
    private val session: FirebaseSession,
) : DeliveryAccount {
    private val app = context.applicationContext
    private val preferences = container.preferencesDataStore
    private val network = app.getSystemService(ConnectivityManager::class.java)
    private val connected = MutableStateFlow(false)
    private val database = (container.databaseState as EncryptedDatabaseState.Ready).database
    private val pairing = requireNotNull(container.pairing)
    private val binding = DeviceBinding(database, pairing, session)
    private val sync = FirebaseSync(database, pairing, session, connected,
        preferences::notificationSettings, AndroidNotifications(app)::post)

    override suspend fun enrolled() = preferences.readOnboardingCompleted() && session.enrolled()

    override suspend fun enrol() {
        check(preferences.readOnboardingCompleted())
        pairing.snapshot() // Check established device custody before creating an account.
        session.enrol()
        SyncWork.wake(app)
    }

    override suspend fun membership(peer: String): Membership = withContext(Dispatchers.IO) {
        check(enrolled())
        val state = database.signalDao().state(peer) ?: return@withContext Membership.UNBOUND
        val routes = session.routes()
        val box = routes.keys().asSequence().map { Mailbox(it, routes.getJSONObject(it)) }
            .singleOrNull { it.peer == peer && it.route == state.transcript && it.generation == state.generation }
        when (box?.state) {
            null -> Membership.UNBOUND
            "pending" -> Membership.PENDING
            "active" -> Membership.ACTIVE
            else -> Membership.REVOKED
        }
    }

    override suspend fun offer(peer: String): String {
        check(preferences.readOnboardingCompleted())
        return binding.offer(peer)
    }

    override suspend fun accept(peer: String, token: String) {
        check(preferences.readOnboardingCompleted())
        binding.accept(peer, token)
        SyncWork.wake(app)
    }

    override suspend fun listen(wake: suspend () -> Unit) {
        if (!preferences.readOnboardingCompleted()) return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { connected.value = true }
            override fun onLost(network: Network) { connected.value = this@AndroidFirebase.network.activeNetwork != null }
        }
        network.registerDefaultNetworkCallback(callback)
        try {
            connected.value = network.activeNetwork != null
            sync.listen(wake)
        } finally {
            network.unregisterNetworkCallback(callback)
        }
    }

    // Estimate poll cost from local, verified routes without querying the relay.
    suspend fun activePeerCount(): Int = withContext(Dispatchers.IO) {
        if (network.activeNetwork == null || !enrolled()) return@withContext 0
        val routes = database.deliveryDao().routes().first().associate { it.peer to it.transcript }
        if (routes.isEmpty()) return@withContext 0
        val boxes = session.routes()
        boxes.keys().asSequence().map { Mailbox(it, boxes.getJSONObject(it)) }.count {
            it.state == "active" && routes[it.peer] == it.route &&
                database.signalDao().state(it.peer)?.generation == it.generation
        }
    }

    override suspend fun run(): SyncOutcome {
        if (!enrolled()) return SyncOutcome(null, false)
        connected.value = network.activeNetwork != null
        return sync.run()
    }
}
