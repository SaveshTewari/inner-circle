package com.example.firebase

import com.example.AppContainer
import com.example.BuildConfig
import com.example.InnerCircleApplication
import com.example.messaging.DeliveryAccount

// Selected only by the isolated manifest. Workers and UI share one session and pass lock.
open class LocalTransportApplication : InnerCircleApplication() {
    internal override val transportFactory: (AppContainer) -> DeliveryAccount = { container ->
        check(packageName == BuildConfig.APPLICATION_ID && packageName.endsWith(".firebaselocal"))
        AndroidFirebase(this, container, FirebaseSession(masterKeyProvider, blobStore))
    }
}
