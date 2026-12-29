package com.example.firebase

import com.example.AppContainer
import com.example.BuildConfig
import com.example.InnerCircleApplication
import com.example.messaging.DeliveryAccount
import com.example.messaging.SyncWork

// Selected only by the production manifest. Workers and UI share one session and pass lock.
class ProductionApplication : InnerCircleApplication() {
    internal override val transportFactory: (AppContainer) -> DeliveryAccount = { container ->
        check(packageName == BuildConfig.APPLICATION_ID)
        AndroidFirebase(this, container, FirebaseSession(masterKeyProvider, blobStore)).also {
            if (BuildConfig.FIREBASE_ACTIVATED) SyncWork.schedulePeriodic(this)
        }
    }
}
