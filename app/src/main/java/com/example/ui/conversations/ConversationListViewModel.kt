package com.example.ui.conversations

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.repository.ConversationRepository
import com.example.domain.model.Conversation
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

sealed interface ConversationListUiState {
    data object Loading : ConversationListUiState
    data class Content(val conversations: List<Conversation>) : ConversationListUiState
}

class ConversationListViewModel(
    conversationRepository: ConversationRepository,
) : ViewModel() {

    val uiState: StateFlow<ConversationListUiState> = conversationRepository.conversationsFlow
        .map<List<Conversation>, ConversationListUiState> { ConversationListUiState.Content(it) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = ConversationListUiState.Loading,
        )
}
