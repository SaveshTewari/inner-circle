package com.example.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.repository.ConversationRepository
import com.example.domain.model.Conversation
import com.example.domain.model.Message
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ConversationUiState(
    val conversation: Conversation? = null,
    val messages: List<Message> = emptyList(),
    val composerText: String = "",
    val isSending: Boolean = false,
    val canQueue: Boolean = false,
    val pendingDeleteMessage: Message? = null,
    val errorMessage: String? = null,
)

class ConversationViewModel(
    private val conversationId: String,
    private val conversationRepository: ConversationRepository,
    canQueue: kotlinx.coroutines.flow.Flow<Boolean> = kotlinx.coroutines.flow.flowOf(false),
    private val sendPeer: suspend (String, String) -> Boolean = { _, _ -> false },
) : ViewModel() {

    private val localInputState = MutableStateFlow(LocalChatControls())

    val uiState: StateFlow<ConversationUiState> = combine(
        conversationRepository.observeConversation(conversationId),
        conversationRepository.observeMessages(conversationId),
        localInputState,
        canQueue,
    ) { conversation, messages, controls, ready ->
        ConversationUiState(
            conversation = conversation,
            canQueue = ready,
            messages = messages,
            composerText = controls.composerText,
            isSending = controls.isSending,
            pendingDeleteMessage = controls.pendingDeleteMessage,
            errorMessage = controls.errorMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ConversationUiState(),
    )

    init {
        viewModelScope.launch {
            try {
                conversationRepository.markConversationRead(conversationId)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // Non-fatal unread counter update; keep conversation usable.
            }
        }
    }

    fun onComposerChanged(text: String) {
        val bounded = if (text.length > ConversationRepository.MAX_MESSAGE_LENGTH) {
            text.take(ConversationRepository.MAX_MESSAGE_LENGTH)
        } else {
            text
        }
        localInputState.update { it.copy(composerText = bounded, errorMessage = null) }
    }

    fun clearErrorMessage() {
        localInputState.update { it.copy(errorMessage = null) }
    }

    fun sendMessage() {
        val currentText = localInputState.value.composerText
        if (currentText.trim().isEmpty() || localInputState.value.isSending) return

        localInputState.update { it.copy(isSending = true, errorMessage = null) }
        viewModelScope.launch {
            val peer = uiState.value.conversation?.peerIdentityId
            val result = if (peer != null) {
                if (uiState.value.canQueue && sendPeer(peer, currentText)) Result.success(Unit)
                else Result.failure(IllegalStateException("Cannot queue securely. Check the verified session. Draft kept."))
            } else conversationRepository.sendLocalMessage(
                conversationId = conversationId,
                rawBody = currentText,
                isOutgoing = true,
            )
            if (result.isSuccess) {
                localInputState.update { it.copy(composerText = if (it.composerText == currentText) "" else it.composerText, isSending = false, errorMessage = null) }
            } else {
                val safeMessage = result.exceptionOrNull()?.message
                    ?.takeIf { it.isNotBlank() }
                    ?: ConversationRepository.USER_SAFE_SEND_ERROR
                localInputState.update {
                    it.copy(
                        isSending = false,
                        errorMessage = safeMessage,
                    )
                }
            }
        }
    }

    fun requestDeleteMessage(message: Message) {
        localInputState.update { it.copy(pendingDeleteMessage = message) }
    }

    fun dismissDeleteDialog() {
        localInputState.update { it.copy(pendingDeleteMessage = null) }
    }

    fun confirmDeleteMessage(onDeleted: () -> Unit) {
        val target = localInputState.value.pendingDeleteMessage ?: return
        localInputState.update { it.copy(pendingDeleteMessage = null) }
        viewModelScope.launch {
            try {
                conversationRepository.deleteLocalMessage(conversationId, target.id)
                onDeleted()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                localInputState.update {
                    it.copy(errorMessage = "Unable to delete message locally.")
                }
            }
        }
    }

    private data class LocalChatControls(
        val composerText: String = "",
        val isSending: Boolean = false,
        val pendingDeleteMessage: Message? = null,
        val errorMessage: String? = null,
    )
}
