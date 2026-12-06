package com.stomo.builder.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.stomo.builder.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: StomoViewModel = viewModel()) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val consoleListState = rememberLazyListState()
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
    var showStockSourceDialog by remember { mutableStateOf(false) }
    var showStartBuildConfirmation by remember { mutableStateOf(false) }
    var showCancelBuildConfirmation by remember { mutableStateOf(false) }
    var consolePointerPressed by remember { mutableStateOf(false) }
    var consoleFollowTail by remember { mutableStateOf(true) }
    var hasAllFilesPermission by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()
        )
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasAllFilesPermission =
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val stockZipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        vm.onSelectStock(uri)
    }
    val stockFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        vm.onSelectStock(uri)
    }
    val devicesPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        vm.onSelectStomoDevices(uri)
    }
    val basePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        vm.onSelectStomoBase(uri)
    }
    LaunchedEffect(vm.logs.size) {
        if (vm.logs.isNotEmpty() && consoleFollowTail && !consolePointerPressed) {
            consoleListState.animateScrollToItem(vm.logs.lastIndex)
        }
    }

    if (showStartBuildConfirmation) {
        AlertDialog(
            onDismissRequest = { showStartBuildConfirmation = false },
            title = { Text(stringResource(R.string.confirm_start_build_title)) },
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

    if (showCancelBuildConfirmation) {
        AlertDialog(
            onDismissRequest = { showCancelBuildConfirmation = false },
            title = { Text(stringResource(R.string.confirm_cancel_build_title)) },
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

    if (showStockSourceDialog) {
        AlertDialog(
            onDismissRequest = { showStockSourceDialog = false },
            title = { Text(stringResource(R.string.stock_select_source_title)) },
            confirmButton = {
                TextButton(onClick = {
                    showStockSourceDialog = false
                    stockZipPicker.launch(arrayOf("application/zip", "application/octet-stream"))
                }) {
                    Text(stringResource(R.string.stock_select_zip))
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showStockSourceDialog = false
                    stockFolderPicker.launch(null)
                }) {
                    Text(stringResource(R.string.stock_select_folder))
                }
            }
        )
    }

    if (vm.isPreparingAddons) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.addon_loading_title)) },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(16.dp))
                    Text(stringResource(R.string.addon_loading_message))
                }
            },
            confirmButton = {}
        )
    } else if (vm.addonPreparationError != null) {
        AlertDialog(
            onDismissRequest = vm::dismissAddonPreparationError,
            title = { Text(stringResource(R.string.addon_error_title)) },
            text = { Text(vm.addonPreparationError.orEmpty()) },
            confirmButton = {
                TextButton(onClick = vm::dismissAddonPreparationError) {
                    Text(stringResource(R.string.addon_confirm))
                }
            }
        )
    } else if (vm.showAddonSelectionDialog) {
        vm.addonCatalog?.let { catalog ->
            AlertDialog(
                onDismissRequest = vm::cancelAddonSelection,
                title = { Text(stringResource(R.string.addon_dialog_title)) },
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
                                onClick = { vm.selectBaseVersion(null) }
                            )
                            catalog.androidVersions.forEach { version ->
                                AddonRadioOption(
                                    label = version,
                                    selected = vm.selectedBaseVersion == version,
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
                                onClick = { vm.selectDeviceVariant(null) }
                            )
                            catalog.deviceVariants.forEach { variant ->
                                AddonRadioOption(
                                    label = variant,
                                    selected = vm.selectedDeviceVariant == variant,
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

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.app_name),
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.app_subtitle),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                colors = TopAppBarDefaults.largeTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        bottomBar = {
            Surface(
                tonalElevation = 3.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
            ) {
                Button(
                    onClick = {
                        if (vm.isBuilding) {
                            showCancelBuildConfirmation = true
                        } else {
                            showStartBuildConfirmation = true
                        }
                    },
                    enabled = vm.stockUri != null && !vm.isCancellingBuild && !vm.isPreparingAddons,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                        .height(56.dp)
                ) {
                    if (vm.isBuilding) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.5.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            stringResource(
                                if (vm.isCancellingBuild) R.string.btn_cancelling_build
                                else R.string.btn_cancel_build
                            ),
                            fontWeight = FontWeight.SemiBold
                        )
                    } else {
                        Icon(Icons.Rounded.Build, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.btn_start_build), fontWeight = FontWeight.SemiBold)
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
                        IconButton(
                            enabled = vm.logs.isNotEmpty(),
                            onClick = {
                                consoleFollowTail = false
                                coroutineScope.launch { consoleListState.animateScrollToItem(0) }
                            }
                        ) {
                            Icon(
                                Icons.Rounded.ArrowUpward,
                                contentDescription = stringResource(R.string.console_scroll_start)
                            )
                        }
                        IconButton(
                            enabled = vm.logs.isNotEmpty(),
                            onClick = {
                                consoleFollowTail = true
                                vm.logs.lastIndex.takeIf { it >= 0 }?.let { lastIndex ->
                                    coroutineScope.launch {
                                        consoleListState.animateScrollToItem(lastIndex)
                                    }
                                }
                            }
                        ) {
                            Icon(
                                Icons.Rounded.ArrowDownward,
                                contentDescription = stringResource(R.string.console_scroll_end)
                            )
                        }
                        TextButton(
                            enabled = vm.logs.isNotEmpty(),
                            onClick = {
                                clipboardManager.setText(AnnotatedString(vm.logs.joinToString("\n")))
                                coroutineScope.launch {
                                    snackbarHostState.showSnackbar(copiedMessage)
                                }
                            }
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.btn_copy_log))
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
                            if (vm.logs.isEmpty()) {
                                item {
                                    Text(
                                        text = stringResource(R.string.console_idle),
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            } else {
                                itemsIndexed(vm.logs) { _, logLine ->
                                    Text(
                                        text = logLine,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        lineHeight = 14.sp,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = vm::toggleBuildPause,
                            enabled = vm.isBuilding && !vm.isCancellingBuild,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                if (vm.isBuildPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                contentDescription = null
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                stringResource(
                                    if (vm.isBuildPaused) R.string.btn_resume_build
                                    else R.string.btn_pause_build
                                ),
                                maxLines = 1
                            )
                        }
                        FilledTonalButton(
                            onClick = {
                                coroutineScope.launch {
                                    try {
                                        vm.openDirectory("/data/STOMO")
                                    } catch (error: CancellationException) {
                                        throw error
                                    } catch (_: Exception) {
                                        snackbarHostState.showSnackbar(
                                            context.getString(R.string.directory_open_error, "/data/STOMO")
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.btn_open_project), maxLines = 1)
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = {
                                coroutineScope.launch {
                                    try {
                                        vm.openDirectory(vm.buildOutputDir.absolutePath)
                                    } catch (error: CancellationException) {
                                        throw error
                                    } catch (_: Exception) {
                                        snackbarHostState.showSnackbar(
                                            context.getString(
                                                R.string.directory_open_error,
                                                vm.buildOutputDir.absolutePath
                                            )
                                        )
                                    }
                                }
                            },
                            enabled = vm.buildOutputDir.isDirectory,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.btn_open_build_folder), maxLines = 1)
                        }
                        FilledTonalButton(
                            onClick = {
                                coroutineScope.launch {
                                    try {
                                        vm.openDirectory(vm.decompiledImagesDir.absolutePath)
                                    } catch (error: CancellationException) {
                                        throw error
                                    } catch (_: Exception) {
                                        snackbarHostState.showSnackbar(
                                            context.getString(
                                                R.string.directory_open_error,
                                                vm.decompiledImagesDir.absolutePath
                                            )
                                        )
                                    }
                                }
                            },
                            enabled = vm.decompiledImagesDir.isDirectory,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.btn_open_decompiled), maxLines = 1)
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
                            }) {
                                Text(stringResource(R.string.btn_grant))
                            }
                        }
                    }
                }
            }

            // Secao 1: Botoes Stock ROM, Stomo Devices e Stomo Base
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
                    subtitle = vm.stockName?.let { name ->
                        if (vm.stockIsFolder) {
                            stringResource(R.string.stock_folder_selected, name)
                        } else {
                            name
                        }
                    } ?: stringResource(R.string.not_selected),
                    icon = Icons.Rounded.SystemUpdate,
                    isSelected = vm.stockUri != null,
                    onClick = { showStockSourceDialog = true }
                )
            }

            item {
                ZipSelectorCard(
                    title = stringResource(R.string.btn_stomo_devices),
                    subtitle = vm.stomoDevicesName ?: stringResource(R.string.optional_not_selected),
                    icon = Icons.Rounded.Smartphone,
                    isSelected = vm.stomoDevicesUri != null,
                    onClick = { devicesPicker.launch(arrayOf("application/zip", "application/octet-stream")) }
                )
            }

            item {
                ZipSelectorCard(
                    title = stringResource(R.string.btn_stomo_base),
                    subtitle = vm.stomoBaseName ?: stringResource(R.string.optional_not_selected),
                    icon = Icons.Rounded.Layers,
                    isSelected = vm.stomoBaseUri != null,
                    onClick = { basePicker.launch(arrayOf("application/zip", "application/octet-stream")) }
                )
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
                            onCheckedChange = { vm.updateOptions(opts.copy(patchScreenCapture = it)) }
                        )
                        PatchSwitchRow(
                            title = stringResource(R.string.opt_games_spoof),
                            desc = stringResource(R.string.opt_games_spoof_desc),
                            checked = opts.patchGamesSpoof,
                            onCheckedChange = { vm.updateOptions(opts.copy(patchGamesSpoof = it)) }
                        )
                        PatchSwitchRow(
                            title = stringResource(R.string.opt_downgrade),
                            desc = stringResource(R.string.opt_downgrade_desc),
                            checked = opts.patchDowngrade,
                            onCheckedChange = { vm.updateOptions(opts.copy(patchDowngrade = it)) }
                        )
                        PatchSwitchRow(
                            title = stringResource(R.string.opt_sig_install),
                            desc = stringResource(R.string.opt_sig_install_desc),
                            checked = opts.patchSignatureInstall,
                            onCheckedChange = { vm.updateOptions(opts.copy(patchSignatureInstall = it)) }
                        )
                        PatchSwitchRow(
                            title = stringResource(R.string.opt_runtime_trust),
                            desc = stringResource(R.string.opt_runtime_trust_desc),
                            checked = opts.patchRuntimeTrust,
                            onCheckedChange = { vm.updateOptions(opts.copy(patchRuntimeTrust = it, patchReinstallAuto = it)) }
                        )
                        PatchSwitchRow(
                            title = stringResource(R.string.opt_fw_sig),
                            desc = stringResource(R.string.opt_fw_sig_desc),
                            checked = opts.patchFrameworkSignature,
                            onCheckedChange = { vm.updateOptions(opts.copy(patchFrameworkSignature = it)) }
                        )
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                        PatchSwitchRow(
                            title = stringResource(R.string.opt_debloater),
                            desc = stringResource(R.string.opt_debloater_desc),
                            checked = opts.enableDebloater,
                            onCheckedChange = { vm.updateOptions(opts.copy(enableDebloater = it)) }
                        )
                        PatchSwitchRow(
                            title = stringResource(R.string.opt_build_prop),
                            desc = stringResource(R.string.opt_build_prop_desc),
                            checked = opts.optBuildProp,
                            onCheckedChange = { vm.updateOptions(opts.copy(optBuildProp = it)) }
                        )
                        PatchSwitchRow(
                            title = stringResource(R.string.opt_sysconfig),
                            desc = stringResource(R.string.opt_sysconfig_desc),
                            checked = opts.optSysconfig,
                            onCheckedChange = { vm.updateOptions(opts.copy(optSysconfig = it)) }
                        )
                        PatchSwitchRow(
                            title = stringResource(R.string.opt_xml_games),
                            desc = stringResource(R.string.opt_xml_games_desc),
                            checked = opts.optXmlGames,
                            onCheckedChange = { vm.updateOptions(opts.copy(optXmlGames = it)) }
                        )
                        PatchSwitchRow(
                            title = stringResource(R.string.opt_drm_fix),
                            desc = stringResource(R.string.opt_drm_fix_desc),
                            checked = opts.optRemoveOemCrypto,
                            onCheckedChange = { vm.updateOptions(opts.copy(optRemoveOemCrypto = it)) }
                        )
                        PatchSwitchRow(
                            title = stringResource(R.string.opt_wallpapers),
                            desc = stringResource(R.string.opt_wallpapers_desc),
                            checked = opts.fixWallpapers,
                            onCheckedChange = { vm.updateOptions(opts.copy(fixWallpapers = it)) }
                        )
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                        PatchSwitchRow(
                            title = stringResource(R.string.opt_vbmeta),
                            desc = stringResource(R.string.opt_vbmeta_desc),
                            checked = opts.patchVbmeta,
                            onCheckedChange = { vm.updateOptions(opts.copy(patchVbmeta = it)) }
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
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun ZipSelectorCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    ElevatedCard(
        onClick = onClick,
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
            Icon(
                imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.FolderOpen,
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
private fun PatchSwitchRow(
    title: String,
    desc: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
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
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
