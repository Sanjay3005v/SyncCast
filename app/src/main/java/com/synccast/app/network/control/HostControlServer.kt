package com.synccast.app.network.control

import android.os.Build
import com.synccast.app.model.ConnectedClient
import com.synccast.app.util.DebugLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * TCP control server running on the Host device.
 * Binds and starts accepting connections BEFORE triggering [onListening] (which registers NSD).
 */
class HostControlServer {

    private val tag = "HostTCP"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val clientSockets = ConcurrentHashMap<String, ClientHandler>()

    private val _listeningPort = MutableStateFlow<Int?>(null)
    val listeningPort: StateFlow<Int?> = _listeningPort.asStateFlow()

    private val _connectedClients = MutableStateFlow<List<ConnectedClient>>(emptyList())
    val connectedClients: StateFlow<List<ConnectedClient>> = _connectedClients.asStateFlow()

    /**
     * Binds the TCP ServerSocket (preferring port 8400, falling back to ephemeral port if busy),
     * starts the accept loop, and invokes [onListening] with the bound port.
     */
    fun start(
        preferredPort: Int = ControlProtocol.DEFAULT_TCP_PORT,
        onListening: (Int) -> Unit
    ) {
        stop()

        scope.launch {
            try {
                val socket = try {
                    ServerSocket().apply {
                        reuseAddress = true
                        bind(InetSocketAddress(preferredPort))
                    }
                } catch (e: Exception) {
                    DebugLogger.w(tag, "Port $preferredPort busy (${e.message}), binding ephemeral port")
                    ServerSocket().apply {
                        reuseAddress = true
                        bind(InetSocketAddress(0))
                    }
                }

                serverSocket = socket
                val port = socket.localPort
                _listeningPort.value = port
                DebugLogger.i(tag, "TCP Server listening on port $port")

                // Start accept loop before notifying caller (so NSD only registers after listening)
                acceptJob = scope.launch {
                    acceptLoop(socket)
                }

                onListening(port)
            } catch (e: Exception) {
                DebugLogger.e(tag, "Failed to start TCP Server", e)
                _listeningPort.value = null
            }
        }
    }

    private suspend fun acceptLoop(server: ServerSocket) {
        while (scope.isActive && !server.isClosed) {
            try {
                val clientSocket = server.accept()
                clientSocket.tcpNoDelay = true
                val remoteIp = clientSocket.inetAddress?.hostAddress ?: "unknown"
                DebugLogger.i(tag, "Accepted TCP client from $remoteIp:${clientSocket.port}")
                val handler = ClientHandler(clientSocket, remoteIp)
                clientSockets[handler.clientId] = handler
                scope.launch { handler.run() }
            } catch (e: Exception) {
                if (!server.isClosed) {
                    DebugLogger.e(tag, "Error in TCP accept loop", e)
                }
                break
            }
        }
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        clientSockets.values.forEach { it.close() }
        clientSockets.clear()
        _connectedClients.value = emptyList()

        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        _listeningPort.value = null
        DebugLogger.i(tag, "TCP Server stopped")
    }

    private fun updateClientList() {
        _connectedClients.value = clientSockets.values.mapNotNull { it.clientInfo }
    }

    private inner class ClientHandler(
        private val socket: Socket,
        private val remoteIp: String
    ) {
        val clientId: String = UUID.randomUUID().toString()
        @Volatile
        var clientInfo: ConnectedClient? = null
        private var writer: BufferedWriter? = null

        fun run() {
            try {
                val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                val out = BufferedWriter(OutputStreamWriter(socket.getOutputStream()))
                writer = out

                while (!socket.isClosed) {
                    val line = reader.readLine() ?: break
                    val parts = line.split("|")
                    when (parts.firstOrNull()) {
                        ControlProtocol.CMD_HELLO -> {
                            val deviceName = parts.getOrNull(1)?.ifBlank { "Client" } ?: "Client"
                            val udpPort = parts.getOrNull(2)?.toIntOrNull() ?: 8402
                            clientInfo = ConnectedClient(
                                id = clientId,
                                deviceName = deviceName,
                                ipAddress = remoteIp,
                                udpPort = udpPort
                            )
                            updateClientList()
                            DebugLogger.i(tag, "Handshake HELLO from '$deviceName' ($remoteIp, udpPort=$udpPort)")

                            val hostName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
                            out.write("${ControlProtocol.CMD_WELCOME}|$hostName|${ControlProtocol.DEFAULT_TARGET_DELAY_MS}\n")
                            out.flush()
                        }
                        ControlProtocol.CMD_PING -> {
                            out.write("${ControlProtocol.CMD_PONG}\n")
                            out.flush()
                        }
                    }
                }
            } catch (e: Exception) {
                if (!socket.isClosed) {
                    DebugLogger.w(tag, "Client $remoteIp disconnected: ${e.message}")
                }
            } finally {
                close()
                clientSockets.remove(clientId)
                updateClientList()
                DebugLogger.i(tag, "Client removed: ${clientInfo?.deviceName ?: remoteIp}")
            }
        }

        fun close() {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }
}
