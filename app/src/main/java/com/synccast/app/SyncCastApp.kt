package com.synccast.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build

class SyncCastApp : Application() {

    companion object {
        const val CHANNEL_HOST_ID = "synccast_host_channel"
        const val CHANNEL_CLIENT_ID = "synccast_client_channel"
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = getSystemService(NotificationManager::class.java)

            val hostChannel = NotificationChannel(
                CHANNEL_HOST_ID,
                "SyncCast Host Streaming",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps the host audio capture and streaming service alive"
                setShowBadge(false)
            }

            val clientChannel = NotificationChannel(
                CHANNEL_CLIENT_ID,
                "SyncCast Client Playback",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps the client audio receiver and playback engine alive"
                setShowBadge(false)
            }

            notificationManager.createNotificationChannel(hostChannel)
            notificationManager.createNotificationChannel(clientChannel)
        }
    }
}
