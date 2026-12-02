package com.synccast.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.synccast.app.network.NetworkUtils
import com.synccast.app.network.control.ControlProtocol
import com.synccast.app.service.HostService

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostScreen(
    isStreaming: Boolean,
    hasNearbyWifiPermission: Boolean,
    onRequestPermissions: () -> Unit,
    onBack: () -> Unit,
    onStartStream: () -> Unit,
    onStopStream: () -> Unit
) {
    val serviceHostIp by HostService.hostIp.collectAsState()
    val listeningPort by HostService.listeningPort.collectAsState()
    val registeredServiceName by HostService.registeredServiceName.collectAsState()
    val isNsdRegistered by HostService.isNsdRegistered.collectAsState()
    val connectedClients by HostService.connectedClients.collectAsState()
    val lockStatus by HostService.lockStatus.collectAsState()

    var detectedLocalIp by remember { mutableStateOf(NetworkUtils.getLocalIpv4Address()) }
    val displayIp = serviceHostIp ?: detectedLocalIp
    val displayPort = listeningPort ?: ControlProtocol.DEFAULT_TCP_PORT

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Host Streaming") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Service Status & Host IP Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (isStreaming) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (isStreaming) "Status: ACTIVE" else "Status: STOPPED",
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp
                            )
                            Text(
                                text = when {
                                    isStreaming && isNsdRegistered -> "NSD Registered: $registeredServiceName"
                                    isStreaming -> "TCP listening; registering NSD..."
                                    else -> "Tap start to begin capturing"
                                },
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { detectedLocalIp = NetworkUtils.getLocalIpv4Address() }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh IP")
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                    Text(
                        text = if (displayIp != null) {
                            "Host IP: $displayIp:$displayPort"
                        } else {
                            "Host IP: Not connected to Wi-Fi"
                        },
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Clients can auto-discover via mDNS or enter this IP manually.",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            LockAndPermissionBadges(
                lockStatus = lockStatus,
                hasNearbyWifiPermission = hasNearbyWifiPermission,
                onRequestPermissions = onRequestPermissions
            )

            Spacer(modifier = Modifier.height(14.dp))

            // Start / Stop Button
            Button(
                onClick = { if (isStreaming) onStopStream() else onStartStream() },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isStreaming) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                ),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(
                    imageVector = if (isStreaming) Icons.Default.Stop else Icons.Default.PlayArrow,
                    contentDescription = null
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isStreaming) "Stop Streaming" else "Start Capture & Stream",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

            Text(
                text = "Connected Clients (${connectedClients.size})",
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
                modifier = Modifier.align(Alignment.Start)
            )

            Spacer(modifier = Modifier.height(8.dp))

            if (connectedClients.isEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                ) {
                    Text(
                        text = if (isStreaming) "Waiting for clients to join..." else "Start streaming to accept clients",
                        color = MaterialTheme.colorScheme.outline,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    connectedClients.forEach { client ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text(client.deviceName, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                    Text(
                                        "${client.ipAddress} (UDP ${client.udpPort})",
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    "CONNECTED",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            DebugLogPanel()
        }
    }
}
