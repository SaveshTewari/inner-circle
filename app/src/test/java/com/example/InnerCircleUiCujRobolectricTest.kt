package com.example

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertTextContains
import com.example.pairing.AnchoredIdentity
import com.example.pairing.DeviceReadout
import com.example.pairing.IdentityInvalid
import com.example.pairing.peerId
import com.example.pairing.readout
import com.example.ui.settings.DeviceIdentityRow
import com.example.pairing.PairingCoordinator
import com.example.pairing.PairMessage
import com.example.ui.connections.ConnectionsScreen
import com.example.ui.connections.ConnectionsViewModel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.EncryptedDatabaseState
import com.example.data.local.InnerCircleDatabase
import com.example.data.local.PreferencesDataStore
import com.example.data.repository.UserProfileRepository
import com.example.security.FileSecretBlobStore
import com.example.security.LocalIdentityManager
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class InnerCircleUiCujRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var tempDir: File
    private lateinit var db: InnerCircleDatabase
    private lateinit var scope: CoroutineScope

    @Test
    fun settingsShowsOnlyTheVerifiedPairingKey() {
        val keys = testPair()
        val master = JvmAesGcmTestMasterKeyProvider()
        val blobs = FileSecretBlobStore(File(tempDir, "readout"))
        val existing = AnchoredIdentity(master, blobs) { mayCreate ->
            org.junit.Assert.assertFalse(mayCreate)
            keys
        }
        org.junit.Assert.assertThrows(IdentityInvalid::class.java) { existing.readout { "TEE" } }
        org.junit.Assert.assertFalse(blobs.exists(AnchoredIdentity.FILE))
        AnchoredIdentity(master, blobs) { keys }.verified(false)
        val verified = existing.readout { key ->
            assertEquals(keys.private, key)
            "TEE"
        }
        val fingerprint = peerId(keys.public.encoded).chunked(8).joinToString(" ")
        val device = mutableStateOf<DeviceReadout?>(verified)
        composeTestRule.setContent { DeviceIdentityRow(device.value) }
        composeTestRule.onNodeWithText("TEE").assertIsDisplayed()
        composeTestRule.onNodeWithText(fingerprint).assertIsDisplayed()
        master.deleteKeyForTesting(AnchoredIdentity.ALIAS)
        org.junit.Assert.assertThrows(IdentityInvalid::class.java) { existing.readout { "TEE" } }
        device.value = null
        composeTestRule.onNodeWithText(fingerprint).assertDoesNotExist()
        composeTestRule.onNodeWithText("No verified key available", substring = true).assertIsDisplayed()
    }

    @Test
    fun contactOffersKeyQrWithoutClipboardOrPrematureConfirmation() {
        val peer = com.example.pairing.PeerReadout("Bob", "fingerprint", null, false)
        val vm = ConnectionsViewModel(null, flowOf("Alice"))
        composeTestRule.setContent {
            androidx.compose.foundation.layout.Column {
                com.example.ui.connections.ContactInfo(vm, "peer", peer)
            }
        }
        composeTestRule.onNodeWithText("Show my key QR").assertIsEnabled()
        composeTestRule.onNodeWithText("Scan their key QR").assertIsEnabled()
        composeTestRule.onNodeWithText("Copy my signed public keys").assertDoesNotExist()
        composeTestRule.onNodeWithText("Contact’s signed public keys").assertDoesNotExist()
        composeTestRule.onNodeWithText("I compared all 12 groups and they match").assertDoesNotExist()
    }

    @Test
    fun settingsAndContactInfoShowSamePeerSafetyNumber() {
        val number = (1..12).joinToString(" ") { it.toString().padStart(5, '0') }
        val peer = com.example.pairing.PeerReadout("Bob", "AAAA BBBB CCCC DDDD EEEE FFFF 0000 1111", number, false)
        val vm = ConnectionsViewModel(null, flowOf("Alice"))
        composeTestRule.setContent {
            androidx.compose.foundation.layout.Column {
                DeviceIdentityRow(DeviceReadout("TEE", "Local key", listOf(peer)))
                com.example.ui.connections.ContactInfo(vm, "peer", peer)
            }
        }
        composeTestRule.onNodeWithText(number).assertIsDisplayed()
        composeTestRule.onNodeWithText("I compared all 12 groups and they match").assertExists()
        composeTestRule.onNodeWithText(number.chunked(24).joinToString("\n") { it.trim() }).assertIsDisplayed()
    }

    @Test
    fun verifiedConversationQueuesLocallyAndRendersDeliveryStates() {
        val alice = testPair()
        val bob = testPair()
        val service = PairingCoordinator(db, { alice })
        val other = Room.inMemoryDatabaseBuilder(context, InnerCircleDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val route = runBlocking { pairForDelivery(service, PairingCoordinator(other, { bob })) }
            val relay = SimulatedRelay(route, System::currentTimeMillis)
            val peer = peerId(bob.public.encoded)
            val offline = service.messaging(peer, route)
            runBlocking { offline.open().accepted() }
            val vm = com.example.ui.chat.ConversationViewModel(route,
                buildTestContainer().requireConversationRepository(), db.deliveryDao().canCompose(route)) { id, body ->
                assertEquals(peer, id)
                offline.send(body) is com.example.security.SecurityOperationResult.Success
            }
            composeTestRule.setContent { com.example.ui.chat.ConversationScreen(vm) {} }
            waitForText("Offline preview · No delivery")
            waitForText("Queue on this device")
            composeTestRule.onNodeWithTag("chat_message_input").performTextInput("Queue this")
            composeTestRule.onNodeWithTag("chat_send_button").performClick()
            waitForChatMessage("Queue this")
            waitForText("· Pending")
            assertEquals(1, runBlocking { offline.pendingCount() })
            val sender = com.example.messaging.PeerMessaging(db, service, peer, route, relay.left)
            val recipient = com.example.messaging.PeerMessaging(other, PairingCoordinator(other, { bob }),
                peerId(alice.public.encoded), route, relay.right)
            runBlocking { sender.requestSync() }
            waitForText("· Sent to service")
            runBlocking {
                assertTrue(recipient.receive(relay.left.attempts.single()))
                recipient.requestSync()
                assertTrue(sender.receive(relay.right.attempts.single()))
            }
            waitForText("· Delivered")
        } finally {
            other.close()
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = Files.createTempDirectory("ic_ui_cuj").toFile()
        db = Room.inMemoryDatabaseBuilder(context, InnerCircleDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    }

    @After
    fun tearDown() {
        db.close()
        scope.cancel()
    }

    private fun buildTestContainer(): AppContainer {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { File(tempDir, "ui_prefs_${System.nanoTime()}.preferences_pb") },
        )
        return AppContainer.createForTesting(
            database = db,
            dataStore = dataStore,
            masterKeyProvider = JvmAesGcmTestMasterKeyProvider(),
            blobStore = FileSecretBlobStore(File(tempDir, "vault")),
            allowLocalSandboxOption = true,
        )
    }

    private fun waitForText(text: String) {
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText(text).assertIsDisplayed()
    }

    private fun waitForTag(tag: String) {
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForChatMessage(text: String) {
        val matcher = hasText(text) and hasAnyAncestor(hasTestTag("chat_message_list"))
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNode(matcher).assertIsDisplayed()
    }

    private fun visitNotices() {
        composeTestRule.onNodeWithTag("licences_action")
            .assertIsDisplayed().assertHasClickAction().assertTextContains("Licence & free source").performClick()
        waitForText("Open-Source Licences")
        waitForText("Copyright © 2026 Inner Circle contributors")
        composeTestRule.onNodeWithTag("licences_back_button").performClick()
    }

    @Test
    fun manualAcceptanceRequiresExplicitFingerprintComparison() {
        val keys = testPair()
        val service = PairingCoordinator(db, { keys })
        runBlocking { service.invite("Alice") }
        val invite = PairMessage.parse(db.pairingDao().sessions().single().outboundToken, System.currentTimeMillis())
        val response = PairMessage.issue(testPair(), System.currentTimeMillis(), invite, "Bob")
        val vm = ConnectionsViewModel(service, flowOf("Alice"))
        composeTestRule.setContent { ConnectionsScreen(vm) {} }
        composeTestRule.waitUntil(15000) {
            composeTestRule.onAllNodesWithText("1 of 4 · Share invitation").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("connections_screen").performScrollToNode(hasTestTag("manual_pairing"))
        composeTestRule.onNodeWithTag("manual_pairing").performClick()
        composeTestRule.onNodeWithTag("connections_screen").performScrollToNode(hasTestTag("pair_code"))
        composeTestRule.onNodeWithTag("pair_code").performTextInput(response.token)
        composeTestRule.onNodeWithTag("connections_screen").performScrollToNode(hasTestTag("connections_validate_button"))
        composeTestRule.onNodeWithTag("connections_validate_button").performClick()
        waitForTag("compare_all")
        composeTestRule.onNodeWithText("Confirm").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("compare_all").performClick()
        composeTestRule.onNodeWithText("Confirm").assertIsEnabled().performClick()
        composeTestRule.waitUntil(15000) {
            composeTestRule.onAllNodesWithTag("compare_all").fetchSemanticsNodes().isEmpty() && !vm.busy
        }
        assertEquals(vm.notice ?: "Confirmation did not advance", "AWAITING_FINAL_ACK", vm.snapshot?.sessions?.singleOrNull()?.state)
        val step = "3 of 4 · Share confirmation and wait for acknowledgement"
        composeTestRule.onNodeWithTag("connections_screen").performScrollToNode(hasText(step))
        composeTestRule.onNodeWithText(step).assertIsDisplayed()
        assertTrue(db.pairingDao().contacts().isEmpty())
    }

    @Test
    fun `first launch onboarding empty state navigation sandbox messaging copy delete and clear flow`() {
        val container = buildTestContainer()
        composeTestRule.setContent {
            InnerCircleAppRoot(container = container)
        }

        // 1. Onboarding renders and rejects empty input
        waitForText("Welcome to Inner Circle")
        composeTestRule.onNodeWithTag("onboarding_get_started_button").performClick()
        composeTestRule.waitForIdle()
        waitForText("Please enter a display name.")

        // 2. Complete onboarding -> lands on empty conversation list
        composeTestRule.onNodeWithTag("onboarding_name_input").performTextInput("Elena")
        visitNotices()
        waitForTag("onboarding_name_input")
        composeTestRule.onNodeWithTag("onboarding_name_input").assertTextContains("Elena")
        composeTestRule.onNodeWithTag("onboarding_get_started_button").performClick()
        waitForText("Your circle starts here.")
        visitNotices()
        waitForText("Your circle starts here.")

        // 3. Navigate to Add Connection screen and verify Stage 2 sections & fail-closed validation
        composeTestRule.onNodeWithTag("home_add_connection_button").performClick()
        waitForText("My Invitation")
        composeTestRule.onNodeWithTag("connections_screen").performScrollToNode(hasTestTag("manual_pairing"))
        composeTestRule.onNodeWithTag("manual_pairing").performClick()
        composeTestRule.onNodeWithTag("connections_screen")
            .performScrollToNode(hasTestTag("connections_validate_button"))
        composeTestRule.onNodeWithTag("connections_validate_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("connections_back_button").performClick()
        waitForText("Your circle starts here.")

        // 4. Navigate to Settings, switch theme to AMOLED dark, enable Local Sandbox
        composeTestRule.onNodeWithTag("home_settings_button").performClick()
        waitForTag("settings_list")
        composeTestRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasTestTag("theme_option_amoled_dark"))
        composeTestRule.onNodeWithTag("theme_option_amoled_dark").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasTestTag("settings_local_sandbox_switch"))
        composeTestRule.onNodeWithTag("settings_local_sandbox_switch").performClick()
        composeTestRule.waitForIdle()

        // Navigate to Open-Source Licences and back
        composeTestRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasTestTag("settings_open_licences_row"))
        composeTestRule.onNodeWithTag("settings_open_licences_row").performClick()
        waitForText("Open-Source Licences")
        composeTestRule.onNodeWithTag("licences_list").performScrollToNode(hasTestTag("licences_view"))
        composeTestRule.onNodeWithTag("licences_view").performClick()
        waitForTag("licences_full_text")
        composeTestRule.onNodeWithTag("licences_back_button").performClick()
        waitForTag("licences_list")
        composeTestRule.onNodeWithTag("licences_back_button").performClick()
        waitForTag("settings_list")

        composeTestRule.onNodeWithTag("settings_back_button").performClick()

        // 5. Open isolated Local Sandbox conversation and send two Unicode/emoji local messages
        waitForTag("conversation_item_stage1-local-sandbox-thread")
        composeTestRule.onNodeWithTag("conversation_item_stage1-local-sandbox-thread")
            .assertIsDisplayed()
            .performClick()

        waitForTag("chat_message_input")
        val firstMessage = "Dinner at 7pm? 🍲✨"
        composeTestRule.onNodeWithTag("chat_message_input").performTextInput(firstMessage)
        composeTestRule.onNodeWithTag("chat_send_button").performClick()
        waitForChatMessage(firstMessage)

        // 6. Copy message via bubble menu and verify Android 13+ EXTRA_IS_SENSITIVE clipboard metadata
        composeTestRule.onNode(hasText(firstMessage) and hasAnyAncestor(hasTestTag("chat_message_list"))).performClick()
        waitForTag("message_action_copy")
        composeTestRule.onNodeWithTag("message_action_copy").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithTag("message_action_copy").fetchSemanticsNodes().isEmpty()
        }

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val primaryClip = clipboard.primaryClip
        assertEquals(firstMessage, primaryClip?.getItemAt(0)?.text?.toString())
        assertTrue(
            "Copied message must carry EXTRA_IS_SENSITIVE=true",
            primaryClip?.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true,
        )

        // 7. Navigate back and clear all local conversations from Settings -> empty state restored
        composeTestRule.onNodeWithTag("chat_back_button").performClick()
        waitForTag("home_settings_button")
        composeTestRule.onNodeWithTag("home_settings_button").performClick()
        waitForTag("settings_list")
        composeTestRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasTestTag("settings_clear_conversations_row"))
        composeTestRule.onNodeWithTag("settings_clear_conversations_row").performClick()
        waitForTag("confirm_clear_conversations_button")
        composeTestRule.onNodeWithTag("confirm_clear_conversations_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_back_button").performClick()

        waitForText("Your circle starts here.")
    }

    @Test
    fun `conversation screen deletes individual message after confirmation dialog`() {
        val container = buildTestContainer()
        composeTestRule.setContent {
            InnerCircleAppRoot(container = container)
        }

        // Complete onboarding
        waitForText("Welcome to Inner Circle")
        composeTestRule.onNodeWithTag("onboarding_name_input").performTextInput("Noah")
        composeTestRule.onNodeWithTag("onboarding_get_started_button").performClick()
        waitForText("Your circle starts here.")

        // Enable Local Sandbox in Settings
        composeTestRule.onNodeWithTag("home_settings_button").performClick()
        waitForTag("settings_list")
        composeTestRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasTestTag("settings_local_sandbox_switch"))
        composeTestRule.onNodeWithTag("settings_local_sandbox_switch").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_back_button").performClick()

        // Open sandbox conversation and send a message
        waitForTag("conversation_item_stage1-local-sandbox-thread")
        composeTestRule.onNodeWithTag("conversation_item_stage1-local-sandbox-thread").performClick()
        waitForTag("chat_message_input")

        val ephemeralMessage = "Temporary note to delete"
        composeTestRule.onNodeWithTag("chat_message_input").performTextInput(ephemeralMessage)
        composeTestRule.onNodeWithTag("chat_send_button").performClick()
        waitForChatMessage(ephemeralMessage)

        // Tap message bubble -> Delete -> Confirm -> Message removed from conversation
        composeTestRule.onNode(hasText(ephemeralMessage) and hasAnyAncestor(hasTestTag("chat_message_list"))).performClick()
        waitForTag("message_action_delete")
        composeTestRule.onNodeWithTag("message_action_delete").performClick()
        waitForTag("confirm_delete_message_button")
        composeTestRule.onNodeWithTag("confirm_delete_message_button").performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodes(hasText(ephemeralMessage) and hasAnyAncestor(hasTestTag("chat_message_list")))
                .fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun `bootstrap host transitions cleanly across loading fail-closed retry and ready states`() {
        val bootState = mutableStateOf<VaultBootState>(VaultBootState.Loading())
        val retryClicks = AtomicInteger(0)

        composeTestRule.setContent {
            InnerCircleBootstrapHost(
                bootState = bootState.value,
                onRetryVault = { retryClicks.incrementAndGet() },
            )
        }

        // Loading state renders non-blocking indicator
        waitForTag("vault_loading_indicator")
        composeTestRule.onNodeWithTag("vault_loading_indicator").assertIsDisplayed()

        // FailedClosed renders VaultErrorScreen and wires Retry button
        bootState.value = VaultBootState.FailedClosed(
            errorCode = "VAULT_MISSING_IDENTITY_AFTER_ONBOARDING",
            userSafeReason = "Local identity is missing after onboarding.",
        )
        waitForText("Encrypted Storage Unavailable")
        composeTestRule.onNodeWithText("VAULT_MISSING_IDENTITY_AFTER_ONBOARDING").assertIsDisplayed()
        visitNotices()
        waitForText("Encrypted Storage Unavailable")
        assertEquals(0, retryClicks.get())
        composeTestRule.onNodeWithTag("vault_retry_button").performClick()
        assertEquals(1, retryClicks.get())

        // Ready renders normal app root
        bootState.value = VaultBootState.Ready(buildTestContainer())
        waitForText("Welcome to Inner Circle")
    }

    @Test
    fun `vault error screen renders fail-closed when encrypted database fails to open`() {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { File(tempDir, "fail_prefs.preferences_pb") },
        )
        val prefs = PreferencesDataStore(dataStore, allowLocalSandboxFeature = false)
        val identityManager = LocalIdentityManager(
            JvmAesGcmTestMasterKeyProvider(),
            FileSecretBlobStore(File(tempDir, "vault_fail")),
        )
        val failedContainer = AppContainer(
            preferencesDataStore = prefs,
            localIdentityManager = identityManager,
            userProfileRepository = UserProfileRepository(prefs, identityManager),
            databaseState = EncryptedDatabaseState.FailedClosed(
                errorCode = "VAULT_MISSING_KEY_EXISTING_DB",
                userSafeReason = "Existing encrypted vault key is missing.",
            ),
            allowLocalSandboxOption = false,
        )

        composeTestRule.setContent {
            InnerCircleAppRoot(container = failedContainer)
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Encrypted Storage Unavailable").assertIsDisplayed()
        composeTestRule.onNodeWithText("VAULT_MISSING_KEY_EXISTING_DB").assertIsDisplayed()
        visitNotices()
        waitForText("Encrypted Storage Unavailable")
    }

    @Test fun notificationTapReturnsToInboxFromSettings() {
        val container = buildTestContainer()
        val pending = mutableStateOf(false)
        composeTestRule.setContent {
            com.example.ui.navigation.InnerCircleNavHost(container, "conversations", pending.value) {
                pending.value = false
            }
        }
        waitForTag("home_settings_button")
        composeTestRule.onNodeWithTag("home_settings_button").performClick()
        waitForTag("settings_list")
        composeTestRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_notifications_sound_switch"))
        val sound = composeTestRule.onNodeWithTag("settings_notifications_sound_switch")
        sound.assertIsDisplayed().assertIsOn().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.waitUntil(5000) {
            sound.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.ToggleableState] ==
                androidx.compose.ui.state.ToggleableState.Off
        }
        sound.assertIsOff()
        assertEquals(false, runBlocking { container.preferencesDataStore.notificationSettings() }.notificationSoundEnabled)
        pending.value = true
        waitForTag("home_settings_button")
        composeTestRule.waitForIdle()
        assertEquals(false, pending.value)
    }
}
