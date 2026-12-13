package com.stomo.builder.otg

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.net.Uri
import com.stomo.builder.engine.SparseImageSplitter
import com.stomo.builder.i18n.stomoTr
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.w3c.dom.Element

enum class OtgRomPackageType {
    STOMO_OS,
    MOTOROLA_STOCK
}

sealed class OtgFlashStep {
    data class GetVar(val variable: String) : OtgFlashStep()
    data class Oem(val args: String) : OtgFlashStep()
    data class Flash(val partition: String, val fileName: String) : OtgFlashStep()
    data class Erase(val partition: String) : OtgFlashStep()
    data class DeleteLogicalPartition(val partition: String) : OtgFlashStep()
    data class CreateLogicalPartition(val partition: String, val sizeBytes: Long) : OtgFlashStep()
    data object RebootFastboot : OtgFlashStep()
    data object RebootBootloader : OtgFlashStep()
    data object RebootSystem : OtgFlashStep()

    fun displayLabel(): String = when (this) {
        is GetVar -> "fastboot getvar $variable"
        is Oem -> "fastboot oem $args"
        is Flash -> "fastboot flash $partition $fileName"
        is Erase -> "fastboot erase $partition"
        is DeleteLogicalPartition -> "fastboot delete-logical-partition $partition"
        is CreateLogicalPartition -> "fastboot create-logical-partition $partition $sizeBytes"
        RebootFastboot -> "fastboot reboot fastboot"
        RebootBootloader -> "fastboot reboot bootloader"
        RebootSystem -> "fastboot reboot"
    }
}

data class OtgFlashPlan(
    val packageType: OtgRomPackageType,
    val sourceDescriptor: String,
    val rootPrefix: String,
    val steps: List<OtgFlashStep>
)

data class OtgConnectedDevice(
    val device: UsbDevice,
    val hasPermission: Boolean,
    val label: String,
    val productName: String? = null
)

data class OtgFlashProgress(
    val currentStep: Int,
    val totalSteps: Int,
    val currentLabel: String
)

internal object OtgFlashPlanParser {
    private val safeTokenRegex = Regex("""^[A-Za-z0-9_.:-]+$""")
    private val safeFileRegex = Regex("""^[A-Za-z0-9_./-]+$""")

    fun parseFastbootScript(scriptText: String, keepUserData: Boolean = false): List<OtgFlashStep> {
        val steps = mutableListOf<OtgFlashStep>()
        for (rawLine in scriptText.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("@") ||
                line.startsWith("printf ") || line.startsWith("echo ") ||
                line.startsWith("read ") || line.startsWith("set ") ||
                line.startsWith("adb ", ignoreCase = true)
            ) {
                continue
            }
            val tokens = line.split(Regex("""\s+""")).filter { it.isNotEmpty() }
            if (tokens.size < 2 || !tokens[0].equals("fastboot", ignoreCase = true)) continue

            when (tokens[1].lowercase()) {
                "getvar" -> {
                    val variable = requireSafeToken(tokens.getOrNull(2), "getvar")
                    steps += OtgFlashStep.GetVar(variable)
                }
                "oem" -> {
                    val args = tokens.drop(2).map { requireSafeToken(it, "oem") }
                    if (args.isNotEmpty()) steps += OtgFlashStep.Oem(args.joinToString(" "))
                }
                "flash" -> {
                    val partition = requireSafeToken(tokens.getOrNull(2), "partition")
                    val filename = requireSafeRelativePath(tokens.getOrNull(3))
                    steps += OtgFlashStep.Flash(partition, filename)
                }
                "erase" -> {
                    val partition = requireSafeToken(tokens.getOrNull(2), "partition")
                    if (keepUserData && partition.equals("userdata", ignoreCase = true)) continue
                    steps += OtgFlashStep.Erase(partition)
                }
                "delete-logical-partition" -> {
                    val partition = requireSafeToken(tokens.getOrNull(2), "logical-partition")
                    steps += OtgFlashStep.DeleteLogicalPartition(partition)
                }
                "create-logical-partition" -> {
                    val partition = requireSafeToken(tokens.getOrNull(2), "logical-partition")
                    val size = tokens.getOrNull(3)?.toLongOrNull() ?: 0L
                    steps += OtgFlashStep.CreateLogicalPartition(partition, size)
                }
                "reboot" -> {
                    when (tokens.getOrNull(2)?.lowercase()) {
                        "fastboot" -> steps += OtgFlashStep.RebootFastboot
                        "bootloader" -> steps += OtgFlashStep.RebootBootloader
                        else -> steps += OtgFlashStep.RebootSystem
                    }
                }
                "reboot-bootloader" -> steps += OtgFlashStep.RebootBootloader
            }
        }
        return steps
    }

    fun parseMotorolaXml(xmlText: String, keepUserData: Boolean = false): List<OtgFlashStep> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            isExpandEntityReferences = false
        }
        val document = factory.newDocumentBuilder()
            .parse(ByteArrayInputStream(xmlText.toByteArray(StandardCharsets.UTF_8)))
        val nodes = document.getElementsByTagName("step")
        val steps = mutableListOf<OtgFlashStep>()
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as? Element ?: continue
            val operation = element.getAttribute("operation").trim().lowercase()
            val partition = element.getAttribute("partition").trim()
            val filename = element.getAttribute("filename").trim()
            val variable = element.getAttribute("var").trim()
            when (operation) {
                "getvar" -> if (variable.isNotEmpty()) {
                    steps += OtgFlashStep.GetVar(requireSafeToken(variable, "var"))
                }
                "oem" -> {
                    val args = variable.split(Regex("""\s+""")).filter { it.isNotEmpty() }
                        .map { requireSafeToken(it, "oem") }
                    if (args.isNotEmpty()) steps += OtgFlashStep.Oem(args.joinToString(" "))
                }
                "flash" -> {
                    steps += OtgFlashStep.Flash(
                        requireSafeToken(partition, "partition"),
                        requireSafeRelativePath(filename)
                    )
                }
                "erase" -> {
                    val safePartition = requireSafeToken(partition, "partition")
                    if (keepUserData && safePartition.equals("userdata", ignoreCase = true)) continue
                    steps += OtgFlashStep.Erase(safePartition)
                }
                "reboot-bootloader" -> steps += OtgFlashStep.RebootBootloader
            }
        }
        if (steps.none { it is OtgFlashStep.RebootSystem }) {
            steps += OtgFlashStep.RebootSystem
        }
        return steps
    }

    private fun requireSafeToken(raw: String?, label: String): String {
        val value = raw?.trim().orEmpty()
        require(value.isNotEmpty() && safeTokenRegex.matches(value)) {
            "Token inválido ($label): $raw"
        }
        return value
    }

    private fun requireSafeRelativePath(raw: String?): String {
        val value = raw?.trim().orEmpty()
        require(
            value.isNotEmpty() &&
                safeFileRegex.matches(value) &&
                !value.startsWith("/") &&
                value.split('/').none { it == ".." }
        ) {
            "Caminho de imagem inválido: $raw"
        }
        return value
    }

    val recognizedZipPlanBaseNames: Set<String> = setOf(
        "flashfile.sh",
        "flashfile.bat",
        "servicefile.sh",
        "servicefile.bat",
        "flash-stomo.sh",
        "flash-stomo.bat",
        "flashfile.xml",
        "servicefile.xml"
    )

    fun selectZipPlanSource(
        candidates: List<OtgZipPlanCandidate>,
        keepUserData: Boolean
    ): OtgSelectedZipPlanSource? {
        val byLowerBase = linkedMapOf<String, OtgZipPlanCandidate>()
        candidates
            .sortedBy { it.entryPath.replace('\\', '/').count { ch -> ch == '/' } }
            .forEach { candidate ->
                val base = candidate.entryPath.replace('\\', '/').substringAfterLast('/').lowercase()
                byLowerBase.putIfAbsent(base, candidate)
            }

        val scriptPriority = if (keepUserData) {
            listOf(
                "servicefile.sh",
                "servicefile.bat",
                "flashfile.sh",
                "flashfile.bat",
                "flash-stomo.sh",
                "flash-stomo.bat"
            )
        } else {
            listOf(
                "flashfile.sh",
                "flashfile.bat",
                "servicefile.sh",
                "servicefile.bat",
                "flash-stomo.sh",
                "flash-stomo.bat"
            )
        }
        for (scriptName in scriptPriority) {
            val found = byLowerBase[scriptName]
            if (found != null) {
                return OtgSelectedZipPlanSource(
                    entryPath = found.entryPath,
                    content = found.content,
                    packageType = OtgRomPackageType.STOMO_OS,
                    isScript = true
                )
            }
        }

        val xmlPriority = if (keepUserData) {
            listOf("servicefile.xml", "flashfile.xml")
        } else {
            listOf("flashfile.xml", "servicefile.xml")
        }
        for (xmlName in xmlPriority) {
            val found = byLowerBase[xmlName]
            if (found != null) {
                return OtgSelectedZipPlanSource(
                    entryPath = found.entryPath,
                    content = found.content,
                    packageType = OtgRomPackageType.MOTOROLA_STOCK,
                    isScript = false
                )
            }
        }
        return null
    }
}

data class OtgZipPlanCandidate(
    val entryPath: String,
    val content: String
)

data class OtgSelectedZipPlanSource(
    val entryPath: String,
    val content: String,
    val packageType: OtgRomPackageType,
    val isScript: Boolean
)

class UsbOtgFastbootFlasher(private val context: Context) {
    private val usbManager: UsbManager? = context.getSystemService(UsbManager::class.java)

    fun findFastbootDevice(): OtgConnectedDevice? {
        val manager = usbManager ?: return null
        val device = manager.deviceList.values.firstOrNull { findFastbootInterface(it) != null } ?: return null
        val hasPermission = manager.hasPermission(device)
        val display = listOfNotNull(
            device.manufacturerName?.takeIf { it.isNotBlank() },
            device.productName?.takeIf { it.isNotBlank() }
        ).joinToString(" ").ifBlank {
            "USB Fastboot (${device.vendorId.toString(16)}:${device.productId.toString(16)})"
        }
        return OtgConnectedDevice(
            device = device,
            hasPermission = hasPermission,
            label = display
        )
    }

    suspend fun probeConnectedDeviceProduct(device: UsbDevice): String? = withContext(Dispatchers.IO) {
        val session = openFastbootSession(device) ?: return@withContext null
        try {
            session.command("getvar:product").payload.trim().ifEmpty { null }
        } catch (_: Exception) {
            null
        } finally {
            session.close()
        }
    }

    suspend fun inspectZipPlan(
        zipUri: Uri,
        keepUserData: Boolean
    ): OtgFlashPlan = withContext(Dispatchers.IO) {
        val candidates = mutableListOf<OtgZipPlanCandidate>()

        val input = context.contentResolver.openInputStream(zipUri)
            ?: throw IllegalStateException(
                stomoTr(
                    "Não foi possível abrir o arquivo ZIP selecionado.",
                    "Could not open the selected ZIP file.",
                    "No se pudo abrir el archivo ZIP seleccionado."
                )
            )

        input.use { raw ->
            ZipInputStream(raw.buffered(64 * 1024)).use { zis ->
                while (true) {
                    ensureActive()
                    val entry = zis.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val name = entry.name.replace('\\', '/')
                    val baseLower = name.substringAfterLast('/').lowercase()
                    if (baseLower in OtgFlashPlanParser.recognizedZipPlanBaseNames) {
                        candidates += OtgZipPlanCandidate(
                            entryPath = name,
                            content = zis.readBytes().toString(StandardCharsets.UTF_8)
                        )
                    }
                }
            }
        }

        val selected = OtgFlashPlanParser.selectZipPlanSource(candidates, keepUserData)
            ?: throw IllegalArgumentException(
                stomoTr(
                    "ZIP incompatível: não contém flashfile.sh/bat, servicefile.sh/bat nem flashfile.xml da Stock ROM.",
                    "Incompatible ZIP: missing flashfile.sh/bat, servicefile.sh/bat and Stock ROM flashfile.xml.",
                    "ZIP incompatible: no contiene flashfile.sh/bat, servicefile.sh/bat ni flashfile.xml de la Stock ROM."
                )
            )

        val prefix = selected.entryPath.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        val descriptor = selected.entryPath.substringAfterLast('/')
        val steps = if (selected.isScript) {
            OtgFlashPlanParser.parseFastbootScript(selected.content, keepUserData)
        } else {
            OtgFlashPlanParser.parseMotorolaXml(selected.content, keepUserData)
        }
        require(steps.isNotEmpty()) {
            stomoTr(
                "Nenhuma etapa válida encontrada em $descriptor.",
                "No valid flash steps found in $descriptor.",
                "No se encontraron pasos válidos en $descriptor."
            )
        }
        OtgFlashPlan(
            packageType = selected.packageType,
            sourceDescriptor = descriptor,
            rootPrefix = prefix,
            steps = steps
        )
    }

    suspend fun flashRomZipViaOtg(
        zipUri: Uri,
        plan: OtgFlashPlan,
        onLog: (String) -> Unit,
        onProgress: (OtgFlashProgress) -> Unit
    ) = withContext(Dispatchers.IO) {
        val otgTmpDir = File(context.filesDir, "stomo/otg_tmp").apply { mkdirs() }
        val localZip = resolveLocalZipOrCopy(zipUri, otgTmpDir, onLog)
        val shouldDeleteLocalZip = localZip.parentFile?.canonicalPath == otgTmpDir.canonicalPath
        val imageStageFile = File(otgTmpDir, "current_flash_image.img")
        var session: FastbootUsbSession? = null

        try {
            var connected = findFastbootDevice()
                ?: throw IllegalStateException(
                    stomoTr(
                        "Nenhum aparelho em modo Fastboot detectado via cabo OTG.",
                        "No Fastboot device detected over USB OTG.",
                        "No se detectó ningún dispositivo en modo Fastboot por USB OTG."
                    )
                )
            if (!connected.hasPermission) {
                throw SecurityException(
                    stomoTr(
                        "Autorize o acesso USB OTG antes de iniciar a instalação.",
                        "Grant USB OTG permission before starting the flash.",
                        "Autoriza el acceso USB OTG antes de iniciar la instalación."
                    )
                )
            }

            session = openFastbootSession(connected.device)
                ?: throw IllegalStateException(
                    stomoTr(
                        "Não foi possível abrir a interface Fastboot USB OTG.",
                        "Could not open the USB OTG Fastboot interface.",
                        "No se pudo abrir la interfaz Fastboot USB OTG."
                    )
                )

            val product = runCatching { session!!.command("getvar:product").payload.trim() }.getOrDefault("desconhecido")
            val maxDownloadBytes = runCatching {
                val raw = session!!.command("getvar:max-download-size").payload.trim()
                parseFastbootHexOrDecimal(raw)
            }.getOrDefault(DEFAULT_MAX_DOWNLOAD_BYTES).coerceAtLeast(16L * 1024L * 1024L)

            onLog(
                stomoTr(
                    "[OTG] Conectado ao aparelho '$product' (max-download-size=${maxDownloadBytes / (1024 * 1024)} MB).",
                    "[OTG] Connected to device '$product' (max-download-size=${maxDownloadBytes / (1024 * 1024)} MB).",
                    "[OTG] Conectado al dispositivo '$product' (max-download-size=${maxDownloadBytes / (1024 * 1024)} MB)."
                )
            )

            ZipFile(localZip).use { zipFile ->
                val entryMap = buildZipEntryLookup(zipFile, plan.rootPrefix)
                val totalSteps = plan.steps.size

                for ((index, step) in plan.steps.withIndex()) {
                    ensureActive()
                    val stepNumber = index + 1
                    onProgress(OtgFlashProgress(stepNumber, totalSteps, step.displayLabel()))
                    onLog("[$stepNumber/$totalSteps] ${step.displayLabel()}")

                    when (step) {
                        is OtgFlashStep.GetVar -> {
                            val resp = session!!.command("getvar:${step.variable}")
                            if (resp.payload.isNotBlank()) onLog("  -> ${resp.payload}")
                        }
                        is OtgFlashStep.Oem -> {
                            val resp = session!!.command("oem ${step.args}", allowFailure = true)
                            if (resp.payload.isNotBlank()) onLog("  -> ${resp.payload}")
                        }
                        is OtgFlashStep.Erase -> {
                            val resp = session!!.command("erase:${step.partition}", allowFailure = true)
                            if (resp.payload.isNotBlank()) onLog("  -> ${resp.payload}")
                        }
                        is OtgFlashStep.DeleteLogicalPartition -> {
                            val resp = session!!.command("delete-logical-partition:${step.partition}", allowFailure = true)
                            if (resp.payload.isNotBlank()) onLog("  -> ${resp.payload}")
                        }
                        is OtgFlashStep.CreateLogicalPartition -> {
                            session!!.command("create-logical-partition:${step.partition}:${step.sizeBytes}")
                        }
                        is OtgFlashStep.Flash -> {
                            val zipEntry = entryMap[step.fileName]
                                ?: entryMap[step.fileName.substringAfterLast('/')]
                                ?: throw IllegalStateException(
                                    stomoTr(
                                        "Arquivo '${step.fileName}' não encontrado dentro do ZIP.",
                                        "File '${step.fileName}' not found inside the ZIP.",
                                        "Archivo '${step.fileName}' no encontrado dentro del ZIP."
                                    )
                                )
                            if (imageStageFile.exists()) imageStageFile.delete()
                            zipFile.getInputStream(zipEntry).use { entryIn ->
                                FileOutputStream(imageStageFile).use { out ->
                                    val buf = ByteArray(64 * 1024)
                                    while (true) {
                                        ensureActive()
                                        val read = entryIn.read(buf)
                                        if (read == -1) break
                                        out.write(buf, 0, read)
                                    }
                                    out.flush()
                                }
                            }
                            flashImageFile(session!!, step.partition, imageStageFile, maxDownloadBytes, onLog)
                            imageStageFile.delete()
                        }
                        OtgFlashStep.RebootFastboot -> {
                            session!!.command("reboot-fastboot")
                            session!!.close()
                            session = null
                            onLog(
                                stomoTr(
                                    "[OTG] Aguardando o aparelho reiniciar em fastbootd (até 45s)...",
                                    "[OTG] Waiting for device to reboot into fastbootd (up to 45s)...",
                                    "[OTG] Esperando que el dispositivo reinicie en fastbootd (hasta 45s)..."
                                )
                            )
                            session = waitForFastbootReconnect(45_000L)
                            onLog(
                                stomoTr(
                                    "[OTG] Reconectado em fastbootd com sucesso.",
                                    "[OTG] Reconnected in fastbootd successfully.",
                                    "[OTG] Reconectado en fastbootd con éxito."
                                )
                            )
                        }
                        OtgFlashStep.RebootBootloader -> {
                            session!!.command("reboot-bootloader")
                            session!!.close()
                            session = null
                            session = waitForFastbootReconnect(30_000L)
                        }
                        OtgFlashStep.RebootSystem -> {
                            session!!.command("reboot")
                            onLog(
                                stomoTr(
                                    "[OK] Instalação via OTG concluída! Aparelho reiniciando...",
                                    "[OK] USB OTG installation finished! Device rebooting...",
                                    "[OK] ¡Instalación por OTG completada! Reiniciando dispositivo..."
                                )
                            )
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            onLog(stomoTr("[AVISO] Instalação OTG cancelada pelo usuário.", "[WARN] OTG installation cancelled by user.", "[AVISO] Instalación OTG cancelada por el usuario."))
            throw cancelled
        } finally {
            runCatching { session?.close() }
            runCatching { if (imageStageFile.exists()) imageStageFile.delete() }
            if (shouldDeleteLocalZip) runCatching { localZip.delete() }
        }
    }

    private suspend fun flashImageFile(
        session: FastbootUsbSession,
        partition: String,
        imageFile: File,
        maxDownloadBytes: Long,
        onLog: (String) -> Unit
    ) {
        val totalSize = imageFile.length()
        if (totalSize <= maxDownloadBytes) {
            session.downloadAndFlash(partition, imageFile.inputStream(), totalSize)
            return
        }

        if (isAndroidSparseImage(imageFile)) {
            val sliceDir = File(imageFile.parentFile ?: context.cacheDir, "otg_sparse_slices")
            if (sliceDir.exists()) sliceDir.deleteRecursively()
            sliceDir.mkdirs()
            val ctx = currentCoroutineContext()
            try {
                onLog(
                    stomoTr(
                        "  -> Fatiando imagem sparse $partition (${totalSize / (1024 * 1024)} MB) para o limite de ${maxDownloadBytes / (1024 * 1024)} MB...",
                        "  -> Reslicing sparse image $partition (${totalSize / (1024 * 1024)} MB) to fit ${maxDownloadBytes / (1024 * 1024)} MB...",
                        "  -> Dividiendo imagen sparse $partition (${totalSize / (1024 * 1024)} MB) para el límite de ${maxDownloadBytes / (1024 * 1024)} MB..."
                    )
                )
                val slices = SparseImageSplitter.splitToSparseChunks(
                    sparseInput = imageFile,
                    outputDir = sliceDir,
                    filePrefix = "otg_slice",
                    maxChunkBytes = maxDownloadBytes,
                    onCheckCancelled = { ctx.ensureActive() }
                )
                slices.forEachIndexed { idx, sliceFile ->
                    ctx.ensureActive()
                    onLog(
                        stomoTr(
                            "  -> Gravando fatia ${idx + 1}/${slices.size} de $partition (${sliceFile.length() / (1024 * 1024)} MB)...",
                            "  -> Flashing slice ${idx + 1}/${slices.size} of $partition (${sliceFile.length() / (1024 * 1024)} MB)...",
                            "  -> Flasheando parte ${idx + 1}/${slices.size} de $partition (${sliceFile.length() / (1024 * 1024)} MB)..."
                        )
                    )
                    sliceFile.inputStream().use { sliceIn ->
                        session.downloadAndFlash(partition, sliceIn, sliceFile.length())
                    }
                    runCatching { sliceFile.delete() }
                }
            } finally {
                runCatching { sliceDir.deleteRecursively() }
            }
            return
        }

        // Split oversized RAW images into valid Android Sparse uploads respecting max-download-size
        val blockSize = 4096L
        val totalBlocks = (totalSize + blockSize - 1L) / blockSize
        val overheadBytes = 28L + 12L + 12L + 12L
        val maxPayloadBytes = ((maxDownloadBytes - overheadBytes) / blockSize) * blockSize
        require(maxPayloadBytes >= blockSize) { "max-download-size insuficiente." }

        val chunkCount = ((totalSize + maxPayloadBytes - 1L) / maxPayloadBytes).toInt()
        onLog(
            stomoTr(
                "  -> Enviando $partition em $chunkCount blocos sparse (${totalSize / (1024 * 1024)} MB)...",
                "  -> Streaming $partition in $chunkCount sparse chunks (${totalSize / (1024 * 1024)} MB)...",
                "  -> Enviando $partition en $chunkCount bloques sparse (${totalSize / (1024 * 1024)} MB)..."
            )
        )

        FileInputStream(imageFile).use { rawIn ->
            var offsetBlocks = 0L
            for (partIndex in 0 until chunkCount) {
                val remainingBytes = totalSize - (offsetBlocks * blockSize)
                val sliceBytes = minOf(maxPayloadBytes, remainingBytes)
                val sliceBlocks = (sliceBytes + blockSize - 1L) / blockSize
                val paddedSliceBytes = sliceBlocks * blockSize
                val trailingBlocks = totalBlocks - offsetBlocks - sliceBlocks

                val chunksInThisUpload =
                    (if (offsetBlocks > 0L) 1 else 0) + 1 + (if (trailingBlocks > 0L) 1 else 0)
                val headerSize = 28 +
                    (if (offsetBlocks > 0L) 12 else 0) +
                    12
                val footerSize = if (trailingBlocks > 0L) 12 else 0
                val uploadTotal = headerSize + paddedSliceBytes + footerSize

                val headerBuf = ByteBuffer.allocate(headerSize).order(ByteOrder.LITTLE_ENDIAN).apply {
                    putInt(0xED26FF3A.toInt()) // sparse magic
                    putShort(1) // major
                    putShort(0) // minor
                    putShort(28) // file_hdr_sz
                    putShort(12) // chunk_hdr_sz
                    putInt(blockSize.toInt())
                    putInt(totalBlocks.toInt())
                    putInt(chunksInThisUpload)
                    putInt(0) // checksum
                    if (offsetBlocks > 0L) {
                        putShort(0xCAC3.toShort()) // CHUNK_TYPE_DONT_CARE
                        putShort(0)
                        putInt(offsetBlocks.toInt())
                        putInt(12)
                    }
                    putShort(0xCAC1.toShort()) // CHUNK_TYPE_RAW
                    putShort(0)
                    putInt(sliceBlocks.toInt())
                    putInt((12L + paddedSliceBytes).toInt())
                }.array()

                val footerBuf = if (trailingBlocks > 0L) {
                    ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).apply {
                        putShort(0xCAC3.toShort()) // CHUNK_TYPE_DONT_CARE
                        putShort(0)
                        putInt(trailingBlocks.toInt())
                        putInt(12)
                    }.array()
                } else {
                    ByteArray(0)
                }

                session.downloadRawSparseSlice(
                    partition = partition,
                    uploadTotal = uploadTotal,
                    header = headerBuf,
                    rawSource = rawIn,
                    rawBytesToRead = sliceBytes,
                    padZeroBytes = paddedSliceBytes - sliceBytes,
                    footer = footerBuf
                )
                offsetBlocks += sliceBlocks
            }
        }
    }

    private suspend fun waitForFastbootReconnect(timeoutMs: Long): FastbootUsbSession {
        delay(2_500L)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val found = findFastbootDevice()
            if (found != null && found.hasPermission) {
                val reopened = openFastbootSession(found.device)
                if (reopened != null) return reopened
            }
            delay(600L)
        }
        throw IllegalStateException(
            stomoTr(
                "Tempo esgotado aguardando o aparelho reconectar em fastbootd via OTG.",
                "Timed out waiting for the device to reconnect in fastbootd over OTG.",
                "Tiempo agotado esperando la reconexión del dispositivo en fastbootd por OTG."
            )
        )
    }

    private fun resolveLocalZipOrCopy(uri: Uri, tmpDir: File, onLog: (String) -> Unit): File {
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            val direct = File(uri.path!!)
            if (direct.isFile && direct.canRead()) return direct
        }
        val copy = File(tmpDir, "selected_rom.zip")
        if (copy.exists()) copy.delete()
        onLog(
            stomoTr(
                "[OTG] Preparando pacote ZIP selecionado...",
                "[OTG] Preparing selected ZIP package...",
                "[OTG] Preparando el paquete ZIP seleccionado..."
            )
        )
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Não foi possível ler o arquivo ZIP selecionado.")
        input.use { src ->
            FileOutputStream(copy).use { dst ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val read = src.read(buf)
                    if (read == -1) break
                    dst.write(buf, 0, read)
                }
                dst.flush()
            }
        }
        return copy
    }

    private fun buildZipEntryLookup(zipFile: ZipFile, rootPrefix: String): Map<String, java.util.zip.ZipEntry> {
        val map = LinkedHashMap<String, java.util.zip.ZipEntry>()
        val entries = zipFile.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            if (entry.isDirectory) continue
            val normalized = entry.name.replace('\\', '/')
            map[normalized] = entry
            if (rootPrefix.isNotEmpty() && normalized.startsWith(rootPrefix)) {
                map[normalized.removePrefix(rootPrefix)] = entry
            }
            val base = normalized.substringAfterLast('/')
            map.putIfAbsent(base, entry)
        }
        return map
    }

    private fun isAndroidSparseImage(file: File): Boolean {
        if (!file.isFile || file.length() < 4L) return false
        val header = ByteArray(4)
        FileInputStream(file).use { if (it.read(header) < 4) return false }
        return header[0] == 0x3A.toByte() &&
            header[1] == 0xFF.toByte() &&
            header[2] == 0x26.toByte() &&
            header[3] == 0xED.toByte()
    }

    private fun parseFastbootHexOrDecimal(raw: String): Long {
        val trimmed = raw.trim()
        return if (trimmed.startsWith("0x", ignoreCase = true)) {
            trimmed.substring(2).toLong(16)
        } else {
            trimmed.toLong()
        }
    }

    private fun findFastbootInterface(device: UsbDevice): UsbInterface? {
        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            if (intf.interfaceClass == 0xFF && intf.interfaceSubclass == 0x42 && intf.interfaceProtocol == 0x03) {
                return intf
            }
        }
        return null
    }

    private fun openFastbootSession(device: UsbDevice): FastbootUsbSession? {
        val manager = usbManager ?: return null
        val intf = findFastbootInterface(device) ?: return null
        var bulkIn: UsbEndpoint? = null
        var bulkOut: UsbEndpoint? = null
        for (i in 0 until intf.endpointCount) {
            val ep = intf.getEndpoint(i)
            if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                if (ep.direction == UsbConstants.USB_DIR_IN) bulkIn = ep
                if (ep.direction == UsbConstants.USB_DIR_OUT) bulkOut = ep
            }
        }
        if (bulkIn == null || bulkOut == null) return null
        val connection = manager.openDevice(device) ?: return null
        if (!connection.claimInterface(intf, true)) {
            connection.close()
            return null
        }
        return FastbootUsbSession(connection, intf, bulkIn, bulkOut)
    }

    private data class FastbootResponse(val status: String, val payload: String)

    private class FastbootUsbSession(
        private val connection: UsbDeviceConnection,
        private val usbInterface: UsbInterface,
        private val bulkIn: UsbEndpoint,
        private val bulkOut: UsbEndpoint
    ) {
        fun command(cmd: String, allowFailure: Boolean = false): FastbootResponse {
            val cmdBytes = cmd.toByteArray(StandardCharsets.UTF_8)
            val sent = connection.bulkTransfer(bulkOut, cmdBytes, cmdBytes.size, USB_TIMEOUT_MS)
            if (sent != cmdBytes.size) {
                throw IllegalStateException("Falha USB ao enviar comando '$cmd' (sent=$sent).")
            }
            val resp = readResponse()
            if (resp.status == "FAIL" && !allowFailure) {
                throw IllegalStateException("Fastboot FAIL em '$cmd': ${resp.payload}")
            }
            return resp
        }

        fun downloadAndFlash(partition: String, stream: InputStream, sizeBytes: Long) {
            stream.use { input ->
                val hexSize = "%08x".format(sizeBytes)
                val dataResp = command("download:$hexSize")
                if (dataResp.status != "DATA") {
                    throw IllegalStateException("Resposta inesperada para download:$hexSize -> ${dataResp.status} ${dataResp.payload}")
                }
                val chunk = ByteArray(USB_CHUNK_BYTES)
                var remaining = sizeBytes
                while (remaining > 0L) {
                    val toRead = minOf(chunk.size.toLong(), remaining).toInt()
                    val read = input.read(chunk, 0, toRead)
                    if (read <= 0) throw IllegalStateException("Fim inesperado ao ler imagem para $partition.")
                    writeAll(chunk, read)
                    remaining -= read
                }
                val finishResp = readResponse()
                if (finishResp.status != "OKAY") {
                    throw IllegalStateException("Erro ao enviar imagem para $partition: ${finishResp.status} ${finishResp.payload}")
                }
                command("flash:$partition")
            }
        }

        fun downloadRawSparseSlice(
            partition: String,
            uploadTotal: Long,
            header: ByteArray,
            rawSource: InputStream,
            rawBytesToRead: Long,
            padZeroBytes: Long,
            footer: ByteArray
        ) {
            val hexSize = "%08x".format(uploadTotal)
            val dataResp = command("download:$hexSize")
            if (dataResp.status != "DATA") {
                throw IllegalStateException("Resposta inesperada para download:$hexSize -> ${dataResp.status}")
            }
            writeAll(header, header.size)
            val chunk = ByteArray(USB_CHUNK_BYTES)
            var remaining = rawBytesToRead
            while (remaining > 0L) {
                val toRead = minOf(chunk.size.toLong(), remaining).toInt()
                val read = rawSource.read(chunk, 0, toRead)
                if (read <= 0) throw IllegalStateException("Fim inesperado lendo dados de $partition.")
                writeAll(chunk, read)
                remaining -= read
            }
            if (padZeroBytes > 0L) {
                val zeros = ByteArray(padZeroBytes.toInt())
                writeAll(zeros, zeros.size)
            }
            if (footer.isNotEmpty()) {
                writeAll(footer, footer.size)
            }
            val finishResp = readResponse()
            if (finishResp.status != "OKAY") {
                throw IllegalStateException("Erro ao enviar bloco sparse de $partition: ${finishResp.status} ${finishResp.payload}")
            }
            command("flash:$partition")
        }

        private fun writeAll(buffer: ByteArray, length: Int) {
            var offset = 0
            while (offset < length) {
                val transferred = connection.bulkTransfer(bulkOut, buffer, offset, length - offset, USB_TIMEOUT_MS)
                if (transferred <= 0) {
                    throw IllegalStateException("Transferência USB OTG interrompida (transferred=$transferred).")
                }
                offset += transferred
            }
        }

        private fun readResponse(): FastbootResponse {
            val buffer = ByteArray(256)
            val infoText = StringBuilder()
            while (true) {
                val count = connection.bulkTransfer(bulkIn, buffer, buffer.size, USB_RESPONSE_TIMEOUT_MS)
                if (count < 4) {
                    throw IllegalStateException("Sem resposta Fastboot pela conexão USB OTG (count=$count).")
                }
                val prefix = String(buffer, 0, 4, StandardCharsets.US_ASCII)
                val payload = String(buffer, 4, count - 4, StandardCharsets.UTF_8)
                when (prefix) {
                    "INFO", "TEXT" -> {
                        if (infoText.isNotEmpty()) infoText.append('\n')
                        infoText.append(payload)
                    }
                    "OKAY", "FAIL", "DATA" -> {
                        val combined = if (payload.isNotBlank()) payload else infoText.toString()
                        return FastbootResponse(prefix, combined)
                    }
                    else -> return FastbootResponse(prefix, payload)
                }
            }
        }

        fun close() {
            runCatching { connection.releaseInterface(usbInterface) }
            runCatching { connection.close() }
        }
    }

    companion object {
        const val ACTION_USB_PERMISSION = "com.stomo.builder.USB_OTG_PERMISSION"
        private const val USB_CHUNK_BYTES = 16 * 1024
        private const val USB_TIMEOUT_MS = 15_000
        private const val USB_RESPONSE_TIMEOUT_MS = 120_000
        private const val DEFAULT_MAX_DOWNLOAD_BYTES = 256L * 1024L * 1024L
    }
}
