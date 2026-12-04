package com.stomo.builder.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.stomo.builder.engine.StomoEngine
import com.stomo.builder.model.BuildOptions
import com.stomo.builder.service.BuildForegroundService
import kotlinx.coroutines.launch

class StomoViewModel(application: Application) : AndroidViewModel(application) {
    private val engine = StomoEngine(application)

    var stockUri by mutableStateOf<Uri?>(null)
    var stockName by mutableStateOf<String?>(null)

    var stomoDevicesUri by mutableStateOf<Uri?>(null)
    var stomoDevicesName by mutableStateOf<String?>(null)

    var stomoBaseUri by mutableStateOf<Uri?>(null)
    var stomoBaseName by mutableStateOf<String?>(null)

    var options by mutableStateOf(BuildOptions())
    var isBuilding by mutableStateOf(false)
    val logs = mutableStateListOf<String>()

    fun onSelectStock(uri: Uri?) {
        stockUri = uri
        stockName = uri?.let { resolveDisplayName(it) }
    }

    fun onSelectStomoDevices(uri: Uri?) {
        stomoDevicesUri = uri
        stomoDevicesName = uri?.let { resolveDisplayName(it) }
    }

    fun onSelectStomoBase(uri: Uri?) {
        stomoBaseUri = uri
        stomoBaseName = uri?.let { resolveDisplayName(it) }
    }

    fun updateOptions(newOptions: BuildOptions) {
        options = newOptions
    }

    fun startBuild() {
        val currentStock = stockUri ?: return
        if (isBuilding) return

        val ctx = getApplication<Application>()
        val serviceIntent = Intent(ctx, BuildForegroundService::class.java)
        ctx.startForegroundService(serviceIntent)

        isBuilding = true
        logs.clear()
        logs.add("[INIT] Iniciando pipeline Stomo Builder...")

        viewModelScope.launch {
            try {
                engine.runFullBuild(
                    stockUri = currentStock,
                    stomoBaseUri = stomoBaseUri,
                    stomoDevicesUri = stomoDevicesUri,
                    options = options,
                    onLog = { line ->
                        viewModelScope.launch {
                            logs.add(line)
                        }
                    }
                )
            } catch (e: Exception) {
                logs.add("[ERRO FATAL] ${e.message}")
            } finally {
                isBuilding = false
                ctx.stopService(serviceIntent)
            }
        }
    }

    private fun resolveDisplayName(uri: Uri): String {
        val cursor = getApplication<Application>().contentResolver.query(uri, null, null, null, null)
        cursor?.use {
            if (it.moveToFirst()) {
                val idx = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return it.getString(idx)
            }
        }
        return uri.lastPathSegment ?: "arquivo.zip"
    }
}
