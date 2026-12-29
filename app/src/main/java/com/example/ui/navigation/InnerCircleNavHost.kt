package com.example.ui.navigation

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import com.example.InnerCircleApplication
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.AppContainer
import com.example.ui.chat.ConversationScreen
import com.example.ui.chat.ConversationViewModel
import com.example.ui.connections.ConnectionsScreen
import com.example.ui.connections.ConnectionsViewModel
import com.example.ui.conversations.ConversationListScreen
import com.example.ui.conversations.ConversationListViewModel
import com.example.ui.onboarding.OnboardingScreen
import com.example.ui.onboarding.OnboardingViewModel
import com.example.ui.settings.OpenSourceLicencesScreen
import com.example.ui.settings.SettingsScreen
import com.example.ui.settings.SettingsViewModel

object InnerCircleRoutes {
    const val ONBOARDING = "onboarding"
    const val CONVERSATIONS = "conversations"
    const val CONVERSATION_ARG = "conversationId"
    const val CONVERSATION_PATTERN = "conversation/{$CONVERSATION_ARG}"
    const val CONNECTIONS = "connections"
    const val SETTINGS = "settings"
    const val LICENCES = "licences"

    fun conversation(conversationId: String): String =
        "conversation/${Uri.encode(conversationId)}"
}

@Composable
fun InnerCircleNavHost(
    container: AppContainer,
    startDestination: String,
    inboxRequested: Boolean = false,
    onInboxOpened: () -> Unit = {},
) {
    val navController = rememberNavController()
    val openLicences: () -> Unit = {
        navController.navigate(InnerCircleRoutes.LICENCES) { launchSingleTop = true }
    }
    val app = LocalContext.current.applicationContext as? InnerCircleApplication
    LaunchedEffect(inboxRequested) {
        if (inboxRequested) {
            navController.navigate(InnerCircleRoutes.CONVERSATIONS) {
                popUpTo(InnerCircleRoutes.CONVERSATIONS) { inclusive = false }
                launchSingleTop = true
            }
            onInboxOpened()
        }
    }

    NavHost(
        navController = navController,
        startDestination = startDestination,
    ) {
        composable(InnerCircleRoutes.ONBOARDING) {
            val vm: OnboardingViewModel = viewModel(
                factory = simpleFactory { OnboardingViewModel(container.userProfileRepository) },
            )
            OnboardingScreen(
                viewModel = vm,
                onOpenLicences = openLicences,
                onCompleted = {
                    navController.navigate(InnerCircleRoutes.CONVERSATIONS) {
                        popUpTo(InnerCircleRoutes.ONBOARDING) { inclusive = true }
                        launchSingleTop = true
                    }
                },
            )
        }

        composable(InnerCircleRoutes.CONVERSATIONS) {
            val vm: ConversationListViewModel = viewModel(
                factory = simpleFactory {
                    ConversationListViewModel(container.requireConversationRepository())
                },
            )
            ConversationListScreen(
                viewModel = vm,
                onOpenLicences = openLicences,
                onOpenConversation = { id ->
                    navController.navigate(InnerCircleRoutes.conversation(id))
                },
                onOpenConnections = {
                    navController.navigate(InnerCircleRoutes.CONNECTIONS)
                },
                onOpenSettings = {
                    navController.navigate(InnerCircleRoutes.SETTINGS)
                },
            )
        }

        composable(
            route = InnerCircleRoutes.CONVERSATION_PATTERN,
            arguments = listOf(navArgument(InnerCircleRoutes.CONVERSATION_ARG) {
                type = NavType.StringType
            }),
        ) { backStackEntry ->
            val conversationId = backStackEntry.arguments
                ?.getString(InnerCircleRoutes.CONVERSATION_ARG)
                .orEmpty()
            val vm: ConversationViewModel = viewModel(
                key = "conversation_$conversationId",
                factory = simpleFactory {
                    ConversationViewModel(
                        conversationId = conversationId,
                        conversationRepository = container.requireConversationRepository(),
                        canQueue = container.canQueue(conversationId),
                        sendPeer = { peer, text ->
                            val queued = container.pairing?.messaging(peer, conversationId)?.send(text) is
                                com.example.security.SecurityOperationResult.Success
                            if (queued) app?.requestSync()
                            queued
                        },
                    )
                },
            )
            ConversationScreen(
                viewModel = vm,
                onNavigateBack = { navController.popBackStack() },
            )
        }

        composable(InnerCircleRoutes.CONNECTIONS) {
            val vm: ConnectionsViewModel = viewModel(
                factory = simpleFactory {
                    ConnectionsViewModel(container.pairing, container.preferencesDataStore.displayNameFlow,
                        app?.deliveryAccount) { app?.requestSync() }
                },
            )
            ConnectionsScreen(
                viewModel = vm,
                onOpenConversation = { navController.navigate(InnerCircleRoutes.conversation(it)) },
                onNavigateBack = { navController.popBackStack() },
            )
        }

        composable(InnerCircleRoutes.SETTINGS) {
            val vm: SettingsViewModel = viewModel(
                factory = simpleFactory {
                    SettingsViewModel(
                        userProfileRepository = container.userProfileRepository,
                        settingsRepository = container.settingsRepository,
                        conversationRepository = container.requireConversationRepository(),
                        allowLocalSandboxOption = container.allowLocalSandboxOption,
                        sqlCipherVersion = container.sqlCipherVersion,
                    )
                },
            )
            SettingsScreen(
                readDevice = { container.pairing?.deviceReadout() },
                viewModel = vm,
                onNavigateBack = { navController.popBackStack() },
                onOpenConnections = { navController.navigate(InnerCircleRoutes.CONNECTIONS) },
                onOpenLicences = openLicences,
            )
        }

        composable(InnerCircleRoutes.LICENCES) {
            OpenSourceLicencesScreen(
                onNavigateBack = { navController.popBackStack() },
            )
        }
    }
}

private inline fun <reified T : ViewModel> simpleFactory(
    crossinline creator: () -> T,
): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <VM : ViewModel> create(modelClass: Class<VM>): VM = creator() as VM
}
