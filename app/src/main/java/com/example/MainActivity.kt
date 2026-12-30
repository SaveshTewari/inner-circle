package com.example

import android.os.Bundle
import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.notifications.AndroidNotifications
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.EncryptedDatabaseState
import com.example.domain.model.AppSettings
import com.example.ui.components.VaultErrorScreen
import com.example.ui.navigation.InnerCircleNavHost
import com.example.ui.navigation.InnerCircleRoutes
import com.example.ui.theme.InnerCircleTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var inboxRequested by mutableStateOf(false)

    override fun onStart() {
        super.onStart()
        if (BuildConfig.FIREBASE_ACTIVATED) {
            try {
                (application as InnerCircleApplication).startMessaging()
            } catch (_: IllegalStateException) {
                // Visibility changed during launch. WorkManager remains available.
            } catch (_: SecurityException) {
                // Device policy may forbid starting the service.
            }
        }
    }

    override fun onResume() {
        super.onResume()
        (application as InnerCircleApplication).syncTiming.resumed.value = true
    }

    override fun onPause() {
        (application as InnerCircleApplication).syncTiming.resumed.value = false
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == AndroidNotifications.OPEN_INBOX) inboxRequested = true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val app = application as InnerCircleApplication
        inboxRequested = savedInstanceState == null && intent.action == AndroidNotifications.OPEN_INBOX
        lifecycleScope.launch(Dispatchers.IO) {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.syncTiming.serviceRunning.collectLatest { running ->
                    if (!running) app.listenWhileStarted()
                }
            }
        }
        setContent {
            val bootState by app.vaultBootState.collectAsStateWithLifecycle()
            LaunchedEffect(Unit) {
                app.ensureVaultInitialized()
            }
            InnerCircleBootstrapHost(
                bootState = bootState,
                onRetryVault = { app.retryVaultInitialization() },
                inboxRequested = inboxRequested,
                onInboxOpened = { inboxRequested = false },
            )
        }
    }
}

@Composable
fun InnerCircleBootstrapHost(
    bootState: VaultBootState,
    inboxRequested: Boolean = false,
    onInboxOpened: () -> Unit = {},
    onRetryVault: () -> Unit,
) {
    when (bootState) {
        is VaultBootState.Loading -> {
            InnerCircleTheme(themeMode = bootState.themeMode) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier
                                .size(28.dp)
                                .testTag("vault_loading_indicator"),
                        )
                    }
                }
            }
        }
        is VaultBootState.FailedClosed -> {
            InnerCircleTheme(themeMode = bootState.themeMode) {
                VaultErrorScreen(
                    errorCode = bootState.errorCode,
                    reason = bootState.userSafeReason,
                    onRetry = onRetryVault,
                )
            }
        }
        is VaultBootState.Ready -> {
            InnerCircleAppRoot(
                container = bootState.container,
                initialSettings = bootState.initialSettings,
                initialOnboardingCompleted = bootState.initialOnboardingCompleted,
                initialHasLocalIdentity = bootState.initialHasLocalIdentity,
                onRetryVault = onRetryVault,
                inboxRequested = inboxRequested,
                onInboxOpened = onInboxOpened,
            )
        }
    }
}

@Composable
fun InnerCircleAppRoot(
    container: AppContainer,
    initialSettings: AppSettings = AppSettings(),
    initialOnboardingCompleted: Boolean? = null,
    initialHasLocalIdentity: Boolean? = null,
    inboxRequested: Boolean = false,
    onInboxOpened: () -> Unit = {},
    onRetryVault: () -> Unit = {},
) {
    val settings by container.settingsRepository.settingsFlow.collectAsStateWithLifecycle(
        initialValue = initialSettings,
    )
    val onboardingCompleted by container.preferencesDataStore.onboardingCompletedFlow
        .collectAsStateWithLifecycle(initialValue = initialOnboardingCompleted)
    var resolvedHasLocalIdentity by remember(container, initialHasLocalIdentity) {
        mutableStateOf(initialHasLocalIdentity)
    }

    LaunchedEffect(container, initialHasLocalIdentity) {
        if (resolvedHasLocalIdentity == null) {
            resolvedHasLocalIdentity = withContext(Dispatchers.IO) {
                container.localIdentityManager.hasLocalIdentity()
            }
        }
    }

    InnerCircleTheme(themeMode = settings.themeMode) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            when (val dbState = container.databaseState) {
                is EncryptedDatabaseState.FailedClosed -> {
                    VaultErrorScreen(
                        errorCode = dbState.errorCode,
                        reason = dbState.userSafeReason,
                        onRetry = onRetryVault,
                    )
                }
                is EncryptedDatabaseState.Ready -> {
                    val completed = onboardingCompleted
                    val hasIdentity = resolvedHasLocalIdentity
                    if (completed == null || hasIdentity == null) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(28.dp),
                            )
                        }
                    } else {
                        val initialStartDestination = remember(container) {
                            if ((completed && hasIdentity) || container.userProfileRepository.completedInProcess) {
                                InnerCircleRoutes.CONVERSATIONS
                            } else {
                                InnerCircleRoutes.ONBOARDING
                            }
                        }
                        InnerCircleNavHost(
                            container = container,
                            startDestination = initialStartDestination,
                            inboxRequested = inboxRequested && completed && hasIdentity,
                            onInboxOpened = onInboxOpened,
                        )
                    }
                }
            }
        }
    }
}
