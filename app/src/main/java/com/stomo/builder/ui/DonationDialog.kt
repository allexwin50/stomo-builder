package com.stomo.builder.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.VolunteerActivism
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.stomo.builder.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

private enum class DonationMethod(
    val label: String,
    val brandColor: Color,
    val fileName: String
) {
    PICPAY(
        label = "PicPay",
        brandColor = Color(0xFF11C76F),
        fileName = "StomoEngine_PicPay_QR.png"
    ),
    PAYPAL(
        label = "PayPal",
        brandColor = Color(0xFF0070BA),
        fileName = "StomoEngine_PayPal_QR.png"
    )
}

@Composable
internal fun DonationDialog(
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedMethod by remember { mutableStateOf(DonationMethod.PICPAY) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var isStatusError by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }

    val picpayRawBitmap = remember { buildPicpayStyledBitmap(DonationQrAssets.picpayPngBytes()) }
    val picpayBitmap = remember(picpayRawBitmap) { picpayRawBitmap?.asImageBitmap() }
    val paypalBitmap = remember { decodeQrImageBitmap(DonationQrAssets.paypalPngBytes()) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        DialogBlurBehind()
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 420.dp),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 8.dp,
            border = BorderStroke(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(selectedMethod.brandColor.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.VolunteerActivism,
                                contentDescription = null,
                                tint = selectedMethod.brandColor,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Column {
                            Text(
                                text = stringResource(R.string.donation_dialog_title),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = stringResource(R.string.donation_dialog_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.donation_btn_close)
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        DonationMethod.entries.forEach { method ->
                            val isSelected = selectedMethod == method
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(role = Role.Tab) {
                                        selectedMethod = method
                                        statusMessage = null
                                        isStatusError = false
                                    },
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSelected) method.brandColor else Color.Transparent,
                                contentColor = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxSize(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.QrCode2,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = method.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }
                }

                AnimatedContent(
                    targetState = selectedMethod,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "DonationQrSwitcher"
                ) { method ->
                    val qrBitmap = when (method) {
                        DonationMethod.PICPAY -> picpayBitmap
                        DonationMethod.PAYPAL -> paypalBitmap
                    }
                    val hintText = when (method) {
                        DonationMethod.PICPAY -> stringResource(R.string.donation_picpay_hint)
                        DonationMethod.PAYPAL -> stringResource(R.string.donation_paypal_hint)
                    }

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth(0.84f)
                                .aspectRatio(1f),
                            shape = RoundedCornerShape(24.dp),
                            color = Color.White,
                            shadowElevation = 4.dp,
                            border = BorderStroke(
                                width = 2.dp,
                                color = method.brandColor.copy(alpha = 0.65f)
                            )
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(14.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                if (qrBitmap != null) {
                                    Image(
                                        bitmap = qrBitmap,
                                        contentDescription = method.label,
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                            }
                        }

                        Text(
                            text = hintText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 8.dp)
                        )
                    }
                }

                statusMessage?.let { message ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (isStatusError) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            selectedMethod.brandColor.copy(alpha = 0.14f)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (isStatusError) {
                                    Icons.Rounded.ErrorOutline
                                } else {
                                    Icons.Rounded.CheckCircle
                                },
                                contentDescription = null,
                                tint = if (isStatusError) {
                                    MaterialTheme.colorScheme.onErrorContainer
                                } else {
                                    selectedMethod.brandColor
                                },
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = message,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isStatusError) {
                                    MaterialTheme.colorScheme.onErrorContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(stringResource(R.string.donation_btn_close))
                    }
                    Button(
                        onClick = {
                            if (isSaving) return@Button
                            val method = selectedMethod
                            isSaving = true
                            scope.launch {
                                val bytes = when (method) {
                                    DonationMethod.PICPAY -> picpayRawBitmap?.let(::bitmapToPngBytes)
                                        ?: DonationQrAssets.picpayPngBytes()
                                    DonationMethod.PAYPAL -> DonationQrAssets.paypalPngBytes()
                                }
                                val savedPath = withContext(Dispatchers.IO) {
                                    saveQrImageToDownloads(context, method.fileName, bytes)
                                }
                                isSaving = false
                                if (savedPath != null) {
                                    isStatusError = false
                                    statusMessage = context.getString(R.string.donation_qr_saved, savedPath)
                                } else {
                                    isStatusError = true
                                    statusMessage = context.getString(R.string.donation_qr_save_error)
                                }
                            }
                        },
                        enabled = !isSaving,
                        modifier = Modifier.weight(1.35f),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = selectedMethod.brandColor,
                            contentColor = Color.White
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.donation_btn_save_qr))
                    }
                }
            }
        }
    }
}

private fun decodeQrImageBitmap(pngBytes: ByteArray): ImageBitmap? {
    return runCatching {
        BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size)?.asImageBitmap()
    }.getOrNull()
}

private fun bitmapToPngBytes(bitmap: Bitmap): ByteArray? {
    return runCatching {
        ByteArrayOutputStream().use { out ->
            if (bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) out.toByteArray() else null
        }
    }.getOrNull()
}

private fun buildPicpayStyledBitmap(pngBytes: ByteArray): Bitmap? {
    return runCatching {
        val raw = BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size) ?: return null
        val w = raw.width
        val h = raw.height

        fun isDark(px: Int): Boolean {
            if (AndroidColor.alpha(px) < 128) return false
            return AndroidColor.red(px) < 245 ||
                AndroidColor.green(px) < 245 ||
                AndroidColor.blue(px) < 245
        }

        var minX = w
        var maxX = 0
        var minY = h
        var maxY = 0
        val row = IntArray(w)
        for (y in 0 until h) {
            raw.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                if (isDark(row[x])) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }

        val contentW = maxX - minX + 1
        val contentH = maxY - minY + 1
        val hasValidBounds = contentW > w / 2 && contentH > h / 2
        val contentSize = if (hasValidBounds) maxOf(contentW, contentH) else minOf(w, h)
        // Match PayPal's quiet-zone ratio (16px margin around 594px QR = ~2.69% of QR body).
        val targetMargin = (contentSize * (16f / 594f)).roundToInt().coerceAtLeast(0)
        val outSize = (contentSize + targetMargin * 2).coerceAtLeast(1)

        val out = Bitmap.createBitmap(outSize, outSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(AndroidColor.WHITE)

        if (hasValidBounds) {
            val srcLeft = (minX - targetMargin).coerceAtLeast(0)
            val srcTop = (minY - targetMargin).coerceAtLeast(0)
            val srcRight = (maxX + 1 + targetMargin).coerceAtMost(w)
            val srcBottom = (maxY + 1 + targetMargin).coerceAtMost(h)
            val dstLeft = (srcLeft - (minX - targetMargin)).toFloat()
            val dstTop = (srcTop - (minY - targetMargin)).toFloat()
            val dstRight = dstLeft + (srcRight - srcLeft)
            val dstBottom = dstTop + (srcBottom - srcTop)
            canvas.drawBitmap(
                raw,
                android.graphics.Rect(srcLeft, srcTop, srcRight, srcBottom),
                RectF(dstLeft, dstTop, dstRight, dstBottom),
                Paint(Paint.FILTER_BITMAP_FLAG)
            )
        } else {
            canvas.drawBitmap(raw, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
        }

        // Draw centered PicPay emblem sized to ~17% of QR body (~9x9 of 53 modules),
        // well within QR Version 9-M error correction capacity on every RS block.
        val cx = outSize / 2f
        val cy = outSize / 2f
        val badgeSize = contentSize * 0.17f
        val badgeHalf = badgeSize / 2f
        val innerSize = badgeSize * 0.82f
        val innerHalf = innerSize / 2f
        val picpayGreen = AndroidColor.parseColor("#11C76F")

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        fillPaint.color = AndroidColor.WHITE
        val outerRect = RectF(cx - badgeHalf, cy - badgeHalf, cx + badgeHalf, cy + badgeHalf)
        canvas.drawRoundRect(outerRect, badgeSize * 0.24f, badgeSize * 0.24f, fillPaint)

        fillPaint.color = picpayGreen
        val innerRect = RectF(cx - innerHalf, cy - innerHalf, cx + innerHalf, cy + innerHalf)
        canvas.drawRoundRect(innerRect, innerSize * 0.24f, innerSize * 0.24f, fillPaint)

        // Geometric bold white "P" glyph (font-independent across Android ROMs).
        val glyphLeft = cx - innerSize * 0.24f
        val glyphTop = cy - innerSize * 0.30f
        val glyphBottom = cy + innerSize * 0.30f
        val glyphRight = cx + innerSize * 0.27f
        val stemWidth = innerSize * 0.165f
        val bowlHeight = innerSize * 0.39f
        val holeInset = innerSize * 0.115f

        fillPaint.color = AndroidColor.WHITE
        canvas.drawRoundRect(
            RectF(glyphLeft, glyphTop, glyphLeft + stemWidth, glyphBottom),
            stemWidth * 0.38f,
            stemWidth * 0.38f,
            fillPaint
        )
        canvas.drawRoundRect(
            RectF(glyphLeft, glyphTop, glyphRight, glyphTop + bowlHeight),
            bowlHeight * 0.5f,
            bowlHeight * 0.5f,
            fillPaint
        )
        fillPaint.color = picpayGreen
        val holeRect = RectF(
            glyphLeft + stemWidth,
            glyphTop + holeInset,
            glyphRight - holeInset,
            glyphTop + bowlHeight - holeInset
        )
        val holeRadius = holeRect.height() * 0.5f
        canvas.drawRoundRect(holeRect, holeRadius, holeRadius, fillPaint)

        out
    }.getOrNull()
}

private fun saveQrImageToDownloads(
    context: Context,
    fileName: String,
    pngBytes: ByteArray
): String? {
    return runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/STOMO_BUILD"
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return null
            resolver.openOutputStream(uri)?.use { out ->
                out.write(pngBytes)
                out.flush()
            } ?: return null
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            "Download/STOMO_BUILD/$fileName"
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "STOMO_BUILD"
            )
            if (!dir.exists()) dir.mkdirs()
            val outFile = File(dir, fileName)
            FileOutputStream(outFile).use { it.write(pngBytes) }
            "Download/STOMO_BUILD/$fileName"
        }
    }.getOrNull()
}

private object DonationQrAssets {
    private val picpayChunks = listOf(
        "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",
        "sApb5NZ/K6emhmP0CNawpvaISy6PYA2rtkdcck3tkZva1DZ+amu/tNbrZxzugBS0trY2974tXaCL1Lpv374BKwEAoHYCSCF938/9mxdnz54duJryXnnllbn2",
        "O336dNrc3By4GgAAaiWAFDLvL5I/9dRTae/evQNXU97y8nJ6/vnn594XAIBp8B2QQuZ55njoP7X76KOPpj/90z9NL7744rb/f/DgwfSjH/0o3XjjjYO95nve",
        "85703HPPZe+36DBs/Rld32HZ3YyHYbX+ttX6+a3tO1Ct19P6eKhN6/PDVAggBXz4wx9Ojz32WPZ+Q5yKl156Kb397W9PW1tbWfstLS2lX/3qV+ld73rXwjXM",
        "M5l+4AMfSI8//njYawogRDIehtX621br57f1BX8u839bWp8fpkIAKWCeyWTRXzhfX19f6Evvr3fy5MmF2pr3F9MXGYq1vUF4A+L1jIdhtf621fr5bX3Bn8v8",
        "35bW54ep8B2QgT344IPZ+6ysrCwUPm6++ebBwkdKKe3fvz8dPnx47v3X1tbS6upq9n4/+MEP5n5NAADa4A7IwOb5JGORUzCbzbIft7pUXdct1HZkX9T2CZVP",
        "wHg942FYrb9ttX5+W7/jkMv835bW54epcAdkZLPZbO59Fw0IF9P3/UITo79uBQDAmwkgA5rni+enTp2a67UWCS5RrzXP76A89NBDc70WAABtEEAGdOutt2bv",
        "s7Kykr3PzTffXPTOx5ttbW2lm266KXu/K664InufT33qU9n7AADQDgFkQM8++2zW9rfffnv2a6yvr6d///d/z95vUUeOHJnrbs3nP//5rO2PHTuW/RoAALTD",
        "l9AHlPt9ic3NzexfTB/7y2q5w6Xv++xjnGdI1vYlQV9C5PWMh2G1/rbV+vlt/Uvfucz/bWl9fpgKd0BGlLswf+mllwpVcun++7//O2t7EysAAK8ngAzkrrvu",
        "Kv4ab3/724u/xsUcOnSo+Gt88YtfLP4aAACMwyNYAzl06FB64YUXLnn7L3/5y+nuu+/Oeo1a7ibkDpl77rknfelLX7rk7VdXV9Pp06ezXqOWvnlV6494eYRg",
        "Z61Pm7U94lJa6fHZ+vU4tfZz1VZPabUdb23vL62f31oIIAPZu3dvOn/+/CVvf+zYsfS2t73tkrd/9NFH00c/+tF5Shvcww8/nG644YZL3v63v/1t1l/7ms1m",
        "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",
        "nly1jYfa6slVW/21jc+pzbcMwyNYldnY2Ejf+c53xi4j2ze+8Y1mgxMAAHHcAanYkD9aWMrq6moVNdb2CUxpU/vErLZPXHPV1p+5aqt/avXkqm081FZPrtrq",
        "r218Tm2+ZRjLYxfAha2vr6fNzc20vFznaTp//nzas2fP2GUAANAQj2BVbjabpb7vU9/36QMf+MDY5aT3vve9r9UjfAAAkEsAacjjjz+e+r5P3//+98Nf+/77",
        "709936enn346/LUBANg9BJAG/fmf//lrdyF++tOfpoMHDw7+GgcOHEg/+clPXnudv/iLvxj8NQAAmB4BpHGf+MQn0osvvvhaUOj7Pn3hC19Iq6uraTabXXT/",
        "2WyWVldX0x133PGGNo4fP55uuummgCMAAGBK/BUsAAAgjDsgAABAGAEEAAAII4AAAABhBBAAACCMAAIAAIQRQAAAgDACCAAAEEYAAQAAwgggAABAGAEEAAAI",
        "I4AAAABhBBAAACCMAAIAAIQRQAAAgDACCAAAEEYAAQAAwgggAABAGAEEAAAII4AAAABhBBAAACCMAAIAAIQRQAAAgDACCAAAEEYAAQAAwgggAABAGAEEAAAI",
        "I4AAAABhBBAAACCMAAIAAIQRQAAAgDACCAAAEEYAAQAAwgggAABAGAEEAAAII4AAAABhBBAAACCMAAIAAIQRQAAAgDACCAAAEEYAAQAAwgggAABAGAEEAAAI",
        "I4AAAABhBBAAACCMAAIAAIQRQAAAgDACCAAAEEYAAQAAwgggAABAGAEEAAAII4AAAABhBBAAACCMAAIAAIQRQAAAgDACCAAAEEYAAQAAwgggAABAGAEEAAAI",
        "I4AAAABhBBAAACCMAAIAAIQRQAAAgDACCAAAEEYAAQAAwgggAABAGAEEAAAII4AAAABhBBAAACCMAAIAAIQRQAAAgDACCAAAEEYAAQAAwgggAABAGAEEAAAI",
        "I4AAAABhBBAAACCMAAIAAIQRQAAAgDACCAAAEEYAAQAAwgggAABAmP8DdvAg7Q5zazwAAAAASUVORK5CYII="
    )

    private val paypalChunks = listOf(
        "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"
    )

    fun picpayPngBytes(): ByteArray =
        Base64.decode(picpayChunks.joinToString(""), Base64.DEFAULT)

    fun paypalPngBytes(): ByteArray =
        Base64.decode(paypalChunks.joinToString(""), Base64.DEFAULT)
}
