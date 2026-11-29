package com.synccast.app.service

import android.content.Context
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.util.Log

/**
 * Manages WakeLock, WifiLock (high performance / low latency), and MulticastLock
 * to ensure that Android does not throttle Wi-Fi packets, sleep CPUs, or filter UDP multicast/unicast.
 */
class LockManager(private val context: Context) {

    private val tag = "LockManager"

    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    @Synchronized
    fun acquireLocks(tagSuffix: String) {
        // 1. Partial WakeLock: CPU stays awake
        if (wakeLock == null) {
            wakeLock = powerManager?.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "SyncCast:$tagSuffix:CpuWakeLock"
            )?.apply {
                setReferenceCounted(false)
                acquire(12 * 60 * 60 * 1000L) // 12 hours safety max
                Log.d(tag, "Acquired WakeLock for $tagSuffix")
            }
        }

        // 2. High-Performance WifiLock (WIFI_MODE_FULL_LOW_LATENCY on Android 10+ / API 29+)
        if (wifiLock == null && wifiManager != null) {
            val mode = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wifiManager.createWifiLock(mode, "SyncCast:$tagSuffix:WifiLock").apply {
                setReferenceCounted(false)
                acquire()
                Log.d(tag, "Acquired Low-Latency WifiLock for $tagSuffix")
            }
        }

        // 3. MulticastLock (allows discovery packets and prevents dropping of local UDP)
        if (multicastLock == null && wifiManager != null) {
            multicastLock = wifiManager.createMulticastLock("SyncCast:$tagSuffix:MulticastLock").apply {
                setReferenceCounted(false)
                acquire()
                Log.d(tag, "Acquired MulticastLock for $tagSuffix")
            }
        }
    }

    @Synchronized
    fun releaseLocks() {
        try {
            wakeLock?.let {
                if (it.isHeld) it.release()
                Log.d(tag, "Released WakeLock")
            }
            wifiLock?.let {
                if (it.isHeld) it.release()
                Log.d(tag, "Released WifiLock")
            }
            multicastLock?.let {
                if (it.isHeld) it.release()
                Log.d(tag, "Released MulticastLock")
            }
        } catch (e: Exception) {
            Log.e(tag, "Error releasing locks", e)
        } finally {
            wakeLock = null
            wifiLock = null
            multicastLock = null
        }
    }
}
