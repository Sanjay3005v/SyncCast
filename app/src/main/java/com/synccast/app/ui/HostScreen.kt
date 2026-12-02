package com.synccast.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.synccast.app.capture.AudioSourceMode
import com.synccast.app.capture.CaptureMetrics
import com.synccast.app.network.NetworkUtils
import com.synccast.app.network.control.ControlProtocol
import com.synccast.app.service.HostService
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostScreen(
    isStreaming: Boolean,
    selectedSourceMode: AudioSourceMode,
    onSelectSourceMode: (AudioSourceMode) -> Unit,
    hasNearbyWifiPermission: Boolean,
    onRequestPermissions: () -> Unit,
    onBack: () -> Unit,
    onStartStream: (AudioSourceMode) -> Unit,
    onStopStream: () -> Unit
) {
    val serviceHostIp by HostService.hostIp.collectAsState()
    val listeningPort by HostService.listeningPort.collectAsState()
    val registeredServiceName by HostService.registeredServiceName.collectAsState()
    val isNsdRegistered by HostService.isNsdRegistered.collectAsState()
    val connectedClients by HostService.connectedClients.collectAsState()
    val lockStatus by HostService.lockStatus.collectAsState()
    val activeSourceMode by HostService.activeSourceMode.collectAsState()
    val captureMetrics by HostService.captureMetrics.collectAsState()
    val captureError by HostService.captureError.collectAsState()

    var detectedLocalIp by remember { mutableStateOf(NetworkUtils.getLocalIpv4Address()) }
    val displayIp = serviceHostIp ?: detectedLocalIp
    val displayPort = listeningPort ?: ControlProtocol.DEFAULT_TCP_PORT
    val displayedMode = if (isStreaming) activeSourceMode else selectedSourceMode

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
                                text = if (isStreaming) "Status: ACTIVE (${displayedMode.displayName})" else "Status: STOPPED",
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp
                            )
                            Text(
                                text = when {
                                    isStreaming && isNsdRegistered -> "NSD Registered: $registeredServiceName"
                                    isStreaming -> "TCP listening; registering NSD..."
                                    else -> "Select audio source and tap start"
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
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            LockAndPermissionBadges(
                lockStatus = lockStatus,
                hasNearbyWifiPermission = hasNearbyWifiPermission,
                onRequestPermissions = onRequestPermissions
            )

            // Error Banner (permission denied, MediaProjection stopped, AudioRecord init failure)
            if (captureError != null) {
                Spacer(modifier = Modifier.height(10.dp))
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = captureError ?: "",
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { HostService.reportError(null) }) {
                            Text("Dismiss")
                        }
                    }
                }
            }

            // Silence / Capture-Blocked Warning Banner
            if (isStreaming && captureMetrics.captureBlockedWarning) {
                Spacer(modifier = Modifier.height(10.dp))
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF3E0))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = Color(0xFFE65100)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "The source app may block audio capture.",
                                color = Color(0xFFBF360C),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Try Test Tone mode to verify the audio pipeline.",
                                color = Color(0xFF5D4037),
                                fontSize = 11.sp
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Audio Source Selector
            Text(
                text = "Audio Source",
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                modifier = Modifier.align(Alignment.Start)
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SourceOptionButton(
                    label = "Capture",
                    selected = displayedMode == AudioSourceMode.PLAYBACK_CAPTURE,
                    enabled = !isStreaming,
                    onClick = { onSelectSourceMode(AudioSourceMode.PLAYBACK_CAPTURE) },
                    modifier = Modifier.weight(1f)
                )
                SourceOptionButton(
                    label = "Test Tone",
                    selected = displayedMode == AudioSourceMode.TONE_GENERATOR,
                    enabled = !isStreaming,
                    onClick = { onSelectSourceMode(AudioSourceMode.TONE_GENERATOR) },
                    modifier = Modifier.weight(1f)
                )
            }
            if (isStreaming) {
                Text(
                    text = "Stop streaming to switch audio source.",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .align(Alignment.Start)
                        .padding(top = 4.dp)
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Start / Stop Button
            Button(
                onClick = {
                    if (isStreaming) onStopStream() else onStartStream(selectedSourceMode)
                },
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
                    text = if (isStreaming) "Stop Streaming" else "Start ${selectedSourceMode.displayName}",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Live Audio Level Meter & Chunks/s Debug Card
            AudioLevelMeterCard(
                isStreaming = isStreaming,
                metrics = captureMetrics
            )

            Spacer(modifier = Modifier.height(16.dp))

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

@Composable
private fun SourceOptionButton(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (selected) {
        Button(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier.height(42.dp),
            shape = RoundedCornerShape(10.dp)
        ) {
            Text(label, fontWeight = FontWeight.SemiBold)
        }
    } else {
        OutlinedButton(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier.height(42.dp),
            shape = RoundedCornerShape(10.dp)
        ) {
            Text(label)
        }
    }
}

@Composable
private fun AudioLevelMeterCard(
    isStreaming: Boolean,
    metrics: CaptureMetrics
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Audio Capture Debug (48kHz Stereo 5ms)",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp
                )
                Text(
                    text = String.format(Locale.US, "%.1f chunks/s", metrics.chunksPerSecond),
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = if (isStreaming && metrics.chunksPerSecond in 185.0..215.0) {
                        Color(0xFF4CAF50)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            ChannelMeterRow(
                channelLabel = "L",
                peak = metrics.peakLeft,
                rms = metrics.rmsLeft
            )

            Spacer(modifier = Modifier.height(8.dp))

            ChannelMeterRow(
                channelLabel = "R",
                peak = metrics.peakRight,
                rms = metrics.rmsRight
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "Total chunks: ${metrics.totalChunks}  •  Signal: ${if (metrics.isSilent) "SILENT" else "ACTIVE"}",
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ChannelMeterRow(
    channelLabel: String,
    peak: Float,
    rms: Float
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = channelLabel,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                modifier = Modifier.width(18.dp)
            )
            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .height(14.dp)
            ) {
                val corner = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                // Track background
                drawRoundRect(
                    color = Color(0xFF263238),
                    cornerRadius = corner
                )
                // Peak bar (translucent highlight up to peak)
                val peakWidth = size.width * peak.coerceIn(0f, 1f)
                if (peakWidth > 0f) {
                    val peakColor = when {
                        peak > 0.9f -> Color(0xFFE53935)
                        peak > 0.7f -> Color(0xFFFFB300)
                        else -> Color(0xFF66BB6A)
                    }
                    drawRoundRect(
                        color = peakColor.copy(alpha = 0.45f),
                        size = Size(peakWidth, size.height),
                        cornerRadius = corner
                    )
                    // Sharp peak indicator line
                    val lineX = (peakWidth - 2.dp.toPx()).coerceAtLeast(0f)
                    drawRect(
                        color = peakColor,
                        topLeft = Offset(lineX, 0f),
                        size = Size(2.dp.toPx(), size.height)
                    )
                }
                // RMS solid inner bar
                val rmsWidth = size.width * rms.coerceIn(0f, 1f)
                if (rmsWidth > 0f) {
                    drawRoundRect(
                        color = Color(0xFF4CAF50),
                        size = Size(rmsWidth, size.height),
                        cornerRadius = corner
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = String.format(Locale.US, "P:%.2f R:%.2f", peak, rms),
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
