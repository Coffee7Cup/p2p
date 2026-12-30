package com.example.p2p.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.p2p.data.repository.P2pRepository
import com.example.p2p.state.ChatsUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class ChatsViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = P2pRepository.getInstance(application)

    private val _uiState = MutableStateFlow(ChatsUiState())
    val uiState: StateFlow<ChatsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            repository.getAllConversations().collect { list ->
                _uiState.update { it.copy(conversations = list, isLoading = false) }
            }
        }
    }

    fun markAsRead(conversationId: String) {
        viewModelScope.launch {
            repository.markConversationAsRead(conversationId)
        }
    }

    fun renameConversation(conversationId: String, newName: String) {
        viewModelScope.launch {
            repository.updateConversationDisplayName(conversationId, newName)
        }
    }

    fun saveNamedAddress(onionAddress: String, name: String) {
        viewModelScope.launch {
            val conv = repository.createOrGetConversation(onionAddress.trim(), name)
            if (name.isNotBlank()) {
                repository.updateConversationDisplayName(conv.id, name)
            }
        }
    }

    fun deleteConversation(conversationId: String) {
        viewModelScope.launch {
            repository.deleteConversation(conversationId)
        }
    }
}
