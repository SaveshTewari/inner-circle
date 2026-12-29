package com.example.ui.connections

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.example.messaging.Membership
import com.example.R
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.example.ui.components.SensitiveClipboard
import com.example.ui.settings.SourceOffer
import java.util.Date
import com.example.security.SecurityOperationResult
import com.example.pairing.PeerReadout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val production = com.example.BuildConfig.BUILD_TYPE == "production"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConnectionsScreen(
    viewModel: ConnectionsViewModel,
    onOpenConversation: (String) -> Unit = {},
    onNavigateBack: () -> Unit,
) {
    val vm = viewModel
    val context = LocalContext.current
    var scanning by remember { mutableStateOf(false) }
    var manual by remember { mutableStateOf(false) }
    var hour by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        scanning = it
        if (!it) manual = true
    }
    LifecycleResumeEffect(vm) {
        if (vm.review == null) vm.perform(keepNotice = true)
        onPauseOrDispose { scanning = false }
    }
    val data = vm.snapshot
    val expiry = (data?.sessions.orEmpty().map { it.invitationExpiresAtEpochMillis } +
        data?.contacts.orEmpty().mapNotNull { it.cachedAckExpiresAtEpochMillis } +
        listOfNotNull(vm.review?.expires)).minOrNull()
    LaunchedEffect(expiry, data?.now, vm.busy) {
        if (expiry != null && !vm.busy) {
            delay((expiry - maxOf(System.currentTimeMillis(), data?.now ?: 0L)).coerceAtLeast(0) + 1)
            vm.perform()
        }
    }
    Scaffold(topBar = {
        TopAppBar(title = { Text(stringResource(R.string.connections_title)) }, navigationIcon = {
            IconButton(onNavigateBack, Modifier.testTag("connections_back_button")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
            }
        })
    }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).testTag("connections_screen"),
            contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item {
                if (vm.account != null) {
                    if (production) SourceOffer()
                    Text(if (production) "Private delivery" else "Local emulator only", style = MaterialTheme.typography.titleLarge)
                    Text(if (production) "Enrol to create an anonymous Firebase account on this device. Firebase sees account links, IP addresses, timing and sizes. Messages are end-to-end encrypted. Losing app data can permanently lose access. Sync or reopen to check for messages."
                        else "Use test data only. Delivery requires an anonymous test account and both delivery QRs. Reopen or sync to check for messages.")
                    when (vm.enrolled) {
                        false -> Button({ vm.accountAction { enrol() } }, enabled = !vm.busy && data != null,
                            modifier = Modifier.testTag("delivery_enrol")) { Text(if (production) "Enrol for delivery" else "Enrol test account") }
                        true -> Row {
                            TextButton(vm.wake, enabled = !vm.busy) { Text("Sync now") }
                            TextButton({ vm.perform() }, enabled = !vm.busy) { Text("Refresh status") }
                        }
                        null -> Unit
                    }
                }
                Text("My Invitation", style = MaterialTheme.typography.titleLarge)
                Text(if (vm.account == null) "Create an invitation on one phone. Take turns scanning the four QRs, then exchange key QRs with your contact. Remote messaging is unavailable."
                    else "Create an invitation on one phone. Take turns scanning the four QRs, then exchange key QRs with your contact.")
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Switch(hour, { hour = it })
                    Text(if (hour) "  Valid for one hour" else "  Valid for 15 minutes")
                }
                Button({ vm.create(hour) }, Modifier.testTag("invite_create"), enabled = data != null && !vm.busy) { Text("Create invitation") }
                if (vm.busy) LinearProgressIndicator()
                vm.notice?.let {
                    Text(it, color = MaterialTheme.colorScheme.error)
                    TextButton({ vm.perform() }) { Text("Refresh") }
                }
            }
            item {
                Button({
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                        PackageManager.PERMISSION_GRANTED) scanning = true
                    else permission.launch(Manifest.permission.CAMERA)
                }, enabled = !vm.busy && data != null) { Text("Scan pairing QR") }
                TextButton({ manual = !manual }, Modifier.testTag("manual_pairing")) {
                    Text(if (manual) "Hide pairing code entry" else "Use a pairing code instead")
                }
                if (manual) {
                    OutlinedTextField(vm.input, {
                        if (it.length <= 1024) vm.input = it else {
                            vm.input = ""
                            vm.notice = "Code too long."
                        }
                    }, Modifier.fillMaxWidth().testTag("pair_code"), label = { Text("Paste a pairing code") }, maxLines = 3)
                    Button({ vm.read(vm.input) }, Modifier.testTag("connections_validate_button"),
                        enabled = !vm.busy && data != null && vm.input.isNotBlank()) { Text("Check code") }
                }
            }
            items(data?.sessions.orEmpty(), key = { it.sessionId }) { session ->
                PairCard {
                    Text(when (session.state) {
                        "OPEN_INVITE" -> "1 of 4 · Share invitation"
                        "AWAITING_FINAL_CONFIRMATION" -> "2 of 4 · Share acceptance"
                        else -> "3 of 4 · Share confirmation and wait for acknowledgement"
                    }, style = MaterialTheme.typography.titleMedium)
                    session.peerDisplayName?.let { Text(it) }
                    session.safetyFingerprint?.let { Fingerprint(it, session.sessionCheckCode) }
                    ShareCode(session.outboundToken, session.invitationExpiresAtEpochMillis, manual)
                    TextButton({ vm.perform { cancel(session) } }) { Text("Cancel pairing") }
                }
            }
            items(data?.contacts.orEmpty(), key = { it.peerIdentityId }) { contact ->
                PairCard {
                    Text(contact.displayName, style = MaterialTheme.typography.titleLarge)
                    Fingerprint(contact.safetyFingerprint, null)
                    val revoked = contact.trustState == "REVOKED"
                    Text(when (contact.trustState) {
                        "TRUSTED_M4_ACK_VERIFIED" -> "Peer acknowledgement verified."
                        "TRUSTED_M3_VERIFIED" -> "Trusted locally. Receipt of your acknowledgement is unknown."
                        else -> "Revoked. Pair again to restore trust."
                    })
                    contact.cachedAckToken?.let {
                        Text("4 of 4 · Share acknowledgement")
                        ShareCode(it, requireNotNull(contact.cachedAckExpiresAtEpochMillis), manual)
                        TextButton({ vm.perform { dismiss(contact) } }) { Text("Dismiss acknowledgement") }
                    }
                    if (!revoked) key(contact.pairingTranscriptHash) {
                        val details = vm.readouts[contact.peerIdentityId]
                        ContactInfo(vm, contact.peerIdentityId, details)
                        if (details?.verified == true && details.number != null) {
                            OutlinedButton({
                                vm.perform {
                                    val chat = messaging(contact.peerIdentityId, contact.pairingTranscriptHash)
                                    when (val opened = chat.open()) {
                                        is SecurityOperationResult.Success -> onOpenConversation(opened.value)
                                        is SecurityOperationResult.FailedClosed -> vm.notice = "Conversation unavailable."
                                    }
                                }
                            }, enabled = !vm.busy) { Text("Open conversation") }
                        }
                    }
                    var confirm by remember { mutableStateOf(false) }
                    val label = if (revoked) "Delete local history" else "Revoke trust"
                    OutlinedButton({ confirm = true }) { Text(label) }
                    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
                        title = { Text("$label?") },
                        text = { Text(if (revoked) "Permanently erase this contact’s local conversations?"
                            else "History stays on this device. Restoring trust requires fresh pairing.") },
                        confirmButton = { TextButton({
                            confirm = false
                            vm.perform {
                                if (revoked) deleteHistory(contact) else {
                                    revoke(contact)
                                    vm.wake()
                                }
                            }
                        }) { Text(label) } },
                        dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } })
                }
            }
        }
    }
    if (scanning) ScannerDialog(onClose = { scanning = false }, onError = {
        scanning = false
        manual = true
        vm.notice = "Camera unavailable. Paste a code instead."
    }) { code ->
        scanning = false
        vm.read(code)
        true
    }
    vm.review?.takeUnless { vm.busy }?.let { review ->
        var compared by remember(review) { mutableStateOf(false) }
        AlertDialog(onDismissRequest = vm::dismissReview,
            title = { Text(if (review.step == 1) "Share your name and public key?" else "Verify identity") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Claimed name")
                    Text(review.name, style = MaterialTheme.typography.titleLarge)
                    if (review.fingerprint == null) Text("This step grants no trust.")
                    else {
                        Fingerprint(review.fingerprint, review.check)
                        Text("Compare all eight groups in person or by a trusted call. Stop if any differ.")
                        Row {
                            Checkbox(compared, { compared = it }, Modifier.testTag("compare_all"))
                            Text("I compared all eight groups and they match.")
                        }
                    }
                }
            },
            confirmButton = {
                Button({ vm.read(review.token, review) }, enabled = review.step == 1 || compared) {
                    Text(when (review.step) { 1 -> "Accept and share"; 2 -> "Confirm"; else -> "Trust and acknowledge" })
                }
            },
            dismissButton = { TextButton(vm::dismissReview) { Text("Cancel") } })
    }
}

@Composable
private fun PairCard(body: @Composable ColumnScope.() -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = body)
    }
}

@Composable
private fun Fingerprint(value: String, check: String?) {
    Text("Safety fingerprint")
    Text(value.split(" ").chunked(4).joinToString("\n") { it.joinToString(" ") }, fontFamily = FontFamily.Monospace)
    if (check != null) Text("Session $check · Quick check only")
}

@Composable
private fun ShareCode(token: String, expires: Long, manual: Boolean) {
    val context = LocalContext.current
    var show by remember(token, manual) { mutableStateOf(!manual) }
    Text("Expires ${Date(expires)}")
    if (show) {
        val bitmap by produceState<android.graphics.Bitmap?>(null, token) {
            value = withContext(Dispatchers.Default) { QrCodec.bitmap(token) }
        }
        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
            bitmap?.let { Image(it.asImageBitmap(), "Pairing code", Modifier.fillMaxSize()) }
        }
    }
    Row {
        TextButton({ show = !show }) { Text(if (show) "Hide QR" else "Show QR") }
        TextButton({
            if (System.currentTimeMillis() <= expires)
                SensitiveClipboard.copySensitiveText(context, "Pairing code", token)
        }) { Text("Copy code") }
    }
}

@Composable
internal fun ContactInfo(vm: ConnectionsViewModel, peer: String, details: PeerReadout?) {
    var expanded by remember(peer) { mutableStateOf(details?.verified != true || details.number == null) }
    TextButton({ expanded = !expanded }) { Text("Contact Info") }
    if (!expanded) return
    if (details == null) {
        Text("Encryption identity unavailable.")
        return
    }
    val number = details.number
    if (number != null) {
        Text("Safety number", style = MaterialTheme.typography.titleSmall)
        Text(number.chunked(24).joinToString("\n") { it.trim() }, fontFamily = FontFamily.Monospace)
        if (details.verified) {
            Text("Compared in person")
            if (vm.account != null) DeliveryControls(vm, peer)
        }
        else {
            Text("Compare all 12 groups in person. If they differ, stop and revoke trust.")
            OutlinedButton({
                vm.perform {
                    if (encryption(peer).markPeerVerified(peer, number) !is SecurityOperationResult.Success)
                        vm.notice = "Safety number could not be verified."
                }
            }, enabled = !vm.busy) { Text("I compared all 12 groups and they match") }
        }
    }
    if (details.canShareKeys) {
        if (!details.verified || number == null) Text(if (number == null) "Show your key QR on one phone and scan it on the other. Then switch phones."
            else "If the other phone still needs your key, let it scan your QR.")
        ExchangeQr(vm, peer, scan = number == null)
    }
}

@Composable
private fun DeliveryControls(vm: ConnectionsViewModel, peer: String) {
    var confirm by remember(peer) { mutableStateOf(false) }
    val membership = vm.memberships[peer]
    if (production) SourceOffer()
    Text(when (membership) {
        Membership.ACTIVE -> "Last sync confirmed both accounts. The inviter sends first."
        Membership.PENDING -> "Code verified locally. Waiting for both accounts to sync."
        Membership.REVOKED -> "Mailbox revoked. This generation cannot be reused."
        Membership.UNBOUND -> if (production) "Scan each other’s delivery QR in private. Binding allows queued encrypted messages to be sent through Firebase."
            else "Scan each other’s delivery QR in private. Binding allows queued messages to leave this device for the local emulator."
        null -> if (production) "Enrol for delivery to exchange delivery QRs." else "Enrol a test account to exchange delivery QRs."
    })
    if (membership == Membership.UNBOUND || membership == Membership.PENDING) {
        ExchangeQr(vm, peer, scan = membership == Membership.UNBOUND, account = true)
    }
    TextButton({ confirm = true }, enabled = !vm.busy) { Text("Rotate session keys") }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Rotate session keys?") },
        text = { Text("This retires the mailbox and discards pending sends. Both contacts must rotate once, then scan each other’s new key and delivery QRs.") },
        confirmButton = { TextButton({
            confirm = false
            vm.perform {
                if (encryption(peer).rotateSignedPreKey() is SecurityOperationResult.Success) vm.wake()
                else vm.notice = "Could not rotate session keys."
            }
        }) { Text("Rotate") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } })
}
