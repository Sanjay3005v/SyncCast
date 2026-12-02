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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.synccast.app.network.NetworkUtils
import com.synccast.app.network.control.ClientConnectionState
import com.synccast.app.network.control.ControlProtocol
import com.synccast.app.service.ClientService
import com.synccast.app.service.DiscoveryManager
import com.synccast.app.service.LockStatus

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JoinScreen(
    isConnected: Boolean,
    hasNearbyWifiPermission: Boolean,
    onRequestPermissions: () -> Unit,
    onBack: () -> Unit,
    onConnectToHost: (hostIp: String, port: Int) -> Unit,
    onDisconnect: () -> Unit
) {
    val context = LocalContext.current
    var manualIp by remember { mutableStateOf("") }
    var ipError by remember { mutableStateOf<String?>(null) }

    val isDiscovering by DiscoveryManager.isDiscovering.collectAsState()
    val discoveredHosts by DiscoveryManager.discoveredHosts.collectAsState()
    val scanLockStatus by DiscoveryManager.scanLockStatus.collectAsState()

    val connectionState by ClientService.connectionState.collectAsState()
    val serviceLockStatus by ClientService.lockStatus.collectAsState()

    val combinedLocks = LockStatus(
        wakeLockHeld = scanLockStatus.wakeLockHeld || serviceLockStatus.wakeLockHeld,
        wifiLockHeld = scanLockStatus.wifiLockHeld || serviceLockStatus.wifiLockHeld,
        multicastLockHeld = scanLockStatus.multicastLockHeld || serviceLockStatus.multicastLockHeld
    )

    // Start mDNS discovery (with WifiLock + MulticastLock) while on JoinScreen
    DisposableEffect(Unit) {
        DiscoveryManager.startScanning(context)
        onDispose {
            DiscoveryManager.stopScanning()
        }
    }

    val activeConnection = isConnected ||
        connectionState is ClientConnectionState.Connecting ||
        connectionState is ClientConnectionState.Connected

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Join Host") },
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
            // Connection Status Card
            val (statusTitle, statusSubtitle, cardColor) = when (val state = connectionState) {
                is ClientConnectionState.Connected -> Triple(
                    "Status: CONNECTED",
                    "Host: ${state.hostName} (${state.hostIp}:${state.port}) • Delay ${state.targetDelayMs}ms",
                    MaterialTheme.colorScheme.primaryContainer
                )
                is ClientConnectionState.Connecting -> Triple(
                    "Status: CONNECTING...",
                    "Opening TCP handshake to ${state.hostIp}:${state.port}",
                    MaterialTheme.colorScheme.secondaryContainer
                )
                is ClientConnectionState.Error -> Triple(
                    "Status: CONNECTION FAILED",
                    state.message,
                    MaterialTheme.colorScheme.errorContainer
                )
                ClientConnectionState.Disconnected -> Triple(
                    if (isConnected) "Status: SERVICE ACTIVE" else "Status: DISCONNECTED",
                    "Tap a discovered host below or enter host IP manually",
                    MaterialTheme.colorScheme.surfaceVariant
                )
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = cardColor)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = statusTitle,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = statusSubtitle,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            LockAndPermissionBadges(
                lockStatus = combinedLocks,
                hasNearbyWifiPermission = hasNearbyWifiPermission,
                onRequestPermissions = onRequestPermissions
            )

            Spacer(modifier = Modifier.height(16.dp))

            // Manual IP fallback
            OutlinedTextField(
                value = manualIp,
                onValueChange = {
                    manualIp = it
                    ipError = null
                },
                label = { Text("Manual Host IP (Fallback)") },
                placeholder = { Text("e.g. 192.168.1.100 or 192.168.1.100:8400") },
                singleLine = true,
                isError = ipError != null,
                supportingText = ipError?.let { msg -> { Text(msg) } },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            )

            Spacer(modifier = Modifier.height(10.dp))

            Button(
                onClick = {
                    if (activeConnection) {
                        onDisconnect()
                    } else {
                        val parsed = NetworkUtils.parseHostAndPort(
                            manualIp,
                            ControlProtocol.DEFAULT_TCP_PORT
                        )
                        if (parsed == null) {
                            ipError = "Enter a valid IP (e.g. 192.168.1.100) or tap a host below"
                        } else {
                            onConnectToHost(parsed.first, parsed.second)
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (activeConnection) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                ),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(
                    imageVector = if (activeConnection) Icons.Default.Stop else Icons.Default.PlayArrow,
                    contentDescription = null
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (activeConnection) "Disconnect" else "Connect via Manual IP",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

            // Discovered Hosts Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Discovered Hosts (${discoveredHosts.size})",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp
                    )
                    Text(
                        text = if (isDiscovering) "Scanning _synccast._tcp. ..." else "Discovery paused",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(
                    onClick = { DiscoveryManager.rescan(context) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Rescan", fontSize = 12.sp)
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (discoveredHosts.isEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                ) {
                    Text(
                        text = if (isDiscovering) {
                            "Scanning for _synccast._tcp. services on Wi-Fi..."
                        } else {
                            "No hosts found. Tap Rescan or enter host IP manually."
                        },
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
                    discoveredHosts.forEach { host ->
                        ElevatedCard(
                            onClick = {
                                manualIp = "${host.hostAddress}:${host.port}"
                                ipError = null
                                onConnectToHost(host.hostAddress, host.port)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = host.serviceName,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 15.sp
                                    )
                                    Text(
                                        text = "${host.hostAddress}:${host.port}",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    text = "JOIN",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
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
