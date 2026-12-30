package com.example.p2p.state

import com.example.p2p.DEFAULT_NICKNAME
import com.example.p2p.LogLevel
import com.example.p2p.data.database.ConversationEntity
import com.example.p2p.data.database.MessageEntity
import com.example.p2p.engine.EngineStatus
import uniffi.backend.TorStatus

data class EngineConfigUiState(
    val threadsCount: String = "2",
    val stateDir: String = "",
    val cacheDir: String = "",
    val logFile: String = "",
    val engineStatus: EngineStatus = EngineStatus.NotInitialized,
    val isEngineStarted: Boolean = false,
    val torStatus: TorStatus = TorStatus.NotConnected,
    val onionAddress: String? = null,
    val isListening: Boolean = false,
    val nickname: String = DEFAULT_NICKNAME,
    val nicknameError: String? = null,
    val isLoading: Boolean = false,
    val errorMessage: String? = null
)

data class ChatsUiState(
    val conversations: List<ConversationEntity> = emptyList(),
    val isLoading: Boolean = false,
    val errorMessage: String? = null
)

data class NewChatUiState(
    val onionAddress: String = "",
    val displayName: String = "",
    val validationError: String? = null,
    val isLoading: Boolean = false,
    val successConversationId: String? = null
)

data class ConversationUiState(
    val conversation: ConversationEntity? = null,
    val messages: List<MessageEntity> = emptyList(),
    val messageText: String = "",
    val sendAsKnown: Boolean = false,
    val isLoading: Boolean = false,
    val errorMessage: String? = null
)

data class LogEntry(
    val id: Int,
    val rawLine: String,
    val level: LogLevel
)

data class LogsUiState(
    val logEntries: List<LogEntry> = emptyList(),
    val logFilePath: String = "",
    val minLogLevelIndex: Int = 0,
    val maxLogLevelIndex: Int = 3,
    val isLoading: Boolean = false,
    val errorMessage: String? = null
)
