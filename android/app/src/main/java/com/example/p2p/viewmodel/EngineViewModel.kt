package com.example.p2p.viewmodel

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.p2p.DEFAULT_NICKNAME
import com.example.p2p.P2pApplication
import com.example.p2p.engine.EngineManager
import com.example.p2p.service.TorForegroundService
import com.example.p2p.state.EngineConfigUiState
import com.example.p2p.validateOnionNickname
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class EngineViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences("p2p_prefs", Context.MODE_PRIVATE)

    private val defaultStateDir = "${application.filesDir.absolutePath}/state_dir"
    private val defaultCacheDir = "${application.cacheDir.absolutePath}/cache_dir"
    private val defaultLogFile = "${application.filesDir.absolutePath}/logs/p2p.log"
    private val initialNickname = prefs.getString("peer_nickname", DEFAULT_NICKNAME) ?: DEFAULT_NICKNAME

    private val _uiState = MutableStateFlow(
        EngineConfigUiState(
            stateDir = defaultStateDir,
            cacheDir = defaultCacheDir,
            logFile = defaultLogFile,
            nickname = initialNickname,
            nicknameError = validateOnionNickname(initialNickname)
        )
    )
    val uiState: StateFlow<EngineConfigUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            EngineManager.engineStatus.collect { status ->
                _uiState.update { it.copy(engineStatus = status) }
            }
        }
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
    }

    fun updateThreads(threads: String) {
        _uiState.update { it.copy(threadsCount = threads) }
    }

    fun updateNickname(nickname: String) {
        val validationError = validateOnionNickname(nickname)
        _uiState.update {
            it.copy(
                nickname = nickname,
                nicknameError = validationError
            )
        }
        prefs.edit().putString("peer_nickname", nickname).apply()
    }

    fun startEngine() {
        val threads = _uiState.value.threadsCount.toULongOrNull() ?: 2UL
        val app = getApplication<P2pApplication>()
        app.ensureEngineRunning(threads)
        TorForegroundService.start(app)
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
        val nickname = _uiState.value.nickname
        val validationError = validateOnionNickname(nickname)
        if (validationError != null) {
            _uiState.update {
                it.copy(
                    nicknameError = validationError,
                    errorMessage = validationError
                )
            }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            EngineManager.listenForMessages(nickname)
            _uiState.update { it.copy(isLoading = false) }
        }
    }

    fun shutdownRuntime() {
        TorForegroundService.stop(getApplication())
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
