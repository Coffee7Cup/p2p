package com.example.p2p.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.p2p.MainActivity
import com.example.p2p.P2pApplication
import com.example.p2p.R
import com.example.p2p.engine.EngineManager
import com.example.p2p.engine.EngineStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import uniffi.backend.TorStatus

/**
 * Foreground service that keeps the Rust engine, Tokio runtime, and Tor client alive
 * while the application is in the background.
 */
class TorForegroundService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var statusObserverJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopServiceAndEngine()
            return START_NOT_STICKY
        }

        val notification = buildNotification(
            statusText = formatStatusText(
                EngineManager.engineStatus.value,
                EngineManager.torStatus.value,
                EngineManager.isListening.value
            )
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        (application as P2pApplication).ensureEngineRunning()
        observeEngineState()

        return START_STICKY
    }

    private fun observeEngineState() {
        if (statusObserverJob?.isActive == true) return
        statusObserverJob = serviceScope.launch {
            combine(
                EngineManager.engineStatus,
                EngineManager.torStatus,
                EngineManager.isListening
            ) { engineStatus, torStatus, isListening ->
                formatStatusText(engineStatus, torStatus, isListening)
            }.collect { statusText ->
                val manager = getSystemService(NotificationManager::class.java)
                manager?.notify(NOTIFICATION_ID, buildNotification(statusText))
            }
        }
    }

    private fun formatStatusText(
        engineStatus: EngineStatus,
        torStatus: TorStatus,
        isListening: Boolean
    ): String {
        return when (engineStatus) {
            EngineStatus.NotInitialized -> "Engine offline"
            EngineStatus.Initializing -> "Initializing P2P engine..."
            is EngineStatus.Failed -> "Engine failed to start"
            EngineStatus.Running -> when (torStatus) {
                TorStatus.Connected -> if (isListening) {
                    "Tor connected • Listening for messages"
                } else {
                    "Tor connected • Engine running"
                }
                TorStatus.Connecting -> "Connecting to Tor network..."
                TorStatus.Disconnecting -> "Disconnecting from Tor..."
                is TorStatus.Failed -> "Tor connection failed • Engine running"
                TorStatus.NotConnected -> "Engine running • Tor not connected"
            }
        }
    }

    private fun buildNotification(statusText: String): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, TorForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.tor_service_notification_title))
            .setContentText(statusText)
            .setSmallIcon(R.drawable.ic_logo)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPendingIntent)
            .addAction(0, getString(R.string.tor_service_stop_action), stopPendingIntent)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.tor_service_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.tor_service_channel_description)
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun stopServiceAndEngine() {
        statusObserverJob?.cancel()
        (application as P2pApplication).shutdownEngine()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        statusObserverJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "tor_service_channel"
        private const val NOTIFICATION_ID = 1001
        const val ACTION_START = "com.example.p2p.action.START_TOR_SERVICE"
        const val ACTION_STOP = "com.example.p2p.action.STOP_TOR_SERVICE"

        fun start(context: Context) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, TorForegroundService::class.java).apply {
                action = ACTION_START
            }
            try {
                ContextCompat.startForegroundService(appContext, intent)
            } catch (_: Throwable) {
                // On Android 12+, starting a foreground service from a backgrounded state
                // throws ForegroundServiceStartNotAllowedException.
            }
        }

        fun stop(context: Context) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, TorForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            try {
                appContext.startService(intent)
            } catch (_: Throwable) {
                (appContext as? P2pApplication)?.shutdownEngine()
            }
        }
    }
}
