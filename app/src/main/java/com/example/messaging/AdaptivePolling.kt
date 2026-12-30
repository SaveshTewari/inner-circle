package com.example.messaging

import android.os.SystemClock
import com.example.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal object AdaptivePolling {
    const val MINUTE = 60_000L

    fun intervalMs(resumed: Boolean, sinceMessageMs: Long, peers: Int): Long {
        require(peers > 0)
        return when {
            resumed || sinceMessageMs < 2 * MINUTE -> 5_000L
            sinceMessageMs <= 30 * MINUTE -> 20_000L * peers
            else -> 45_000L * peers
        }
    }

    // An empty query and its rules lookup cost two reads per active mailbox.
    fun idleReadsPerDay(peers: Int, deep: Boolean): Long {
        if (peers == 0) return 0
        val interval = intervalMs(false, (if (deep) 31 else 2) * MINUTE, peers)
        return ((86_400_000L + interval - 1) / interval) * 2 * peers
    }

    // Persist one virtual timestamp. Allow a 1,000-read burst, then refill one read
    // per 10 seconds. Four installations can spend at most 38,560 poll reads/day
    // at the empty-inbox rate, leaving room for events, receipts and workers.
    const val BURST_MS = 10_000_000L
    fun reserve(now: Long, chargedUntil: Long, peers: Int): Long? {
        require(peers > 0)
        val next = maxOf(now, chargedUntil) + 20_000L * peers
        return next.takeIf { it <= now + BURST_MS }
    }
}

/** Only elapsed times and lifecycle signals cross the vault boundary. */
internal object MessageActivity {
    val lastMessage = MutableStateFlow<Long?>(null)
    fun record() {
        if (BuildConfig.FIREBASE_ACTIVATED) lastMessage.value = SystemClock.elapsedRealtime()
    }
}

/** Shared by the service and WorkManager in one application process. */
internal class SyncTiming(private val clock: () -> Long = SystemClock::elapsedRealtime) {
    val resumed = MutableStateFlow(false)
    val serviceRunning = MutableStateFlow(false)
    private val gate = Mutex()
    private var completed: Long? = null

    suspend fun run(minGapMs: Long, pass: suspend () -> SyncOutcome?): SyncOutcome? = gate.withLock {
        if (completed?.let { clock() - it < minGapMs } == true) return@withLock null
        pass()?.also { if (!it.interrupted) completed = clock() }
    }
}
