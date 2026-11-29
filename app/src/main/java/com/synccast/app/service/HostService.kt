package com.synccast.app.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.synccast.app.R
import com.synccast.app.SyncCastApp
import com.synccast.app.ui.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class HostService : Service() {

    companion object {
        const val ACTION_START = "com.synccast.app.ACTION_START_HOST"
        const val ACTION_STOP = "com.synccast.app.ACTION_STOP_HOST"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val NOTIFICATION_ID = 1001

        private val _isRunning = MutableStateFlow(false)
        val isRunning = _isRunning.asStateFlow()
    }

    private val tag = "HostService"
    private val binder = LocalBinder()
    private lateinit var lockManager: LockManager
    private var mediaProjection: MediaProjection? = null

    inner class LocalBinder : Binder() {
        fun getService(): HostService = this@HostService
    }

    override fun onCreate() {
        super.onCreate()
        lockManager = LockManager(this)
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
            ACTION_STOP -> {
                stopHost()
            }
        }
        return START_NOT_STICKY
    }

    private fun startHostForeground(resultCode: Int, resultData: Intent?) {
        val notification = buildNotification("Host service active - Ready to capture and stream")

        // Android 14+ requirement: startForeground with FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        // MUST happen right after user granted permission and BEFORE / alongside getMediaProjection.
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
            val mpManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = mpManager.getMediaProjection(resultCode, resultData)
            mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    Log.i(tag, "MediaProjection stopped by system")
                    mediaProjection = null
                    stopHost()
                }
            }, null)
            Log.d(tag, "MediaProjection acquired successfully")
        }

        _isRunning.value = true
        Log.i(tag, "HostService started")
    }

    fun getMediaProjection(): MediaProjection? = mediaProjection

    private fun stopHost() {
        Log.i(tag, "Stopping HostService")
        try {
            mediaProjection?.stop()
            mediaProjection = null
        } catch (e: Exception) {
            Log.e(tag, "Error stopping MediaProjection", e)
        }

        lockManager.releaseLocks()
        _isRunning.value = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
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
        super.onDestroy()
    }
}
