package com.synccast.app.network

import java.net.Inet4Address
import java.net.NetworkInterface

object NetworkUtils {

    /**
     * Returns the primary local IPv4 address for Wi-Fi or hotspot interfaces,
     * falling back to any non-loopback IPv4 site-local address.
     */
    fun getLocalIpv4Address(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            val candidates = mutableListOf<Pair<Int, String>>()

            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase()
                val priority = when {
                    name.startsWith("wlan") -> 0
                    name.startsWith("ap") || name.startsWith("swlan") -> 1
                    name.startsWith("eth") -> 2
                    name.startsWith("rmnet") || name.startsWith("ccmni") -> 10 // cellular last
                    else -> 5
                }
                for (addr in iface.inetAddresses) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        val hostAddr = addr.hostAddress ?: continue
                        candidates.add(priority to hostAddr)
                    }
                }
            }
            candidates.minByOrNull { it.first }?.second
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Parses a user-entered "ip" or "ip:port" string, returning null if invalid.
     */
    fun parseHostAndPort(input: String, defaultPort: Int): Pair<String, Int>? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        val parts = trimmed.split(":")
        return when (parts.size) {
            1 -> parts[0].trim().takeIf { it.isNotEmpty() }?.let { it to defaultPort }
            2 -> {
                val host = parts[0].trim()
                val port = parts[1].trim().toIntOrNull()
                if (host.isNotEmpty() && port != null && port in 1..65535) {
                    host to port
                } else {
                    null
                }
            }
            else -> null
        }
    }
}
