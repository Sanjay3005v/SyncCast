package com.synccast.app.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.synccast.app.SyncCastApp
import com.synccast.app.model.ConnectedClient
import com.synccast.app.network.NetworkUtils
import com.synccast.app.network.control.ControlProtocol
import com.synccast.app.network.control.HostControlServer
import com.synccast.app.network.nsd.NsdHelper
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

class HostService : Service() {

    companion object {
        const val ACTION_START = "com.synccast.app.ACTION_START_HOST"
        const val ACTION_STOP = "com.synccast.app.ACTION_STOP_HOST"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val NOTIFICATION_ID = 1001
        private const val TAG = "HostService"

        private val _isRunning = MutableStateFlow(false)
        val isRunning = _isRunning.asStateFlow()

        private val _hostIp = MutableStateFlow<String?>(null)
        val hostIp = _hostIp.asStateFlow()

        private val _listeningPort = MutableStateFlow<Int?>(null)
        val listeningPort = _listeningPort.asStateFlow()

        private val _registeredServiceName = MutableStateFlow<String?>(null)
        val registeredServiceName = _registeredServiceName.asStateFlow()

        private val _isNsdRegistered = MutableStateFlow(false)
        val isNsdRegistered = _isNsdRegistered.asStateFlow()

        private val _connectedClients = MutableStateFlow<List<ConnectedClient>>(emptyList())
        val connectedClients = _connectedClients.asStateFlow()

        private val _lockStatus = MutableStateFlow(LockStatus())
        val lockStatus = _lockStatus.asStateFlow()
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var lockManager: LockManager
    private lateinit var nsdHelper: NsdHelper
    private lateinit var controlServer: HostControlServer

    private var stateSyncJob: Job? = null
    private var mediaProjection: MediaProjection? = null

    inner class LocalBinder : Binder() {
        fun getService(): HostService = this@HostService
    }

    override fun onCreate() {
        super.onCreate()
        lockManager = LockManager(this)
        nsdHelper = NsdHelper(this)
        controlServer = HostControlServer()
        startObservingSubcomponents()
    }

    private fun startObservingSubcomponents() {
        stateSyncJob?.cancel()
        stateSyncJob = serviceScope.launch {
            launch { lockManager.status.collect { _lockStatus.value = it } }
            launch { nsdHelper.registeredServiceName.collect { _registeredServiceName.value = it } }
            launch { nsdHelper.isRegistered.collect { _isNsdRegistered.value = it } }
            launch { controlServer.listeningPort.collect { _listeningPort.value = it } }
            launch { controlServer.connectedClients.collect { _connectedClients.value = it } }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                startHostForeground(resultCode, resultData)
            }
            ACTION_STOP -> stopHost()
        }
        return START_NOT_STICKY
    }

    private fun startHostForeground(resultCode: Int, resultData: Intent?) {
        val notification = buildNotification("Starting Host TCP & NSD...")

        // Android 14+ requirement: startForeground with FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        // MUST happen right after user grants capture permission.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            }
            startForeground(NOTIFICATION_ID, notification, fgsType)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        lockManager.acquireLocks("Host")

        if (resultCode != 0 && resultData != null) {
            try {
                val mpManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                mediaProjection = mpManager.getMediaProjection(resultCode, resultData)
                mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() {
                        DebugLogger.w(TAG, "MediaProjection stopped by system")
                        mediaProjection = null
                        stopHost()
                    }
                }, null)
                DebugLogger.i(TAG, "MediaProjection acquired")
            } catch (e: Exception) {
                DebugLogger.e(TAG, "Failed to acquire MediaProjection", e)
            }
        }

        val ip = NetworkUtils.getLocalIpv4Address()
        _hostIp.value = ip
        DebugLogger.i(TAG, "Host local IPv4: ${ip ?: "unavailable"}")

        // Start TCP control server FIRST; register NSD ONLY after server is listening!
        controlServer.start(ControlProtocol.DEFAULT_TCP_PORT) { boundPort ->
            DebugLogger.i(TAG, "TCP listening on port $boundPort -> registering NSD now")
            nsdHelper.registerService(port = boundPort)
            updateNotification("Host active on ${ip ?: "Wi-Fi"}:$boundPort")
        }

        _isRunning.value = true
        DebugLogger.i(TAG, "HostService started")
    }

    fun getMediaProjection(): MediaProjection? = mediaProjection

    private fun stopHost() {
        if (!_isRunning.value && mediaProjection == null) {
            return
        }
        DebugLogger.i(TAG, "Stopping HostService")
        _isRunning.value = false

        nsdHelper.unregisterService()
        controlServer.stop()

        try {
            mediaProjection?.stop()
            mediaProjection = null
        } catch (e: Exception) {
            DebugLogger.e(TAG, "Error stopping MediaProjection", e)
        }

        lockManager.releaseLocks("Host")
        _hostIp.value = null
        _listeningPort.value = null
        _registeredServiceName.value = null
        _isNsdRegistered.value = false
        _connectedClients.value = emptyList()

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

        return NotificationCompat.Builder(this, SyncCastApp.CHANNEL_HOST_ID)
            .setContentTitle("SyncCast - Host")
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    override fun onDestroy() {
        stopHost()
        stateSyncJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }
}
