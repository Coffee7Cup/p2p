package com.example.p2p.engine

import android.content.Context
import com.example.p2p.formatP2pError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uniffi.backend.Message
import uniffi.backend.P2pEngine
import uniffi.backend.TorStatus
import java.io.File

sealed interface EngineStatus {
    data object NotInitialized : EngineStatus
    data object Initializing : EngineStatus
    data object Running : EngineStatus
    data class Failed(val message: String) : EngineStatus
}

object EngineManager {
    private val lifecycleMutex = Mutex()

    @Volatile
    private var engine: P2pEngine? = null

    private val _engineStatus = MutableStateFlow<EngineStatus>(EngineStatus.NotInitialized)
    val engineStatus: StateFlow<EngineStatus> = _engineStatus.asStateFlow()

    private val _isEngineStarted = MutableStateFlow(false)
    val isEngineStarted: StateFlow<Boolean> = _isEngineStarted.asStateFlow()

    private val _torStatus = MutableStateFlow<TorStatus>(TorStatus.NotConnected)
    val torStatus: StateFlow<TorStatus> = _torStatus.asStateFlow()

    private val _onionAddress = MutableStateFlow<String?>(null)
    val onionAddress: StateFlow<String?> = _onionAddress.asStateFlow()

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _engineError = MutableStateFlow<String?>(null)
    val engineError: StateFlow<String?> = _engineError.asStateFlow()

    suspend fun ensureStarted(
        context: Context,
        threads: ULong = 2UL
    ): Result<Unit> {
        val appContext = context.applicationContext
        return startEngine(
            threads = threads,
            stateDir = "${appContext.filesDir.absolutePath}/state_dir",
            cacheDir = "${appContext.cacheDir.absolutePath}/cache_dir",
            logFile = "${appContext.filesDir.absolutePath}/logs/p2p.log"
        )
    }

    suspend fun startEngine(
        threads: ULong,
        stateDir: String,
        cacheDir: String,
        logFile: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        lifecycleMutex.withLock {
            if (engine != null) {
                return@withContext Result.success(Unit)
            }

            _engineStatus.value = EngineStatus.Initializing
            _engineError.value = null

            try {
                File(stateDir).mkdirs()
                File(cacheDir).mkdirs()
                File(logFile).parentFile?.mkdirs()

                val instance = P2pEngine.start(threads, stateDir, cacheDir, logFile)
                engine = instance
                _isEngineStarted.value = true
                _engineStatus.value = EngineStatus.Running
                _engineError.value = null
                refreshTorStatusInternal(instance)
                Result.success(Unit)
            } catch (e: Throwable) {
                val errorMsg = formatP2pError(e)
                _isEngineStarted.value = false
                _engineStatus.value = EngineStatus.Failed(errorMsg)
                _engineError.value = errorMsg
                Result.failure(e)
            }
        }
    }

    suspend fun initializeTor(): Result<Unit> = withContext(Dispatchers.IO) {
        val inst = engine ?: return@withContext Result.failure(IllegalStateException("Engine not started"))
        try {
            _torStatus.value = TorStatus.Connecting
            inst.initializeTor()
            refreshTorStatusInternal(inst)
            _engineError.value = null
            Result.success(Unit)
        } catch (e: Throwable) {
            val errorMsg = formatP2pError(e)
            _torStatus.value = TorStatus.Failed(errorMsg)
            _engineError.value = errorMsg
            Result.failure(e)
        }
    }

    suspend fun exitTor(): Result<Unit> = withContext(Dispatchers.IO) {
        val inst = engine ?: return@withContext Result.failure(IllegalStateException("Engine not started"))
        try {
            _torStatus.value = TorStatus.Disconnecting
            inst.exitTor()
            _torStatus.value = TorStatus.NotConnected
            _onionAddress.value = null
            _isListening.value = false
            _engineError.value = null
            Result.success(Unit)
        } catch (e: Throwable) {
            val errorMsg = formatP2pError(e)
            _engineError.value = errorMsg
            Result.failure(e)
        }
    }

    suspend fun listenForMessages(nickname: String): Result<Unit> = withContext(Dispatchers.IO) {
        val inst = engine ?: return@withContext Result.failure(IllegalStateException("Engine not started"))
        try {
            inst.listenForMessages(nickname)
            _isListening.value = true
            _engineError.value = null

            // Onion service launch is asynchronous in the Rust actor; poll briefly for the address.
            repeat(20) {
                val addr = try {
                    inst.getOnionAddress().trim()
                } catch (_: Throwable) {
                    ""
                }
                if (addr.isNotEmpty()) {
                    _onionAddress.value = addr
                    return@withContext Result.success(Unit)
                }
                delay(150)
            }
            Result.success(Unit)
        } catch (e: Throwable) {
            val errorMsg = formatP2pError(e)
            _engineError.value = errorMsg
            Result.failure(e)
        }
    }

    suspend fun getOrRefreshOnionAddress(): String? = withContext(Dispatchers.IO) {
        val current = _onionAddress.value?.trim()
        if (!current.isNullOrEmpty()) {
            return@withContext current
        }
        val inst = engine ?: return@withContext null
        val fetched = try {
            inst.getOnionAddress().trim()
        } catch (_: Throwable) {
            ""
        }
        if (fetched.isNotEmpty()) {
            _onionAddress.value = fetched
            fetched
        } else {
            null
        }
    }

    suspend fun sendMessage(sendTo: String, message: Message): Result<Unit> = withContext(Dispatchers.IO) {
        val inst = engine ?: return@withContext Result.failure(IllegalStateException("Engine not started"))
        try {
            inst.sendMessage(sendTo, message)
            _engineError.value = null
            Result.success(Unit)
        } catch (e: Throwable) {
            val errorMsg = formatP2pError(e)
            _engineError.value = errorMsg
            Result.failure(e)
        }
    }

    suspend fun receiveNextMessage(): Message = withContext(Dispatchers.IO) {
        val inst = engine ?: throw IllegalStateException("Engine not started")
        inst.nextMessage()
    }

    suspend fun refreshTorStatus(): Result<TorStatus> = withContext(Dispatchers.IO) {
        val inst = engine ?: return@withContext Result.success(TorStatus.NotConnected)
        try {
            val status = refreshTorStatusInternal(inst)
            Result.success(status)
        } catch (e: Throwable) {
            val errorMsg = formatP2pError(e)
            _engineError.value = errorMsg
            Result.failure(e)
        }
    }

    suspend fun shutdownRuntime(): Result<Unit> = withContext(Dispatchers.IO) {
        lifecycleMutex.withLock {
            val inst = engine ?: return@withContext Result.success(Unit)
            try {
                inst.shutdownRuntime()
            } catch (_: Throwable) {
                // Ignore errors during shutdown
            } finally {
                engine = null
                _isEngineStarted.value = false
                _engineStatus.value = EngineStatus.NotInitialized
                _isListening.value = false
                _torStatus.value = TorStatus.NotConnected
                _onionAddress.value = null
            }
            Result.success(Unit)
        }
    }

    fun clearError() {
        _engineError.value = null
    }

    private fun refreshTorStatusInternal(inst: P2pEngine): TorStatus {
        val status = try {
            inst.torStatus()
        } catch (e: Throwable) {
            TorStatus.NotConnected
        }
        _torStatus.value = status
        if (status is TorStatus.Connected) {
            try {
                val addr = inst.getOnionAddress()
                if (addr.isNotEmpty()) {
                    _onionAddress.value = addr
                }
            } catch (e: Throwable) {
                // Address not available yet
            }
        }
        return status
    }
}
