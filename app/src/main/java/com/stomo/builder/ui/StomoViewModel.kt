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
import com.stomo.builder.R
import com.stomo.builder.engine.AddonPackageCatalog
import com.stomo.builder.engine.StomoEngine
import com.stomo.builder.i18n.stomoTr
import com.stomo.builder.model.BuildOptions
import com.stomo.builder.model.OutputFilesystem
import com.stomo.builder.model.sanitizeMaintainerName
import com.stomo.builder.service.BuildRuntime
import com.stomo.builder.update.AppUpdateInfo
import com.stomo.builder.update.AppUpdateManager
import com.stomo.builder.service.BuildForegroundService
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class StomoViewModel(application: Application) : AndroidViewModel(application) {
    private val engine = StomoEngine(application)
    private val preferences = application.getSharedPreferences("build_preferences", Application.MODE_PRIVATE)

    var stockUri by mutableStateOf<Uri?>(null)
    var stockName by mutableStateOf<String?>(null)

    var stomoDevicesUri by mutableStateOf<Uri?>(null)
    var stomoDevicesName by mutableStateOf<String?>(null)

    var stomoBaseUri by mutableStateOf<Uri?>(null)
    var stomoBaseName by mutableStateOf<String?>(null)

    var platformToolsUri by mutableStateOf<Uri?>(null)
        private set
    var platformToolsName by mutableStateOf<String?>(null)
        private set

    var availableUpdate by mutableStateOf<AppUpdateInfo?>(null)
        private set
    var isDownloadingUpdate by mutableStateOf(false)
        private set
    var updateDownloadProgress by mutableStateOf<Int?>(null)
        private set
    var updateStatusMessage by mutableStateOf<String?>(null)
        private set

    var options by mutableStateOf(
        BuildOptions(
            outputFilesystem = preferences.getString(PREF_OUTPUT_FILESYSTEM, null)
                ?.let { stored ->
                    OutputFilesystem.entries.firstOrNull { it.name == stored }
                }
                ?: OutputFilesystem.AUTOMATIC,
            maintainer = sanitizeMaintainerName(preferences.getString(PREF_MAINTAINER, "").orEmpty())
        )
    )
    var isBuilding by mutableStateOf(false)
    var isCancellingBuild by mutableStateOf(false)
        private set
    var isBuildPaused by mutableStateOf(false)
        private set
    val logs = mutableStateListOf<String>()
    val buildOutputDir: File
        get() = engine.buildOutputDir
    val projectDir: File
        get() = engine.projectDir

    suspend fun openDirectory(path: String) {
        engine.openDirectory(path)
    }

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

    init {
        viewModelScope.launch {
            var observedLogVersion = -1
            var wasBuilding = BuildRuntime.progress.value.isBuilding
            BuildRuntime.progress.collect { progress ->
                if (wasBuilding && !progress.isBuilding) {
                    addonCatalog = null
                    preparedAddonUris = null
                    addonSelectionConfirmed = false
                }
                wasBuilding = progress.isBuilding
                isBuilding = progress.isBuilding
                isCancellingBuild = progress.isCancelling
                isBuildPaused = progress.isPaused
                if (observedLogVersion != progress.logVersion) {
                    logs.clear()
                    logs.addAll(BuildRuntime.logsSnapshot())
                    observedLogVersion = progress.logVersion
                }
            }
        }
        checkForAppUpdate()
    }

    fun onSelectStock(uri: Uri?) {
        if (uri == null || buildLocked) return
        persistReadPermission(uri)
        stockUri = uri
        stockName = resolveDisplayName(uri)
    }

    fun onSelectStomoDevices(uri: Uri?) {
        if (uri == null || buildLocked) return
        persistReadPermission(uri)
        stomoDevicesUri = uri
        stomoDevicesName = resolveDisplayName(uri)
        onAddonPackageChanged()
    }

    fun onSelectStomoBase(uri: Uri?) {
        if (uri == null || buildLocked) return
        persistReadPermission(uri)
        stomoBaseUri = uri
        stomoBaseName = resolveDisplayName(uri)
        onAddonPackageChanged()
    }

    fun onSelectPlatformTools(uri: Uri?) {
        if (uri == null || buildLocked) return
        persistReadPermission(uri)
        platformToolsUri = uri
        platformToolsName = resolveDisplayName(uri)
    }

    fun clearPlatformTools() {
        if (buildLocked) return
        platformToolsUri = null
        platformToolsName = null
    }

    fun checkForAppUpdate() {
        viewModelScope.launch {
            val update = AppUpdateManager.checkLatestRelease(getApplication())
            if (update != null) {
                availableUpdate = update
            }
        }
    }

    fun startBackgroundUpdateDownload() {
        val update = availableUpdate ?: return
        if (isDownloadingUpdate) return
        val ctx = getApplication<Application>()
        if (update.apkUrl.isNullOrBlank()) {
            runCatching {
                val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(update.releaseUrl)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(browserIntent)
            }
            return
        }
        isDownloadingUpdate = true
        updateDownloadProgress = 0
        updateStatusMessage = ctx.getString(R.string.update_download_started, update.latestVersion)
        viewModelScope.launch {
            try {
                val apkFile = AppUpdateManager.downloadUpdateApk(
                    context = ctx,
                    update = update,
                    onProgress = { progress -> updateDownloadProgress = progress }
                )
                isDownloadingUpdate = false
                updateDownloadProgress = null
                AppUpdateManager.launchApkInstaller(ctx, apkFile)
            } catch (e: CancellationException) {
                isDownloadingUpdate = false
                updateDownloadProgress = null
                throw e
            } catch (_: Exception) {
                isDownloadingUpdate = false
                updateDownloadProgress = null
                updateStatusMessage = ctx.getString(R.string.update_download_failed)
            }
        }
    }

    fun consumeUpdateStatusMessage() {
        updateStatusMessage = null
    }

    fun updateOptions(newOptions: BuildOptions) {
        if (buildLocked) return
        options = newOptions.copy(maintainer = sanitizeMaintainerName(newOptions.maintainer))
    }

    fun selectOutputFilesystem(filesystem: OutputFilesystem) {
        if (buildLocked) return
        options = options.copy(outputFilesystem = filesystem)
        preferences.edit().putString(PREF_OUTPUT_FILESYSTEM, filesystem.name).apply()
    }

    fun updateMaintainer(value: String) {
        if (buildLocked) return
        val maintainer = sanitizeMaintainerName(value)
        options = options.copy(maintainer = maintainer)
        preferences.edit().putString(PREF_MAINTAINER, maintainer).apply()
    }

    fun startBuild() {
        val currentStock = stockUri ?: return
        if (buildLocked) return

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
        BuildRuntime.requestCancellation()
        BuildRuntime.appendLog(stomoTr("[INFO] Cancelamento da compilação solicitado.", "[INFO] Build cancellation requested.", "[INFO] Cancelación de la compilación solicitada."))
        getApplication<Application>().startService(
            Intent(getApplication(), BuildForegroundService::class.java)
                .setAction(BuildForegroundService.ACTION_CANCEL)
        )
    }

    fun toggleBuildPause() {
        if (!isBuilding || isCancellingBuild) return
        getApplication<Application>().startService(
            Intent(getApplication(), BuildForegroundService::class.java)
                .setAction(BuildForegroundService.ACTION_TOGGLE_PAUSE)
        )
    }

    fun confirmAddonSelection() {
        if (buildLocked) return
        addonSelectionConfirmed = true
        showAddonSelectionDialog = false
        if (pendingBuildAfterSelection) {
            pendingBuildAfterSelection = false
            stockUri?.let(::runBuild)
        }
    }

    fun cancelAddonSelection() {
        if (buildLocked) return
        showAddonSelectionDialog = false
        pendingBuildAfterSelection = false
    }

    fun dismissAddonPreparationError() {
        addonPreparationError = null
    }

    fun selectBaseVersion(version: String?) {
        if (buildLocked) return
        selectedBaseVersion = version
    }

    fun selectDeviceVariant(variant: String?) {
        if (buildLocked) return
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
                    val catalog = engine.prepareAddonPackages(baseUri, devicesUri, BuildRuntime::appendLog)
                    if (request == addonPreparationRequest) {
                        addonCatalog = catalog
                        preparedAddonUris = baseUri to devicesUri
                        showAddonSelectionDialog = true
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (request == addonPreparationRequest) {
                        addonPreparationError = e.message ?: stomoTr("Falha ao ler os pacotes Stomo.", "Failed to read Stomo packages.", "Error al leer los paquetes Stomo.")
                        logs.add(stomoTr("[ERRO] ${addonPreparationError}", "[ERROR] ${addonPreparationError}", "[ERROR] ${addonPreparationError}"))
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
        val serviceIntent = Intent(ctx, BuildForegroundService::class.java).apply {
            action = BuildForegroundService.ACTION_START
            putExtra(BuildForegroundService.EXTRA_STOCK_URI, currentStock.toString())
            putExtra(BuildForegroundService.EXTRA_BASE_URI, stomoBaseUri?.toString())
            putExtra(BuildForegroundService.EXTRA_DEVICES_URI, stomoDevicesUri?.toString())
            putExtra(BuildForegroundService.EXTRA_BASE_VERSION, selectedBaseVersion)
            putExtra(BuildForegroundService.EXTRA_DEVICE_VARIANT, selectedDeviceVariant)
            putExtra(BuildForegroundService.EXTRA_PLATFORM_TOOLS_URI, platformToolsUri?.toString())
            putExtra(BuildForegroundService.EXTRA_OPTIONS, options)
        }
        BuildRuntime.start(ctx.getString(R.string.log_build_init))
        try {
            ctx.startForegroundService(serviceIntent)
        } catch (e: IllegalStateException) {
            reportServiceStartFailure(e)
        } catch (e: SecurityException) {
            reportServiceStartFailure(e)
        }
    }

    private fun reportServiceStartFailure(error: Exception) {
        BuildRuntime.appendLog(stomoTr("[ERRO FATAL] Não foi possível iniciar o serviço: ${error.message}", "[FATAL ERROR] Could not start build service: ${error.message}", "[ERROR FATAL] No se pudo iniciar el servicio: ${error.message}"))
        viewModelScope.launch {
            try {
                val logFile = engine.persistBuildLog(
                    BuildRuntime.logFileName(),
                    BuildRuntime.logsSnapshot()
                )
                val logDisplayPath = if (logFile.parentFile?.canonicalPath == engine.buildOutputDir.canonicalPath) {
                    "Download/STOMO_BUILD/${logFile.name}"
                } else {
                    logFile.absolutePath
                }
                BuildRuntime.appendLog(stomoTr("[LOG] Registro completo salvo em: $logDisplayPath", "[LOG] Full log saved to: $logDisplayPath", "[LOG] Registro completo guardado en: $logDisplayPath"))
            } catch (saveError: Exception) {
                BuildRuntime.appendLog(
                    stomoTr(
                        "[ERRO] Não foi possível salvar o registro da build: ${saveError.message}",
                        "[ERROR] Could not save build log: ${saveError.message}",
                        "[ERROR] No se pudo guardar el registro de compilación: ${saveError.message}"
                    )
                )
            } finally {
                BuildRuntime.finish()
            }
        }
    }

    private companion object {
        const val PREF_OUTPUT_FILESYSTEM = "output_filesystem"
        const val PREF_MAINTAINER = "maintainer"
    }

    private val buildLocked: Boolean
        get() = isBuilding || BuildRuntime.progress.value.isBuilding

    private fun persistReadPermission(uri: Uri) {
        try {
            getApplication<Application>().contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (e: SecurityException) {
            logs.add(stomoTr("[AVISO] O acesso persistente ao arquivo não foi concedido: ${e.message}", "[WARN] Persistent file access was not granted: ${e.message}", "[AVISO] No se concedió acceso persistente al archivo: ${e.message}"))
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
