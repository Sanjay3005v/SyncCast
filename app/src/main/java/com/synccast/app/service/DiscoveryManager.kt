package com.synccast.app.service

import android.content.Context
import com.synccast.app.model.DiscoveredHost
import com.synccast.app.network.nsd.NsdHelper
import com.synccast.app.util.DebugLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Coordinates mDNS/NSD discovery and holds WifiLock + MulticastLock
 * while the Join screen is actively scanning for nearby hosts.
 */
object DiscoveryManager {
    private const val TAG = "DiscoveryMgr"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var lockManager: LockManager? = null
    private var nsdHelper: NsdHelper? = null
    private var observeJob: Job? = null

    private val _isDiscovering = MutableStateFlow(false)
    val isDiscovering: StateFlow<Boolean> = _isDiscovering.asStateFlow()

    private val _discoveredHosts = MutableStateFlow<List<DiscoveredHost>>(emptyList())
    val discoveredHosts: StateFlow<List<DiscoveredHost>> = _discoveredHosts.asStateFlow()

    private val _scanLockStatus = MutableStateFlow(LockStatus())
    val scanLockStatus: StateFlow<LockStatus> = _scanLockStatus.asStateFlow()

    @Synchronized
    fun startScanning(context: Context) {
        val appContext = context.applicationContext
        if (lockManager == null) {
            lockManager = LockManager(appContext)
        }
        if (nsdHelper == null) {
            nsdHelper = NsdHelper(appContext)
        }

        val lm = lockManager!!
        val helper = nsdHelper!!

        // Hold MulticastLock and WifiLock while scanning so mDNS packets aren't dropped
        lm.acquireLocks("ClientScan", acquireWakeLock = false)

        observeJob?.cancel()
        observeJob = scope.launch {
            launch { lm.status.collect { _scanLockStatus.value = it } }
            launch { helper.isDiscovering.collect { _isDiscovering.value = it } }
            launch { helper.discoveredHosts.collect { _discoveredHosts.value = it } }
        }

        DebugLogger.i(TAG, "Starting NSD discovery with MulticastLock & WifiLock held")
        helper.startDiscovery()
    }

    @Synchronized
    fun rescan(context: Context) {
        DebugLogger.i(TAG, "Manual NSD rescan requested")
        stopScanning()
        startScanning(context)
    }

    @Synchronized
    fun stopScanning() {
        nsdHelper?.stopDiscovery()
        lockManager?.releaseLocks("ClientScan")
        observeJob?.cancel()
        observeJob = null
        _isDiscovering.value = false
    }
}
