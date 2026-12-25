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
import com.stomo.builder.otg.OtgConnectedDevice
import com.stomo.builder.otg.OtgFlashPlan
import com.stomo.builder.otg.OtgFlashProgress
import com.stomo.builder.otg.UsbOtgFastbootFlasher
import com.stomo.builder.service.BuildForegroundService
import com.stomo.builder.stock.MotoSessionExpiredException
import com.stomo.builder.stock.MotorolaFirmwareItem
import com.stomo.builder.stock.MotorolaStockDownloader
import com.stomo.builder.stock.StockDownloadProgress
import com.stomo.builder.update.AppUpdateInfo
import com.stomo.builder.update.AppUpdateManager
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class StomoViewModel(application: Application) : AndroidViewModel(application) {
    private val engine = StomoEngine(application)
    private val stockDownloader = MotorolaStockDownloader(application)
    private val otgFlasher = UsbOtgFastbootFlasher(application)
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

    private val addonPreparationMutex = Mutex()
    private var addonPreparationRequest = 0
    private var preparedBaseUri: Uri? = null
    private var verifiedDevicesUri: Uri? = null
    private var addonSelectionConfirmed = false
    private var pendingBuildAfterSelection = false

    init {
        viewModelScope.launch {
            var observedLogVersion = -1
            var wasBuilding = BuildRuntime.progress.value.isBuilding
            BuildRuntime.progress.collect { progress ->
                if (wasBuilding && !progress.isBuilding) {
                    addonCatalog = null
                    preparedBaseUri = null
                    verifiedDevicesUri = null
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
        checkForAppUpdate(force = true)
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
        verifiedDevicesUri = null
        verifyStomoDevicesInBackground(uri)
    }

    fun onSelectStomoBase(uri: Uri?) {
        if (uri == null || buildLocked) return
        persistReadPermission(uri)
        stomoBaseUri = uri
        stomoBaseName = resolveDisplayName(uri)
        onBasePackageChanged()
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

    private var lastUpdateCheckElapsedMs = 0L
    private var isCheckingUpdate = false

    fun checkForAppUpdate(force: Boolean = false) {
        if (isCheckingUpdate || isDownloadingUpdate) return
        val now = System.currentTimeMillis()
        if (!force && availableUpdate == null && now - lastUpdateCheckElapsedMs < 60_000L) return
        if (!force && availableUpdate != null && now - lastUpdateCheckElapsedMs < 300_000L) return
        isCheckingUpdate = true
        lastUpdateCheckElapsedMs = now
        viewModelScope.launch {
            try {
                val update = AppUpdateManager.checkLatestRelease(getApplication())
                if (update != null) {
                    availableUpdate = update
                }
            } finally {
                isCheckingUpdate = false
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

        if (stomoBaseUri != null) {
            if (preparedBaseUri != stomoBaseUri || addonCatalog == null) {
                prepareBasePackage(afterConfirmationBuild = true)
                return
            }
            if (!addonSelectionConfirmed || selectedBaseVersion.isNullOrBlank()) {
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
        if (buildLocked || selectedBaseVersion.isNullOrBlank()) return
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

    private fun onBasePackageChanged() {
        addonCatalog = null
        preparedBaseUri = null
        addonSelectionConfirmed = false
        selectedBaseVersion = null
        showAddonSelectionDialog = false
        pendingBuildAfterSelection = false
        addonPreparationError = null
        if (stomoBaseUri != null) {
            prepareBasePackage(afterConfirmationBuild = false)
        }
    }

    private fun verifyStomoDevicesInBackground(devicesUri: Uri) {
        val request = ++addonPreparationRequest
        viewModelScope.launch {
            addonPreparationMutex.withLock {
                if (request != addonPreparationRequest || stomoDevicesUri != devicesUri) return@withLock
                isPreparingAddons = true
                addonPreparationError = null
                try {
                    engine.verifyAddonPackage(devicesUri, "Stomo Devices", BuildRuntime::appendLog)
                    if (stomoDevicesUri == devicesUri) {
                        verifiedDevicesUri = devicesUri
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (stomoDevicesUri == devicesUri) {
                        stomoDevicesUri = null
                        stomoDevicesName = null
                        verifiedDevicesUri = null
                        addonPreparationError = e.message ?: stomoTr(
                            "A base selecionada (Stomo Devices) foi adulterada ou está sem a chave criptográfica válida.",
                            "The selected package (Stomo Devices) has been tampered with or does not have a valid cryptographic key.",
                            "El paquete seleccionado (Stomo Devices) fue adulterado o no tiene una clave criptográfica válida."
                        )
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

    private fun prepareBasePackage(afterConfirmationBuild: Boolean) {
        pendingBuildAfterSelection = afterConfirmationBuild
        val baseUri = stomoBaseUri ?: return
        val request = ++addonPreparationRequest
        viewModelScope.launch {
            addonPreparationMutex.withLock {
                if (request != addonPreparationRequest || stomoBaseUri != baseUri) return@withLock
                isPreparingAddons = true
                addonPreparationError = null
                try {
                    val catalog = engine.prepareAddonPackages(baseUri, BuildRuntime::appendLog)
                    if (request == addonPreparationRequest && stomoBaseUri == baseUri) {
                        addonCatalog = catalog
                        preparedBaseUri = baseUri
                        selectedBaseVersion = if (catalog.androidVersions.size == 1) {
                            catalog.androidVersions.first()
                        } else {
                            null
                        }
                        showAddonSelectionDialog = true
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (request == addonPreparationRequest && stomoBaseUri == baseUri) {
                        stomoBaseUri = null
                        stomoBaseName = null
                        preparedBaseUri = null
                        addonCatalog = null
                        selectedBaseVersion = null
                        showAddonSelectionDialog = false
                        pendingBuildAfterSelection = false
                        addonPreparationError = e.message ?: stomoTr("Falha ao ler o pacote Stomo Base.", "Failed to read Stomo Base package.", "Error al leer el paquete Stomo Base.")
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

    // --- Motorola Stock ROM Downloader state ---
    var isMotoLoggedIn by mutableStateOf(stockDownloader.hasSavedSession())
        private set
    var isPreparingMotoLogin by mutableStateOf(false)
        private set
    var isValidatingMotoLogin by mutableStateOf(false)
        private set
    var waitingForBrowserLogin by mutableStateOf(false)
        private set
    var manualMotoCallbackInput by mutableStateOf("")
        private set
    var stockModelCode by mutableStateOf("")
        private set
    var stockImeiInput by mutableStateOf("")
        private set
    var stockGlobalSearch by mutableStateOf(false)
        private set
    var isSearchingStockRom by mutableStateOf(false)
        private set
    var stockSearchStatus by mutableStateOf<String?>(null)
        private set
    var stockSearchError by mutableStateOf<String?>(null)
        private set
    var stockSearchResults by mutableStateOf<List<MotorolaFirmwareItem>>(emptyList())
        private set
    var isDownloadingStockRom by mutableStateOf(false)
        private set
    var downloadingStockName by mutableStateOf<String?>(null)
        private set
    var stockDownloadProgress by mutableStateOf<StockDownloadProgress?>(null)
        private set
    var lastDownloadedStockFile by mutableStateOf<File?>(null)
        private set
    private var stockDownloadJob: Job? = null

    // --- USB OTG ROM Flasher state ---
    var otgConnectedDevice by mutableStateOf<OtgConnectedDevice?>(null)
        private set
    var otgZipUri by mutableStateOf<Uri?>(null)
        private set
    var otgZipName by mutableStateOf<String?>(null)
        private set
    var otgKeepUserData by mutableStateOf(false)
        private set
    var isInspectingOtgZip by mutableStateOf(false)
        private set
    var otgFlashPlan by mutableStateOf<OtgFlashPlan?>(null)
        private set
    var isFlashingOtg by mutableStateOf(false)
        private set
    var otgFlashProgress by mutableStateOf<OtgFlashProgress?>(null)
        private set
    var otgError by mutableStateOf<String?>(null)
        private set
    val otgLogs = mutableStateListOf<String>()
    private var otgFlashJob: Job? = null

    fun prepareStockDownloaderModal() {
        isMotoLoggedIn = stockDownloader.hasSavedSession()
        if (stockModelCode.isBlank()) {
            val detected = stockDownloader.detectDeviceXtModel(logs.toList())
            if (detected.isNotBlank()) stockModelCode = detected
        }
    }

    fun updateStockModelCode(value: String) {
        stockModelCode = value.uppercase().filter { it.isLetterOrDigit() || it == '-' || it == '_' }
    }

    fun updateStockImeiInput(value: String) {
        stockImeiInput = value.filter { it.isLetterOrDigit() || it == ' ' || it == '-' }.take(32)
    }

    fun updateStockGlobalSearch(enabled: Boolean) {
        stockGlobalSearch = enabled
    }

    fun updateManualMotoCallbackInput(value: String) {
        manualMotoCallbackInput = value.trim()
    }

    fun openMotoBrowserLogin(onLaunchUrl: (String) -> Unit) {
        if (isPreparingMotoLogin) return
        isPreparingMotoLogin = true
        stockSearchError = null
        stockSearchStatus = null
        viewModelScope.launch {
            try {
                val loginUrl = stockDownloader.prepareLoginUrl()
                waitingForBrowserLogin = true
                onLaunchUrl(loginUrl)
            } catch (e: Exception) {
                stockSearchError = e.message ?: stomoTr(
                    "Não foi possível abrir o login da Motorola no navegador.",
                    "Could not open Motorola login in the browser.",
                    "No se pudo abrir el inicio de sesión de Motorola en el navegador."
                )
            } finally {
                isPreparingMotoLogin = false
            }
        }
    }

    fun submitManualMotoCallback() {
        val raw = manualMotoCallbackInput.trim()
        if (raw.isBlank()) return
        handleMotoLoginCallback(raw)
    }

    fun handleMotoLoginCallback(rawUri: String) {
        if (isValidatingMotoLogin) return
        isValidatingMotoLogin = true
        stockSearchError = null
        viewModelScope.launch {
            try {
                val ok = stockDownloader.completeLoginFromCallback(rawUri)
                if (ok) {
                    isMotoLoggedIn = true
                    waitingForBrowserLogin = false
                    manualMotoCallbackInput = ""
                    stockSearchStatus = stomoTr(
                        "Login Motorola confirmado! Agora você já pode buscar a Stock ROM.",
                        "Motorola login confirmed! You can now search for Stock ROM.",
                        "¡Inicio de sesión de Motorola confirmado! Ahora puedes buscar la Stock ROM."
                    )
                } else {
                    stockSearchError = stomoTr(
                        "Não foi possível validar o token de login da Motorola. Tente entrar novamente.",
                        "Could not validate Motorola login token. Please sign in again.",
                        "No se pudo validar el token de Motorola. Intenta iniciar sesión nuevamente."
                    )
                }
            } catch (e: Exception) {
                stockSearchError = e.message
            } finally {
                isValidatingMotoLogin = false
            }
        }
    }

    fun logoutMotoSession() {
        stockDownloader.clearSession()
        isMotoLoggedIn = false
        waitingForBrowserLogin = false
        manualMotoCallbackInput = ""
        stockSearchResults = emptyList()
        stockSearchStatus = null
        stockSearchError = null
    }

    fun searchMotorolaStockRom() {
        if (isSearchingStockRom || isDownloadingStockRom) return
        isSearchingStockRom = true
        stockSearchError = null
        stockSearchStatus = null
        stockSearchResults = emptyList()
        viewModelScope.launch {
            try {
                val results = stockDownloader.searchFirmwares(
                    modelCode = stockModelCode,
                    rawIdentifier = stockImeiInput,
                    globalSearch = stockGlobalSearch,
                    onStatus = { status -> stockSearchStatus = status }
                )
                stockSearchResults = results
                stockSearchStatus = if (results.isEmpty()) {
                    stomoTr(
                        "Nenhuma Stock ROM encontrada. Verifique o modelo XT, o IMEI ou ative a Busca Global.",
                        "No Stock ROM found. Verify XT model, IMEI, or enable Global Search.",
                        "No se encontró Stock ROM. Verifica modelo XT, IMEI o activa Búsqueda Global."
                    )
                } else {
                    stomoTr(
                        "${results.size} ROM(s) encontrada(s).",
                        "${results.size} ROM(s) found.",
                        "${results.size} ROM(s) encontrada(s)."
                    )
                }
            } catch (expired: MotoSessionExpiredException) {
                isMotoLoggedIn = false
                stockSearchError = expired.message
            } catch (e: Exception) {
                stockSearchError = e.message ?: stomoTr(
                    "Falha na consulta da Stock ROM.",
                    "Stock ROM search failed.",
                    "Error al consultar la Stock ROM."
                )
            } finally {
                isSearchingStockRom = false
            }
        }
    }

    fun startStockRomDownload(firmware: MotorolaFirmwareItem) {
        if (isDownloadingStockRom) return
        isDownloadingStockRom = true
        downloadingStockName = firmware.romName
        stockDownloadProgress = null
        stockSearchError = null
        lastDownloadedStockFile = null
        stockDownloadJob = viewModelScope.launch {
            try {
                val saved = stockDownloader.downloadFirmware(
                    firmware = firmware,
                    outputDir = engine.buildOutputDir,
                    onProgress = { progress -> stockDownloadProgress = progress }
                )
                lastDownloadedStockFile = saved
                stockSearchStatus = stomoTr(
                    "Stock ROM salva em Download/STOMO_BUILD/${saved.name}",
                    "Stock ROM saved to Download/STOMO_BUILD/${saved.name}",
                    "Stock ROM guardada en Download/STOMO_BUILD/${saved.name}"
                )
            } catch (_: CancellationException) {
                stockSearchStatus = stomoTr("Download cancelado.", "Download cancelled.", "Descarga cancelada.")
            } catch (e: Exception) {
                stockSearchError = e.message
            } finally {
                isDownloadingStockRom = false
                downloadingStockName = null
                stockDownloadProgress = null
                stockDownloadJob = null
            }
        }
    }

    fun cancelStockRomDownload() {
        stockDownloadJob?.cancel()
    }

    fun useDownloadedStockRom(file: File) {
        if (buildLocked) return
        stockUri = Uri.fromFile(file)
        stockName = file.name
    }

    fun refreshOtgDevice() {
        val found = otgFlasher.findFastbootDevice()
        otgConnectedDevice = found
        if (found != null && found.hasPermission) {
            viewModelScope.launch {
                val product = otgFlasher.probeConnectedDeviceProduct(found.device)
                if (otgConnectedDevice?.device?.deviceId == found.device.deviceId) {
                    otgConnectedDevice = found.copy(productName = product)
                }
            }
        }
    }

    fun setOtgRomZip(uri: Uri) {
        if (isFlashingOtg) return
        persistReadPermission(uri)
        otgZipUri = uri
        otgZipName = resolveDisplayName(uri)
        inspectCurrentOtgZip()
    }

    fun updateOtgKeepUserData(keep: Boolean) {
        otgKeepUserData = keep
        if (otgZipUri != null && !isFlashingOtg) {
            inspectCurrentOtgZip()
        }
    }

    private fun inspectCurrentOtgZip() {
        val uri = otgZipUri ?: return
        isInspectingOtgZip = true
        otgError = null
        otgFlashPlan = null
        viewModelScope.launch {
            try {
                otgFlashPlan = otgFlasher.inspectZipPlan(uri, otgKeepUserData)
            } catch (e: Exception) {
                otgError = e.message
            } finally {
                isInspectingOtgZip = false
            }
        }
    }

    fun startOtgFlash() {
        val uri = otgZipUri ?: return
        val plan = otgFlashPlan ?: return
        if (isFlashingOtg) return
        isFlashingOtg = true
        otgError = null
        otgLogs.clear()
        otgFlashProgress = null
        otgFlashJob = viewModelScope.launch {
            try {
                otgFlasher.flashRomZipViaOtg(
                    zipUri = uri,
                    plan = plan,
                    onLog = { line ->
                        otgLogs.add(line)
                        if (otgLogs.size > 400) otgLogs.removeAt(0)
                    },
                    onProgress = { progress -> otgFlashProgress = progress }
                )
            } catch (_: CancellationException) {
                // Cancellation already logged by flasher.
            } catch (e: Exception) {
                val msg = e.message ?: stomoTr(
                    "Falha na instalação via OTG.",
                    "USB OTG flash failed.",
                    "Falló la instalación por OTG."
                )
                otgError = msg
                otgLogs.add("[ERRO] $msg")
            } finally {
                isFlashingOtg = false
                otgFlashJob = null
                refreshOtgDevice()
            }
        }
    }

    fun cancelOtgFlash() {
        otgFlashJob?.cancel()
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
