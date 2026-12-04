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
import com.stomo.builder.engine.AddonPackageCatalog
import com.stomo.builder.engine.StomoEngine
import com.stomo.builder.model.BuildOptions
import com.stomo.builder.service.BuildForegroundService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
    var isCancellingBuild by mutableStateOf(false)
        private set
    val logs = mutableStateListOf<String>()

    var addonCatalog by mutableStateOf<AddonPackageCatalog?>(null)
        private set
    var isPreparingAddons by mutableStateOf(false)
        private set
    var showAddonSelectionDialog by mutableStateOf(false)
        private set
    var addonPreparationError by mutableStateOf<String?>(null)
        private set
    var selectedBaseVersion by mutableStateOf<String?>(null)
        private set
    var selectedDeviceVariant by mutableStateOf<String?>(null)
        private set

    private val addonPreparationMutex = Mutex()
    private var addonPreparationRequest = 0
    private var preparedAddonUris: Pair<Uri?, Uri?>? = null
    private var addonSelectionConfirmed = false
    private var pendingBuildAfterSelection = false
    private var buildJob: Job? = null

    fun onSelectStock(uri: Uri?) {
        if (uri == null) return
        stockUri = uri
        stockName = uri?.let { resolveDisplayName(it) }
    }

    fun onSelectStomoDevices(uri: Uri?) {
        if (uri == null) return
        stomoDevicesUri = uri
        stomoDevicesName = uri?.let { resolveDisplayName(it) }
        onAddonPackageChanged()
    }

    fun onSelectStomoBase(uri: Uri?) {
        if (uri == null) return
        stomoBaseUri = uri
        stomoBaseName = uri?.let { resolveDisplayName(it) }
        onAddonPackageChanged()
    }

    fun updateOptions(newOptions: BuildOptions) {
        options = newOptions
    }

    fun startBuild() {
        val currentStock = stockUri ?: return
        if (isBuilding) return

        if (stomoBaseUri != null || stomoDevicesUri != null) {
            val selectedUris = stomoBaseUri to stomoDevicesUri
            if (preparedAddonUris != selectedUris || addonCatalog == null) {
                prepareAddonPackages(afterConfirmationBuild = true)
                return
            }
            if (!addonSelectionConfirmed) {
                pendingBuildAfterSelection = true
                showAddonSelectionDialog = true
                return
            }
        }

        runBuild(currentStock)
    }

    fun cancelBuild() {
        if (!isBuilding || isCancellingBuild) return
        isCancellingBuild = true
        logs.add("[INFO] Cancelamento da build solicitado...")
        engine.cancelBuild()
        buildJob?.cancel()
    }

    fun confirmAddonSelection() {
        addonSelectionConfirmed = true
        showAddonSelectionDialog = false
        if (pendingBuildAfterSelection) {
            pendingBuildAfterSelection = false
            stockUri?.let(::runBuild)
        }
    }

    fun cancelAddonSelection() {
        showAddonSelectionDialog = false
        pendingBuildAfterSelection = false
    }

    fun dismissAddonPreparationError() {
        addonPreparationError = null
    }

    fun selectBaseVersion(version: String?) {
        selectedBaseVersion = version
    }

    fun selectDeviceVariant(variant: String?) {
        selectedDeviceVariant = variant
    }

    private fun onAddonPackageChanged() {
        addonCatalog = null
        preparedAddonUris = null
        addonSelectionConfirmed = false
        selectedBaseVersion = null
        selectedDeviceVariant = null
        showAddonSelectionDialog = false
        pendingBuildAfterSelection = false
        addonPreparationError = null
        if (stomoBaseUri != null && stomoDevicesUri != null) {
            prepareAddonPackages(afterConfirmationBuild = false)
        }
    }

    private fun prepareAddonPackages(afterConfirmationBuild: Boolean) {
        pendingBuildAfterSelection = afterConfirmationBuild
        val baseUri = stomoBaseUri
        val devicesUri = stomoDevicesUri
        val request = ++addonPreparationRequest
        viewModelScope.launch {
            addonPreparationMutex.withLock {
                if (request != addonPreparationRequest) return@withLock
                isPreparingAddons = true
                addonPreparationError = null
                try {
                    val catalog = engine.prepareAddonPackages(baseUri, devicesUri)
                    if (request == addonPreparationRequest) {
                        addonCatalog = catalog
                        preparedAddonUris = baseUri to devicesUri
                        showAddonSelectionDialog = true
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (request == addonPreparationRequest) {
                        addonPreparationError = e.message ?: "Falha ao extrair os pacotes Stomo."
                        logs.add("[ERRO] ${addonPreparationError}")
                    }
                } finally {
                    if (request == addonPreparationRequest) {
                        isPreparingAddons = false
                    }
                }
            }
        }
    }

    private fun runBuild(currentStock: Uri) {
        val ctx = getApplication<Application>()
        val serviceIntent = Intent(ctx, BuildForegroundService::class.java)
        ctx.startForegroundService(serviceIntent)

        isBuilding = true
        logs.clear()
        logs.add("[INIT] Iniciando pipeline Stomo Builder...")

        buildJob = viewModelScope.launch {
            try {
                val output = engine.runFullBuild(
                    stockUri = currentStock,
                    stomoBaseUri = stomoBaseUri,
                    stomoDevicesUri = stomoDevicesUri,
                    stomoBaseVersion = selectedBaseVersion,
                    stomoDeviceVariant = selectedDeviceVariant,
                    options = options,
                    onLog = { line ->
                        viewModelScope.launch {
                            logs.add(line)
                        }
                    }
                )
                logs.add("[RESULTADO] Build concluída: ${output.name}")
            } catch (e: CancellationException) {
                logs.add("[RESULTADO] Build cancelada.")
                throw e
            } catch (e: Exception) {
                logs.add("[ERRO FATAL] ${e.message}")
                logs.add("[RESULTADO] Build não concluída.")
            } finally {
                isBuilding = false
                isCancellingBuild = false
                buildJob = null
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
