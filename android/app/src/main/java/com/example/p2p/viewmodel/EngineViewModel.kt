package com.example.p2p.viewmodel

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.p2p.data.repository.P2pRepository
import com.example.p2p.engine.EngineManager
import com.example.p2p.state.EngineConfigUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class EngineViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = P2pRepository.getInstance(application)
    private val prefs = application.getSharedPreferences("p2p_prefs", Context.MODE_PRIVATE)

    private val defaultStateDir = "${application.filesDir.absolutePath}/state_dir"
    private val defaultCacheDir = "${application.cacheDir.absolutePath}/cache_dir"
    private val defaultLogFile = "${application.filesDir.absolutePath}/logs/p2p.log"
    private val initialNickname = prefs.getString("peer_nickname", "AndroidUser") ?: "AndroidUser"

    private val _uiState = MutableStateFlow(
        EngineConfigUiState(
            stateDir = defaultStateDir,
            cacheDir = defaultCacheDir,
            logFile = defaultLogFile,
            nickname = initialNickname
        )
    )
    val uiState: StateFlow<EngineConfigUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            EngineManager.isEngineStarted.collect { started ->
                _uiState.update { it.copy(isEngineStarted = started) }
            }
        }
        viewModelScope.launch {
            EngineManager.torStatus.collect { status ->
                _uiState.update { it.copy(torStatus = status) }
            }
        }
        viewModelScope.launch {
            EngineManager.onionAddress.collect { address ->
                _uiState.update { it.copy(onionAddress = address) }
            }
        }
        viewModelScope.launch {
            EngineManager.isListening.collect { listening ->
                _uiState.update { it.copy(isListening = listening) }
            }
        }
        viewModelScope.launch {
            EngineManager.engineError.collect { error ->
                _uiState.update { it.copy(errorMessage = error) }
            }
        }

        // Auto start engine with default config
        startEngine()
    }

    fun updateThreads(threads: String) {
        _uiState.update { it.copy(threadsCount = threads) }
    }

    fun updateNickname(nickname: String) {
        _uiState.update { it.copy(nickname = nickname) }
        prefs.edit().putString("peer_nickname", nickname).apply()
    }

    fun startEngine() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            val threads = _uiState.value.threadsCount.toULongOrNull() ?: 2UL
            val result = EngineManager.startEngine(
                threads = threads,
                stateDir = _uiState.value.stateDir,
                cacheDir = _uiState.value.cacheDir,
                logFile = _uiState.value.logFile
            )
            _uiState.update { it.copy(isLoading = false) }
            if (result.isSuccess) {
                repository.startMessageConsumer(viewModelScope)
            }
        }
    }

    fun initializeTor() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            EngineManager.initializeTor()
            _uiState.update { it.copy(isLoading = false) }
        }
    }

    fun exitTor() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            EngineManager.exitTor()
            _uiState.update { it.copy(isLoading = false) }
        }
    }

    fun startListening() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            val nickname = _uiState.value.nickname.ifBlank { "AndroidUser" }
            EngineManager.listenForMessages(nickname)
            _uiState.update { it.copy(isLoading = false) }
        }
    }

    fun shutdownRuntime() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            repository.stopMessageConsumer()
            EngineManager.shutdownRuntime()
            _uiState.update { it.copy(isLoading = false) }
        }
    }

    fun clearError() {
        EngineManager.clearError()
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun refreshTorStatus() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            EngineManager.refreshTorStatus()
            _uiState.update { it.copy(isLoading = false) }
        }
    }
}
