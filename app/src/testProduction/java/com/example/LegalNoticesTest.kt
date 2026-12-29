package com.example

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import androidx.room.Room
import com.example.data.local.InnerCircleDatabase
import com.example.domain.model.ThemeMode
import com.example.messaging.DeliveryAccount
import com.example.pairing.PairingCoordinator
import com.example.pairing.PeerReadout
import com.example.ui.components.VaultErrorScreen
import com.example.ui.connections.ConnectionsScreen
import com.example.ui.connections.ConnectionsViewModel
import com.example.ui.connections.ContactInfo
import com.example.ui.settings.OpenSourceLicencesScreen
import com.example.ui.settings.SourceDownload
import com.example.ui.settings.licenceParagraphs
import com.example.ui.theme.InnerCircleTheme
import java.security.MessageDigest
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// A plain host avoids launching MainActivity, the production transport or the vault.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "en-rUS-w360dp-h760dp")
@OptIn(ExperimentalTestApi::class)
class LegalNoticesTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val host by lazy { Robolectric.buildActivity(ComponentActivity::class.java).setup() }
    private val opened = mutableListOf<String>()
    private val browser = object : UriHandler {
        override fun openUri(uri: String) { opened.add(uri) }
    }

    private fun render(scale: Float = 1f, body: @Composable () -> Unit) {
        ui.runOnUiThread {
            host.get().setContent {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, scale),
                    LocalUriHandler provides browser,
                ) {
                    InnerCircleTheme(ThemeMode.AMOLED_DARK, body)
                }
            }
        }
    }

    @After fun close() {
        ui.runOnUiThread { host.close() }
        assertTrue("Unexpected external navigation", opened.isEmpty())
    }

    @Test fun showsCombinedGrantAndSourceOfferAtLargeText() {
        assertEquals("production", BuildConfig.BUILD_TYPE)
        assertEquals("https://github.com/SaveshTewari/inner-circle", BuildConfig.SOURCE_INDEX)
        if (BuildConfig.FIREBASE_ACTIVATED) {
            assertNotEquals("DISABLED", BuildConfig.FIREBASE_PROJECT)
        }
        render(2f) { OpenSourceLicencesScreen { fail("Unexpected exit") } }
        ui.onNodeWithText("Inner Circle 1.0.2 (13)").assertIsDisplayed()
        for (text in listOf(
            "Copyright © 2026 Inner Circle contributors",
            "You may copy, modify and redistribute Inner Circle under the GNU Affero General Public License, version 3 only.",
            "This program comes without warranty to the extent permitted by law.",
            "Free source code for Inner Circle 1.0.2 (13) and all participating versions",
            "Download the complete source code at no charge, including the versions your contacts use.",
            BuildConfig.SOURCE_INDEX,
            "Apache Licence 2.0 · BSD terms for libyuv",
        )) {
            ui.onNodeWithTag("licences_list").performScrollToNode(hasText(text))
            ui.onNodeWithText(text).assertIsDisplayed()
        }
        ui.onNodeWithTag("licences_list").performScrollToNode(hasTestTag("source_download"))
        ui.onNodeWithTag("source_download").assertIsDisplayed().assertHasClickAction()
        ui.onNodeWithText("Open source downloads in browser").assertIsDisplayed()
        assertTrue("Unexpected external navigation", opened.isEmpty())
    }

    @Test fun fullTextAndSystemBackDoNotRetryTheVault() {
        render { VaultErrorScreen("VAULT_TEST", "Private reason") { fail("Unexpected retry") } }
        ui.onNodeWithText("Licence & free source").assertHasClickAction().performClick()
        ui.onNodeWithText("Private reason").assertDoesNotExist()
        ui.onNodeWithTag("vault_retry_button").assertDoesNotExist()
        ui.onNodeWithTag("licences_view").assertIsDisplayed().performClick()
        val parts = licenceParagraphs(host.get().assets)
        val bytes = parts.joinToString("\n\n").toByteArray()
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals("0d96a4ff68ad6d4b6f1f30f713b18d5184912ba8dd389f86aa7710db079abcb0", digest)
        ui.onNodeWithText(parts.first()).assertIsDisplayed()
        ui.onNodeWithTag("licences_full_text").performScrollToIndex(parts.lastIndex)
        ui.onNodeWithText(parts.last()).assertIsDisplayed()
        ui.runOnIdle { host.get().onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithTag("licences_list").assertIsDisplayed()
        ui.runOnIdle { host.get().onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithTag("vault_retry_button").assertIsDisplayed()
    }

    @Test fun browserOnlyReceivesTheDisplayedAddressAfterATap() {
        // Test-only reserved domain and in-memory handler verifying tap-gated URI opening.
        val address = "https://source.invalid/1.0.2-13/"
        val attempts = mutableListOf<String>()
        val unavailable = object : UriHandler {
            override fun openUri(uri: String) {
                attempts.add(uri)
                throw IllegalArgumentException("No browser")
            }
        }
        render {
            CompositionLocalProvider(LocalUriHandler provides unavailable) {
                Column { SourceDownload(address) }
            }
        }
        ui.onNodeWithText(address).assertIsDisplayed()
        assertTrue(attempts.isEmpty())
        ui.onNodeWithTag("source_download").assertHasClickAction().performClick()
        ui.onNodeWithText("Could not open the link.", substring = true).assertIsDisplayed()
        assertEquals(listOf(address), attempts)
        ui.onNodeWithText(address).assertIsDisplayed()
    }

    private class LocalAccount(val existing: Boolean) : DeliveryAccount {
        override suspend fun enrolled() = existing
        override suspend fun enrol(): Nothing = throw AssertionError("No enrolment")
        override suspend fun offer(peer: String): Nothing = throw AssertionError("No offer")
        override suspend fun accept(peer: String, token: String): Nothing = throw AssertionError("No acceptance")
        override suspend fun membership(peer: String): Nothing = throw AssertionError("No account lookup")
        override suspend fun listen(wake: suspend () -> Unit): Nothing = throw AssertionError("No listener")
        override suspend fun run(): Nothing = throw AssertionError("No sync")
    }

    private fun checkDeliveryEntry(existing: Boolean) {
        val db = Room.inMemoryDatabaseBuilder(host.get(), InnerCircleDatabase::class.java).build()
        try {
            val keys = testPair()
            val vm = ConnectionsViewModel(PairingCoordinator(db, { keys }), flowOf("Test"), LocalAccount(existing))
            render { ConnectionsScreen(vm) {} }
            val control = if (existing) hasText("Sync now") else hasTestTag("delivery_enrol")
            ui.waitUntil(10_000) { ui.onAllNodes(control).fetchSemanticsNodes().isNotEmpty() }
            val offer = ui.onNodeWithTag("source_offer").assertIsDisplayed().fetchSemanticsNode()
            assertTrue(offer.boundsInRoot.bottom <= ui.onNode(control).fetchSemanticsNode().boundsInRoot.top)
            ui.onNodeWithText("Download the complete source code at no charge, including the versions your contacts use.").assertIsDisplayed()
            ui.onNodeWithText(BuildConfig.SOURCE_INDEX).assertIsDisplayed()
            ui.onNodeWithTag("source_download").assertIsDisplayed().assertHasClickAction()
        } finally {
            db.close()
        }
    }

    @Test fun beforeEnrolment() = checkDeliveryEntry(false)
    @Test fun existingAccount() = checkDeliveryEntry(true)

    @Test fun verifiedContactAlsoSeesTheOffer() {
        val vm = ConnectionsViewModel(null, flowOf("Test"), LocalAccount(true))
        val info = PeerReadout("Test", "Fingerprint", "12345", verified = true, canShareKeys = false)
        render { Column { ContactInfo(vm, "peer", info) } }
        ui.onNodeWithText("Contact Info").performClick()
        ui.onNodeWithTag("source_offer").assertIsDisplayed()
        ui.onNodeWithText("Enrol for delivery to exchange delivery QRs.").assertIsDisplayed()
        ui.onNodeWithText("Download the complete source code at no charge, including the versions your contacts use.").assertIsDisplayed()
        ui.onNodeWithText(BuildConfig.SOURCE_INDEX).assertIsDisplayed()
        ui.onNodeWithTag("source_download").assertIsDisplayed().assertHasClickAction()
    }
}
