package com.example.p2p.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.p2p.data.repository.P2pRepository
import com.example.p2p.state.ConversationUiState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class ConversationViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = P2pRepository.getInstance(application)

    private val _uiState = MutableStateFlow(ConversationUiState())
    val uiState: StateFlow<ConversationUiState> = _uiState.asStateFlow()

    private var messagesJob: Job? = null
    private var conversationJob: Job? = null

    fun loadConversation(conversationId: String) {
        messagesJob?.cancel()
        conversationJob?.cancel()

        viewModelScope.launch {
            repository.markConversationAsRead(conversationId)
        }

        conversationJob = viewModelScope.launch {
            repository.getConversationById(conversationId).collect { conv ->
                _uiState.update { it.copy(conversation = conv) }
            }
        }

        messagesJob = viewModelScope.launch {
            repository.getMessagesForConversation(conversationId).collect { msgList ->
                _uiState.update { it.copy(messages = msgList) }
            }
        }
    }

    fun renameConversation(conversationId: String, newName: String) {
        viewModelScope.launch {
            repository.updateConversationDisplayName(conversationId, newName)
        }
    }

    fun deleteConversation(conversationId: String, onDeleted: () -> Unit) {
        viewModelScope.launch {
            repository.deleteConversation(conversationId)
            onDeleted()
        }
    }

    fun onMessageTextChanged(text: String) {
        _uiState.update { it.copy(messageText = text) }
    }

    fun toggleSendAsKnown() {
        _uiState.update { it.copy(sendAsKnown = !it.sendAsKnown) }
    }

    fun setSendAsKnown(known: Boolean) {
        _uiState.update { it.copy(sendAsKnown = known) }
    }

    fun sendMessage(conversationId: String, recipientOnion: String) {
        val text = _uiState.value.messageText.trim()
        if (text.isEmpty()) return

        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            val sendAsKnown = _uiState.value.sendAsKnown
            val result = repository.sendMessage(
                conversationId = conversationId,
                recipientOnion = recipientOnion,
                text = text,
                sendAsKnown = sendAsKnown
            )
            _uiState.update { it.copy(isLoading = false) }
            if (result.isSuccess) {
                _uiState.update { it.copy(messageText = "") }
            } else {
                _uiState.update { it.copy(errorMessage = result.exceptionOrNull()?.message ?: "Failed to send message") }
            }
        }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }
}
