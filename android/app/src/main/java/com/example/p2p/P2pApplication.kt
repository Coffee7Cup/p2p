package com.example.p2p

import android.app.Application
import com.example.p2p.data.repository.P2pRepository
import com.example.p2p.engine.EngineManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Application-level owner for the Rust P2P/Tor engine runtime and message consumer.
 * Ensures the engine is initialized once at startup off the main thread and survives
 * Activity lifecycle changes and background transitions.
 */
class P2pApplication : Application() {
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    var isManuallyStopped: Boolean = false

    override fun onCreate() {
        super.onCreate()
        ensureEngineRunning()
    }

    fun ensureEngineRunning(threads: ULong = 2UL) {
        isManuallyStopped = false
        applicationScope.launch {
            val result = EngineManager.ensureStarted(this@P2pApplication, threads = threads)
            if (result.isSuccess) {
                P2pRepository.getInstance(this@P2pApplication)
                    .startMessageConsumer(applicationScope)
            }
        }
    }

    fun shutdownEngine() {
        isManuallyStopped = true
        applicationScope.launch {
            P2pRepository.getInstance(this@P2pApplication).stopMessageConsumer()
            EngineManager.shutdownRuntime()
        }
    }

    override fun onTerminate() {
        shutdownEngine()
        super.onTerminate()
    }
}
