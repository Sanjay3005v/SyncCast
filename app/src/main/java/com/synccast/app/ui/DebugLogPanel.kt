package com.synccast.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.synccast.app.service.LockStatus
import com.synccast.app.util.DebugLogger

@Composable
fun LockAndPermissionBadges(
    lockStatus: LockStatus,
    hasNearbyWifiPermission: Boolean,
    onRequestPermissions: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            StatusChip(label = "WifiLock", active = lockStatus.wifiLockHeld)
            StatusChip(label = "MulticastLock", active = lockStatus.multicastLockHeld)
            StatusChip(label = "NearbyWiFi", active = hasNearbyWifiPermission)
        }
        if (!hasNearbyWifiPermission) {
            Spacer(modifier = Modifier.height(6.dp))
            TextButton(
                onClick = onRequestPermissions,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
            ) {
                Text("Grant NEARBY_WIFI_DEVICES permission", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun StatusChip(label: String, active: Boolean) {
    val bg = if (active) Color(0xFF1B5E20).copy(alpha = 0.2f) else Color(0xFFB71C1C).copy(alpha = 0.15f)
    val fg = if (active) Color(0xFF4CAF50) else Color(0xFFE57373)
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = bg
    ) {
        Text(
            text = "$label: ${if (active) "OK" else "OFF"}",
            color = fg,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
fun DebugLogPanel(modifier: Modifier = Modifier) {
    val allLogs by DebugLogger.logs.collectAsState()
    val last20 = remember(allLogs) { allLogs.takeLast(20) }
    val scrollState = rememberScrollState()

    LaunchedEffect(last20.size) {
        scrollState.animateScrollTo(scrollState.maxValue)
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF121417))
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Debug Logs (last ${last20.size}/20)",
                    color = Color(0xFF90CAF9),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                TextButton(
                    onClick = { DebugLogger.clear() },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.height(24.dp)
                ) {
                    Text("Clear", fontSize = 11.sp, color = Color(0xFFB0BEC5))
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(170.dp)
                    .background(Color(0xFF0A0C0E), RoundedCornerShape(8.dp))
                    .padding(8.dp)
                    .verticalScroll(scrollState)
            ) {
                if (last20.isEmpty()) {
                    Text(
                        text = "No logs yet...",
                        color = Color(0xFF78909C),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp
                    )
                } else {
                    Text(
                        text = last20.joinToString("\n"),
                        color = Color(0xFFE0E0E0),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        lineHeight = 14.sp
                    )
                }
            }
        }
    }
}
