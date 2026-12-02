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
import com.synccast.app.capture.AudioSourceMode
import com.synccast.app.service.ClientService
import com.synccast.app.service.HostService
import com.synccast.app.util.DebugLogger

class MainActivity : ComponentActivity() {

    private val tag = "MainActivity"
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
                var selectedSourceMode by remember { mutableStateOf(AudioSourceMode.PLAYBACK_CAPTURE) }

                var hasNearbyWifiPermission by remember {
                    mutableStateOf(checkNearbyWifiPermission())
                }

                // MediaProjection permission launcher (Android 14+: start FGS only after granted)
                val mediaProjectionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartActivityForResult()
                ) { result ->
                    if (result.resultCode == RESULT_OK && result.data != null) {
                        DebugLogger.i(tag, "MediaProjection permission granted -> starting HostService")
                        val startIntent = Intent(this, HostService::class.java).apply {
                            action = HostService.ACTION_START
                            putExtra(HostService.EXTRA_SOURCE_MODE, AudioSourceMode.PLAYBACK_CAPTURE.name)
                            putExtra(HostService.EXTRA_RESULT_CODE, result.resultCode)
                            putExtra(HostService.EXTRA_RESULT_DATA, result.data)
                        }
                        ContextCompat.startForegroundService(this, startIntent)
                    } else {
                        val msg = "Screen capture permission denied"
                        DebugLogger.w(tag, msg)
                        HostService.reportError(msg)
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    }
                }

                // General permission launcher
                val permissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) { permissions ->
                    permissions.forEach { (perm, granted) ->
                        DebugLogger.i(tag, "Permission ${perm.substringAfterLast('.')}: $granted")
                    }
                    hasNearbyWifiPermission = checkNearbyWifiPermission()
                    if (!permissions.entries.all { it.value }) {
                        Toast.makeText(this, "Some required permissions were not granted", Toast.LENGTH_SHORT).show()
                    }
                }

                LaunchedEffect(Unit) {
                    logPermissionSummary()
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
                            selectedSourceMode = selectedSourceMode,
                            onSelectSourceMode = { selectedSourceMode = it },
                            hasNearbyWifiPermission = hasNearbyWifiPermission,
                            onRequestPermissions = { checkAndRequestPermissions(permissionLauncher) },
                            onBack = { currentScreen = Screen.Home },
                            onStartStream = { mode ->
                                HostService.reportError(null)
                                when (mode) {
                                    AudioSourceMode.PLAYBACK_CAPTURE -> {
                                        if (!checkRecordAudioPermission()) {
                                            val msg = "RECORD_AUDIO permission required for audio capture"
                                            DebugLogger.w(tag, msg)
                                            HostService.reportError(msg)
                                            checkAndRequestPermissions(permissionLauncher)
                                        } else {
                                            DebugLogger.i(tag, "Requesting MediaProjection consent dialog...")
                                            mediaProjectionLauncher.launch(
                                                mediaProjectionManager.createScreenCaptureIntent()
                                            )
                                        }
                                    }
                                    AudioSourceMode.TONE_GENERATOR -> {
                                        DebugLogger.i(tag, "Starting HostService in ToneGenerator mode")
                                        val startIntent = Intent(this, HostService::class.java).apply {
                                            action = HostService.ACTION_START
                                            putExtra(HostService.EXTRA_SOURCE_MODE, AudioSourceMode.TONE_GENERATOR.name)
                                        }
                                        ContextCompat.startForegroundService(this, startIntent)
                                    }
                                }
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
                            hasNearbyWifiPermission = hasNearbyWifiPermission,
                            onRequestPermissions = { checkAndRequestPermissions(permissionLauncher) },
                            onBack = { currentScreen = Screen.Home },
                            onConnectToHost = { hostIp, port ->
                                val startIntent = Intent(this, ClientService::class.java).apply {
                                    action = ClientService.ACTION_START
                                    putExtra(ClientService.EXTRA_HOST_IP, hostIp)
                                    putExtra(ClientService.EXTRA_HOST_PORT, port)
                                }
                                ContextCompat.startForegroundService(this, startIntent)
                            },
                            onDisconnect = {
                                val stopIntent = Intent(this, ClientService::class.java).apply {
                                    action = ClientService.ACTION_STOP
                                }
                                startService(stopIntent)
                            }
                        )
                    }
                }
            }
        }
    }

    private fun checkRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun checkNearbyWifiPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.NEARBY_WIFI_DEVICES
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun logPermissionSummary() {
        val perms = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_WIFI_STATE,
            Manifest.permission.CHANGE_WIFI_MULTICAST_STATE
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
            perms.add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }
        perms.forEach { perm ->
            val granted = ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED
            DebugLogger.d(tag, "Check ${perm.substringAfterLast('.')}: granted=$granted (SDK ${Build.VERSION.SDK_INT})")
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
            DebugLogger.i(tag, "Requesting permissions: ${missing.joinToString { it.substringAfterLast('.') }}")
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
                try {
                    val fallbackIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                    startActivity(fallbackIntent)
                } catch (_: Exception) {
                }
            }
        }
    }
}
