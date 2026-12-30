package com.example

import com.example.messaging.AdaptivePolling
import com.example.messaging.AdaptivePolling.intervalMs
import com.example.messaging.SyncOutcome
import com.example.messaging.SyncTiming
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AdaptivePollingTest {
    @Test fun tierBoundariesAndPeerScaling() {
        assertEquals(5_000L, intervalMs(true, 3_600_000, 3))
        assertEquals(5_000L, intervalMs(false, 119_999, 1))
        assertEquals(20_000L, intervalMs(false, 120_000, 1))
        assertEquals(60_000L, intervalMs(false, 1_800_000, 3))
        assertEquals(45_000L, intervalMs(false, 1_800_001, 1))
        assertEquals(135_000L, intervalMs(false, 1_800_001, 3))
    }

    @Test fun fourInstallationsStayWithinEmptyPollBudget() {
        assertEquals(0L, AdaptivePolling.idleReadsPerDay(0, false))
        for (peers in listOf(1, 2, 3)) {
            assertEquals(34_560L, 4 * AdaptivePolling.idleReadsPerDay(peers, false))
            assertEquals(15_360L, 4 * AdaptivePolling.idleReadsPerDay(peers, true))
            var until = 0L
            var reads = 0
            for (now in 0L until 86_400_000L step 5_000L) {
                until = AdaptivePolling.reserve(now, until, peers) ?: continue
                reads += peers * 2
            }
            assertTrue(reads * 4 in 38_500..38_560)
        }
    }

    @Test fun concurrentPollChecksFreshnessAfterTheRunningPass() = runBlocking {
        val timing = SyncTiming { 100L }
        val running = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = async {
            timing.run(0) {
                running.complete(Unit)
                release.await()
                SyncOutcome(null, false)
            }
        }
        running.await()
        val second = async { timing.run(5_000) { error("overlapping poll") } }
        release.complete(Unit)
        assertNotNull(first.await())
        assertNull(second.await())
    }

    @Test fun recentPassSkipsPeriodicButAllowsImmediateEvents() = runBlocking {
        var now = 100L
        val timing = SyncTiming { now }
        val success = SyncOutcome(null, false)
        assertEquals(success, timing.run(0) { success })
        assertNull(timing.run(10_000) { error("duplicate periodic pass") })
        assertEquals(success, timing.run(0) { success })
        now += 10_000
        assertEquals(success, timing.run(10_000) { success })
    }
}
