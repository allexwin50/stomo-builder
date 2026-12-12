package com.stomo.builder.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Login
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.stomo.builder.R
import com.stomo.builder.otg.OtgRomPackageType
import com.stomo.builder.stock.MotorolaFirmwareItem
import java.io.File
import java.util.Locale

@Composable
fun StockRomDownloaderDialog(
    vm: StomoViewModel,
    onOpenExternalBrowser: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var pendingDownloadItem by remember { mutableStateOf<MotorolaFirmwareItem?>(null) }
    var showCancelDownloadConfirmation by remember { mutableStateOf(false) }

    val confirmItem = pendingDownloadItem
    if (confirmItem != null && !vm.isDownloadingStockRom) {
        AlertDialog(
            onDismissRequest = { pendingDownloadItem = null },
            title = { DialogTitle(stringResource(R.string.stock_dl_confirm_start_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.stock_dl_confirm_start_message,
                        confirmItem.romName
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDownloadItem = null
                    vm.startStockRomDownload(confirmItem)
                }) {
                    Text(stringResource(R.string.stock_dl_btn_download_rom))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDownloadItem = null }) {
                    Text(stringResource(R.string.addon_cancel))
                }
            }
        )
    }

    if (showCancelDownloadConfirmation && vm.isDownloadingStockRom) {
        AlertDialog(
            onDismissRequest = { showCancelDownloadConfirmation = false },
            title = { DialogTitle(stringResource(R.string.stock_dl_confirm_cancel_title)) },
            text = { Text(stringResource(R.string.stock_dl_confirm_cancel_message)) },
            confirmButton = {
                TextButton(onClick = {
                    showCancelDownloadConfirmation = false
                    vm.cancelStockRomDownload()
                }) {
                    Text(stringResource(R.string.stock_dl_btn_confirm_cancel))
                }
            },
            dismissButton = {
                TextButton(onClick = { showCancelDownloadConfirmation = false }) {
                    Text(stringResource(R.string.addon_cancel))
                }
            }
        )
    }

    val isStockConfirmOpen =
        (confirmItem != null && !vm.isDownloadingStockRom) ||
        (showCancelDownloadConfirmation && vm.isDownloadingStockRom)

    Dialog(
        onDismissRequest = { if (!vm.isDownloadingStockRom) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        DialogBlurBehind()
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .heightIn(max = 680.dp)
                .then(if (isStockConfirmOpen) Modifier.blur(8.dp) else Modifier),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CloudDownload,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = stringResource(R.string.stock_dl_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = onDismiss,
                        enabled = !vm.isDownloadingStockRom
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = null)
                    }
                }

                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // 1. Mandatory Motorola Login Card
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = if (vm.isMotoLoggedIn) {
                                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f)
                            } else {
                                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
                            }
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = if (vm.isMotoLoggedIn) Icons.Rounded.CheckCircle else Icons.Rounded.Login,
                                    contentDescription = null,
                                    tint = if (vm.isMotoLoggedIn) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.error
                                    }
                                )
                                Text(
                                    text = stringResource(
                                        if (vm.isMotoLoggedIn) R.string.stock_dl_login_active
                                        else R.string.stock_dl_login_required
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (!vm.isMotoLoggedIn) {
                                Text(
                                    text = stringResource(R.string.stock_dl_login_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Button(
                                    onClick = { vm.openMotoBrowserLogin(onOpenExternalBrowser) },
                                    enabled = !vm.isPreparingMotoLogin && !vm.isValidatingMotoLogin && !vm.isDownloadingStockRom,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    if (vm.isPreparingMotoLogin || vm.isValidatingMotoLogin) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp,
                                            color = MaterialTheme.colorScheme.onPrimary
                                        )
                                        Spacer(Modifier.width(8.dp))
                                    } else {
                                        Icon(Icons.Rounded.OpenInNew, contentDescription = null)
                                        Spacer(Modifier.width(8.dp))
                                    }
                                    Text(
                                        stringResource(
                                            if (vm.isValidatingMotoLogin) R.string.stock_dl_validating_login
                                            else R.string.stock_dl_btn_login
                                        )
                                    )
                                }
                                if (vm.waitingForBrowserLogin) {
                                    Text(
                                        text = stringResource(R.string.stock_dl_browser_waiting_hint),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    OutlinedTextField(
                                        value = vm.manualMotoCallbackInput,
                                        onValueChange = vm::updateManualMotoCallbackInput,
                                        label = { Text(stringResource(R.string.stock_dl_manual_callback_label)) },
                                        singleLine = true,
                                        enabled = !vm.isValidatingMotoLogin,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    if (vm.manualMotoCallbackInput.isNotBlank()) {
                                        FilledTonalButton(
                                            onClick = vm::submitManualMotoCallback,
                                            enabled = !vm.isValidatingMotoLogin,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text(stringResource(R.string.stock_dl_btn_confirm_login))
                                        }
                                    }
                                }
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    TextButton(
                                        onClick = vm::logoutMotoSession,
                                        enabled = !vm.isSearchingStockRom && !vm.isDownloadingStockRom
                                    ) {
                                        Icon(
                                            Icons.Rounded.Logout,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(R.string.stock_dl_btn_logout))
                                    }
                                }
                            }
                        }
                    }

                    // 2. Visible XT... Model Code Field (auto-detected)
                    OutlinedTextField(
                        value = vm.stockModelCode,
                        onValueChange = vm::updateStockModelCode,
                        label = { Text(stringResource(R.string.stock_dl_model_label)) },
                        placeholder = { Text("XT2401-1") },
                        supportingText = { Text(stringResource(R.string.stock_dl_model_hint)) },
                        singleLine = true,
                        enabled = !vm.isSearchingStockRom && !vm.isDownloadingStockRom,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Characters,
                            keyboardType = KeyboardType.Ascii
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )

                    // 3. Masked IMEI Field (****) with *#06# tip
                    OutlinedTextField(
                        value = vm.stockImeiInput,
                        onValueChange = vm::updateStockImeiInput,
                        label = { Text(stringResource(R.string.stock_dl_imei_label)) },
                        placeholder = { Text("***************") },
                        supportingText = { Text(stringResource(R.string.stock_dl_imei_dial_hint)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation('*'),
                        enabled = !vm.isSearchingStockRom && !vm.isDownloadingStockRom,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth()
                    )

                    // 4. Global Search Toggle (like ROMFlow)
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Public,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.stock_dl_global_search_title),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = stringResource(R.string.stock_dl_global_search_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Switch(
                                checked = vm.stockGlobalSearch,
                                onCheckedChange = vm::updateStockGlobalSearch,
                                enabled = !vm.isSearchingStockRom && !vm.isDownloadingStockRom
                            )
                        }
                    }

                    // 5. Search Button (requires login)
                    Button(
                        onClick = vm::searchMotorolaStockRom,
                        enabled = vm.isMotoLoggedIn &&
                            !vm.isSearchingStockRom &&
                            !vm.isDownloadingStockRom &&
                            vm.stockModelCode.isNotBlank() &&
                            vm.stockImeiInput.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        if (vm.isSearchingStockRom) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(Modifier.width(8.dp))
                        } else {
                            Icon(Icons.Rounded.Search, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            stringResource(
                                if (vm.isSearchingStockRom) R.string.stock_dl_searching
                                else R.string.stock_dl_btn_search
                            )
                        )
                    }

                    // Status / Error Feedback
                    vm.stockSearchStatus?.let { status ->
                        Text(
                            text = status,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    vm.stockSearchError?.let { err ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }

                    // Active Download Progress
                    if (vm.isDownloadingStockRom) {
                        val progress = vm.stockDownloadProgress
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                            )
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.stock_dl_downloading_label, vm.downloadingStockName.orEmpty()),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val pct = progress?.percent
                                if (pct != null) {
                                    LinearProgressIndicator(
                                        progress = { pct / 100f },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                } else {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                }
                                if (progress != null) {
                                    val downMb = progress.downloadedBytes / (1024.0 * 1024.0)
                                    val totMb = progress.totalBytes / (1024.0 * 1024.0)
                                    val speedMb = progress.speedBytesPerSec / (1024.0 * 1024.0)
                                    val summary = if (progress.totalBytes > 0L) {
                                        String.format(
                                            Locale.US,
                                            "%d%% • %.1f / %.1f MB • %.2f MB/s",
                                            progress.percent ?: 0,
                                            downMb,
                                            totMb,
                                            speedMb
                                        )
                                    } else {
                                        String.format(Locale.US, "%.1f MB • %.2f MB/s", downMb, speedMb)
                                    }
                                    Text(
                                        text = summary,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                                OutlinedButton(
                                    onClick = { showCancelDownloadConfirmation = true },
                                    modifier = Modifier.align(Alignment.End)
                                ) {
                                    Text(stringResource(R.string.btn_cancel))
                                }
                            }
                        }
                    }

                    // Completed Download Banner
                    vm.lastDownloadedStockFile?.let { file: File ->
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer
                            )
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.stock_dl_saved_banner, file.name),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                FilledTonalButton(
                                    onClick = {
                                        vm.useDownloadedStockRom(file)
                                        onDismiss()
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(stringResource(R.string.stock_dl_use_for_build))
                                }
                            }
                        }
                    }

                    // Firmware Results List
                    if (vm.stockSearchResults.isNotEmpty()) {
                        HorizontalDivider()
                        Text(
                            text = stringResource(R.string.stock_dl_results_title, vm.stockSearchResults.size),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        vm.stockSearchResults.forEach { fw ->
                            FirmwareResultCard(
                                item = fw,
                                enabled = !vm.isDownloadingStockRom,
                                onDownload = { pendingDownloadItem = fw }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FirmwareResultCard(
    item: MotorolaFirmwareItem,
    enabled: Boolean,
    onDownload: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${item.marketName} (${item.carrier.uppercase()})",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                if (item.sizeBytes > 0L) {
                    val gb = item.sizeBytes / (1024.0 * 1024.0 * 1024.0)
                    Text(
                        text = String.format(Locale.US, "%.2f GB", gb),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
            Text(
                text = item.romName,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (item.fingerPrint.isNotBlank()) {
                Text(
                    text = item.fingerPrint,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (item.publishDate.isNotBlank()) {
                Text(
                    text = item.publishDate,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(4.dp))
            FilledTonalButton(
                onClick = onDownload,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Rounded.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.stock_dl_btn_download_rom))
            }
        }
    }
}

@Composable
fun UsbOtgFlashDialog(
    vm: StomoViewModel,
    onPickZip: () -> Unit,
    onRequestUsbPermission: () -> Unit,
    onDismiss: () -> Unit
) {
    var showStartOtgConfirmation by remember { mutableStateOf(false) }
    var showCancelOtgConfirmation by remember { mutableStateOf(false) }

    val activePlan = vm.otgFlashPlan
    if (showStartOtgConfirmation && !vm.isFlashingOtg && activePlan != null) {
        val typeLabel = if (activePlan.packageType == OtgRomPackageType.STOMO_OS) "Stomo OS" else "Motorola Stock ROM"
        AlertDialog(
            onDismissRequest = { showStartOtgConfirmation = false },
            title = { DialogTitle(stringResource(R.string.otg_confirm_start_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.otg_confirm_start_message,
                        typeLabel,
                        activePlan.steps.size
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showStartOtgConfirmation = false
                    vm.startOtgFlash()
                }) {
                    Text(stringResource(R.string.otg_btn_start_flash))
                }
            },
            dismissButton = {
                TextButton(onClick = { showStartOtgConfirmation = false }) {
                    Text(stringResource(R.string.addon_cancel))
                }
            }
        )
    }

    if (showCancelOtgConfirmation && vm.isFlashingOtg) {
        AlertDialog(
            onDismissRequest = { showCancelOtgConfirmation = false },
            title = { DialogTitle(stringResource(R.string.otg_confirm_cancel_title)) },
            text = { Text(stringResource(R.string.otg_confirm_cancel_message)) },
            confirmButton = {
                TextButton(onClick = {
                    showCancelOtgConfirmation = false
                    vm.cancelOtgFlash()
                }) {
                    Text(stringResource(R.string.otg_btn_cancel_flash))
                }
            },
            dismissButton = {
                TextButton(onClick = { showCancelOtgConfirmation = false }) {
                    Text(stringResource(R.string.addon_cancel))
                }
            }
        )
    }

    val isOtgConfirmOpen =
        (showStartOtgConfirmation && !vm.isFlashingOtg && activePlan != null) ||
        (showCancelOtgConfirmation && vm.isFlashingOtg)

    Dialog(
        onDismissRequest = { if (!vm.isFlashingOtg) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        DialogBlurBehind()
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .heightIn(max = 680.dp)
                .then(if (isOtgConfirmOpen) Modifier.blur(8.dp) else Modifier),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Usb,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = stringResource(R.string.otg_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = onDismiss,
                        enabled = !vm.isFlashingOtg
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = null)
                    }
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = stringResource(R.string.otg_info_banner),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                val device = vm.otgConnectedDevice
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (device?.hasPermission == true) {
                            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        }
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = device?.label ?: stringResource(R.string.otg_no_device),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                val subtitle = when {
                                    device == null -> stringResource(R.string.otg_connect_hint)
                                    !device.hasPermission -> stringResource(R.string.otg_permission_needed)
                                    device.productName != null -> stringResource(R.string.otg_device_ready_product, device.productName)
                                    else -> stringResource(R.string.otg_device_ready)
                                }
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(
                                onClick = vm::refreshOtgDevice,
                                enabled = !vm.isFlashingOtg
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null)
                            }
                        }
                        if (device != null && !device.hasPermission) {
                            FilledTonalButton(
                                onClick = onRequestUsbPermission,
                                enabled = !vm.isFlashingOtg,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(stringResource(R.string.otg_btn_grant_usb))
                            }
                        }
                    }
                }

                OutlinedButton(
                    onClick = onPickZip,
                    enabled = !vm.isFlashingOtg && !vm.isInspectingOtgZip,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.FolderZip, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = vm.otgZipName ?: stringResource(R.string.otg_btn_select_zip),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.otg_keep_data_title),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = stringResource(R.string.otg_keep_data_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = vm.otgKeepUserData,
                        onCheckedChange = vm::updateOtgKeepUserData,
                        enabled = !vm.isFlashingOtg && !vm.isInspectingOtgZip
                    )
                }

                if (vm.isInspectingOtgZip) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text(
                            text = stringResource(R.string.otg_inspecting_zip),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                } else {
                    vm.otgFlashPlan?.let { plan ->
                        val typeLabel = if (plan.packageType == OtgRomPackageType.STOMO_OS) "Stomo OS" else "Motorola Stock ROM"
                        Text(
                            text = stringResource(R.string.otg_plan_summary, typeLabel, plan.steps.size, plan.sourceDescriptor),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                vm.otgError?.let { err ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                vm.otgFlashProgress?.let { prog ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        LinearProgressIndicator(
                            progress = {
                                if (prog.totalSteps > 0) prog.currentStep.toFloat() / prog.totalSteps.toFloat() else 0f
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = "${prog.currentStep}/${prog.totalSteps} • ${prog.currentLabel}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (vm.otgLogs.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp)
                    ) {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            items(vm.otgLogs) { line ->
                                Text(
                                    text = line,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    lineHeight = 14.sp
                                )
                            }
                        }
                    }
                }

                Button(
                    onClick = {
                        if (vm.isFlashingOtg) showCancelOtgConfirmation = true
                        else showStartOtgConfirmation = true
                    },
                    enabled = if (vm.isFlashingOtg) {
                        true
                    } else {
                        device?.hasPermission == true && vm.otgFlashPlan != null && !vm.isInspectingOtgZip
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (vm.isFlashingOtg) Color(0xFFC62828) else Color(0xFF2E7D32),
                        contentColor = Color.White
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (vm.isFlashingOtg) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = Color.White
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.otg_btn_cancel_flash))
                    } else {
                        Icon(Icons.Rounded.Usb, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.otg_btn_start_flash))
                    }
                }
            }
        }
    }
}
