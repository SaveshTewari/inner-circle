package com.example.firebase

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import com.example.BuildConfig
import com.example.messaging.AdaptivePolling
import com.example.messaging.MessageActivity
import com.example.messaging.SyncWork
import com.example.notifications.AndroidNotifications
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

class MessagingForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val app get() = application as ProductionApplication
    private val budget by lazy { getSharedPreferences("poll_budget", MODE_PRIVATE) }
    private var started = false

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!BuildConfig.FIREBASE_ACTIVATED) return stop()
        if (started) return START_STICKY
        try {
            val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING else 0
            ServiceCompat.startForeground(this, AndroidNotifications.ONGOING_ID,
                AndroidNotifications(this).syncStatus(), type)
        } catch (_: IllegalStateException) {
            return stop()
        } catch (_: SecurityException) {
            return stop()
        }
        started = true
        app.syncTiming.serviceRunning.value = true
        scope.launch {
            try {
                // Keep connectivity and pairing events live even when the activity stops.
                coroutineScope {
                    launch { app.listenWhileStarted() }
                    poll()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                stopSelf()
            }
        }
        return START_STICKY
    }

    private fun stop(): Int {
        stopSelf()
        return START_NOT_STICKY
    }

    private suspend fun poll() {
        val timing = app.syncTiming
        val changes = combine(timing.resumed, MessageActivity.lastMessage) { resumed, last -> resumed to last }
        val start = SystemClock.elapsedRealtime()
        var previous = start
        while (currentCoroutineContext().isActive) {
            try {
                val account = app.backgroundSync() as? AndroidFirebase
                val peers = account?.activePeerCount() ?: 0
                val now = SystemClock.elapsedRealtime()
                val state = timing.resumed.value to MessageActivity.lastMessage.value
                val age = state.second?.let { now - it } ?: maxOf(2 * AdaptivePolling.MINUTE, now - start)
                val interval = AdaptivePolling.intervalMs(state.first, age, maxOf(peers, 1))
                val remaining = previous + interval - now
                if (remaining > 0) {
                    // Recalculate the deadline on resume or send without cancelling an in-flight pass.
                    if (withTimeoutOrNull(remaining) { changes.first { it != state } } != null) continue
                }
                if (peers > 0 && account != null) {
                    timing.run(interval) {
                        val current = account.activePeerCount()
                        if (current == 0) return@run null
                        val charge = AdaptivePolling.reserve(System.currentTimeMillis(),
                            budget.getLong("until", 0L), current) ?: return@run null
                        if (!budget.edit().putLong("until", charge).commit()) return@run null
                        val result = account.run()
                        SyncWork.next(app, result.nextAt)
                        result
                    }
                }
                previous = SystemClock.elapsedRealtime()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep the encrypted queue intact on transient network or vault failures.
                delay(20_000L)
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        if (started) app.syncTiming.serviceRunning.value = false
        super.onDestroy()
    }
}
