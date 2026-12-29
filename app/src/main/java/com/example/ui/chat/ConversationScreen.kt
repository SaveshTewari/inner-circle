package com.example.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.domain.model.Message
import com.example.domain.model.MessageDeliveryState
import com.example.ui.components.AppIcons
import com.example.ui.components.InitialsAvatar
import com.example.ui.components.SensitiveClipboard
import com.example.ui.components.TimestampFormatter
import kotlinx.coroutines.launch

internal enum class ConversationScrollAction {
    NONE,
    JUMP_TO_LATEST,
    ANIMATE_TO_LATEST,
}

/**
 * Pure scroll decision helper for [ConversationScreen]:
 * - Jumps directly to the latest message on initial load of an existing conversation.
 * - Animates to the latest message when new messages arrive.
 * - Animates to the latest message on keyboard open ONLY when the user was already near the bottom.
 * - Never repositions the list on keyboard dismissal or when reading older messages.
 */
internal fun resolveConversationScrollAction(
    currentItemCount: Int,
    previousItemCount: Int,
    hasScrolledInitially: Boolean,
    isImeVisible: Boolean,
    previousImeVisible: Boolean,
    lastVisibleItemIndex: Int,
): ConversationScrollAction {
    if (currentItemCount <= 0) return ConversationScrollAction.NONE
    if (!hasScrolledInitially) return ConversationScrollAction.JUMP_TO_LATEST
    if (currentItemCount > previousItemCount) return ConversationScrollAction.ANIMATE_TO_LATEST

    val imeJustOpened = !previousImeVisible && isImeVisible
    if (imeJustOpened) {
        val lastIndex = currentItemCount - 1
        val isNearBottom = lastVisibleItemIndex >= (lastIndex - 2).coerceAtLeast(0)
        if (isNearBottom) {
            return ConversationScrollAction.ANIMATE_TO_LATEST
        }
    }
    return ConversationScrollAction.NONE
}

private sealed interface ChatListItem {
    val key: String

    data class DateHeader(val dayKey: Long, val label: String) : ChatListItem {
        override val key: String = "date_$dayKey"
    }

    data class MessageRow(val message: Message) : ChatListItem {
        override val key: String = "msg_${message.id}"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationScreen(
    viewModel: ConversationViewModel,
    onNavigateBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current
    val listState = rememberLazyListState()
    val isImeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    val chatItems = remember(state.messages) {
        buildList {
            var lastDayKey: Long? = null
            for (msg in state.messages) {
                val dayKey = TimestampFormatter.dayBucketKey(msg.timestampEpochMillis)
                if (dayKey != lastDayKey) {
                    add(
                        ChatListItem.DateHeader(
                            dayKey = dayKey,
                            label = TimestampFormatter.formatDateSeparator(msg.timestampEpochMillis),
                        ),
                    )
                    lastDayKey = dayKey
                }
                add(ChatListItem.MessageRow(msg))
            }
        }
    }

    var hasScrolledInitially by rememberSaveable { mutableStateOf(false) }
    var previousItemCount by rememberSaveable { mutableIntStateOf(0) }
    var previousImeVisible by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(chatItems.size, isImeVisible) {
        if (chatItems.isEmpty() && state.conversation == null) return@LaunchedEffect
        val lastVisibleIndex = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
        when (
            resolveConversationScrollAction(
                currentItemCount = chatItems.size,
                previousItemCount = previousItemCount,
                hasScrolledInitially = hasScrolledInitially,
                isImeVisible = isImeVisible,
                previousImeVisible = previousImeVisible,
                lastVisibleItemIndex = lastVisibleIndex,
            )
        ) {
            ConversationScrollAction.JUMP_TO_LATEST -> {
                listState.scrollToItem(chatItems.lastIndex)
                hasScrolledInitially = true
            }
            ConversationScrollAction.ANIMATE_TO_LATEST -> {
                listState.animateScrollToItem(chatItems.lastIndex)
            }
            ConversationScrollAction.NONE -> Unit
        }
        previousItemCount = chatItems.size
        previousImeVisible = isImeVisible
    }

    LaunchedEffect(state.errorMessage) {
        val error = state.errorMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(error)
        viewModel.clearErrorMessage()
    }

    val copiedSnackbarText = stringResource(R.string.chat_copied_snackbar)
    val deletedSnackbarText = stringResource(R.string.chat_deleted_snackbar)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            Column {
                TopAppBar(
                    navigationIcon = {
                        IconButton(
                            onClick = onNavigateBack,
                            modifier = Modifier.testTag("chat_back_button"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.action_navigate_back),
                            )
                        }
                    },
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            state.conversation?.let { conv ->
                                InitialsAvatar(
                                    initials = conv.contactInitials,
                                    size = 36.dp,
                                    isSandbox = conv.isSandbox,
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                            }
                            Column {
                                Text(
                                    text = state.conversation?.contactDisplayName ?: "",
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("chat_contact_name"),
                                )
                                Text(
                                    text = if (state.conversation?.peerIdentityId != null) stringResource(R.string.chat_delivery_subtitle)
                                        else stringResource(R.string.chat_local_only_subtitle),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        titleContentColor = MaterialTheme.colorScheme.onBackground,
                        navigationIconContentColor = MaterialTheme.colorScheme.onBackground,
                    ),
                )
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
            }
        },
        bottomBar = {
            if (state.conversation?.peerIdentityId != null && !state.canQueue) {
                Text("Read-only history · An active verified session is required. The inviter sends first.",
                    Modifier.navigationBarsPadding().padding(16.dp))
            } else MessageComposerBar(
                text = state.composerText,
                isSending = state.isSending,
                onTextChanged = viewModel::onComposerChanged,
                onSend = viewModel::sendMessage,
                queueOnly = state.conversation?.peerIdentityId != null,
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 760.dp),
            ) {
                if (state.conversation?.isSandbox == true) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline),
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.chat_sandbox_banner),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }

                if (chatItems.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.widthIn(max = 320.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.chat_empty_thread_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onBackground,
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.chat_empty_thread_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .testTag("chat_message_list"),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(
                            items = chatItems,
                            key = { it.key },
                        ) { item ->
                            when (item) {
                                is ChatListItem.DateHeader -> DateSeparatorChip(label = item.label)
                                is ChatListItem.MessageRow -> MessageBubbleRow(
                                    message = item.message,
                                    onCopy = {
                                        SensitiveClipboard.copySensitiveText(
                                            context = context,
                                            label = "Inner Circle message",
                                            text = item.message.body,
                                        )
                                        coroutineScope.launch {
                                            snackbarHostState.showSnackbar(copiedSnackbarText)
                                        }
                                    },
                                    onDeleteRequested = if (state.conversation?.peerIdentityId != null) null
                                        else ({ viewModel.requestDeleteMessage(item.message) }),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (state.pendingDeleteMessage != null) {
        AlertDialog(
            onDismissRequest = viewModel::dismissDeleteDialog,
            title = { Text(stringResource(R.string.chat_delete_dialog_title)) },
            text = { Text(stringResource(R.string.chat_delete_dialog_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.confirmDeleteMessage {
                            coroutineScope.launch {
                                snackbarHostState.showSnackbar(deletedSnackbarText)
                            }
                        }
                    },
                    modifier = Modifier.testTag("confirm_delete_message_button"),
                ) {
                    Text(
                        text = stringResource(R.string.action_delete),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = viewModel::dismissDeleteDialog,
                    modifier = Modifier.testTag("cancel_delete_message_button"),
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

@Composable
private fun DateSeparatorChip(label: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceVariant,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubbleRow(
    message: Message,
    onCopy: () -> Unit,
    onDeleteRequested: (() -> Unit)?,
) {
    var menuExpanded by remember(message.id) { mutableStateOf(false) }

    val alignment = if (message.isOutgoing) Alignment.End else Alignment.Start
    val bubbleColor = if (message.isOutgoing) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surface
    }
    val contentColor = if (message.isOutgoing) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val bubbleBorder = if (message.isOutgoing) {
        BorderStroke(0.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.28f))
    } else {
        BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
    }
    val bubbleShape = if (message.isOutgoing) {
        RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp, bottomStart = 12.dp, bottomEnd = 4.dp)
    } else {
        RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp, bottomStart = 4.dp, bottomEnd = 12.dp)
    }

    val stateLabel = when (message.deliveryState) {
        MessageDeliveryState.LOCAL_ONLY -> stringResource(R.string.state_local_only)
        MessageDeliveryState.PENDING -> stringResource(R.string.state_pending)
        MessageDeliveryState.SENT_TO_SERVICE -> stringResource(R.string.state_sent_to_service)
        MessageDeliveryState.DELIVERED -> stringResource(R.string.state_delivered)
        MessageDeliveryState.FAILED -> stringResource(R.string.state_failed)
        MessageDeliveryState.RETRY_REQUIRED -> stringResource(R.string.state_retry_required)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = alignment,
    ) {
        Box {
            Surface(
                shape = bubbleShape,
                color = bubbleColor,
                border = bubbleBorder,
                modifier = Modifier.widthIn(max = 310.dp),
            ) {
                Column(
                    modifier = Modifier
                        .combinedClickable(
                            onClick = { menuExpanded = true },
                            onLongClick = { menuExpanded = true },
                        )
                        .testTag("message_bubble_${message.id}")
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                ) {
                    Text(
                        text = message.body,
                        style = MaterialTheme.typography.bodyLarge,
                        color = contentColor,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = TimestampFormatter.formatMessageTime(message.timestampEpochMillis),
                            style = MaterialTheme.typography.labelSmall,
                            color = contentColor.copy(alpha = 0.68f),
                        )
                        if (message.isOutgoing) {
                            Text(
                                text = "· $stateLabel",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (message.deliveryState == MessageDeliveryState.FAILED) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    contentColor.copy(alpha = 0.68f)
                                },
                            )
                        }
                        Icon(
                            imageVector = Icons.Filled.MoreVert,
                            contentDescription = stringResource(R.string.chat_message_options_cd),
                            tint = contentColor.copy(alpha = 0.5f),
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }

            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
            ) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.chat_action_copy)) },
                    leadingIcon = {
                        Icon(
                            imageVector = AppIcons.Copy,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onCopy()
                    },
                    modifier = Modifier.testTag("message_action_copy"),
                )
                if (onDeleteRequested != null) DropdownMenuItem(
                    text = {
                        Text(
                            text = stringResource(R.string.chat_action_delete),
                            color = MaterialTheme.colorScheme.error,
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onDeleteRequested()
                    },
                    modifier = Modifier.testTag("message_action_delete"),
                )
            }
        }
    }
}

@Composable
private fun MessageComposerBar(
    text: String,
    isSending: Boolean,
    onTextChanged: (String) -> Unit,
    onSend: () -> Unit,
    queueOnly: Boolean,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                OutlinedTextField(
                    value = text,
                    onValueChange = onTextChanged,
                    placeholder = {
                        Text(
                            text = if (queueOnly) "Queue on this device" else stringResource(R.string.chat_input_placeholder),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    },
                    maxLines = 5,
                    shape = MaterialTheme.shapes.medium,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                        focusedContainerColor = MaterialTheme.colorScheme.background,
                        unfocusedContainerColor = MaterialTheme.colorScheme.background,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("chat_message_input"),
                )
                Spacer(modifier = Modifier.width(8.dp))
                val canSend = text.trim().isNotEmpty() && !isSending
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = if (canSend) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                ) {
                    IconButton(
                        onClick = onSend,
                        enabled = canSend,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("chat_send_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = if (queueOnly) "Queue encrypted message" else stringResource(R.string.chat_send_cd),
                            tint = if (canSend) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                            },
                        )
                    }
                }
            }
        }
    }
}
