package com.stomo.builder.ui

import android.app.Activity
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.view.WindowManager
import androidx.core.content.ContextCompat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.stomo.builder.R
import com.stomo.builder.model.ErofsCompression
import com.stomo.builder.model.ImageContainerFormat
import com.stomo.builder.model.ImageSizeMode
import com.stomo.builder.model.OutputFilesystem
import com.stomo.builder.model.UsbConfigMode
import com.stomo.builder.otg.UsbOtgFastbootFlasher
import com.stomo.builder.stock.MotoAuthCallbackBus
import com.stomo.builder.update.AppUpdateManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val URL_YOUTUBE = "https://youtu.be/U12p-oUHZ6w?is=Hi-XWM_Vf248YLWy"
private const val URL_STOMO_BASE = "https://drive.google.com/drive/folders/1fo9Yw5uBQ1Ez3GsUc3bC0iCYlgpk0wop"
private const val URL_STOMO_DEVICES = "https://drive.google.com/drive/folders/1GOwuYcSj8abj0SoZP-VXdd2mIck9o0KU"
private const val URL_PLATFORM_TOOLS = "https://dl.google.com/android/repository/platform-tools_r35.0.0-windows.zip"
private const val URL_GITHUB = "https://github.com/allexwin50/stomo-builder"
private const val URL_GITHUB_RELEASES = "https://github.com/allexwin50/stomo-builder/releases"
private const val URL_TELEGRAM = "https://t.me/getstomo"
private const val URL_ABOUT_PROJECT = "https://educated-knife-638.notion.site/Project-Stomo-355c3544aef580579119d11fe2513ca1?source=copy_link"
private const val URL_CHANGELOG = "https://educated-knife-638.notion.site/Hist-rico-completo-de-mudan-as-3b0c3544aef580aeb4d7ea84cab5d18f?source=copy_link"
private const val URL_SPOOFS = "https://educated-knife-638.notion.site/Spoofs-por-aplicativo-404c3544aef5800ebd2be5720c3c20ea?source=copy_link"
private const val URL_AUTHOR_TELEGRAM = "https://t.me/allexwin50"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: StomoViewModel = viewModel()) {
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    val darkTheme = androidx.compose.foundation.isSystemInDarkTheme()
    val lifecycleOwner = LocalLifecycleOwner.current
    val consoleListState = rememberLazyListState()
    val consoleLogs by remember {
        derivedStateOf { vm.logs.filter(::shouldShowBuildLogInConsole) }
    }
    val consoleScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset = Offset(x = 0f, y = available.y)

            override suspend fun onPostFling(
                consumed: Velocity,
                available: Velocity
            ): Velocity = Velocity(x = 0f, y = available.y)
        }
    }
    val clipboardManager = LocalClipboardManager.current
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val copiedMessage = stringResource(R.string.console_copied)
    var showStartBuildConfirmation by remember { mutableStateOf(false) }
    var showCancelBuildConfirmation by remember { mutableStateOf(false) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var autoPromptedUpdateVersion by remember { mutableStateOf<String?>(null) }
    var showStockDownloaderDialog by remember { mutableStateOf(false) }
    var showOtgFlashDialog by remember { mutableStateOf(false) }
    var showDonationDialog by remember { mutableStateOf(false) }
    val pendingMotoAuthUri by MotoAuthCallbackBus.pendingCallbackUri.collectAsState()

    LaunchedEffect(pendingMotoAuthUri) {
        val callbackUri = pendingMotoAuthUri ?: return@LaunchedEffect
        MotoAuthCallbackBus.consume()
        vm.prepareStockDownloaderModal()
        showStockDownloaderDialog = true
        vm.handleMotoLoginCallback(callbackUri)
    }

    val otgZipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.setOtgRomZip(it) }
    }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    UsbOtgFastbootFlasher.ACTION_USB_PERMISSION,
                    UsbManager.ACTION_USB_DEVICE_ATTACHED,
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> vm.refreshOtgDevice()
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(UsbOtgFastbootFlasher.ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    fun requestUsbOtgPermission() {
        val usbDevice = vm.otgConnectedDevice?.device ?: return
        val usbManager = context.getSystemService(UsbManager::class.java) ?: return
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val permIntent = Intent(UsbOtgFastbootFlasher.ACTION_USB_PERMISSION).setPackage(context.packageName)
        val pending = PendingIntent.getBroadcast(context, 0, permIntent, flags)
        usbManager.requestPermission(usbDevice, pending)
    }
    var consolePointerPressed by remember { mutableStateOf(false) }
    var consoleFollowTail by remember { mutableStateOf(true) }
    var hasAllFilesPermission by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()
        )
    }

    SideEffect {
        (context as? Activity)?.window?.let { window ->
            window.navigationBarColor = colorScheme.surface.toArgb()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.isNavigationBarContrastEnforced = false
            }
            androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                .isAppearanceLightNavigationBars = !darkTheme
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasAllFilesPermission =
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()
                vm.checkForAppUpdate()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val zipMimeTypes = remember { arrayOf("application/zip", "application/octet-stream") }
    val stockZipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        vm.onSelectStock(uri)
    }
    val devicesZipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        vm.onSelectStomoDevices(uri)
    }
    val baseZipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        vm.onSelectStomoBase(uri)
    }
    val platformToolsZipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        vm.onSelectPlatformTools(uri)
    }
    LaunchedEffect(vm.updateStatusMessage) {
        val message = vm.updateStatusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        vm.consumeUpdateStatusMessage()
    }
    LaunchedEffect(consoleLogs.size) {
        if (consoleLogs.isNotEmpty() && consoleFollowTail && !consolePointerPressed) {
            consoleListState.animateScrollToItem(consoleLogs.lastIndex)
        }
    }

    val pendingUpdate = vm.availableUpdate
    LaunchedEffect(pendingUpdate?.latestVersion) {
        val version = pendingUpdate?.latestVersion ?: return@LaunchedEffect
        if (autoPromptedUpdateVersion != version && !vm.isBuilding && !vm.isDownloadingUpdate) {
            autoPromptedUpdateVersion = version
            showUpdateDialog = true
        }
    }

    if (showUpdateDialog && pendingUpdate != null) {
        AlertDialog(
            onDismissRequest = { showUpdateDialog = false },
            icon = {
                Icon(
                    imageVector = Icons.Rounded.SystemUpdate,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            title = { DialogTitle(stringResource(R.string.update_dialog_title)) },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = stringResource(
                            R.string.update_dialog_message,
                            pendingUpdate.latestVersion,
                            pendingUpdate.currentVersion
                        ),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (pendingUpdate.releaseNotes.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = pendingUpdate.releaseNotes.take(600),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    showUpdateDialog = false
                    vm.startBackgroundUpdateDownload()
                }) {
                    Text(stringResource(R.string.update_dialog_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showUpdateDialog = false }) {
                    Text(stringResource(R.string.update_dialog_later))
                }
            }
        )
    }

    if (showStartBuildConfirmation && !vm.isBuilding) {
        AlertDialog(
            onDismissRequest = { showStartBuildConfirmation = false },
            title = { DialogTitle(stringResource(R.string.confirm_start_build_title)) },
            text = { Text(stringResource(R.string.confirm_start_build_message)) },
            confirmButton = {
                TextButton(onClick = {
                    showStartBuildConfirmation = false
                    vm.startBuild()
                }) {
                    Text(stringResource(R.string.btn_start_build))
                }
            },
            dismissButton = {
                TextButton(onClick = { showStartBuildConfirmation = false }) {
                    Text(stringResource(R.string.addon_cancel))
                }
            }
        )
    }

    if (showCancelBuildConfirmation && vm.isBuilding) {
        AlertDialog(
            onDismissRequest = { showCancelBuildConfirmation = false },
            title = { DialogTitle(stringResource(R.string.confirm_cancel_build_title)) },
            text = { Text(stringResource(R.string.confirm_cancel_build_message)) },
            confirmButton = {
                TextButton(onClick = {
                    showCancelBuildConfirmation = false
                    vm.cancelBuild()
                }) {
                    Text(stringResource(R.string.btn_cancel_build))
                }
            },
            dismissButton = {
                TextButton(onClick = { showCancelBuildConfirmation = false }) {
                    Text(stringResource(R.string.addon_cancel))
                }
            }
        )
    }

    if (vm.isPreparingAddons) {
        AlertDialog(
            onDismissRequest = {},
            title = { DialogTitle(stringResource(R.string.addon_loading_title)) },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(16.dp))
                    Text(stringResource(R.string.addon_loading_message))
                }
            },
            confirmButton = {}
        )
    } else if (vm.addonPreparationError != null && !vm.isBuilding) {
        AlertDialog(
            onDismissRequest = vm::dismissAddonPreparationError,
            title = { DialogTitle(stringResource(R.string.addon_error_title)) },
            text = { Text(vm.addonPreparationError.orEmpty()) },
            confirmButton = {
                TextButton(onClick = vm::dismissAddonPreparationError) {
                    Text(stringResource(R.string.addon_confirm))
                }
            }
        )
    } else if (vm.showAddonSelectionDialog && !vm.isBuilding) {
        vm.addonCatalog?.let { catalog ->
            AlertDialog(
                onDismissRequest = vm::cancelAddonSelection,
                title = { DialogTitle(stringResource(R.string.addon_dialog_title)) },
                text = {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 440.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text(stringResource(R.string.addon_dialog_description))
                        Spacer(Modifier.height(16.dp))

                        Text(
                            text = stringResource(R.string.addon_android_version),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (catalog.androidVersions.isEmpty()) {
                            Text(
                                text = stringResource(R.string.addon_no_version_folders),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            AddonRadioOption(
                                label = stringResource(R.string.addon_no_version),
                                selected = vm.selectedBaseVersion == null,
                                enabled = !vm.isBuilding,
                                onClick = { vm.selectBaseVersion(null) }
                            )
                            catalog.androidVersions.forEach { version ->
                                AddonRadioOption(
                                    label = version,
                                    selected = vm.selectedBaseVersion == version,
                                    enabled = !vm.isBuilding,
                                    onClick = { vm.selectBaseVersion(version) }
                                )
                            }
                        }

                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.addon_device_variant),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (catalog.deviceVariants.isEmpty()) {
                            Text(
                                text = stringResource(R.string.addon_no_device_folders),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            AddonRadioOption(
                                label = stringResource(R.string.addon_no_device),
                                selected = vm.selectedDeviceVariant == null,
                                enabled = !vm.isBuilding,
                                onClick = { vm.selectDeviceVariant(null) }
                            )
                            catalog.deviceVariants.forEach { variant ->
                                AddonRadioOption(
                                    label = variant,
                                    selected = vm.selectedDeviceVariant == variant,
                                    enabled = !vm.isBuilding,
                                    onClick = { vm.selectDeviceVariant(variant) }
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = vm::confirmAddonSelection) {
                        Text(stringResource(R.string.addon_confirm))
                    }
                },
                dismissButton = {
                    TextButton(onClick = vm::cancelAddonSelection) {
                        Text(stringResource(R.string.addon_cancel))
                    }
                }
            )
        }
    }

    val openExternalUrl: (String) -> Unit = { url ->
        try {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: ActivityNotFoundException) {
            coroutineScope.launch {
                snackbarHostState.showSnackbar(context.getString(R.string.link_open_error))
            }
        }
    }

    if (showStockDownloaderDialog) {
        StockRomDownloaderDialog(
            vm = vm,
            onOpenExternalBrowser = openExternalUrl,
            onDismiss = { showStockDownloaderDialog = false }
        )
    }

    if (showOtgFlashDialog) {
        UsbOtgFlashDialog(
            vm = vm,
            onPickZip = { otgZipPicker.launch(zipMimeTypes) },
            onRequestUsbPermission = ::requestUsbOtgPermission,
            onDismiss = { showOtgFlashDialog = false }
        )
    }

    if (showDonationDialog) {
        DonationDialog(
            onDismiss = { showDonationDialog = false }
        )
    }

    val isAnyOverlayOpen =
        (showUpdateDialog && pendingUpdate != null) ||
        (showStartBuildConfirmation && !vm.isBuilding) ||
        (showCancelBuildConfirmation && vm.isBuilding) ||
        vm.isPreparingAddons ||
        (vm.addonPreparationError != null && !vm.isBuilding) ||
        (vm.showAddonSelectionDialog && !vm.isBuilding) ||
        showStockDownloaderDialog ||
        showOtgFlashDialog ||
        showDonationDialog

    Scaffold(
        modifier = if (isAnyOverlayOpen) Modifier.blur(10.dp) else Modifier,
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.app_name),
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(R.string.app_subtitle),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    val appVersion = remember(context) {
                        AppUpdateManager.getInstalledVersionName(context)
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(end = 8.dp)
                    ) {
                        if (vm.availableUpdate != null) {
                            UpdateAvailableIconButton(
                                isDownloading = vm.isDownloadingUpdate,
                                contentDescription = stringResource(R.string.update_available_cd),
                                onClick = {
                                    if (vm.isDownloadingUpdate) {
                                        val progress = vm.updateDownloadProgress
                                        val msg = if (progress != null) {
                                            context.getString(R.string.update_downloading_progress, progress)
                                        } else {
                                            context.getString(R.string.update_downloading_indeterminate)
                                        }
                                        coroutineScope.launch { snackbarHostState.showSnackbar(msg) }
                                    } else {
                                        showUpdateDialog = true
                                    }
                                }
                            )
                        }
                        Surface(
                            onClick = { openExternalUrl(URL_GITHUB_RELEASES) },
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
                            border = BorderStroke(
                                width = 1.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Verified,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = stringResource(R.string.footer_app_version, appVersion),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    maxLines = 1,
                                    softWrap = false
                                )
                                Icon(
                                    imageVector = Icons.Rounded.Link,
                                    contentDescription = stringResource(R.string.link_releases_cd),
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.largeTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        bottomBar = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = RoundedCornerShape(30.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    tonalElevation = 8.dp,
                    shadowElevation = 10.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        // 1º botão redondo: Download da Stock ROM
                        FilledTonalIconButton(
                            onClick = {
                                vm.prepareStockDownloaderModal()
                                showStockDownloaderDialog = true
                            },
                            enabled = !vm.isBuilding,
                            shape = CircleShape,
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                            ),
                            modifier = Modifier.size(52.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CloudDownload,
                                contentDescription = stringResource(R.string.cd_download_stock_rom)
                            )
                        }

                        // 2º botão mais largo (ocupa o restante da barra): Compilar / Cancelar build Stomo
                        Button(
                            onClick = {
                                if (vm.isBuilding) showCancelBuildConfirmation = true
                                else showStartBuildConfirmation = true
                            },
                            enabled = if (vm.isBuilding) {
                                !vm.isCancellingBuild
                            } else {
                                vm.stockUri != null && !vm.isPreparingAddons
                            },
                            shape = RoundedCornerShape(26.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (vm.isBuilding) Color(0xFFC62828) else Color(0xFF2E7D32),
                                contentColor = Color.White
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(52.dp)
                        ) {
                            if (vm.isBuilding) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.5.dp,
                                    color = Color.White
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = stringResource(
                                        if (vm.isCancellingBuild) R.string.btn_cancelling_build
                                        else R.string.btn_cancel_build
                                    ),
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            } else {
                                Icon(Icons.Rounded.Build, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.btn_start_build),
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        // 3º botão redondo: Instalação de ROM via USB OTG
                        FilledTonalIconButton(
                            onClick = {
                                vm.refreshOtgDevice()
                                showOtgFlashDialog = true
                            },
                            enabled = !vm.isBuilding,
                            shape = CircleShape,
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                            ),
                            modifier = Modifier.size(52.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Usb,
                                contentDescription = stringResource(R.string.cd_otg_flash)
                            )
                        }
                    }
                }
            }
        }
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
                start = 16.dp,
                end = 16.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.section_console),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            enabled = vm.logs.isNotEmpty(),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            modifier = Modifier.defaultMinSize(minWidth = 0.dp, minHeight = 0.dp),
                            onClick = {
                                val payload = buildLogClipboardPayload(
                                    vm.logs,
                                    context.getString(R.string.console_truncated_header)
                                )
                                val message = try {
                                    clipboardManager.setText(AnnotatedString(payload.text))
                                    if (payload.truncated) {
                                        context.getString(R.string.console_copied_truncated)
                                    } else {
                                        copiedMessage
                                    }
                                } catch (_: RuntimeException) {
                                    context.getString(R.string.console_copy_failed)
                                }
                                coroutineScope.launch {
                                    snackbarHostState.showSnackbar(message)
                                }
                            }
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.btn_copy_log),
                                maxLines = 1
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(230.dp)
                            .nestedScroll(consoleScrollConnection)
                            .clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                            .padding(12.dp)
                    ) {
                        LazyColumn(
                            state = consoleListState,
                            modifier = Modifier.pointerInput(consoleListState) {
                                awaitEachGesture {
                                    awaitFirstDown(
                                        requireUnconsumed = false,
                                        pass = PointerEventPass.Initial
                                    )
                                    val firstVisibleIndex = consoleListState.firstVisibleItemIndex
                                    val firstVisibleOffset = consoleListState.firstVisibleItemScrollOffset
                                    consolePointerPressed = true
                                    try {
                                        do {
                                            val event = awaitPointerEvent(PointerEventPass.Initial)
                                        } while (event.changes.any { it.pressed })
                                    } finally {
                                        val listMoved =
                                            firstVisibleIndex != consoleListState.firstVisibleItemIndex ||
                                                firstVisibleOffset != consoleListState.firstVisibleItemScrollOffset
                                        if (listMoved) {
                                            consoleFollowTail = !consoleListState.canScrollForward
                                        }
                                        consolePointerPressed = false
                                    }
                                }
                            }
                        ) {
                            if (consoleLogs.isEmpty()) {
                                item {
                                    Text(
                                        text = stringResource(R.string.console_idle),
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            } else {
                                itemsIndexed(consoleLogs) { _, logLine ->
                                    Text(
                                        text = buildAnnotatedString {
                                            if (isErrorBuildLogLine(logLine)) {
                                                pushStyle(
                                                    SpanStyle(
                                                        color = Color(0xFFFF1744),
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                )
                                            }
                                            append(logLine)
                                            if (isErrorBuildLogLine(logLine)) pop()
                                        },
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        lineHeight = 14.sp,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (!hasAllFilesPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer
                        ),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.perm_storage_banner),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(8.dp))
                            FilledTonalButton(onClick = {
                                val intent = Intent(
                                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    Uri.parse("package:${context.packageName}")
                                )
                                context.startActivity(intent)
                            }, enabled = !vm.isBuilding) {
                                Text(stringResource(R.string.btn_grant))
                            }
                        }
                    }
                }
            }

            // Secao 1: Botoes Stock ROM, Stomo Base, Stomo Devices e Platform-Tools
            item {
                Text(
                    text = stringResource(R.string.section_inputs),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            item {
                ZipSelectorCard(
                    title = stringResource(R.string.btn_stock_rom),
                    subtitle = vm.stockName ?: stringResource(R.string.not_selected),
                    icon = Icons.Rounded.SystemUpdate,
                    isSelected = vm.stockUri != null,
                    enabled = !vm.isBuilding && !vm.isPreparingAddons,
                    onClick = { stockZipPicker.launch(zipMimeTypes) }
                )
            }

            item {
                ZipSelectorCard(
                    title = stringResource(R.string.btn_stomo_base),
                    subtitle = vm.stomoBaseName ?: stringResource(R.string.optional_not_selected),
                    icon = Icons.Rounded.Layers,
                    isSelected = vm.stomoBaseUri != null,
                    enabled = !vm.isBuilding && !vm.isPreparingAddons,
                    linkContentDescription = stringResource(R.string.link_stomo_base_cd),
                    onLinkClick = { openExternalUrl(URL_STOMO_BASE) },
                    onClick = { baseZipPicker.launch(zipMimeTypes) }
                )
            }

            item {
                ZipSelectorCard(
                    title = stringResource(R.string.btn_stomo_devices),
                    subtitle = vm.stomoDevicesName ?: stringResource(R.string.optional_not_selected),
                    icon = Icons.Rounded.Smartphone,
                    isSelected = vm.stomoDevicesUri != null,
                    enabled = !vm.isBuilding && !vm.isPreparingAddons,
                    linkContentDescription = stringResource(R.string.link_stomo_devices_cd),
                    onLinkClick = { openExternalUrl(URL_STOMO_DEVICES) },
                    onClick = { devicesZipPicker.launch(zipMimeTypes) }
                )
            }

            item {
                ZipSelectorCard(
                    title = stringResource(R.string.btn_platform_tools),
                    subtitle = vm.platformToolsName ?: stringResource(R.string.optional_not_selected),
                    icon = Icons.Rounded.Terminal,
                    isSelected = vm.platformToolsUri != null,
                    enabled = !vm.isBuilding && !vm.isPreparingAddons,
                    linkContentDescription = stringResource(R.string.link_platform_tools_cd),
                    onLinkClick = { openExternalUrl(URL_PLATFORM_TOOLS) },
                    onClick = { platformToolsZipPicker.launch(zipMimeTypes) }
                )
            }

            item {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.output_filesystem_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            item {
                val opts = vm.options
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            OutputFilesystem.values().forEach { filesystem ->
                                val selected = opts.outputFilesystem == filesystem
                                val label = when (filesystem) {
                                    OutputFilesystem.AUTOMATIC -> stringResource(R.string.output_filesystem_automatic)
                                    OutputFilesystem.EROFS -> stringResource(R.string.output_filesystem_erofs)
                                    OutputFilesystem.EXT4 -> stringResource(R.string.output_filesystem_ext4)
                                    OutputFilesystem.F2FS -> stringResource(R.string.output_filesystem_f2fs)
                                }
                                Surface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(40.dp)
                                        .selectable(
                                            selected = selected,
                                            enabled = !vm.isBuilding && !vm.isPreparingAddons,
                                            role = Role.RadioButton,
                                            onClick = { vm.selectOutputFilesystem(filesystem) }
                                        ),
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.secondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerHighest
                                    },
                                    contentColor = if (selected) {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    border = BorderStroke(
                                        width = if (selected) 1.5.dp else 1.dp,
                                        color = if (selected) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.outlineVariant
                                    )
                                ) {
                                    Box(
                                        modifier = Modifier.fillMaxSize(),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = label,
                                            fontSize = 11.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                        Text(
                            text = stringResource(R.string.output_filesystem_description),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (opts.outputFilesystem == OutputFilesystem.AUTOMATIC ||
                            opts.outputFilesystem == OutputFilesystem.EROFS
                        ) {
                            Text(
                                text = stringResource(R.string.erofs_compression_label),
                                style = MaterialTheme.typography.labelLarge
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                ErofsCompression.values().forEach { compression ->
                                    val label = when (compression) {
                                        ErofsCompression.LZ4HC -> stringResource(R.string.erofs_compression_lz4hc)
                                        ErofsCompression.LZ4 -> stringResource(R.string.erofs_compression_lz4)
                                        ErofsCompression.LZMA -> stringResource(R.string.erofs_compression_lzma)
                                    }
                                    BuildOptionChip(
                                        label = label,
                                        selected = opts.erofsCompression == compression,
                                        enabled = !vm.isBuilding && !vm.isPreparingAddons,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        vm.updateOptions(opts.copy(erofsCompression = compression))
                                    }
                                }
                            }
                            Text(
                                text = stringResource(R.string.erofs_level_label, opts.erofsLevel),
                                style = MaterialTheme.typography.labelLarge
                            )
                            Slider(
                                value = opts.erofsLevel.toFloat(),
                                onValueChange = { vm.updateOptions(opts.copy(erofsLevel = it.roundToInt())) },
                                valueRange = 0f..9f,
                                steps = 8,
                                enabled = !vm.isBuilding && !vm.isPreparingAddons
                            )
                        }
                        if (opts.outputFilesystem == OutputFilesystem.AUTOMATIC ||
                            opts.outputFilesystem == OutputFilesystem.EXT4 ||
                            opts.outputFilesystem == OutputFilesystem.F2FS
                        ) {
                            Text(
                                text = stringResource(R.string.image_size_mode_label),
                                style = MaterialTheme.typography.labelLarge
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                ImageSizeMode.values().forEach { sizeMode ->
                                    BuildOptionChip(
                                        label = when (sizeMode) {
                                            ImageSizeMode.AUTOMATIC -> stringResource(R.string.image_size_auto)
                                            ImageSizeMode.ORIGINAL -> stringResource(R.string.image_size_original)
                                        },
                                        selected = opts.imageSizeMode == sizeMode,
                                        enabled = !vm.isBuilding && !vm.isPreparingAddons,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        vm.updateOptions(
                                            opts.copy(
                                                imageSizeMode = sizeMode,
                                                ext4Shrink = if (sizeMode == ImageSizeMode.ORIGINAL) false else opts.ext4Shrink
                                            )
                                        )
                                    }
                                }
                            }
                        }
                        if (opts.outputFilesystem == OutputFilesystem.AUTOMATIC ||
                            opts.outputFilesystem == OutputFilesystem.EXT4
                        ) {
                            Text(
                                text = stringResource(R.string.ext4_mode_label),
                                style = MaterialTheme.typography.labelLarge
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(true, false).forEach { readOnly ->
                                    BuildOptionChip(
                                        label = stringResource(
                                            if (readOnly) R.string.ext4_mode_readonly else R.string.ext4_mode_readwrite
                                        ),
                                        selected = opts.ext4ReadOnly == readOnly,
                                        enabled = !vm.isBuilding && !vm.isPreparingAddons,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        vm.updateOptions(opts.copy(ext4ReadOnly = readOnly))
                                    }
                                }
                            }
                            PatchSwitchRow(
                                title = stringResource(R.string.ext4_shrink),
                                desc = stringResource(R.string.ext4_shrink_desc),
                                checked = opts.ext4Shrink,
                                onCheckedChange = { vm.updateOptions(opts.copy(ext4Shrink = it)) },
                                enabled = !vm.isBuilding && !vm.isPreparingAddons &&
                                    opts.imageSizeMode == ImageSizeMode.AUTOMATIC
                            )
                        }
                        Text(
                            text = stringResource(R.string.image_container_format_label),
                            style = MaterialTheme.typography.labelLarge
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ImageContainerFormat.values().forEach { format ->
                                BuildOptionChip(
                                    label = stringResource(
                                        if (format == ImageContainerFormat.RAW) {
                                            R.string.image_container_raw
                                        } else {
                                            R.string.image_container_sparse
                                        }
                                    ),
                                    selected = opts.imageContainerFormat == format,
                                    enabled = !vm.isBuilding && !vm.isPreparingAddons,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    vm.updateOptions(opts.copy(imageContainerFormat = format))
                                }
                            }
                        }
                    }
                }
            }

            // Secao 2: Menu de Patches e Customizacoes
            item {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.section_patches),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            item {
                val opts = vm.options
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    )
                ) {
                    Column(modifier = Modifier.padding(vertical = 8.dp)) {
                        PatchSwitchRow(
                            title = stringResource(R.string.opt_screen_capture),
                            desc = stringResource(R.string.opt_screen_capture_desc),
                            checked = opts.patchScreenCapture,
                            onCheckedChange = { vm.updateOptions(opts.copy(patchScreenCapture = it)) },
                            enabled = !vm.isBuilding && !vm.isPreparingAddons
                        )
                        PatchSwitchRow(
                            title = stringResource(R.string.opt_games_spoof),
                            desc = stringResource(R.string.opt_games_spoof_desc),
                            checked = opts.patchGamesSpoof,
                            onCheckedChange = { vm.updateOptions(opts.copy(patchGamesSpoof = it)) },
                            enabled = !vm.isBuilding && !vm.isPreparingAddons
                        )
                        PatchSwitchRow(
                            title = stringResource(R.string.opt_downgrade),
                            desc = stringResource(R.string.opt_downgrade_desc),
                            checked = opts.patchDowngrade,
                            onCheckedChange = { vm.updateOptions(opts.copy(patchDowngrade = it)) },
                            enabled = !vm.isBuilding && !vm.isPreparingAddons
                        )
                        PatchSwitchRow(
                            title = stringResource(R.string.opt_sig_install),
                            desc = stringResource(R.string.opt_sig_install_desc),
                            checked = opts.patchSignatureInstall,
                            onCheckedChange = { vm.updateOptions(opts.copy(patchSignatureInstall = it)) },
                            enabled = !vm.isBuilding && !vm.isPreparingAddons
                        )
                        PatchSwitchRow(
                            title = stringResource(R.string.opt_runtime_trust),
                            desc = stringResource(R.string.opt_runtime_trust_desc),
                            checked = opts.patchRuntimeTrust,
                            onCheckedChange = { vm.updateOptions(opts.copy(patchRuntimeTrust = it)) },
                            enabled = !vm.isBuilding && !vm.isPreparingAddons
                        )
                        PatchSwitchRow(
                            title = stringResource(R.string.opt_reinstall_auto),
                            desc = stringResource(R.string.opt_reinstall_auto_desc),
                            checked = opts.patchReinstallAuto,
                            onCheckedChange = { vm.updateOptions(opts.copy(patchReinstallAuto = it)) },
                            enabled = !vm.isBuilding && !vm.isPreparingAddons
                        )
                        PatchSwitchRow(
                            title = stringResource(R.string.opt_sysconfig),
                            desc = stringResource(R.string.opt_sysconfig_desc),
                            checked = opts.optSysconfig,
                            onCheckedChange = { vm.updateOptions(opts.copy(optSysconfig = it)) },
                            enabled = !vm.isBuilding && !vm.isPreparingAddons
                        )
                        PatchSwitchRow(
                            title = stringResource(R.string.opt_xml_games),
                            desc = stringResource(R.string.opt_xml_games_desc),
                            checked = opts.optXmlGames,
                            onCheckedChange = { vm.updateOptions(opts.copy(optXmlGames = it)) },
                            enabled = !vm.isBuilding && !vm.isPreparingAddons
                        )
                        PatchSwitchRow(
                            title = stringResource(R.string.opt_setup_wizard),
                            desc = stringResource(R.string.opt_setup_wizard_desc),
                            checked = opts.enableSetupWizard,
                            onCheckedChange = { vm.updateOptions(opts.copy(enableSetupWizard = it)) },
                            enabled = !vm.isBuilding && !vm.isPreparingAddons
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = stringResource(R.string.opt_usb_config),
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = stringResource(R.string.opt_usb_config_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                BuildOptionChip(
                                    label = stringResource(R.string.opt_usb_config_mtp),
                                    selected = opts.usbConfigMode == UsbConfigMode.MTP,
                                    enabled = !vm.isBuilding && !vm.isPreparingAddons,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    vm.updateOptions(opts.copy(usbConfigMode = UsbConfigMode.MTP))
                                }
                                BuildOptionChip(
                                    label = stringResource(R.string.opt_usb_config_adb),
                                    selected = opts.usbConfigMode == UsbConfigMode.ADB,
                                    enabled = !vm.isBuilding && !vm.isPreparingAddons,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    vm.updateOptions(opts.copy(usbConfigMode = UsbConfigMode.ADB))
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                BuildOptionChip(
                                    label = stringResource(R.string.opt_usb_config_both),
                                    selected = opts.usbConfigMode == UsbConfigMode.MTP_ADB,
                                    enabled = !vm.isBuilding && !vm.isPreparingAddons,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    vm.updateOptions(opts.copy(usbConfigMode = UsbConfigMode.MTP_ADB))
                                }
                                BuildOptionChip(
                                    label = stringResource(R.string.opt_usb_config_system),
                                    selected = opts.usbConfigMode == UsbConfigMode.SYSTEM_DEFAULT,
                                    enabled = !vm.isBuilding && !vm.isPreparingAddons,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    vm.updateOptions(opts.copy(usbConfigMode = UsbConfigMode.SYSTEM_DEFAULT))
                                }
                            }
                        }
                    }
                }
            }

            item {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.maintainer_label),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            item {
                val opts = vm.options
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    )
                ) {
                    OutlinedTextField(
                        value = opts.maintainer,
                        onValueChange = vm::updateMaintainer,
                        enabled = !vm.isBuilding && !vm.isPreparingAddons,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        supportingText = {
                            Text(stringResource(R.string.maintainer_restrictions))
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii)
                    )
                }
            }

            item {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.section_questions),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            item {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    )
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        QuestionLinkRow(
                            icon = Icons.Rounded.Info,
                            title = stringResource(R.string.question_about_project),
                            onClick = { openExternalUrl(URL_ABOUT_PROJECT) }
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                        QuestionLinkRow(
                            icon = Icons.Rounded.History,
                            title = stringResource(R.string.question_changelog),
                            onClick = { openExternalUrl(URL_CHANGELOG) }
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                        QuestionLinkRow(
                            icon = Icons.Rounded.VerifiedUser,
                            title = stringResource(R.string.question_spoofs),
                            onClick = { openExternalUrl(URL_SPOOFS) }
                        )
                    }
                }
            }

            item {
                ElevatedCard(
                    onClick = { showDonationDialog = true },
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.VolunteerActivism,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.donation_card_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Text(
                                text = stringResource(R.string.donation_card_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.QrCode2,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
            }

            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp, bottom = 16.dp, start = 8.dp, end = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.footer_thanks),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Button) { openExternalUrl(URL_AUTHOR_TELEGRAM) }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = remember { telegramIconVector() },
                            contentDescription = null,
                            tint = Color(0xFF229ED9),
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "David Allex",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            textDecoration = TextDecoration.Underline
                        )
                    }
                    Row(
                        modifier = Modifier.padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SocialLinkIconButton(
                            icon = remember { youtubeIconVector() },
                            contentDescription = stringResource(R.string.link_youtube_cd),
                            tint = Color.Unspecified,
                            onClick = { openExternalUrl(URL_YOUTUBE) }
                        )
                        SocialLinkIconButton(
                            icon = remember { githubIconVector() },
                            contentDescription = stringResource(R.string.link_github_cd),
                            tint = MaterialTheme.colorScheme.onSurface,
                            onClick = { openExternalUrl(URL_GITHUB) }
                        )
                        SocialLinkIconButton(
                            icon = remember { telegramIconVector() },
                            contentDescription = stringResource(R.string.link_telegram_cd),
                            tint = Color(0xFF229ED9),
                            onClick = { openExternalUrl(URL_TELEGRAM) }
                        )
                    }
                }
            }

        }
    }
}

@Composable
private fun AddonRadioOption(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick, enabled = enabled)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun BuildOptionChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .height(40.dp)
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick
            ),
        shape = RoundedCornerShape(10.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        },
        contentColor = if (selected) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun ZipSelectorCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    isSelected: Boolean,
    enabled: Boolean,
    linkContentDescription: String? = null,
    onLinkClick: (() -> Unit)? = null,
    onClick: () -> Unit
) {
    ElevatedCard(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = if (isSelected)
                MaterialTheme.colorScheme.secondaryContainer
            else
                MaterialTheme.colorScheme.surfaceContainer
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (isSelected)
                    MaterialTheme.colorScheme.onSecondaryContainer
                else
                    MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp)
            )
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
            if (onLinkClick != null) {
                IconButton(
                    onClick = onLinkClick,
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Link,
                        contentDescription = linkContentDescription,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Spacer(Modifier.width(4.dp))
            }
            val zipFileIcon = remember { zipFileIconVector() }
            Icon(
                imageVector = if (isSelected) Icons.Rounded.CheckCircle else zipFileIcon,
                contentDescription = null,
                tint = if (isSelected)
                    MaterialTheme.colorScheme.primary
                else
                    MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun DialogTitle(text: String) {
    DialogBlurBehind()
    Text(text)
}

@Composable
internal fun DialogBlurBehind() {
    val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
    val blurRadius = with(LocalDensity.current) { 28.dp.roundToPx() }
    DisposableEffect(dialogWindow, blurRadius) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dialogWindow != null) {
            val originalAttributes = dialogWindow.attributes
            val originallyBlurred =
                originalAttributes.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND != 0
            dialogWindow.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            dialogWindow.attributes = dialogWindow.attributes.apply {
                this.blurBehindRadius = blurRadius
            }
            onDispose {
                dialogWindow.attributes = dialogWindow.attributes.apply {
                    blurBehindRadius = originalAttributes.blurBehindRadius
                }
                if (!originallyBlurred) {
                    dialogWindow.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                }
            }
        } else {
            onDispose {}
        }
    }
}

@Composable
private fun PatchSwitchRow(
    title: String,
    desc: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = desc,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
private fun QuestionLinkRow(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Icon(
            imageVector = Icons.Rounded.OpenInNew,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun UpdateAvailableIconButton(
    isDownloading: Boolean,
    contentDescription: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.errorContainer,
        border = BorderStroke(1.2.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.7f)),
        modifier = Modifier.size(32.dp)
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            if (isDownloading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.PriorityHigh,
                    contentDescription = contentDescription,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun SocialLinkIconButton(
    icon: ImageVector,
    contentDescription: String,
    tint: Color,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        shadowElevation = 1.dp,
        modifier = Modifier.size(44.dp)
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

private fun zipFileIconVector(): ImageVector =
    ImageVector.Builder(
        name = "ZipFileIcon",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        addPath(
            pathData = PathParser().parsePathString(
                "M6 2C4.9 2 4 2.9 4 4V20C4 21.1 4.9 22 6 22H18C19.1 22 20 21.1 20 20V8.83C20 8.3 19.79 7.79 19.41 7.41L14.59 2.59C14.21 2.21 13.7 2 13.17 2H6ZM6 4H13V9H18V20H6V4Z"
            ).toNodes(),
            pathFillType = PathFillType.EvenOdd,
            fill = SolidColor(Color.Black)
        )
        addPath(
            pathData = PathParser().parsePathString(
                "M8 5H10V7H8ZM10 7H12V9H10ZM8 9H10V11H8ZM10 11H12V13H10ZM8 13.5H12V16.5C12 17.33 11.33 18 10.5 18H9.5C8.67 18 8 17.33 8 16.5V13.5ZM9.25 15V16.5H10.75V15H9.25Z"
            ).toNodes(),
            pathFillType = PathFillType.EvenOdd,
            fill = SolidColor(Color.Black)
        )
    }.build()

private fun telegramIconVector(): ImageVector =
    ImageVector.Builder(
        name = "TelegramIcon",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        addPath(
            pathData = PathParser().parsePathString(
                "M21.93 3.24a1.15 1.15 0 0 0-1.21-.18L2.58 10.17a1.08 1.08 0 0 0 .06 2.02l4.47 1.49 1.72 5.42a1.0 1.0 0 0 0 1.65.41l2.5-2.43 4.55 3.35a1.15 1.15 0 0 0 1.81-.68l2.77-15.43a1.15 1.15 0 0 0-.18-1.08zM18.67 6.82l-8.46 7.59-.35 3.26-1.36-4.26 10.17-6.59z"
            ).toNodes(),
            pathFillType = PathFillType.NonZero,
            fill = SolidColor(Color.Black)
        )
    }.build()

private fun githubIconVector(): ImageVector =
    ImageVector.Builder(
        name = "GitHubIcon",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        addPath(
            pathData = PathParser().parsePathString(
                "M12 2C6.477 2 2 6.484 2 12.017c0 4.425 2.865 8.18 6.839 9.504.5.092.682-.217.682-.483 0-.237-.008-.868-.013-1.703-2.782.605-3.369-1.343-3.369-1.343-.454-1.158-1.11-1.466-1.11-1.466-.908-.62.069-.608.069-.608 1.003.07 1.53 1.032 1.53 1.032.892 1.53 2.341 1.088 2.91.832.092-.647.35-1.088.636-1.338-2.22-.253-4.555-1.113-4.555-4.951 0-1.093.39-1.988 1.029-2.688-.103-.253-.446-1.272.098-2.65 0 0 .84-.27 2.75 1.026A9.564 9.564 0 0 1 12 6.844a9.59 9.59 0 0 1 2.504.337c1.909-1.296 2.747-1.027 2.747-1.027.546 1.379.202 2.398.1 2.651.64.7 1.028 1.595 1.028 2.688 0 3.848-2.339 4.695-4.566 4.943.359.309.678.92.678 1.855 0 1.338-.012 2.419-.012 2.747 0 .268.18.58.688.482A10.02 10.02 0 0 0 22 12.017C22 6.484 17.522 2 12 2z"
            ).toNodes(),
            pathFillType = PathFillType.EvenOdd,
            fill = SolidColor(Color.Black)
        )
    }.build()

private fun youtubeIconVector(): ImageVector =
    ImageVector.Builder(
        name = "YouTubeIcon",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        addPath(
            pathData = PathParser().parsePathString(
                "M22.54 6.67a2.78 2.78 0 0 0-1.95-1.96C18.88 4.25 12 4.25 12 4.25s-6.88 0-8.59.46A2.78 2.78 0 0 0 1.46 6.67 29.0 29.0 0 0 0 1 12a29.0 29.0 0 0 0 .46 5.33 2.78 2.78 0 0 0 1.95 1.96c1.71.46 8.59.46 8.59.46s6.88 0 8.59-.46a2.78 2.78 0 0 0 1.95-1.96A29.0 29.0 0 0 0 23 12a29.0 29.0 0 0 0-.46-5.33z"
            ).toNodes(),
            pathFillType = PathFillType.NonZero,
            fill = SolidColor(Color(0xFFFF0000))
        )
        addPath(
            pathData = PathParser().parsePathString(
                "M9.75 15.27V8.73L15.5 12l-5.75 3.27z"
            ).toNodes(),
            pathFillType = PathFillType.NonZero,
            fill = SolidColor(Color.White)
        )
    }.build()
