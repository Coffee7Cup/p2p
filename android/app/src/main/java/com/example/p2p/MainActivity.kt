package com.example.p2p

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModelProvider
import com.example.p2p.ui.theme.P2pTheme
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val factory = P2pViewModel.Factory(
            stateDir = File(filesDir, "tor/state"),
            cacheDir = File(cacheDir, "tor/cache"),
            logFile = File(filesDir, "logs/app.log"),
        )
        val viewModel = ViewModelProvider(this, factory)[P2pViewModel::class.java]

        setContent {
            P2pTheme {
                val state by viewModel.uiState.collectAsState()
                P2pScreen(
                    state = state,
                    onStartEngine = viewModel::startEngine,
                    onShutdownEngine = viewModel::shutdownEngine,
                    onConnectTor = viewModel::connectTor,
                    onDisconnectTor = viewModel::disconnectTor,
                    onRefreshStatus = viewModel::refreshStatus,
                    onStartListening = viewModel::startListening,
                    onRefreshOnionAddress = viewModel::refreshOnionAddress,
                    onSendMessage = viewModel::sendMessage,
                    onClearMessages = viewModel::clearMessages,
                    onRefreshLog = viewModel::loadLogTail,
                )
            }
        }
    }
}
