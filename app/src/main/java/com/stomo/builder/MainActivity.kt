package com.stomo.builder

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.stomo.builder.ui.HomeScreen
import com.stomo.builder.ui.theme.StomoBuilderTheme
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            requestStoragePermission()
        }
    private val storagePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            requestRootPermission()
        }
    private val allFilesAccessLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            requestRootPermission()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            StomoBuilderTheme {
                HomeScreen()
            }
        }
        window.decorView.post(::requestStartupPermissions)
    }

    private fun requestStartupPermissions() {
        val preferences = getSharedPreferences("startup_permissions", MODE_PRIVATE)
        if (preferences.getBoolean("requested", false)) return
        preferences.edit().putBoolean("requested", true).apply()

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
                requestRootPermission()
            }
        } else {
            requestRootPermission()
        }
    }

    private fun requestRootPermission() {
        lifecycleScope.launch {
            val granted = withContext(Dispatchers.IO) {
                try {
                    val process = ProcessBuilder("su", "-c", "id -u")
                        .redirectErrorStream(true)
                        .start()
                    val output = process.inputStream.bufferedReader().use { it.readText().trim() }
                    process.waitFor() == 0 && output == "0"
                } catch (_: IOException) {
                    false
                }
            }
            Toast.makeText(
                this@MainActivity,
                getString(if (granted) R.string.startup_root_granted else R.string.startup_root_denied),
                Toast.LENGTH_LONG
            ).show()
        }
    }
}
