package com.synccast.app.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.synccast.app.SyncCastApp
import com.synccast.app.network.control.ClientConnectionState
import com.synccast.app.network.control.ClientControlConnection
import com.synccast.app.network.control.ControlProtocol
import com.synccast.app.ui.MainActivity
import com.synccast.app.util.DebugLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class ClientService : Service() {

    companion object {
        const val ACTION_START = "com.synccast.app.ACTION_START_CLIENT"
        const val ACTION_STOP = "com.synccast.app.ACTION_STOP_CLIENT"
        const val EXTRA_HOST_IP = "extra_host_ip"
        const val EXTRA_HOST_PORT = "extra_host_port"
        const val NOTIFICATION_ID = 1002
        private const val TAG = "ClientService"

        private val _isRunning = MutableStateFlow(false)
        val isRunning = _isRunning.asStateFlow()

        private val _connectionState = MutableStateFlow<ClientConnectionState>(ClientConnectionState.Disconnected)
        val connectionState = _connectionState.asStateFlow()

        private val _lockStatus = MutableStateFlow(LockStatus())
        val lockStatus = _lockStatus.asStateFlow()
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var lockManager: LockManager
    private lateinit var controlConnection: ClientControlConnection
    private var stateSyncJob: Job? = null

    inner class LocalBinder : Binder() {
        fun getService(): ClientService = this@ClientService
    }

    override fun onCreate() {
        super.onCreate()
        lockManager = LockManager(this)
        controlConnection = ClientControlConnection()
        startObservingSubcomponents()
    }

    private fun startObservingSubcomponents() {
        stateSyncJob?.cancel()
        stateSyncJob = serviceScope.launch {
            launch { lockManager.status.collect { _lockStatus.value = it } }
            launch {
                controlConnection.state.collect { state ->
                    _connectionState.value = state
                    when (state) {
                        is ClientConnectionState.Connected -> {
                            updateNotification("Connected to ${state.hostName} (${state.hostIp}:${state.port})")
                        }
                        is ClientConnectionState.Error -> {
                            updateNotification("Connection error: ${state.message}")
                        }
                        is ClientConnectionState.Connecting -> {
                            updateNotification("Connecting to ${state.hostIp}:${state.port}...")
                        }
                        ClientConnectionState.Disconnected -> Unit
                    }
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val hostIp = intent.getStringExtra(EXTRA_HOST_IP)
                val hostPort = intent.getIntExtra(EXTRA_HOST_PORT, ControlProtocol.DEFAULT_TCP_PORT)
                startClientForeground(hostIp, hostPort)
            }
            ACTION_STOP -> stopClient()
        }
        return START_NOT_STICKY
    }

    private fun startClientForeground(hostIp: String?, hostPort: Int) {
        val statusMsg = if (hostIp != null) "Connecting to $hostIp:$hostPort..." else "Client ready"
        val notification = buildNotification(statusMsg)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        lockManager.acquireLocks("Client")
        _isRunning.value = true
        DebugLogger.i(TAG, "ClientService started")

        if (!hostIp.isNullOrBlank()) {
            controlConnection.connect(hostIp, hostPort)
        } else {
            DebugLogger.w(TAG, "ClientService started without host IP")
        }
    }

    private fun stopClient() {
        if (!_isRunning.value) {
            return
        }
        DebugLogger.i(TAG, "Stopping ClientService")
        _isRunning.value = false
        controlConnection.disconnect()
        lockManager.releaseLocks("Client")
        _connectionState.value = ClientConnectionState.Disconnected
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun updateNotification(statusText: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager?.notify(NOTIFICATION_ID, buildNotification(statusText))
    }

    private fun buildNotification(statusText: String): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, SyncCastApp.CHANNEL_CLIENT_ID)
            .setContentTitle("SyncCast - Client")
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    override fun onDestroy() {
        stopClient()
        stateSyncJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }
}
