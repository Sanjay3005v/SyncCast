package com.synccast.app.model

data class DiscoveredHost(
    val serviceName: String,
    val hostAddress: String,
    val port: Int,
    val resolvedAtMs: Long = System.currentTimeMillis()
)

data class ConnectedClient(
    val id: String,
    val deviceName: String,
    val ipAddress: String,
    val udpPort: Int,
    val connectedAtMs: Long = System.currentTimeMillis()
)
