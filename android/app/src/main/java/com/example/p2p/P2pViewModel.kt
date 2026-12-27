package com.example.p2p

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.backend.Message
import uniffi.backend.MessageV1
import uniffi.backend.P2pEngine
import uniffi.backend.P2pException
import uniffi.backend.TorStatus
import uniffi.backend.User

enum class MessageDirection {
    INCOMING,
    OUTGOING,
}

enum class LogLevel {
    ERROR,
    WARN,
    INFO,
    DEBUG,
    TRACE,
    OTHER,
}

private val LOG_LEVEL_PREFIX = Regex("""^\S+\s+(ERROR|WARN|INFO|DEBUG|TRACE)\b""")

fun parseLogLevel(line: String): LogLevel =
    when (LOG_LEVEL_PREFIX.find(line.trimStart())?.groupValues?.get(1)) {
        "ERROR" -> LogLevel.ERROR
        "WARN" -> LogLevel.WARN
        "INFO" -> LogLevel.INFO
        "DEBUG" -> LogLevel.DEBUG
        "TRACE" -> LogLevel.TRACE
        else -> when {
            line.startsWith("ERROR") || line.contains(" ERROR ") -> LogLevel.ERROR
            line.startsWith("WARN") || line.contains(" WARN ") -> LogLevel.WARN
            line.startsWith("INFO") || line.contains(" INFO ") -> LogLevel.INFO
            line.startsWith("DEBUG") || line.contains(" DEBUG ") -> LogLevel.DEBUG
            line.startsWith("TRACE") || line.contains(" TRACE ") -> LogLevel.TRACE
            else -> LogLevel.OTHER
        }
    }

data class ChatMessage(
    val id: Long,
    val direction: MessageDirection,
    val timestamp: String,
    val identity: String,
    val text: String,
    val isEncrypted: Boolean,
    val isCompressed: Boolean,
    val protocolVersion: Int,
)

data class P2pUiState(
    val engineRunning: Boolean = false,
    val torStatus: TorStatus = TorStatus.NotConnected,
    val isBusy: Boolean = false,
    val isSending: Boolean = false,
    val isListening: Boolean = false,
    val listenNickname: String = "",
    val onionAddress: String? = null,
    val messages: List<ChatMessage> = emptyList(),
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val stateDir: String = "",
    val cacheDir: String = "",
    val logFile: String = "",
    val logTail: String = "",
)

fun formatTorStatus(status: TorStatus): String = when (status) {
    is TorStatus.NotConnected -> "Not connected"
    is TorStatus.Connecting -> "Connecting..."
    is TorStatus.Connected -> "Connected"
    is TorStatus.Disconnecting -> "Disconnecting..."
    is TorStatus.Failed -> "Failed: ${status.reason ?: "unknown reason"}"
}

fun formatUser(user: User): String = when (user) {
    is User.Anonymous -> "Anonymous"
    is User.Known -> user.identity
}

fun formatP2pError(error: Throwable): String = when (error) {
    is P2pException.TorInit -> "Tor init failed: ${error.reason}"
    is P2pException.TorBootstrap -> "Tor bootstrap failed: ${error.reason}"
    is P2pException.TorNotConnected -> "Tor is not connected"
    is P2pException.AlreadyConnected -> "Tor is already connected"
    is P2pException.NotConnected -> "Tor is not running"
    is P2pException.EngineShuttingDown -> "Engine is shutting down"
    is P2pException.ChannelClosed -> "Message channel closed"
    is P2pException.Encoding -> "Encoding error: ${error.reason}"
    is P2pException.Decoding -> "Decoding error: ${error.reason}"
    is P2pException.Network -> "Network error: ${error.reason}"
    is P2pException.Runtime -> "Runtime error: ${error.reason}"
    is P2pException.Internal -> "Internal error: ${error.reason}"
    is P2pException.TorConfig -> "Invalid config: ${error.reason}"
    is P2pException.CommandFailed -> "Command failed"
    is UnsatisfiedLinkError -> "Native library 'libbackend.so' is missing or not built for this ABI (${error.message ?: "unknown"})"
    else -> error.message ?: error.javaClass.simpleName
}

fun validateKnownIdentity(identity: String): String? {
    val len = identity.length
    return if (len == 56 || len == 62) {
        null
    } else {
        "Known identity must be 56 or 62 characters (got $len)"
    }
}

fun buildOutgoingMessage(
    text: String,
    knownIdentity: String?,
    isEncrypted: Boolean,
    isCompressed: Boolean,
): Message {
    val user = if (knownIdentity == null) {
        User.Anonymous
    } else {
        User.Known(knownIdentity)
    }
    return Message.MessageV1(
        MessageV1(
            protocolVersion = 1u,
            identity = user,
            payload = text.toByteArray(Charsets.UTF_8),
            isEncrypted = isEncrypted,
            isCompressed = isCompressed,
        )
    )
}

class P2pViewModel(
    private val stateDir: File,
    private val cacheDir: File,
    private val logFile: File,
) : ViewModel() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val nextMessageId = AtomicLong(1L)

    @Volatile
    private var engine: P2pEngine? = null
    private var listenJob: Job? = null
    private var pollJob: Job? = null

    private val _uiState = MutableStateFlow(
        P2pUiState(
            stateDir = stateDir.absolutePath,
            cacheDir = cacheDir.absolutePath,
            logFile = logFile.absolutePath,
        )
    )
    val uiState: StateFlow<P2pUiState> = _uiState.asStateFlow()

    fun startEngine(threadsText: String) {
        if (engine != null) {
            setStatus("Engine is already running")
            return
        }
        val threads = threadsText.trim().toULongOrNull()
        if (threads == null || threads == 0uL) {
            setError("Threads must be a positive integer")
            return
        }

        runBusyAction("Starting engine...") {
            val started = withContext(Dispatchers.IO) {
                logFile.parentFile?.mkdirs()
                P2pEngine.start(
                    threads = threads,
                    stateDir = stateDir.absolutePath,
                    cacheDir = cacheDir.absolutePath,
                    logFile = logFile.absolutePath,
                )
            }
            engine = started
            _uiState.update {
                it.copy(
                    engineRunning = true,
                    torStatus = TorStatus.NotConnected,
                    statusMessage = "Engine started ($threads threads)",
                    errorMessage = null,
                )
            }
            startStatusPolling(started)
        }
    }

    fun shutdownEngine() {
        val current = engine ?: run {
            setStatus("Engine is not running")
            return
        }

        runBusyAction("Shutting down engine...") {
            stopBackgroundJobs()
            withContext(Dispatchers.IO) {
                try {
                    current.shutdownRuntime()
                } finally {
                    current.close()
                }
            }
            engine = null
            _uiState.update {
                it.copy(
                    engineRunning = false,
                    isListening = false,
                    listenNickname = "",
                    onionAddress = null,
                    torStatus = TorStatus.NotConnected,
                    statusMessage = "Engine shut down",
                    errorMessage = null,
                )
            }
        }
    }

    fun connectTor() {
        val current = requireEngine() ?: return

        runBusyAction("Bootstrapping Tor (this can take a minute)...") {
            _uiState.update { it.copy(torStatus = TorStatus.Connecting) }
            withContext(Dispatchers.IO) {
                current.initializeTor()
            }
            val status = withContext(Dispatchers.IO) { current.torStatus() }
            _uiState.update {
                it.copy(
                    torStatus = status,
                    statusMessage = "Tor connected",
                    errorMessage = null,
                )
            }
        }
    }

    fun disconnectTor() {
        val current = requireEngine() ?: return

        runBusyAction("Disconnecting Tor...") {
            listenJob?.cancel()
            listenJob = null
            withContext(Dispatchers.IO) {
                current.exitTor()
            }
            val status = withContext(Dispatchers.IO) { current.torStatus() }
            _uiState.update {
                it.copy(
                    torStatus = status,
                    isListening = false,
                    onionAddress = null,
                    statusMessage = "Tor disconnected",
                    errorMessage = null,
                )
            }
        }
    }

    fun refreshStatus() {
        val current = requireEngine() ?: return

        scope.launch {
            try {
                val status = withContext(Dispatchers.IO) { current.torStatus() }
                _uiState.update { it.copy(torStatus = status, errorMessage = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                setError(formatP2pError(e))
            }
        }
    }

    fun startListening(nickname: String) {
        val current = requireEngine() ?: return
        val trimmed = nickname.trim()
        if (trimmed.isEmpty()) {
            setError("Enter an onion service nickname")
            return
        }

        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    current.listenForMessages(trimmed)
                }
                _uiState.update {
                    it.copy(
                        isListening = true,
                        listenNickname = trimmed,
                        statusMessage = "Listener requested for '$trimmed'",
                        errorMessage = null,
                    )
                }
                if (listenJob?.isActive != true) {
                    startMessageLoop(current)
                }
                // Best-effort fetch because the listener task launches asynchronously.
                repeat(5) {
                    delay(300L)
                    if (engine !== current || !_uiState.value.isListening) return@launch
                    val addr = withContext(Dispatchers.IO) {
                        runCatching { current.getOnionAddress() }.getOrNull()
                    }
                    if (addr != null) {
                        _uiState.update { it.copy(onionAddress = addr) }
                        return@launch
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                setError(formatP2pError(e))
            }
        }
    }

    fun refreshOnionAddress() {
        val current = requireEngine() ?: return

        scope.launch {
            try {
                val address = withContext(Dispatchers.IO) { current.getOnionAddress() }
                _uiState.update { it.copy(onionAddress = address, errorMessage = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _uiState.update { it.copy(onionAddress = null, errorMessage = formatP2pError(e)) }
            }
        }
    }

    fun sendMessage(
        recipient: String,
        text: String,
        useKnownIdentity: Boolean,
        knownIdentityInput: String,
        isEncrypted: Boolean,
        isCompressed: Boolean,
    ) {
        val current = requireEngine() ?: return
        val target = recipient.trim()
        if (target.isEmpty()) {
            setError("Enter a recipient address (e.g. peer.onion:80)")
            return
        }
        if (text.isEmpty()) {
            setError("Message text cannot be empty")
            return
        }

        val knownIdentity = if (useKnownIdentity) {
            val trimmedId = knownIdentityInput.trim()
            val validationError = validateKnownIdentity(trimmedId)
            if (validationError != null) {
                setError(validationError)
                return
            }
            trimmedId
        } else {
            null
        }

        val message = buildOutgoingMessage(
            text = text,
            knownIdentity = knownIdentity,
            isEncrypted = isEncrypted,
            isCompressed = isCompressed,
        )

        scope.launch {
            _uiState.update { it.copy(isSending = true, statusMessage = "Sending message...", errorMessage = null) }
            try {
                withContext(Dispatchers.IO) {
                    current.sendMessage(target, message)
                }
                appendMessage(
                    ChatMessage(
                        id = nextMessageId.getAndIncrement(),
                        direction = MessageDirection.OUTGOING,
                        timestamp = nowTime(),
                        identity = knownIdentity ?: "Anonymous",
                        text = text,
                        isEncrypted = isEncrypted,
                        isCompressed = isCompressed,
                        protocolVersion = 1,
                    )
                )
                _uiState.update { it.copy(statusMessage = "Message sent to $target") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                setError(formatP2pError(e))
            } finally {
                _uiState.update { it.copy(isSending = false) }
            }
        }
    }

    fun clearMessages() {
        _uiState.update { it.copy(messages = emptyList()) }
    }

    fun loadLogTail(maxLines: Int = 40) {
        scope.launch {
            val tail = withContext(Dispatchers.IO) {
                if (!logFile.exists()) {
                    "No log file yet."
                } else {
                    try {
                        val lines = logFile.readLines()
                        if (lines.isEmpty()) "Log file is empty."
                        else lines.takeLast(maxLines).joinToString("\n")
                    } catch (e: Throwable) {
                        "Failed to read log: ${e.message}"
                    }
                }
            }
            _uiState.update { it.copy(logTail = tail) }
        }
    }

    private fun startMessageLoop(current: P2pEngine) {
        listenJob = scope.launch {
            while (isActive && engine === current) {
                try {
                    val incoming = withContext(Dispatchers.IO) {
                        current.nextMessage()
                    }
                    when (incoming) {
                        is Message.MessageV1 -> {
                            val v1 = incoming.message
                            appendMessage(
                                ChatMessage(
                                    id = nextMessageId.getAndIncrement(),
                                    direction = MessageDirection.INCOMING,
                                    timestamp = nowTime(),
                                    identity = formatUser(v1.identity),
                                    text = v1.payload.toString(Charsets.UTF_8),
                                    isEncrypted = v1.isEncrypted,
                                    isCompressed = v1.isCompressed,
                                    protocolVersion = v1.protocolVersion.toInt(),
                                )
                            )
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: P2pException.TorNotConnected) {
                    _uiState.update {
                        it.copy(
                            isListening = false,
                            onionAddress = null,
                            errorMessage = formatP2pError(e),
                        )
                    }
                    break
                } catch (e: P2pException.TorInit) {
                    _uiState.update {
                        it.copy(
                            isListening = false,
                            onionAddress = null,
                            errorMessage = formatP2pError(e),
                        )
                    }
                    break
                } catch (e: P2pException.ChannelClosed) {
                    _uiState.update {
                        it.copy(
                            isListening = false,
                            onionAddress = null,
                            statusMessage = "Message channel closed",
                        )
                    }
                    break
                } catch (e: Throwable) {
                    setError("Incoming message error: ${formatP2pError(e)}")
                }
            }
        }
    }

    private fun startStatusPolling(current: P2pEngine) {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (isActive && engine === current) {
                delay(2_000L)
                if (_uiState.value.isBusy) continue
                try {
                    val status = withContext(Dispatchers.IO) { current.torStatus() }
                    _uiState.update { it.copy(torStatus = status) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // Best-effort polling; explicit actions surface errors.
                }
            }
        }
    }

    private fun stopBackgroundJobs() {
        pollJob?.cancel()
        pollJob = null
        listenJob?.cancel()
        listenJob = null
    }

    private fun requireEngine(): P2pEngine? {
        val current = engine
        if (current == null) {
            setError("Start the engine first")
        }
        return current
    }

    private fun runBusyAction(status: String, block: suspend () -> Unit) {
        if (_uiState.value.isBusy) return
        scope.launch {
            _uiState.update { it.copy(isBusy = true, statusMessage = status, errorMessage = null) }
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val refreshed = engine?.let { eng ->
                    try {
                        withContext(Dispatchers.IO) { eng.torStatus() }
                    } catch (_: Throwable) {
                        null
                    }
                }
                _uiState.update {
                    it.copy(
                        torStatus = refreshed ?: it.torStatus,
                        errorMessage = formatP2pError(e),
                    )
                }
            } finally {
                _uiState.update { it.copy(isBusy = false) }
            }
        }
    }

    private fun appendMessage(message: ChatMessage) {
        _uiState.update { it.copy(messages = listOf(message) + it.messages) }
    }

    private fun setStatus(message: String) {
        _uiState.update { it.copy(statusMessage = message, errorMessage = null) }
    }

    private fun setError(message: String) {
        _uiState.update { it.copy(errorMessage = message) }
    }

    private fun nowTime(): String =
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())

    override fun onCleared() {
        stopBackgroundJobs()
        val current = engine
        engine = null
        if (current != null) {
            Thread {
                try {
                    current.shutdownRuntime()
                } catch (_: Throwable) {
                } finally {
                    try {
                        current.close()
                    } catch (_: Throwable) {
                    }
                }
            }.start()
        }
        scope.cancel()
        super.onCleared()
    }

    class Factory(
        private val stateDir: File,
        private val cacheDir: File,
        private val logFile: File,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return P2pViewModel(stateDir, cacheDir, logFile) as T
        }
    }
}
