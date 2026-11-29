package com.synccast.app.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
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

class ClientService : Service() {

    companion object {
        const val ACTION_START = "com.synccast.app.ACTION_START_CLIENT"
        const val ACTION_STOP = "com.synccast.app.ACTION_STOP_CLIENT"
        const val NOTIFICATION_ID = 1002

        private val _isRunning = MutableStateFlow(false)
        val isRunning = _isRunning.asStateFlow()
    }

    private val tag = "ClientService"
    private val binder = LocalBinder()
    private lateinit var lockManager: LockManager

    inner class LocalBinder : Binder() {
        fun getService(): ClientService = this@ClientService
    }

    override fun onCreate() {
        super.onCreate()
        lockManager = LockManager(this)
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startClientForeground()
            ACTION_STOP -> stopClient()
        }
        return START_NOT_STICKY
    }

    private fun startClientForeground() {
        val notification = buildNotification("Client connected - Synchronized playback active")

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
        Log.i(tag, "ClientService started")
    }

    private fun stopClient() {
        Log.i(tag, "Stopping ClientService")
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
        super.onDestroy()
    }
}
