package com.synccast.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import com.synccast.app.service.ClientService
import com.synccast.app.service.HostService

class MainActivity : ComponentActivity() {

    private lateinit var mediaProjectionManager: MediaProjectionManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mediaProjectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

        requestBatteryOptimizationExemption()

        setContent {
            MaterialTheme {
                var currentScreen by remember { mutableStateOf<Screen>(Screen.Home) }
                val isHostRunning by HostService.isRunning.collectAsState()
                val isClientRunning by ClientService.isRunning.collectAsState()

                // MediaProjection permission launcher
                val mediaProjectionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartActivityForResult()
                ) { result ->
                    if (result.resultCode == RESULT_OK && result.data != null) {
                        // Crucial: Start MediaProjection Foreground service right after permission granted
                        val startIntent = Intent(this, HostService::class.java).apply {
                            action = HostService.ACTION_START
                            putExtra(HostService.EXTRA_RESULT_CODE, result.resultCode)
                            putExtra(HostService.EXTRA_RESULT_DATA, result.data)
                        }
                        ContextCompat.startForegroundService(this, startIntent)
                    } else {
                        Toast.makeText(this, "Screen capture permission denied", Toast.LENGTH_SHORT).show()
                    }
                }

                // General permission launcher
                val permissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) { permissions ->
                    val allGranted = permissions.entries.all { it.value }
                    if (!allGranted) {
                        Toast.makeText(this, "Some required permissions were not granted", Toast.LENGTH_SHORT).show()
                    }
                }

                LaunchedEffect(Unit) {
                    checkAndRequestPermissions(permissionLauncher)
                }

                when (currentScreen) {
                    is Screen.Home -> {
                        HomeScreen(
                            onSelectHost = { currentScreen = Screen.Host },
                            onSelectJoin = { currentScreen = Screen.Join }
                        )
                    }
                    is Screen.Host -> {
                        HostScreen(
                            isStreaming = isHostRunning,
                            onBack = { currentScreen = Screen.Home },
                            onStartStream = {
                                // Request MediaProjection capture permission
                                mediaProjectionLauncher.launch(mediaProjectionManager.createScreenCaptureIntent())
                            },
                            onStopStream = {
                                val stopIntent = Intent(this, HostService::class.java).apply {
                                    action = HostService.ACTION_STOP
                                }
                                startService(stopIntent)
                            }
                        )
                    }
                    is Screen.Join -> {
                        JoinScreen(
                            isConnected = isClientRunning,
                            onBack = { currentScreen = Screen.Home },
                            onConnectToggle = {
                                if (isClientRunning) {
                                    val stopIntent = Intent(this, ClientService::class.java).apply {
                                        action = ClientService.ACTION_STOP
                                    }
                                    startService(stopIntent)
                                } else {
                                    val startIntent = Intent(this, ClientService::class.java).apply {
                                        action = ClientService.ACTION_START
                                    }
                                    ContextCompat.startForegroundService(this, startIntent)
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    private fun checkAndRequestPermissions(launcher: androidx.activity.result.ActivityResultLauncher<Array<String>>) {
        val permissions = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.MODIFY_AUDIO_SETTINGS
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
            permissions.add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }

        val missing = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missing.isNotEmpty()) {
            launcher.launch(missing.toTypedArray())
        }
    }

    private fun requestBatteryOptimizationExemption() {
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (powerManager != null && !powerManager.isIgnoringBatteryOptimizations(packageName)) {
            try {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            } catch (e: Exception) {
                // Fallback to general battery settings
                val fallbackIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                startActivity(fallbackIntent)
            }
        }
    }
}
