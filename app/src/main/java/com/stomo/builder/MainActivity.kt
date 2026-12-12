package com.stomo.builder

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.stomo.builder.stock.MotoAuthCallbackBus
import com.stomo.builder.ui.HomeScreen
import com.stomo.builder.ui.theme.StomoBuilderTheme

class MainActivity : ComponentActivity() {
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            requestStoragePermission()
        }
    private val storagePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            requestContinuousBackgroundPermission()
        }
    private val allFilesAccessLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            requestContinuousBackgroundPermission()
        }
    private val batteryOptimizationLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            // Result handled by system battery settings.
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingAuthIntent(intent)
        setContent {
            StomoBuilderTheme {
                HomeScreen()
            }
        }
        window.decorView.post(::requestStartupPermissions)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingAuthIntent(intent)
    }

    private fun handleIncomingAuthIntent(incomingIntent: Intent?) {
        val rawUri = incomingIntent?.dataString ?: return
        MotoAuthCallbackBus.emit(rawUri)
    }

    private fun requestStartupPermissions() {
        val preferences = getSharedPreferences("startup_permissions", MODE_PRIVATE)
        if (preferences.getBoolean("requested_v2", false)) return
        preferences.edit().putBoolean("requested_v2", true).apply()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            requestStoragePermission()
        }
    }

    private fun requestStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:$packageName")
            )
            allFilesAccessLauncher.launch(settingsIntent)
        } else if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
            val missingPermissions = arrayOf(
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ).filter {
                ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
            }
            if (missingPermissions.isNotEmpty()) {
                storagePermissionLauncher.launch(missingPermissions.toTypedArray())
            } else {
                requestContinuousBackgroundPermission()
            }
        } else {
            requestContinuousBackgroundPermission()
        }
    }

    private fun requestContinuousBackgroundPermission() {
        val powerManager = getSystemService(PowerManager::class.java) ?: return
        if (powerManager.isIgnoringBatteryOptimizations(packageName)) return
        try {
            val intent = Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:$packageName")
            )
            batteryOptimizationLauncher.launch(intent)
        } catch (_: Exception) {
            // Device OEM does not expose the direct battery optimization prompt.
        }
    }
}
