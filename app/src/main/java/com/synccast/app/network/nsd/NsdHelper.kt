package com.synccast.app.network.nsd

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import com.synccast.app.model.DiscoveredHost
import com.synccast.app.util.DebugLogger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.InetAddress
import kotlin.random.Random

/**
 * Wraps Android NsdManager for registering the Host service ("_synccast._tcp.")
 * and discovering/sequentially resolving nearby SyncCast hosts on the Client.
 */
class NsdHelper(context: Context) {

    companion object {
        const val SERVICE_TYPE = "_synccast._tcp."
        private const val TAG = "NSD"
        private const val RESOLVE_TIMEOUT_MS = 6000L
        private const val MAX_ALREADY_ACTIVE_RETRIES = 4
        private const val RETRY_DELAY_MS = 350L

        fun errorCodeToString(errorCode: Int): String = when (errorCode) {
            NsdManager.FAILURE_INTERNAL_ERROR -> "FAILURE_INTERNAL_ERROR($errorCode)"
            NsdManager.FAILURE_ALREADY_ACTIVE -> "FAILURE_ALREADY_ACTIVE($errorCode)"
            NsdManager.FAILURE_MAX_LIMIT -> "FAILURE_MAX_LIMIT($errorCode)"
            NsdManager.FAILURE_BAD_PARAMETERS -> "FAILURE_BAD_PARAMETERS($errorCode)"
            NsdManager.FAILURE_OPERATION_NOT_RUNNING -> "FAILURE_OPERATION_NOT_RUNNING($errorCode)"
            else -> "UNKNOWN_ERROR($errorCode)"
        }

        fun buildUniqueServiceName(): String {
            val cleanModel = Build.MODEL
                .replace(Regex("[^A-Za-z0-9_-]"), "")
                .ifEmpty { "Android" }
                .take(18)
            val suffix = Random.nextInt(1000, 9999)
            return "SyncCast-$cleanModel-$suffix"
        }
    }

    private val nsdManager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // --- Host Registration State ---
    private var registrationListener: NsdManager.RegistrationListener? = null
    private val _registeredServiceName = MutableStateFlow<String?>(null)
    val registeredServiceName: StateFlow<String?> = _registeredServiceName.asStateFlow()

    private val _isRegistered = MutableStateFlow(false)
    val isRegistered: StateFlow<Boolean> = _isRegistered.asStateFlow()

    // --- Client Discovery State ---
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val _isDiscovering = MutableStateFlow(false)
    val isDiscovering: StateFlow<Boolean> = _isDiscovering.asStateFlow()

    private val _discoveredHosts = MutableStateFlow<List<DiscoveredHost>>(emptyList())
    val discoveredHosts: StateFlow<List<DiscoveredHost>> = _discoveredHosts.asStateFlow()

    private var resolveQueueChannel: Channel<NsdServiceInfo>? = null
    private var resolveWorkerJob: Job? = null

    /**
     * Registers the SyncCast host service on NSD.
     * Must ONLY be called AFTER the TCP control server socket is bound and listening!
     */
    @Synchronized
    fun registerService(port: Int, serviceName: String = buildUniqueServiceName()) {
        val manager = nsdManager
        if (manager == null) {
            DebugLogger.e(TAG, "registerService failed: NsdManager is null")
            return
        }

        unregisterService()

        val serviceInfo = NsdServiceInfo().apply {
            this.serviceName = serviceName
            this.serviceType = SERVICE_TYPE
            this.port = port
        }

        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(registeredInfo: NsdServiceInfo) {
                val actualName = registeredInfo.serviceName
                _registeredServiceName.value = actualName
                _isRegistered.value = true
                DebugLogger.i(
                    TAG,
                    "Registration SUCCESS: name='$actualName', type='${registeredInfo.serviceType}', port=$port"
                )
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                _isRegistered.value = false
                _registeredServiceName.value = null
                DebugLogger.e(
                    TAG,
                    "Registration FAILED: name='${serviceInfo.serviceName}', port=$port, error=${errorCodeToString(errorCode)}"
                )
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                _isRegistered.value = false
                _registeredServiceName.value = null
                DebugLogger.i(TAG, "Unregistered service: name='${serviceInfo.serviceName}'")
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                DebugLogger.e(
                    TAG,
                    "Unregistration FAILED: name='${serviceInfo.serviceName}', error=${errorCodeToString(errorCode)}"
                )
            }
        }

        registrationListener = listener
        DebugLogger.i(TAG, "Registering NSD: name='$serviceName', type='$SERVICE_TYPE', port=$port")
        try {
            manager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            registrationListener = null
            _isRegistered.value = false
            DebugLogger.e(TAG, "Exception calling registerService", e)
        }
    }

    @Synchronized
    fun unregisterService() {
        val listener = registrationListener ?: return
        registrationListener = null
        _isRegistered.value = false
        _registeredServiceName.value = null
        try {
            nsdManager?.unregisterService(listener)
            DebugLogger.d(TAG, "Requested NSD unregisterService")
        } catch (e: Exception) {
            DebugLogger.e(TAG, "Exception calling unregisterService", e)
        }
    }

    /**
     * Starts mDNS service discovery for `_synccast._tcp.` and queues found services
     * through a single-file sequential resolver.
     */
    @Synchronized
    fun startDiscovery() {
        val manager = nsdManager
        if (manager == null) {
            DebugLogger.e(TAG, "startDiscovery failed: NsdManager is null")
            return
        }

        stopDiscovery()
        _discoveredHosts.value = emptyList()

        val channel = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        resolveQueueChannel = channel
        resolveWorkerJob = scope.launch {
            processResolveQueue(manager, channel)
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                _isDiscovering.value = true
                DebugLogger.i(TAG, "Discovery STARTED: type='$regType'")
            }

            override fun onDiscoveryStopped(serviceType: String) {
                _isDiscovering.value = false
                DebugLogger.i(TAG, "Discovery STOPPED: type='$serviceType'")
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                _isDiscovering.value = false
                DebugLogger.e(
                    TAG,
                    "onStartDiscoveryFailed: type='$serviceType', error=${errorCodeToString(errorCode)}"
                )
                stopDiscovery()
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                _isDiscovering.value = false
                DebugLogger.e(
                    TAG,
                    "onStopDiscoveryFailed: type='$serviceType', error=${errorCodeToString(errorCode)}"
                )
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                val foundName = serviceInfo.serviceName
                val foundType = serviceInfo.serviceType
                DebugLogger.i(TAG, "onServiceFound: name='$foundName', type='$foundType'")

                // Normalize trailing dot because Android OEMs sometimes omit or include it in callbacks
                val expectedNormalized = SERVICE_TYPE.trimEnd('.')
                val foundNormalized = foundType?.trimEnd('.') ?: ""
                if (foundNormalized != expectedNormalized) {
                    DebugLogger.d(TAG, "Ignoring non-matching service type: '$foundType'")
                    return
                }

                // Enqueue for sequential resolution so we never fire overlapping resolveService calls
                resolveQueueChannel?.trySend(serviceInfo)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val lostName = serviceInfo.serviceName
                DebugLogger.w(TAG, "onServiceLost: name='$lostName', type='${serviceInfo.serviceType}'")
                _discoveredHosts.value = _discoveredHosts.value.filterNot { it.serviceName == lostName }
            }
        }

        discoveryListener = listener
        DebugLogger.i(TAG, "Starting NSD discovery for '$SERVICE_TYPE'...")
        try {
            manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            discoveryListener = null
            _isDiscovering.value = false
            DebugLogger.e(TAG, "Exception calling discoverServices", e)
        }
    }

    @Synchronized
    fun stopDiscovery() {
        val listener = discoveryListener
        discoveryListener = null
        _isDiscovering.value = false

        resolveQueueChannel?.close()
        resolveQueueChannel = null
        resolveWorkerJob?.cancel()
        resolveWorkerJob = null

        if (listener != null) {
            try {
                nsdManager?.stopServiceDiscovery(listener)
                DebugLogger.d(TAG, "Requested NSD stopServiceDiscovery")
            } catch (e: Exception) {
                DebugLogger.e(TAG, "Exception calling stopServiceDiscovery", e)
            }
        }
    }

    private suspend fun processResolveQueue(manager: NsdManager, channel: Channel<NsdServiceInfo>) {
        for (serviceInfo in channel) {
            var attempt = 0
            var done = false
            while (!done && attempt <= MAX_ALREADY_ACTIVE_RETRIES) {
                attempt++
                val outcome = resolveSingleService(manager, serviceInfo, attempt)
                when (outcome) {
                    is ResolveOutcome.Success -> {
                        val resolved = outcome.host
                        val existing = _discoveredHosts.value.filterNot { it.serviceName == resolved.serviceName }
                        _discoveredHosts.value = existing + resolved
                        done = true
                    }
                    is ResolveOutcome.RetryAlreadyActive -> {
                        DebugLogger.w(
                            TAG,
                            "Queueing retry for '${serviceInfo.serviceName}' after FAILURE_ALREADY_ACTIVE (attempt $attempt)"
                        )
                        delay(RETRY_DELAY_MS * attempt)
                    }
                    is ResolveOutcome.Failed -> {
                        done = true
                    }
                }
            }
        }
    }

    private sealed class ResolveOutcome {
        data class Success(val host: DiscoveredHost) : ResolveOutcome()
        object RetryAlreadyActive : ResolveOutcome()
        object Failed : ResolveOutcome()
    }

    private suspend fun resolveSingleService(
        manager: NsdManager,
        serviceInfo: NsdServiceInfo,
        attempt: Int
    ): ResolveOutcome {
        val deferred = CompletableDeferred<ResolveOutcome>()
        DebugLogger.d(TAG, "Resolving '${serviceInfo.serviceName}' (attempt $attempt)...")

        val resolveListener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(failedInfo: NsdServiceInfo, errorCode: Int) {
                DebugLogger.e(
                    TAG,
                    "onResolveFailed: name='${failedInfo.serviceName}', error=${errorCodeToString(errorCode)}"
                )
                if (errorCode == NsdManager.FAILURE_ALREADY_ACTIVE) {
                    deferred.complete(ResolveOutcome.RetryAlreadyActive)
                } else {
                    deferred.complete(ResolveOutcome.Failed)
                }
            }

            override fun onServiceResolved(resolvedInfo: NsdServiceInfo) {
                val ipv4 = extractPreferredIpv4(resolvedInfo)
                val port = resolvedInfo.port
                val name = resolvedInfo.serviceName
                if (ipv4 != null && port > 0) {
                    DebugLogger.i(
                        TAG,
                        "onServiceResolved: name='$name', host=$ipv4, port=$port"
                    )
                    deferred.complete(
                        ResolveOutcome.Success(
                            DiscoveredHost(
                                serviceName = name,
                                hostAddress = ipv4,
                                port = port
                            )
                        )
                    )
                } else {
                    DebugLogger.w(
                        TAG,
                        "onServiceResolved missing valid IP/port: name='$name', ip=$ipv4, port=$port"
                    )
                    deferred.complete(ResolveOutcome.Failed)
                }
            }
        }

        try {
            @Suppress("DEPRECATION")
            manager.resolveService(serviceInfo, resolveListener)
        } catch (e: Exception) {
            DebugLogger.e(TAG, "Exception calling resolveService for '${serviceInfo.serviceName}'", e)
            return ResolveOutcome.Failed
        }

        return withTimeoutOrNull(RESOLVE_TIMEOUT_MS) {
            deferred.await()
        } ?: run {
            DebugLogger.w(TAG, "resolveService TIMED OUT for '${serviceInfo.serviceName}' after ${RESOLVE_TIMEOUT_MS}ms")
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    manager.stopServiceResolution(resolveListener)
                }
            } catch (_: Exception) {
            }
            ResolveOutcome.Failed
        }
    }

    private fun extractPreferredIpv4(info: NsdServiceInfo): String? {
        val addresses: List<InetAddress> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            info.hostAddresses
        } else {
            @Suppress("DEPRECATION")
            listOfNotNull(info.host)
        }

        val preferred = addresses.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
            ?: addresses.firstOrNull { !it.isLoopbackAddress }
            ?: @Suppress("DEPRECATION") info.host

        return preferred?.hostAddress?.substringBefore('%')
    }
}
