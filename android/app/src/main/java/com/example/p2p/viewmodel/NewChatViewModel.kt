package com.example.p2p.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.p2p.data.repository.P2pRepository
import com.example.p2p.state.NewChatUiState
import com.example.p2p.validateKnownIdentity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class NewChatViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = P2pRepository.getInstance(application)

    private val _uiState = MutableStateFlow(NewChatUiState())
    val uiState: StateFlow<NewChatUiState> = _uiState.asStateFlow()

    fun onAddressChanged(address: String) {
        val trimmed = address.trim()
        val error = if (trimmed.isEmpty()) null else validateKnownIdentity(trimmed)
        _uiState.update {
            it.copy(
                onionAddress = address,
                validationError = error
            )
        }
    }

    fun onDisplayNameChanged(name: String) {
        _uiState.update { it.copy(displayName = name) }
    }

    fun startChat(onSuccess: (String) -> Unit) {
        val address = _uiState.value.onionAddress.trim()
        val displayName = _uiState.value.displayName
        val error = validateKnownIdentity(address)
        if (error != null) {
            _uiState.update { it.copy(validationError = error) }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, validationError = null) }
            val conv = repository.createOrGetConversation(address, displayName)
            _uiState.update { it.copy(isLoading = false, successConversationId = conv.id) }
            onSuccess(conv.id)
        }
    }

    fun clearState() {
        _uiState.update { NewChatUiState() }
    }
}
