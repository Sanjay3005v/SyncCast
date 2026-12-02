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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.synccast.app.SyncCastApp
import com.synccast.app.capture.AudioSource
import com.synccast.app.capture.AudioSourceMode
import com.synccast.app.capture.CaptureMetrics
import com.synccast.app.capture.CaptureStatsTracker
import com.synccast.app.capture.PlaybackCaptureSource
import com.synccast.app.capture.ToneGeneratorSource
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
        const val EXTRA_SOURCE_MODE = "extra_source_mode"
        const val NOTIFICATION_ID = 1001
        private const val TAG = "HostService"

        private val _isRunning = MutableStateFlow(false)
        val isRunning = _isRunning.asStateFlow()

        private val _activeSourceMode = MutableStateFlow(AudioSourceMode.PLAYBACK_CAPTURE)
        val activeSourceMode = _activeSourceMode.asStateFlow()

        private val _captureMetrics = MutableStateFlow(CaptureMetrics())
        val captureMetrics = _captureMetrics.asStateFlow()

        private val _captureError = MutableStateFlow<String?>(null)
        val captureError = _captureError.asStateFlow()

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

        fun reportError(message: String?) {
            _captureError.value = message
        }
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var lockManager: LockManager
    private lateinit var nsdHelper: NsdHelper
    private lateinit var controlServer: HostControlServer
    private lateinit var statsTracker: CaptureStatsTracker

    private var stateSyncJob: Job? = null
    private var mediaProjection: MediaProjection? = null
    private var audioSource: AudioSource? = null

    inner class LocalBinder : Binder() {
        fun getService(): HostService = this@HostService
    }

    override fun onCreate() {
        super.onCreate()
        lockManager = LockManager(this)
        nsdHelper = NsdHelper(this)
        controlServer = HostControlServer()
        statsTracker = CaptureStatsTracker(this)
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
            launch { statsTracker.metrics.collect { _captureMetrics.value = it } }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val modeName = intent.getStringExtra(EXTRA_SOURCE_MODE)
                val sourceMode = AudioSourceMode.entries.firstOrNull { it.name == modeName }
                    ?: AudioSourceMode.PLAYBACK_CAPTURE

                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                startHostForeground(sourceMode, resultCode, resultData)
            }
            ACTION_STOP -> stopHost(clearError = true)
        }
        return START_NOT_STICKY
    }

    private fun startHostForeground(
        sourceMode: AudioSourceMode,
        resultCode: Int,
        resultData: Intent?
    ) {
        // Reset previous session state cleanly
        stopAudioCaptureOnly()
        _captureError.value = null
        _activeSourceMode.value = sourceMode

        val notification = buildNotification("Starting Host (${sourceMode.displayName})...")

        // Android 14+ requirement:
        // Only start with FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION after user granted permission.
        // For ToneGenerator mode (no MediaProjection), use FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val fgsType = if (sourceMode == AudioSourceMode.PLAYBACK_CAPTURE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            }
            try {
                startForeground(NOTIFICATION_ID, notification, fgsType)
            } catch (e: SecurityException) {
                val msg = "Foreground service start denied: ${e.message}"
                DebugLogger.e(TAG, msg, e)
                _captureError.value = msg
                stopSelf()
                return
            }
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        lockManager.acquireLocks("Host")

        val source: AudioSource = when (sourceMode) {
            AudioSourceMode.PLAYBACK_CAPTURE -> {
                if (resultCode == 0 || resultData == null) {
                    val msg = "MediaProjection permission token missing"
                    DebugLogger.e(TAG, msg)
                    _captureError.value = msg
                    stopHost(clearError = false)
                    return
                }
                val projection = try {
                    val mpManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    mpManager.getMediaProjection(resultCode, resultData)
                } catch (e: Exception) {
                    val msg = "Failed to create MediaProjection: ${e.message}"
                    DebugLogger.e(TAG, msg, e)
                    _captureError.value = msg
                    stopHost(clearError = false)
                    return
                }

                if (projection == null) {
                    val msg = "MediaProjection returned null"
                    DebugLogger.e(TAG, msg)
                    _captureError.value = msg
                    stopHost(clearError = false)
                    return
                }

                projection.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() {
                        DebugLogger.w(TAG, "MediaProjection stopped by the system")
                        _captureError.value = "MediaProjection stopped by the system"
                        mediaProjection = null
                        stopHost(clearError = false)
                    }
                }, Handler(Looper.getMainLooper()))

                mediaProjection = projection
                DebugLogger.i(TAG, "MediaProjection acquired")
                PlaybackCaptureSource(this, projection)
            }
            AudioSourceMode.TONE_GENERATOR -> {
                ToneGeneratorSource()
            }
        }

        val ip = NetworkUtils.getLocalIpv4Address()
        _hostIp.value = ip
        DebugLogger.i(TAG, "Host local IPv4: ${ip ?: "unavailable"}")

        // Start TCP control server FIRST; register NSD ONLY after server is listening!
        controlServer.start(ControlProtocol.DEFAULT_TCP_PORT) { boundPort ->
            DebugLogger.i(TAG, "TCP listening on port $boundPort -> registering NSD now")
            nsdHelper.registerService(port = boundPort)
            updateNotification("Host active (${sourceMode.displayName}) on ${ip ?: "Wi-Fi"}:$boundPort")
        }

        // Start audio capture / tone generation + zero-allocation meter tracking
        statsTracker.startTracking(isPlaybackCaptureMode = sourceMode == AudioSourceMode.PLAYBACK_CAPTURE)
        audioSource = source
        _isRunning.value = true

        source.start(
            onChunk = { pcmBytes, lengthBytes, timestampNanos ->
                // Hot path: zero allocations. Phase 4 will forward chunks to UDP sender here.
                statsTracker.onAudioChunk(pcmBytes, lengthBytes, timestampNanos)
            },
            onError = { errMsg ->
                serviceScope.launch {
                    DebugLogger.e(TAG, "Capture error: $errMsg")
                    _captureError.value = errMsg
                    stopHost(clearError = false)
                }
            }
        )

        DebugLogger.i(TAG, "HostService started (${sourceMode.displayName})")
    }

    private fun stopAudioCaptureOnly() {
        try {
            audioSource?.stop()
        } catch (e: Exception) {
            DebugLogger.e(TAG, "Error stopping AudioSource", e)
        }
        audioSource = null
        statsTracker.stopTracking()
    }

    private fun stopHost(clearError: Boolean) {
        if (!_isRunning.value && mediaProjection == null && audioSource == null) {
            if (clearError) _captureError.value = null
            return
        }
        DebugLogger.i(TAG, "Stopping HostService")
        _isRunning.value = false
        if (clearError) {
            _captureError.value = null
        }

        stopAudioCaptureOnly()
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
        stopHost(clearError = false)
        stateSyncJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }
}
