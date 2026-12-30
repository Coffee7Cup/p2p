package com.example.p2p.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.p2p.parseLogLevel
import com.example.p2p.state.LogEntry
import com.example.p2p.state.LogsUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class LogsViewModel(application: Application) : AndroidViewModel(application) {
    private val logFilePath = "${application.filesDir.absolutePath}/logs/p2p.log"

    private val _uiState = MutableStateFlow(LogsUiState(logFilePath = logFilePath))
    val uiState: StateFlow<LogsUiState> = _uiState.asStateFlow()

    init {
        // Start auto-refreshing logs periodically
        viewModelScope.launch {
            while (isActive) {
                refreshLogsInternal()
                delay(2000)
            }
        }
    }

    fun refreshLogs() {
        viewModelScope.launch {
            refreshLogsInternal()
        }
    }

    fun updateLogLevelRange(minIndex: Int, maxIndex: Int) {
        val low = minOf(minIndex, maxIndex).coerceIn(0, 3)
        val high = maxOf(minIndex, maxIndex).coerceIn(0, 3)
        _uiState.update {
            it.copy(
                minLogLevelIndex = low,
                maxLogLevelIndex = high
            )
        }
    }

    fun clearLogs() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val file = File(logFilePath)
                if (file.exists()) {
                    file.writeText("")
                }
                _uiState.update { it.copy(logEntries = emptyList(), errorMessage = null) }
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = "Failed to clear log file: ${e.message}") }
            }
        }
    }

    private suspend fun refreshLogsInternal() = withContext(Dispatchers.IO) {
        try {
            val file = File(logFilePath)
            if (!file.exists()) {
                _uiState.update { it.copy(logEntries = emptyList()) }
                return@withContext
            }

            val lines = file.readLines()
            val entries = lines.mapIndexed { index, line ->
                LogEntry(
                    id = index,
                    rawLine = line,
                    level = parseLogLevel(line)
                )
            }

            _uiState.update { it.copy(logEntries = entries, errorMessage = null) }
        } catch (e: Exception) {
            _uiState.update { it.copy(errorMessage = "Error reading log file: ${e.message}") }
        }
    }
}
