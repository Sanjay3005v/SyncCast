package com.synccast.app.service

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import com.synccast.app.util.DebugLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class LockStatus(
    val wakeLockHeld: Boolean = false,
    val wifiLockHeld: Boolean = false,
    val multicastLockHeld: Boolean = false
)

/**
 * Manages WakeLock, WifiLock (high performance / low latency), and MulticastLock
 * to ensure that Android does not throttle Wi-Fi packets, sleep CPUs, or filter mDNS/UDP.
 */
class LockManager(context: Context) {

    private val tag = "Lock"

    private val powerManager = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    private val _status = MutableStateFlow(LockStatus())
    val status: StateFlow<LockStatus> = _status.asStateFlow()

    @Synchronized
    fun acquireLocks(tagSuffix: String, acquireWakeLock: Boolean = true) {
        if (acquireWakeLock && wakeLock == null) {
            try {
                wakeLock = powerManager?.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "SyncCast:$tagSuffix:CpuWakeLock"
                )?.apply {
                    setReferenceCounted(false)
                    acquire(12 * 60 * 60 * 1000L) // 12 hours safety max
                    DebugLogger.d(tag, "WakeLock acquired ($tagSuffix): isHeld=$isHeld")
                }
            } catch (e: Exception) {
                DebugLogger.e(tag, "Failed to acquire WakeLock ($tagSuffix)", e)
            }
        }

        if (wifiLock == null && wifiManager != null) {
            try {
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wifiManager.createWifiLock(mode, "SyncCast:$tagSuffix:WifiLock").apply {
                    setReferenceCounted(false)
                    acquire()
                    DebugLogger.d(tag, "WifiLock acquired ($tagSuffix, mode=$mode): isHeld=$isHeld")
                }
            } catch (e: Exception) {
                DebugLogger.e(tag, "Failed to acquire WifiLock ($tagSuffix)", e)
            }
        } else if (wifiManager == null) {
            DebugLogger.w(tag, "WifiManager unavailable ($tagSuffix)")
        }

        if (multicastLock == null && wifiManager != null) {
            try {
                multicastLock = wifiManager.createMulticastLock("SyncCast:$tagSuffix:MulticastLock").apply {
                    setReferenceCounted(false)
                    acquire()
                    DebugLogger.d(tag, "MulticastLock acquired ($tagSuffix): isHeld=$isHeld")
                }
            } catch (e: Exception) {
                DebugLogger.e(tag, "Failed to acquire MulticastLock ($tagSuffix)", e)
            }
        }

        publishStatus()
    }

    @Synchronized
    fun releaseLocks(tagSuffix: String = "") {
        try {
            wakeLock?.let {
                if (it.isHeld) it.release()
                DebugLogger.d(tag, "Released WakeLock $tagSuffix")
            }
            wifiLock?.let {
                if (it.isHeld) it.release()
                DebugLogger.d(tag, "Released WifiLock $tagSuffix")
            }
            multicastLock?.let {
                if (it.isHeld) it.release()
                DebugLogger.d(tag, "Released MulticastLock $tagSuffix")
            }
        } catch (e: Exception) {
            DebugLogger.e(tag, "Error releasing locks $tagSuffix", e)
        } finally {
            wakeLock = null
            wifiLock = null
            multicastLock = null
            publishStatus()
        }
    }

    private fun publishStatus() {
        _status.value = LockStatus(
            wakeLockHeld = wakeLock?.isHeld == true,
            wifiLockHeld = wifiLock?.isHeld == true,
            multicastLockHeld = multicastLock?.isHeld == true
        )
    }
}
