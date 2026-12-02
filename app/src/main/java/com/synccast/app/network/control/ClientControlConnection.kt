package com.synccast.app.network.control

import android.os.Build
import com.synccast.app.util.DebugLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket

sealed class ClientConnectionState {
    object Disconnected : ClientConnectionState()
    data class Connecting(val hostIp: String, val port: Int) : ClientConnectionState()
    data class Connected(val hostName: String, val hostIp: String, val port: Int, val targetDelayMs: Int) : ClientConnectionState()
    data class Error(val message: String) : ClientConnectionState()
}

/**
 * Manages the TCP control connection from a Client device to the Host.
 */
class ClientControlConnection {

    private val tag = "ClientTCP"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var connectionJob: Job? = null
    private var socket: Socket? = null

    private val _state = MutableStateFlow<ClientConnectionState>(ClientConnectionState.Disconnected)
    val state: StateFlow<ClientConnectionState> = _state.asStateFlow()

    fun connect(hostIp: String, port: Int = ControlProtocol.DEFAULT_TCP_PORT, localUdpPort: Int = 8402) {
        disconnect()

        _state.value = ClientConnectionState.Connecting(hostIp, port)
        DebugLogger.i(tag, "Connecting TCP to $hostIp:$port...")

        connectionJob = scope.launch {
            var currentSocket: Socket? = null
            try {
                currentSocket = Socket().apply {
                    tcpNoDelay = true
                    connect(InetSocketAddress(hostIp, port), 5000)
                }
                socket = currentSocket

                val out = BufferedWriter(OutputStreamWriter(currentSocket.getOutputStream()))
                val reader = BufferedReader(InputStreamReader(currentSocket.getInputStream()))

                val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim().replace("|", "")
                out.write("${ControlProtocol.CMD_HELLO}|$deviceName|$localUdpPort\n")
                out.flush()
                DebugLogger.d(tag, "Sent HELLO as '$deviceName'")

                // Wait for WELCOME response (with read timeout for handshake)
                currentSocket.soTimeout = 5000
                val welcomeLine = reader.readLine()
                    ?: throw IllegalStateException("Host closed connection during handshake")
                currentSocket.soTimeout = 0 // clear timeout for ongoing stream

                val parts = welcomeLine.split("|")
                if (parts.firstOrNull() != ControlProtocol.CMD_WELCOME) {
                    throw IllegalStateException("Unexpected handshake response: $welcomeLine")
                }

                val hostName = parts.getOrNull(1)?.ifBlank { hostIp } ?: hostIp
                val targetDelay = parts.getOrNull(2)?.toIntOrNull() ?: ControlProtocol.DEFAULT_TARGET_DELAY_MS

                _state.value = ClientConnectionState.Connected(hostName, hostIp, port, targetDelay)
                DebugLogger.i(tag, "CONNECTED to '$hostName' ($hostIp:$port), targetDelay=${targetDelay}ms")

                // Keepalive writer coroutine
                val keepaliveJob = launch {
                    while (isActive && !currentSocket.isClosed) {
                        delay(5000)
                        try {
                            synchronized(out) {
                                out.write("${ControlProtocol.CMD_PING}\n")
                                out.flush()
                            }
                        } catch (_: Exception) {
                            break
                        }
                    }
                }

                try {
                    while (isActive && !currentSocket.isClosed) {
                        val line = reader.readLine() ?: break
                        // Handle future control messages (DELAY updates, START/STOP, etc.)
                        val msgParts = line.split("|")
                        if (msgParts.firstOrNull() == ControlProtocol.CMD_TARGET_DELAY) {
                            val newDelay = msgParts.getOrNull(1)?.toIntOrNull()
                            if (newDelay != null) {
                                val current = _state.value
                                if (current is ClientConnectionState.Connected) {
                                    _state.value = current.copy(targetDelayMs = newDelay)
                                }
                            }
                        }
                    }
                } finally {
                    keepaliveJob.cancel()
                }

                if (isActive) {
                    DebugLogger.w(tag, "Host closed TCP connection")
                    _state.value = ClientConnectionState.Disconnected
                }
            } catch (e: Exception) {
                if (isActive) {
                    val msg = e.message ?: e.javaClass.simpleName
                    DebugLogger.e(tag, "TCP connection failed to $hostIp:$port", e)
                    _state.value = ClientConnectionState.Error(msg)
                }
            } finally {
                try {
                    currentSocket?.close()
                } catch (_: Exception) {
                }
                if (socket == currentSocket) {
                    socket = null
                }
            }
        }
    }

    fun disconnect() {
        connectionJob?.cancel()
        connectionJob = null
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
        if (_state.value !is ClientConnectionState.Disconnected) {
            DebugLogger.i(tag, "Disconnected TCP client")
        }
        _state.value = ClientConnectionState.Disconnected
    }
}
