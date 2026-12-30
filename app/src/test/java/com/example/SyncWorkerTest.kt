package com.example

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.*
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.data.local.InnerCircleDatabase
import com.example.domain.model.AppSettings
import com.example.messaging.*
import com.example.pairing.PairingCoordinator
import com.example.pairing.peerId
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class SyncTestApplication : InnerCircleApplication() {
    internal var service: BackgroundSync? = null
    override suspend fun backgroundSync() = service
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = SyncTestApplication::class)
class SyncWorkerTest {
    @Test fun periodicWorkIsUniqueAndPollsCoalesceWithEvents() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<SyncTestApplication>()
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        val manager = WorkManager.getInstance(app)
        try {
            fun periodic() = manager.getWorkInfosForUniqueWork(SyncWork.PERIODIC).get().single()
            SyncWork.schedulePeriodic(app).result.get()
            val job = periodic()
            assertTrue(SyncWork.PERIODIC in job.tags)
            assertEquals(900_000L, job.periodicityInfo?.repeatIntervalMillis)
            assertEquals(NetworkType.CONNECTED, job.constraints.requiredNetworkType)
            SyncWork.schedulePeriodic(app).result.get()
            assertEquals(job.id, periodic().id)
            coroutineScope {
                repeat(4) { launch { SyncWork.wake(app, poll = true) } }
                launch { SyncWork.wake(app) }
            }
            val event = manager.getWorkInfosForUniqueWork(SyncWork.EVENT).get().single()
            assertEquals(WorkInfo.State.ENQUEUED, event.state)
        } finally {
            WorkManagerTestInitHelper.closeWorkDatabase()
        }
    }

    @Test fun constrainedWorkCoalescesAndWorkerRetriesWithoutInputData() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<SyncTestApplication>()
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        val manager = WorkManager.getInstance(app)
        val db = Room.inMemoryDatabaseBuilder(app, InnerCircleDatabase::class.java).build()
        val other = Room.inMemoryDatabaseBuilder(app, InnerCircleDatabase::class.java).build()
        try {
            val alice = testPair()
            val bob = testPair()
            val pairing = PairingCoordinator(db, { alice })
            val route = pairForDelivery(pairing, PairingCoordinator(other, { bob }))
            val relay = SimulatedRelay(route, System::currentTimeMillis)
            app.service = BackgroundSync(db, pairing, { relay.left }, { AppSettings() }, {})
            val sender = pairing.messaging(peerId(bob.public.encoded), route)
            sender.send("held").accepted()
            SyncWork.wake(app)
            SyncWork.wake(app)
            val job = manager.getWorkInfosForUniqueWork(SyncWork.EVENT).get().single()
            assertEquals(WorkInfo.State.ENQUEUED, job.state)
            assertEquals(NetworkType.CONNECTED, job.constraints.requiredNetworkType)
            assertTrue(job.tags.none { route in it })
            relay.left.connected.value = false
            suspend fun pass() = TestListenableWorkerBuilder<SyncWorker>(app).build().doWork()
            assertEquals(ListenableWorker.Result.retry(), pass())
            assertEquals(1, sender.pendingCount())
            relay.left.connected.value = true
            relay.left.interruptAfterAccept = true
            assertEquals(ListenableWorker.Result.success(), pass())
            val timer = manager.getWorkInfosForUniqueWork("message-retry").get().single()
            assertEquals(WorkInfo.State.ENQUEUED, timer.state)
            assertEquals(1, relay.writes)
            assertEquals(1, sender.pendingCount())
        } finally {
            app.service = null
            db.close()
            other.close()
            WorkManagerTestInitHelper.closeWorkDatabase()
        }
    }
}
