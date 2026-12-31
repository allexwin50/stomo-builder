package com.stomo.builder.engine

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.system.Os
import android.system.OsConstants
import android.util.Base64
import com.stomo.builder.i18n.stomoScriptLang
import com.stomo.builder.i18n.stomoTr
import com.stomo.builder.model.BuildOptions
import com.stomo.builder.model.ImageContainerFormat
import com.stomo.builder.model.ImageSizeMode
import com.stomo.builder.model.OutputFilesystem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.ZipInputStream
import kotlin.concurrent.withLock

data class AddonPackageCatalog(
    val androidVersions: List<String>
)

private data class PartitionSourceInfo(
    val fsType: FsType,
    val erofsUuid: String?,
    val imageSizeBytes: Long
)

class StomoEngine(private val context: Context) {

    private val appFilesDir = context.filesDir
    private val nativeLibDir = resolveNativeLibDir(context)
    private val scriptsDir = File(appFilesDir, "scripts")
    val projectDir = File(appFilesDir, "stomo")
    private val stomoRoot = projectDir
    private val workRoot = File(projectDir, "workspace")
    private val addonRoot = File(stomoRoot, "addons")
    private val baseAddonDir = File(addonRoot, "base")
    private val devicesAddonDir = File(addonRoot, "devices")
    val extractedDir = File(workRoot, "extracted")
    private val romOutputDir = File(workRoot, "rom_output")
    private val stockRawDir = File(workRoot, "stock_raw")
    private val superWorkDir = File(workRoot, "super_work")
    private val superSlotBDir = File(workRoot, "super_slot_b")
    private val imageWorkDir = File(workRoot, "image_work")
    private val cancellationRequested = AtomicBoolean(false)
    private val runningProcess = AtomicReference<Process?>(null)
    private val pauseLock = ReentrantLock()
    private val resumedCondition = pauseLock.newCondition()
    private var pauseRequested = false
    val buildOutputDir = File("/sdcard/Download/STOMO_BUILD")

    private val zipBin = File(nativeLibDir, "libzip.so").absolutePath
    private val sevenZipBin = File(nativeLibDir, "lib7z.so").absolutePath
    private val simg2imgBin = File(nativeLibDir, "libsimg2img.so").absolutePath
    private val img2simgBin = File(nativeLibDir, "libimg2simg.so").absolutePath
    private val lpunpackBin = File(nativeLibDir, "liblpunpack.so").absolutePath
    private val lpmakeBin = File(nativeLibDir, "liblpmake.so").absolutePath
    private val apktoolJar = File(scriptsDir, "apktool.jar")
    private val romToolScript = File(scriptsDir, "romtool.sh")
    private val romToolDir = File(workRoot, "romtools/tools")
    private val romToolBinaries = mapOf(
        "busybox" to "libbusybox.so",
        "debugfs" to "libdebugfs.so",
        "e2fsck" to "libe2fsck.so",
        "e2fsdroid" to "libe2fsdroid.so",
        "extract.erofs" to "libextract.erofs.so",
        "extract.f2fs" to "libextract.f2fs.so",
        "img2simg" to "libimg2simg.so",
        "lpmake" to "liblpmake.so",
        "lpunpack" to "liblpunpack.so",
        "mke2fs" to "libmke2fs.so",
        "mkfs.erofs" to "libmkfs.erofs.so",
        "mkfs.f2fs" to "libmkfs.f2fs.so",
        "resize2fs" to "libresize2fs.so",
        "simg2img" to "libsimg2img.so",
        "sload.f2fs" to "libsload.f2fs.so",
        "sload_f2fs" to "libsload.f2fs.so",
        "fsck.f2fs" to "libsload.f2fs.so",
        "dump.f2fs" to "libsload.f2fs.so"
    )

    private val encryptedAddonKey: String by lazy {
        String(
            Base64.decode("amFoZHVkazJ5ZTczOTJvd2hkZ3Nva3EyaGU=", Base64.NO_WRAP),
            StandardCharsets.UTF_8
        )
    }

    private fun tamperedPackageError(label: String): SecurityException =
        SecurityException(
            stomoTr(
                "A base selecionada ($label) foi adulterada ou está sem a chave criptográfica válida. Baixe novamente o pacote oficial.",
                "The selected package ($label) has been tampered with or does not have a valid cryptographic key. Please re-download the official package.",
                "El paquete seleccionado ($label) fue adulterado o no tiene una clave criptográfica válida. Vuelve a descargar el paquete oficial."
            )
        )

    private fun maskSecrets(text: String, secrets: List<String>): String {
        var sanitized = text
        secrets.forEach { secret ->
            if (secret.isNotEmpty() && sanitized.contains(secret)) {
                sanitized = sanitized.replace(secret, "***")
            }
        }
        return sanitized
    }

    suspend fun verifyAddonPackage(
        uri: Uri,
        label: String,
        onLog: (String) -> Unit
    ) = withContext(Dispatchers.IO) {
        cancellationRequested.set(false)
        verifyEncryptedAddonUri(uri, label, onLog)
    }

    suspend fun prepareAddonPackages(
        stomoBaseUri: Uri?,
        onLog: (String) -> Unit
    ): AddonPackageCatalog = withContext(Dispatchers.IO) {
        cancellationRequested.set(false)
        if (stomoBaseUri == null) {
            return@withContext AddonPackageCatalog(androidVersions = emptyList())
        }
        val topFolders = verifyEncryptedAddonUri(stomoBaseUri, "Stomo Base", onLog)
        val androidVersions = topFolders
            .filter { it.matches(Regex("android_\\d+")) }
            .sorted()
        AddonPackageCatalog(androidVersions = androidVersions)
    }

    suspend fun prepareEnvironment(onLog: (String) -> Unit) = withContext(Dispatchers.IO) {
        scriptsDir.mkdirs()
        val assetsToCopy = listOf(
            "bin/apktool.jar" to "apktool.jar",
            "bin/mke2fs.conf" to "mke2fs.conf",
            "scripts/romtool.sh" to "romtool.sh",
            "scripts/00-patch_stomo_unificado.sh" to "00-patch_stomo_unificado.sh",
            "scripts/01-debloater.sh" to "01-debloater.sh",
            "scripts/02-optimizations.sh" to "02-optimizations.sh",
            "scripts/03-fix_wallpapers.sh" to "03-fix_wallpapers.sh"
        )
        for ((assetPath, destName) in assetsToCopy) {
            val outFile = File(scriptsDir, destName)
            if (outFile.exists()) outFile.setWritable(true)
            context.assets.open(assetPath).use { input ->
                FileOutputStream(outFile).use { output -> input.copyTo(output) }
            }
            if (destName.endsWith(".sh")) outFile.setExecutable(true)
            if (destName.endsWith(".jar")) outFile.setReadOnly()
        }
        onLog(stomoTr("[OK] Ambiente interno pronto em ${workRoot.absolutePath}", "[OK] Internal environment ready at ${workRoot.absolutePath}", "[OK] Entorno interno listo en ${workRoot.absolutePath}"))
    }

    fun cancelBuild() {
        cancellationRequested.set(true)
        resumeBuild()
        runningProcess.get()?.destroyForcibly()
    }

    fun setBuildPaused(paused: Boolean) {
        pauseLock.withLock {
            pauseRequested = paused
            if (!paused) resumedCondition.signalAll()
        }
    }

    fun resetBuildCancellation() {
        cancellationRequested.set(false)
        setBuildPaused(false)
    }

    suspend fun persistBuildLog(fileName: String, lines: List<String>): File = withContext(Dispatchers.IO) {
        require(fileName.matches(Regex("StomoBuilder_\\d{8}_\\d{6}_\\d{3}\\.log"))) {
            stomoTr(
                "Nome de arquivo de log inválido.",
                "Invalid build log file name.",
                "Nombre de archivo de registro no válido."
            )
        }
        val logContent = lines.joinToString(separator = "\n", postfix = "\n")
        try {
            writeBuildLog(buildOutputDir, fileName, logContent)
        } catch (outputStorageError: CancellationException) {
            throw outputStorageError
        } catch (outputStorageError: Exception) {
            try {
                writeBuildLog(File(context.filesDir, "build-logs"), fileName, logContent)
            } catch (fallbackError: Exception) {
                outputStorageError.addSuppressed(fallbackError)
                throw IllegalStateException(
                    stomoTr("Não foi possível salvar o log em Download/STOMO_BUILD nem no armazenamento privado do app.", "Could not save build log to Download/STOMO_BUILD or private app storage.", "No se pudo guardar el registro en Download/STOMO_BUILD ni en el almacenamiento privado de la app."),
                    outputStorageError
                )
            }
        }
    }

    private fun writeBuildLog(directory: File, fileName: String, content: String): File {
        if (!directory.isDirectory && !directory.mkdirs()) {
            throw IllegalStateException(stomoTr("Não foi possível criar o diretório de logs ${directory.absolutePath}.", "Could not create logs directory ${directory.absolutePath}.", "No se pudo crear el directorio de registros ${directory.absolutePath}."))
        }
        val logFile = File(directory, fileName)
        FileOutputStream(logFile).bufferedWriter(Charsets.UTF_8).use { it.write(content) }
        return logFile
    }

    suspend fun openDirectory(path: String) = withContext(Dispatchers.Main) {
        require(
            path == projectDir.absolutePath ||
                path == buildOutputDir.absolutePath
        ) {
            "Diretório fora dos caminhos permitidos."
        }
        val candidates = if (path == buildOutputDir.absolutePath) {
            listOf(
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(
                        Uri.parse("content://com.android.externalstorage.documents/document/primary:Download%2FSTOMO_BUILD"),
                        DocumentsContract.Document.MIME_TYPE_DIR
                    )
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
                Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        } else {
            listOf(
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(Uri.fromFile(File(path)), DocumentsContract.Document.MIME_TYPE_DIR)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }
        var lastError: Exception? = null
        for (intent in candidates) {
            try {
                context.startActivity(intent)
                return@withContext
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw IllegalStateException(
            lastError?.message ?: stomoTr("Não foi possível abrir o diretório.", "Could not open directory.", "No se pudo abrir el directorio."),
            lastError
        )
    }

    suspend fun runFullBuild(
        stockUri: Uri,
        stomoBaseUri: Uri?,
        stomoDevicesUri: Uri?,
        stomoBaseVersion: String?,
        platformToolsUri: Uri? = null,
        options: BuildOptions,
        onLog: (String) -> Unit
    ): File = withContext(Dispatchers.IO) {
        var buildFailure: Exception? = null
        var completedZip: File? = null
        try {
            prepareEnvironment(onLog)
            prepareStomoStorage(onLog)
            removeObsoleteInspectionExports(onLog)

            forceDeletePath(workRoot, onLog)
            superWorkDir.mkdirs()
            superSlotBDir.mkdirs()
            stockRawDir.mkdirs()
            extractedDir.mkdirs()
            romOutputDir.mkdirs()
            imageWorkDir.mkdirs()
            prepareRomToolLinks(onLog)

            if (stomoBaseUri != null) {
                verifyEncryptedAddonUri(stomoBaseUri, "Stomo Base", onLog)
                if (stomoBaseVersion.isNullOrBlank()) {
                    throw IllegalArgumentException(
                        stomoTr(
                            "É obrigatório escolher uma versão do Android para o pacote Stomo Base.",
                            "Choosing an Android version is mandatory for the Stomo Base package.",
                            "Es obligatorio elegir una versión de Android para el paquete Stomo Base."
                        )
                    )
                }
            }
            if (stomoDevicesUri != null) {
                verifyEncryptedAddonUri(stomoDevicesUri, "Stomo Devices", onLog)
            }

            val targetPartitions = listOf("product_a", "system_a", "system_ext_a", "vendor_a")
            onLog(stomoTr(">>> [1/11] Preparando a Stock ROM: arquivos originais e imagens de partição...", ">>> [1/11] Preparing Stock ROM: original files and partition images...", ">>> [1/11] Preparando la Stock ROM: archivos originales e imágenes de partición..."))
            unzipStockToBuildDirs(stockUri, romOutputDir, stockRawDir, superWorkDir, onLog)

            val hasPreExtractedImages = targetPartitions.all { File(superWorkDir, "$it.img").isFile }
            var superLayout: SuperPartitionLayout? = null
            if (hasPreExtractedImages) {
                onLog(stomoTr("[INFO] Imagens .img já extraídas detectadas na Stock (product, system, system_ext, vendor).", "[INFO] Pre-extracted .img images detected in Stock (product, system, system_ext, vendor).", "[INFO] Imágenes .img ya extraídas detectadas en la Stock (product, system, system_ext, vendor)."))
                onLog(stomoTr(">>> [2/11] Mesclagem de sparsechunks ignorada (imagens .img já prontas).", ">>> [2/11] Sparsechunk merge skipped (.img images already ready).", ">>> [2/11] Fusión de sparsechunks omitida (imágenes .img ya listas)."))
                onLog(stomoTr(">>> [3/11] Extração de super.img ignorada (imagens .img já prontas).", ">>> [3/11] super.img extraction skipped (.img images already ready).", ">>> [3/11] Extracción de super.img omitida (imágenes .img ya listas)."))
                deleteWorkspacePath(stockRawDir, onLog)
            } else {
                onLog(stomoTr(">>> [2/11] Mesclando os arquivos sparsechunk de super...", ">>> [2/11] Merging super sparsechunk files...", ">>> [2/11] Fusionando los archivos sparsechunk de super..."))
                val sparseChunks = stockRawDir.walkTopDown()
                    .filter { it.isFile && it.name.startsWith("super.img_sparsechunk") }
                    .sortedBy { it.name.substringAfterLast(".").toIntOrNull() ?: 0 }
                    .toList()
                val superImg = File(superWorkDir, "super.img")
                if (sparseChunks.isNotEmpty()) {
                    onLog(stomoTr("Encontrados ${sparseChunks.size} sparsechunks. Mesclando com simg2img...", "Found ${sparseChunks.size} sparsechunks. Merging with simg2img...", "Se encontraron ${sparseChunks.size} sparsechunks. Fusionando con simg2img..."))
                    runProcess(
                        listOf(simg2imgBin) + sparseChunks.map { it.absolutePath } + superImg.absolutePath,
                        emptyMap(),
                        onLog
                    )
                } else {
                    val rawSuper = stockRawDir.walkTopDown().firstOrNull { it.name == "super.img" }
                        ?: throw IllegalStateException(
                            stomoTr("Nenhum super.img, sparsechunk ou conjunto completo de imagens .img (product/system/system_ext/vendor) foi encontrado na Stock.", "No super.img, sparsechunks, or complete set of .img images (product/system/system_ext/vendor) found in Stock ROM.", "No se encontró super.img, sparsechunks ni el conjunto completo de imágenes .img (product/system/system_ext/vendor) en la Stock.")
                        )
                    if (isAndroidSparseImage(rawSuper)) {
                        onLog(stomoTr("[INFO] Convertendo super.img sparse da Stock para raw com simg2img...", "[INFO] Converting sparse Stock super.img to raw with simg2img...", "[INFO] Convirtiendo super.img sparse de la Stock a raw con simg2img..."))
                        runProcess(
                            listOf(simg2imgBin, rawSuper.absolutePath, superImg.absolutePath),
                            emptyMap(),
                            onLog
                        )
                    } else {
                        rawSuper.copyTo(superImg, overwrite = true)
                    }
                }
                deleteWorkspacePath(stockRawDir, onLog)

                val parsedLayout = SuperPartitionMetadata.parse(superImg)
                superLayout = parsedLayout
                onLog(
                    stomoTr(
                        "[SUPER] Layout detectado: ${parsedLayout.superPartitionName} = ${parsedLayout.superPartitionSizeBytes} bytes (${parsedLayout.superPartitionSizeBytes / (1024 * 1024)} MB), slots=${parsedLayout.metadataSlotCount}, virtualAB=${parsedLayout.isVirtualAb}, partições=${parsedLayout.partitions.size}.",
                        "[SUPER] Detected layout: ${parsedLayout.superPartitionName} = ${parsedLayout.superPartitionSizeBytes} bytes (${parsedLayout.superPartitionSizeBytes / (1024 * 1024)} MB), slots=${parsedLayout.metadataSlotCount}, virtualAB=${parsedLayout.isVirtualAb}, partitions=${parsedLayout.partitions.size}.",
                        "[SUPER] Diseño detectado: ${parsedLayout.superPartitionName} = ${parsedLayout.superPartitionSizeBytes} bytes (${parsedLayout.superPartitionSizeBytes / (1024 * 1024)} MB), slots=${parsedLayout.metadataSlotCount}, virtualAB=${parsedLayout.isVirtualAb}, particiones=${parsedLayout.partitions.size}."
                    )
                )

                onLog(stomoTr(">>> [3/11] Extraindo todas as partições da imagem super (preservando DLKMs e slot _b)...", ">>> [3/11] Extracting all partitions from super image (preserving DLKMs and slot _b)...", ">>> [3/11] Extrayendo todas las particiones de super (preservando DLKMs y slot _b)..."))
                runProcess(
                    listOf(lpunpackBin, "--slot=0", superImg.absolutePath, superWorkDir.absolutePath),
                    emptyMap(),
                    onLog
                )
                val hasSlotBInPrimary = superWorkDir.listFiles().orEmpty()
                    .any { it.isFile && it.name.endsWith("_b.img") && it.length() > 0L }
                if (parsedLayout.metadataSlotCount >= 2 &&
                    !hasSlotBInPrimary &&
                    SuperPartitionMetadata.hasPopulatedSlotBInSecondarySlot(superImg, parsedLayout)
                ) {
                    runCatching {
                        runProcess(
                            listOf(lpunpackBin, "--slot=1", superImg.absolutePath, superSlotBDir.absolutePath),
                            emptyMap(),
                            onLog
                        )
                        // Mantém apenas partições _b preenchidas para não duplicar imagens _a em disco
                        superSlotBDir.listFiles().orEmpty()
                            .filter { it.isFile && (!it.name.endsWith("_b.img") || it.length() == 0L) }
                            .forEach { it.delete() }
                    }.onFailure {
                        onLog(
                            stomoTr(
                                "[SUPER] Slot _b da Stock não possui metadados secundários ativos (layout Virtual A/B padrão mantido intacto).",
                                "[SUPER] Stock slot _b has no separate active secondary metadata (default Virtual A/B layout kept intact).",
                                "[SUPER] El slot _b de la Stock no tiene metadatos secundarios activos (se mantiene el diseño Virtual A/B original)."
                            )
                        )
                    }
                }
                deleteWorkspacePath(superImg, onLog)
            }

            onLog(stomoTr(">>> [4/11] Extraindo o conteúdo das partições e preservando metadados...", ">>> [4/11] Extracting partition contents and preserving metadata...", ">>> [4/11] Extrayendo el contenido de las particiones y preservando metadatos..."))
            val partitionTypes = linkedMapOf<String, PartitionSourceInfo>()
            for (partition in targetPartitions) {
                checkBuildCancellation()
                var imageFile = File(superWorkDir, "$partition.img")
                if (!imageFile.isFile) {
                    throw IllegalStateException(stomoTr("$partition.img não encontrada no slot _a de super.", "$partition.img not found in super slot _a.", "$partition.img no encontrada en el slot _a de super."))
                }
                if (isAndroidSparseImage(imageFile)) {
                    val rawImage = File(superWorkDir, "$partition.raw.img")
                    onLog(stomoTr("[INFO] Convertendo imagem sparse $partition.img para raw antes da extração...", "[INFO] Converting sparse image $partition.img to raw before unpacking...", "[INFO] Convirtiendo imagen sparse $partition.img a raw antes de extraer..."))
                    runProcess(
                        listOf(simg2imgBin, imageFile.absolutePath, rawImage.absolutePath),
                        emptyMap(),
                        onLog
                    )
                    deleteWorkspacePath(imageFile, onLog)
                    if (!rawImage.renameTo(imageFile)) {
                        imageFile = rawImage
                    }
                }
                val partitionDir = File(extractedDir, partition.removeSuffix("_a")).apply { mkdirs() }
                val fsType = unpackWithRomTool(
                    imageFile,
                    partitionDir,
                    partition.removeSuffix("_a"),
                    onLog
                )
                onLog("[FS] $partition.img -> $fsType")
                if (fsType == FsType.UNKNOWN) {
                    throw IllegalStateException(stomoTr("Tipo de filesystem desconhecido em $partition.img.", "Unknown filesystem type in $partition.img.", "Tipo de sistema de archivos desconocido en $partition.img."))
                }
                val erofsUuid = if (fsType == FsType.EROFS) {
                    FilesystemDetector.readErofsUuid(imageFile)
                } else {
                    null
                }
                partitionTypes[partition] = PartitionSourceInfo(
                    fsType = fsType,
                    erofsUuid = erofsUuid,
                    imageSizeBytes = imageFile.length()
                )
                if (superLayout == null || options.shouldRebuildImage(partition)) {
                    deleteWorkspacePath(imageFile, onLog)
                }
            }
            if (superLayout == null) {
                deleteWorkspacePath(superWorkDir, onLog)
                deleteWorkspacePath(superSlotBDir, onLog)
            } else {
                val preservedCount = (superWorkDir.listFiles()?.toList().orEmpty() + superSlotBDir.listFiles()?.toList().orEmpty())
                    .count { it.isFile && it.name.endsWith(".img") && it.length() > 0L }
                onLog(
                    stomoTr(
                        "[SUPER] $preservedCount partição(ões) intocada(s) (DLKMs, ODM e slot _b) preservada(s) para recompilação completa da super.",
                        "[SUPER] Preserved $preservedCount untouched partition(s) (DLKMs, ODM and slot _b) for full super rebuild.",
                        "[SUPER] $preservedCount partición(es) intacta(s) (DLKMs, ODM y slot _b) preservada(s) para recompilar super completa."
                    )
                )
            }
            onLog(
                if (options.outputFilesystem == OutputFilesystem.AUTOMATIC) {
                    stomoTr(
                        "[INFO] Filesystem de saída: AUTOMATIC; as quatro imagens manterão o formato detectado.",
                        "[INFO] Output filesystem: AUTOMATIC; all four images will keep their detected format.",
                        "[INFO] Sistema de archivos de salida: AUTOMATIC; las cuatro imágenes mantendrán el formato detectado."
                    )
                } else {
                    stomoTr(
                        "[INFO] Filesystem de saída: ${options.outputFilesystem.name}; as quatro imagens serão convertidas para ${options.outputFilesystem.name}.",
                        "[INFO] Output filesystem: ${options.outputFilesystem.name}; all four images will be converted to ${options.outputFilesystem.name}.",
                        "[INFO] Sistema de archivos de salida: ${options.outputFilesystem.name}; las cuatro imágenes se convertirán a ${options.outputFilesystem.name}."
                    )
                }
            )
            onLog(stomoTr(">>> [5/11] Executando os scripts de modificação selecionados...", ">>> [5/11] Running selected modification scripts...", ">>> [5/11] Ejecutando los scripts de modificación seleccionados..."))
            val scriptEnv = options.toEnvironmentMap().toMutableMap().apply {
                put("STOMO_WORK_DIR", extractedDir.absolutePath)
                put("STOMO_APKTOOL_JAR", apktoolJar.absolutePath)
                put("STOMO_ZIP_BIN", zipBin)
                put("STOMO_LANG", stomoScriptLang())
            }
            runScript("01-debloater.sh", scriptEnv, onLog)

            val hasJarPatches = options.patchScreenCapture ||
                options.patchGamesSpoof ||
                options.patchDowngrade ||
                options.patchSignatureInstall ||
                options.patchRuntimeTrust
            if (hasJarPatches) {
                runPatchScript(options, scriptEnv, onLog)
            } else {
                onLog(stomoTr("[INFO] 00-patch_stomo_unificado.sh desativado pelas opções.", "[INFO] 00-patch_stomo_unificado.sh disabled by options.", "[INFO] 00-patch_stomo_unificado.sh desactivado por las opciones."))
            }

            runScript("02-optimizations.sh", scriptEnv, onLog)

            onLog(stomoTr(">>> [6/11] Aplicando os arquivos do pacote Stomo Base...", ">>> [6/11] Applying Stomo Base package files...", ">>> [6/11] Aplicando los archivos del paquete Stomo Base..."))
            copySelectedBaseAddons(stomoBaseUri, stomoBaseVersion, onLog)

            onLog(stomoTr(">>> [7/11] Aplicando os arquivos do pacote Stomo Devices...", ">>> [7/11] Applying Stomo Devices package files...", ">>> [7/11] Aplicando los archivos del paquete Stomo Devices..."))
            copySelectedDeviceAddons(stomoDevicesUri, onLog)

            onLog(stomoTr(">>> [8/11] Executando a padronização de wallpapers...", ">>> [8/11] Running wallpaper standardization...", ">>> [8/11] Ejecutando la estandarización de wallpapers..."))
            runScript("03-fix_wallpapers.sh", scriptEnv, onLog)

            val flashXml = findStockFileOrNull("flashfile.xml")
            val serviceXml = findStockFileOrNull("servicefile.xml")
            val hasStockXmls = flashXml != null && serviceXml != null
            val firmwareDir = if (hasStockXmls) {
                if (flashXml!!.parentFile.canonicalPath != serviceXml!!.parentFile.canonicalPath) {
                    throw IllegalStateException(stomoTr("flashfile.xml e servicefile.xml devem estar na mesma pasta da Stock.", "flashfile.xml and servicefile.xml must be in the same Stock folder.", "flashfile.xml y servicefile.xml deben estar en la misma carpeta de la Stock."))
                }
                flashXml.parentFile
            } else if (hasPreExtractedImages) {
                onLog(stomoTr("[AVISO] flashfile.xml/servicefile.xml não encontrados; usando a raiz de saída para as imagens recompiladas.", "[WARN] flashfile.xml/servicefile.xml not found; placing rebuilt images in output root.", "[AVISO] No se encontraron flashfile.xml/servicefile.xml; usando la raíz de salida para las imágenes recompiladas."))
                romOutputDir
            } else {
                val missing = if (flashXml == null) "flashfile.xml" else "servicefile.xml"
                throw IllegalStateException(stomoTr("$missing não encontrado na Stock ROM.", "$missing not found in Stock ROM.", "$missing no encontrado en la Stock ROM."))
            }

            val buildFullSuper = superLayout != null
            onLog(
                if (buildFullSuper) {
                    stomoTr(
                        ">>> [9/11] Recompilando partições, remontando super completa e gerando sparsechunks...",
                        ">>> [9/11] Rebuilding partitions, assembling full super and splitting sparsechunks...",
                        ">>> [9/11] Recompilando particiones, ensamblando super completa y dividiendo sparsechunks..."
                    )
                } else {
                    stomoTr(
                        ">>> [9/11] Recompilando as quatro imagens de partição...",
                        ">>> [9/11] Rebuilding all four partition images...",
                        ">>> [9/11] Recompilando las cuatro imágenes de partición..."
                    )
                }
            )
            val fileContexts = prepareFileContexts(
                required = partitionTypes.any { (partition, source) ->
                    options.shouldRebuildImage(partition) &&
                        resolveOutputFilesystem(source.fsType, options.outputFilesystem) == FsType.EROFS
                },
                onLog = onLog
            )
            val rebuiltPartitionSizes = compilePartitionImages(
                partitionTypes = partitionTypes,
                options = options,
                firmwareDir = firmwareDir,
                fileContexts = fileContexts,
                rawOnlyForSuper = buildFullSuper,
                onLog = onLog
            )
            val rebuiltSuperFiles = if (buildFullSuper) {
                rebuildFullSuperSparseChunks(
                    layout = superLayout!!,
                    firmwareDir = firmwareDir,
                    onLog = onLog
                )
            } else {
                emptyList()
            }
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val archiveMetadata = RomArchiveNaming.createMetadata(
                buildPropFile = File(extractedDir, "product/etc/build.prop"),
                filesystemTypes = partitionTypes.filter { (partition, _) ->
                    options.shouldRebuildImage(partition)
                }.map { (partition, source) ->
                    resolveOutputFilesystem(
                        source.fsType,
                        options.outputFilesystem
                    )
                }.ifEmpty { partitionTypes.values.map { it.fsType } },
                timestamp = timestamp,
                maintainer = options.maintainer
            )
            val finalFilename = archiveMetadata.filename
            onLog(stomoTr("[INFO] Nome da ROM definido com o build.prop e filesystem(s) de saída: $finalFilename", "[INFO] ROM archive name resolved from build.prop and output filesystem(s): $finalFilename", "[INFO] Nombre de la ROM definido con build.prop y sistema(s) de archivos de salida: $finalFilename"))
            deleteWorkspacePath(extractedDir, onLog)
            deleteWorkspacePath(imageWorkDir, onLog)
            deleteWorkspacePath(superWorkDir, onLog)
            deleteWorkspacePath(superSlotBDir, onLog)

            onLog(stomoTr(">>> [10/11] Aplicando patch nas imagens VBMeta (dm-verity e verification)...", ">>> [10/11] Patching VBMeta images (dm-verity and verification)...", ">>> [10/11] Aplicando parche en las imágenes VBMeta (dm-verity y verification)..."))
            val vbmetaFiles = romOutputDir.walkTopDown()
                .filter { it.isFile && it.name.startsWith("vbmeta") && it.name.endsWith(".img") }
                .map { it.absolutePath }
                .toList()
            if (vbmetaFiles.isNotEmpty()) {
                runRomTool(
                    listOf("vbmeta", "both") + vbmetaFiles,
                    onLog,
                    noVbmetaBackup = true
                )
            } else {
                onLog(stomoTr("[AVISO] Nenhum vbmeta*.img foi encontrado para patch.", "[WARN] No vbmeta*.img found to patch.", "[AVISO] No se encontró ningún vbmeta*.img para parchear."))
            }

            if (hasStockXmls) {
                onLog(
                    if (rebuiltSuperFiles.isNotEmpty()) {
                        stomoTr(
                            "Gerando scripts Fastboot .sh/.bat (modo bootloader com ${rebuiltSuperFiles.size} sparsechunks de super, sem fastbootd)...",
                            "Generating Fastboot .sh/.bat scripts (bootloader mode with ${rebuiltSuperFiles.size} super sparsechunks, no fastbootd)...",
                            "Generando scripts Fastboot .sh/.bat (modo bootloader con ${rebuiltSuperFiles.size} sparsechunks de super, sin fastbootd)..."
                        )
                    } else {
                        stomoTr(
                            "Gerando scripts Fastboot .sh/.bat a partir dos XML da Stock...",
                            "Generating Fastboot .sh/.bat scripts from Stock XML files...",
                            "Generando scripts Fastboot .sh/.bat a partir de los XML de la Stock..."
                        )
                    }
                )
                MotorolaFlashScripts.generate(
                    xmlFiles = listOf(flashXml!!, serviceXml!!),
                    outputDir = firmwareDir,
                    partitionSizes = rebuiltPartitionSizes,
                    identity = archiveMetadata.identity,
                    onLog = onLog,
                    rebuiltSuperFiles = rebuiltSuperFiles
                )
                listOf(flashXml, serviceXml).forEach { xmlFile ->
                    if (xmlFile.exists() && !xmlFile.delete()) {
                        throw IllegalStateException(
                            stomoTr(
                                "Não foi possível remover ${xmlFile.name} antes de empacotar a Stomo.",
                                "Could not remove ${xmlFile.name} before packaging Stomo.",
                                "No se pudo eliminar ${xmlFile.name} antes de empaquetar Stomo."
                            )
                        )
                    }
                }
                onLog(
                    stomoTr(
                        "[LIMPEZA] flashfile.xml e servicefile.xml removidos do pacote final da Stomo.",
                        "[CLEANUP] Removed flashfile.xml and servicefile.xml from final Stomo package.",
                        "[LIMPIEZA] flashfile.xml y servicefile.xml eliminados del paquete final de Stomo."
                    )
                )
            } else {
                onLog(stomoTr("[AVISO] Scripts Fastboot .sh/.bat ignorados porque flashfile.xml/servicefile.xml não estavam presentes.", "[WARN] Skipped Fastboot .sh/.bat scripts because flashfile.xml/servicefile.xml were missing.", "[AVISO] Scripts Fastboot .sh/.bat omitidos porque faltaban flashfile.xml/servicefile.xml."))
            }

            if (platformToolsUri != null) {
                mergePlatformToolsIntoFirmware(platformToolsUri, firmwareDir, onLog)
            }

            onLog(stomoTr(">>> [11/11] Empacotando o arquivo ZIP final da ROM...", ">>> [11/11] Packaging final ROM ZIP archive...", ">>> [11/11] Empaquetando el archivo ZIP final de la ROM..."))
            if (!buildOutputDir.isDirectory && !buildOutputDir.mkdirs()) {
                throw IllegalStateException(stomoTr("Não foi possível criar o diretório de saída Download/STOMO_BUILD.", "Could not create output directory Download/STOMO_BUILD.", "No se pudo crear el directorio de salida Download/STOMO_BUILD."))
            }
            val finalZip = File(buildOutputDir, finalFilename)
            onLog(
                if (rebuiltSuperFiles.isNotEmpty()) {
                    stomoTr(
                        "Empacotando sem compressão a Stock, os ${rebuiltSuperFiles.size} sparsechunks da super recompilada e os scripts em ${finalZip.absolutePath}...",
                        "Packaging uncompressed Stock, ${rebuiltSuperFiles.size} rebuilt super sparsechunks, and scripts into ${finalZip.absolutePath}...",
                        "Empaquetando sin compresión la Stock, los ${rebuiltSuperFiles.size} sparsechunks de super recompilada y los scripts en ${finalZip.absolutePath}..."
                    )
                } else {
                    stomoTr(
                        "Empacotando sem compressão a Stock sem super, as quatro imagens novas e os scripts em ${finalZip.absolutePath}...",
                        "Packaging uncompressed Stock (without super), the four rebuilt images, and scripts into ${finalZip.absolutePath}...",
                        "Empaquetando sin compresión la Stock sin super, las cuatro imágenes nuevas y los scripts en ${finalZip.absolutePath}..."
                    )
                }
            )
            try {
                zipDirectory(romOutputDir, finalZip)
            } catch (e: Exception) {
                finalZip.delete()
                throw e
            }

            completedZip = finalZip
        } catch (error: Exception) {
            buildFailure = error
            throw error
        } finally {
            val cleanupFailure = cleanupTemporaryData(onLog)
            if (cleanupFailure != null) {
                if (buildFailure != null) {
                    buildFailure.addSuppressed(cleanupFailure)
                } else {
                    throw cleanupFailure
                }
            }
        }

        val finalZip = completedZip
            ?: throw IllegalStateException(stomoTr("A build terminou sem gerar o ZIP final.", "Build finished without producing the final ZIP.", "La compilación terminó sin generar el ZIP final."))
        finalZip
    }

    private fun runScript(
        scriptName: String,
        env: Map<String, String>,
        onLog: (String) -> Unit
    ) {
        val scriptFile = File(scriptsDir, scriptName)
        val command = listOf("/system/bin/sh", scriptFile.absolutePath, extractedDir.absolutePath)
        runToolProcess(
            command,
            env,
            onLog,
            additionalPathEntries = listOf(romToolDir.absolutePath)
        )
    }

    private fun runPatchScript(
        options: BuildOptions,
        env: Map<String, String>,
        onLog: (String) -> Unit
    ) {
        val source = File(scriptsDir, "00-patch_stomo_unificado.sh")
        val configured = File(scriptsDir, ".00-patch_stomo_unificado.runtime.sh")
        val dalvikDataDir = File(workRoot, "dalvik_data")
        File(dalvikDataDir, "dalvik-cache").mkdirs()
        try {
            configured.writeText(
                PatchScriptConfigurator.configure(
                    source.readText(),
                    options,
                    extractedDir
                )
            )
            runToolProcess(
                listOf("/system/bin/ln", "-sf", zipBin, File(scriptsDir, "zip").absolutePath),
                emptyMap(),
                onLog
            )
            runToolProcess(
                listOf("/system/bin/sh", configured.absolutePath),
                env + mapOf(
                    "ANDROID_DATA" to dalvikDataDir.absolutePath,
                    "TMPDIR" to workRoot.absolutePath
                ),
                onLog,
                additionalPathEntries = listOf(romToolDir.absolutePath)
            )
        } finally {
            if (configured.exists() && !configured.delete()) {
                onLog(stomoTr("[AVISO] Não foi possível remover o script temporário ${configured.absolutePath}.", "[WARN] Could not delete temporary script ${configured.absolutePath}.", "[AVISO] No se pudo eliminar el script temporal ${configured.absolutePath}."))
            }
        }
    }

    private fun runProcess(
        command: List<String>,
        env: Map<String, String>,
        onLog: (String) -> Unit,
        allowDuringCancellation: Boolean = false,
        includeNativeLibraryPath: Boolean = true,
        secretsToMask: List<String> = emptyList()
    ) {
        if (!allowDuringCancellation) checkBuildCancellation()
        val pb = ProcessBuilder(command).redirectErrorStream(true)
        pb.environment().putAll(env)
        if (includeNativeLibraryPath) {
            val existingLibraryPath = pb.environment()["LD_LIBRARY_PATH"]
            pb.environment()["LD_LIBRARY_PATH"] = listOfNotNull(nativeLibDir, existingLibraryPath)
                .filter { it.isNotBlank() }
                .joinToString(File.pathSeparator)
        } else {
            pb.environment().remove("LD_LIBRARY_PATH")
        }
        val process = startProcessWithFallback(pb, command)
        runningProcess.set(process)
        try {
            if (cancellationRequested.get() && !allowDuringCancellation) process.destroyForcibly()
            val tailLines = ArrayDeque<String>(6)
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { rawLine ->
                    if (!allowDuringCancellation) checkBuildCancellation()
                    val line = if (secretsToMask.isNotEmpty()) maskSecrets(rawLine, secretsToMask) else rawLine
                    val trimmed = line.trim()
                    if (trimmed.isNotEmpty()) {
                        if (tailLines.size >= 6) tailLines.removeFirst()
                        tailLines.addLast(trimmed)
                    }
                    onLog(line)
                }
            }
            val exitCode = process.waitFor()
            if (!allowDuringCancellation) checkBuildCancellation()
            if (exitCode != 0) {
                val processName = File(command.first()).name
                val detail = tailLines.lastOrNull()
                if (!detail.isNullOrBlank()) {
                    onLog("[ERRO] $processName: $detail")
                }
                val detailSuffix = if (!detail.isNullOrBlank()) " ($detail)" else ""
                throw IllegalStateException(
                    stomoTr(
                        "$processName falhou com código $exitCode$detailSuffix.",
                        "$processName failed with exit code $exitCode$detailSuffix.",
                        "$processName falló con código $exitCode$detailSuffix."
                    )
                )
            }
        } catch (e: CancellationException) {
            process.destroyForcibly()
            throw e
        } catch (e: Exception) {
            if (cancellationRequested.get()) {
                throw CancellationException(stomoTr("Build cancelada pelo usuário.", "Build cancelled by user.", "Compilación cancelada por el usuario.")).also { it.initCause(e) }
            }
            throw e
        } finally {
            runningProcess.compareAndSet(process, null)
        }
    }

    private fun runToolProcess(
        command: List<String>,
        env: Map<String, String>,
        onLog: (String) -> Unit,
        allowDuringCancellation: Boolean = false,
        additionalPathEntries: List<String> = emptyList(),
        secretsToMask: List<String> = emptyList()
    ) {
        val toolPath = listOf(
            "/system/bin",
            "/system/xbin",
            "/system_ext/bin",
            "/product/bin",
            "/vendor/bin",
            "/vendor/xbin",
            "/apex/com.android.art/bin",
            "/apex/com.android.runtime/bin"
        ) + additionalPathEntries + listOfNotNull(nativeLibDir.takeIf { it.isNotBlank() })
        val toolEnv = mapOf(
            "TMPDIR" to workRoot.absolutePath,
            "HOME" to workRoot.absolutePath,
            "PATH" to toolPath.distinct().joinToString(File.pathSeparator)
        ) + env
        runProcess(
            command,
            toolEnv,
            onLog,
            allowDuringCancellation,
            includeNativeLibraryPath = true,
            secretsToMask = secretsToMask
        )
    }

    private fun forceDeletePath(
        path: File,
        onLog: (String) -> Unit,
        allowDuringCancellation: Boolean = false
    ) {
        val quoted = shellQuote(path.absolutePath)
        runToolProcess(
            listOf(
                "/system/bin/sh",
                "-c",
                "if [ -e $quoted ] || [ -L $quoted ]; then " +
                    "find $quoted ! -type l -exec chmod u+rwX {} + 2>/dev/null || true; " +
                    "/system/bin/rm -rf $quoted; " +
                    "fi"
            ),
            emptyMap(),
            onLog,
            allowDuringCancellation = allowDuringCancellation
        )
    }

    private fun prepareRomToolLinks(onLog: (String) -> Unit) {
        val missingBinaries = (romToolBinaries.values + "lib7z.so")
            .distinct()
            .filter { !File(nativeLibDir, it).isFile }
        if (missingBinaries.isNotEmpty()) {
            throw IllegalStateException(
                stomoTr(
                    "Ferramentas ROM nativas ausentes em $nativeLibDir: ${missingBinaries.joinToString()}.",
                    "Native ROM tools missing in $nativeLibDir: ${missingBinaries.joinToString()}.",
                    "Faltan herramientas ROM nativas en $nativeLibDir: ${missingBinaries.joinToString()}."
                )
            )
        }

        val busyboxLib = File(nativeLibDir, "libbusybox.so").absolutePath
        val script = buildString {
            append("/system/bin/mkdir -p ").append(shellQuote(romToolDir.absolutePath))
            romToolBinaries.forEach { (tool, library) ->
                val destination = File(romToolDir, tool).absolutePath
                val source = File(nativeLibDir, library).absolutePath
                append(" && /system/bin/ln -sf ").append(shellQuote(source))
                    .append(" ").append(shellQuote(destination))
            }
            listOf(
                "awk", "basename", "cat", "comm", "cp", "date", "dd", "dirname", "du",
                "find", "grep", "head", "md5sum", "mkdir", "mv", "nproc", "od", "rm",
                "sed", "sort", "stat", "tail", "touch", "tr", "unzip", "wc", "xargs"
            )
                .forEach { applet ->
                    append(" && /system/bin/ln -sf ").append(shellQuote(busyboxLib))
                        .append(" ").append(shellQuote(File(romToolDir, applet).absolutePath))
                }
        }
        runToolProcess(listOf("/system/bin/sh", "-c", script), emptyMap(), onLog)
    }

    private fun runRomTool(
        arguments: List<String>,
        onLog: (String) -> Unit,
        noVbmetaBackup: Boolean = false,
        onOutputLine: ((String) -> Unit)? = null
    ) {
        val env = buildMap {
            put("TOOLS", romToolDir.absolutePath)
            put("TMPDIR", workRoot.absolutePath)
            put("MKE2FS_CONFIG", File(scriptsDir, "mke2fs.conf").absolutePath)
            put("STOMO_LANG", stomoScriptLang())
            put("ROMTOOL_ROOTLESS", "1")
            if (noVbmetaBackup) put("ROMTOOL_NO_BACKUP", "1")
        }
        runToolProcess(
            listOf("/system/bin/sh", romToolScript.absolutePath) + arguments,
            env,
            onLog = { line ->
                onOutputLine?.invoke(line)
                onLog(line)
            }
        )
    }

    private fun unpackWithRomTool(
        imageFile: File,
        outputDir: File,
        mountPoint: String,
        onLog: (String) -> Unit
    ): FsType {
        var filesystem: String? = null
        runRomTool(
            listOf("unpack", imageFile.absolutePath, outputDir.absolutePath, mountPoint),
            onLog,
            onOutputLine = { line ->
                if (line.startsWith("ROMTOOL_FS=")) filesystem = line.substringAfter('=')
            }
        )
        val detectedFilesystem = filesystem
            ?: throw IllegalStateException(stomoTr("romtool.sh não informou o filesystem de ${imageFile.name}.", "romtool.sh did not report the filesystem of ${imageFile.name}.", "romtool.sh no informó el sistema de archivos de ${imageFile.name}."))
        return when (detectedFilesystem) {
            "erofs" -> FsType.EROFS
            "ext4" -> FsType.EXT4
            "f2fs" -> FsType.F2FS
            else -> FsType.UNKNOWN
        }
    }

    private fun resolvePreExtractedPartitionName(fileName: String): String? =
        when (fileName.lowercase(Locale.US)) {
            "product.img", "product_a.img" -> "product_a"
            "system.img", "system_a.img" -> "system_a"
            "system_ext.img", "system_ext_a.img" -> "system_ext_a"
            "vendor.img", "vendor_a.img" -> "vendor_a"
            else -> null
        }

    private fun collectPreExtractedPartitionsInTree(
        treeUri: Uri,
        parentDocumentId: String,
        foundPartitions: MutableSet<String>
    ) {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocumentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        val cursor = context.contentResolver.query(childrenUri, projection, null, null, null) ?: return
        cursor.use {
            while (it.moveToNext()) {
                checkBuildCancellation()
                val documentId = it.getString(0) ?: continue
                val name = it.getString(1) ?: continue
                val mimeType = it.getString(2) ?: continue
                if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                    collectPreExtractedPartitionsInTree(treeUri, documentId, foundPartitions)
                } else {
                    resolvePreExtractedPartitionName(name)?.let { partition ->
                        foundPartitions.add(partition)
                    }
                }
            }
        }
    }

    private fun treeHasAllTargetPartitionImages(treeUri: Uri, rootDocumentId: String): Boolean {
        val required = setOf("product_a", "system_a", "system_ext_a", "vendor_a")
        val found = mutableSetOf<String>()
        collectPreExtractedPartitionsInTree(treeUri, rootDocumentId, found)
        return found.containsAll(required)
    }

    private fun unzipStockToBuildDirs(
        stockUri: Uri,
        outputDir: File,
        superDir: File,
        extractedImagesDir: File,
        onLog: (String) -> Unit
    ) {
        if (DocumentsContract.isTreeUri(stockUri)) {
            copyStockFolderToBuildDirs(stockUri, outputDir, superDir, extractedImagesDir, onLog)
            return
        }
        extractZipFromUri(stockUri, outputDir, "Stock ROM", onLog)

        val preExtractedFiles = linkedMapOf<String, File>()
        outputDir.walkTopDown()
            .filter { it.isFile }
            .forEach { file ->
                val partition = resolvePreExtractedPartitionName(file.name)
                if (partition != null && !preExtractedFiles.containsKey(partition)) {
                    preExtractedFiles[partition] = file
                }
            }
        val required = listOf("product_a", "system_a", "system_ext_a", "vendor_a")
        if (required.all { preExtractedFiles.containsKey(it) }) {
            for (partition in required) {
                checkBuildCancellation()
                val srcFile = preExtractedFiles.getValue(partition)
                val destFile = File(extractedImagesDir, "$partition.img")
                if (!srcFile.renameTo(destFile)) {
                    srcFile.copyTo(destFile, overwrite = true)
                    srcFile.delete()
                }
            }
        }

        val superFiles = outputDir.walkTopDown()
            .filter { it.isFile && it.name.startsWith("super") }
            .toList()
        for (file in superFiles) {
            checkBuildCancellation()
            val destination = File(superDir, file.relativeTo(outputDir).path)
            destination.parentFile?.let { parent ->
                if (!parent.isDirectory && !parent.mkdirs()) {
                    throw IllegalStateException("Não foi possível criar ${parent.absolutePath}.")
                }
            }
            if (!file.renameTo(destination)) {
                throw IllegalStateException("Não foi possível separar ${file.name} do conteúdo da Stock.")
            }
        }
    }

    private fun resolveTreeUriToLocalDir(treeUri: Uri): File? {
        if (!DocumentsContract.isTreeUri(treeUri)) return null
        if (treeUri.authority != "com.android.externalstorage.documents") return null
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri) ?: return null
        val separatorIndex = treeDocId.indexOf(':')
        if (separatorIndex <= 0) return null
        val volumeId = treeDocId.substring(0, separatorIndex)
        val relativePath = treeDocId.substring(separatorIndex + 1).trimStart('/')
        val basePath = if (volumeId.equals("primary", ignoreCase = true)) {
            Environment.getExternalStorageDirectory().absolutePath
        } else {
            "/storage/$volumeId"
        }
        val resolved = if (relativePath.isEmpty()) File(basePath) else File(basePath, relativePath)
        return resolved.takeIf { it.isDirectory && it.canRead() }
    }

    private fun resolveDocumentUriToLocalFile(uri: Uri): File? {
        if (uri.scheme == "file") {
            return uri.path?.let(::File)?.takeIf { it.isFile && it.canRead() }
        }
        if (DocumentsContract.isTreeUri(uri)) return null
        if (uri.authority != "com.android.externalstorage.documents") return null
        if (!DocumentsContract.isDocumentUri(context, uri)) return null
        val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
        val separatorIndex = docId.indexOf(':')
        if (separatorIndex <= 0) return null
        val volumeId = docId.substring(0, separatorIndex)
        val relativePath = docId.substring(separatorIndex + 1).trimStart('/')
        if (relativePath.isEmpty()) return null
        val basePath = if (volumeId.equals("primary", ignoreCase = true)) {
            Environment.getExternalStorageDirectory().absolutePath
        } else {
            "/storage/$volumeId"
        }
        return File(basePath, relativePath).takeIf { it.isFile && it.canRead() }
    }

    private fun listTopLevelZipFolders(uri: Uri, label: String): List<String> {
        readTopLevelZipFoldersFromCentralDirectory(uri)?.let { return it }
        return readTopLevelZipFoldersFromStream(uri, label)
    }

    private fun readTopLevelZipFoldersFromCentralDirectory(uri: Uri): List<String>? {
        val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
            ?: return null
        return pfd.use { descriptor ->
            runCatching {
                FileInputStream(descriptor.fileDescriptor).use { fis ->
                    readTopLevelZipFoldersFromChannel(fis.channel)
                }
            }.getOrNull()
        }
    }

    private fun readTopLevelZipFoldersFromChannel(channel: FileChannel): List<String>? {
        val fileSize = channel.size()
        if (fileSize < 22L) return null
        val tailLength = minOf(fileSize, 65557L).toInt()
        val tailStart = fileSize - tailLength
        val tailBytes = readChannelFully(channel, tailStart, tailLength)
        if (tailBytes.size < 22) return null
        val tail = ByteBuffer.wrap(tailBytes).order(ByteOrder.LITTLE_ENDIAN)

        var eocdIdx = -1
        for (i in (tailBytes.size - 22) downTo 0) {
            if (tail.getInt(i) == 0x06054b50) {
                val commentLen = tail.getShort(i + 20).toInt() and 0xFFFF
                if (i + 22 + commentLen == tailBytes.size) {
                    eocdIdx = i
                    break
                }
            }
        }
        if (eocdIdx < 0) return null

        var cdSize = tail.getInt(eocdIdx + 12).toLong() and 0xFFFFFFFFL
        var cdOffset = tail.getInt(eocdIdx + 16).toLong() and 0xFFFFFFFFL
        val eocdFilePos = tailStart + eocdIdx
        if ((cdOffset == 0xFFFFFFFFL || cdSize == 0xFFFFFFFFL) && eocdFilePos >= 20L) {
            val locatorBytes = readChannelFully(channel, eocdFilePos - 20L, 20)
            if (locatorBytes.size == 20) {
                val locator = ByteBuffer.wrap(locatorBytes).order(ByteOrder.LITTLE_ENDIAN)
                if (locator.getInt(0) == 0x07064b50) {
                    val zip64EocdOffset = locator.getLong(8)
                    if (zip64EocdOffset in 0L..(fileSize - 56L)) {
                        val z64Bytes = readChannelFully(channel, zip64EocdOffset, 56)
                        if (z64Bytes.size == 56) {
                            val z64 = ByteBuffer.wrap(z64Bytes).order(ByteOrder.LITTLE_ENDIAN)
                            if (z64.getInt(0) == 0x06064b50) {
                                cdSize = z64.getLong(40)
                                cdOffset = z64.getLong(48)
                            }
                        }
                    }
                }
            }
        }

        if (cdSize <= 0L || cdSize > 64L * 1024L * 1024L || cdOffset < 0L || cdOffset + cdSize > fileSize) {
            return null
        }
        val cdBytes = readChannelFully(channel, cdOffset, cdSize.toInt())
        val cd = ByteBuffer.wrap(cdBytes).order(ByteOrder.LITTLE_ENDIAN)
        val folders = LinkedHashSet<String>()
        var pos = 0
        while (pos + 46 <= cdBytes.size) {
            checkBuildCancellation()
            if (cd.getInt(pos) != 0x02014b50) break
            val nameLen = cd.getShort(pos + 28).toInt() and 0xFFFF
            val extraLen = cd.getShort(pos + 30).toInt() and 0xFFFF
            val commentLen = cd.getShort(pos + 32).toInt() and 0xFFFF
            val nameStart = pos + 46
            if (nameStart + nameLen > cdBytes.size) break
            val entryName = String(cdBytes, nameStart, nameLen, StandardCharsets.UTF_8)
            extractTopLevelZipFolderName(entryName)?.let { folders.add(it) }
            pos = nameStart + nameLen + extraLen + commentLen
        }
        return folders.toList()
    }

    private fun readTopLevelZipFoldersFromStream(uri: Uri, label: String): List<String> {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException(stomoTr("Não foi possível abrir o ZIP de $label.", "Could not open ZIP for $label.", "No se pudo abrir el ZIP de $label."))
        val folders = LinkedHashSet<String>()
        input.use { source ->
            ZipInputStream(source).use { zis ->
                while (true) {
                    checkBuildCancellation()
                    val entry = zis.nextEntry ?: break
                    extractTopLevelZipFolderName(entry.name)?.let { folders.add(it) }
                    zis.closeEntry()
                }
            }
        }
        return folders.toList()
    }

    private fun extractTopLevelZipFolderName(entryName: String): String? {
        var normalized = entryName.replace('\\', '/')
        while (normalized.startsWith("./")) {
            normalized = normalized.removePrefix("./")
        }
        normalized = normalized.trimStart('/')
        val slashIndex = normalized.indexOf('/')
        if (slashIndex <= 0) return null
        val topFolder = normalized.substring(0, slashIndex)
        if (topFolder == "." || topFolder == ".." || topFolder == "__MACOSX") return null
        return topFolder
    }

    private fun readChannelFully(channel: FileChannel, filePos: Long, length: Int): ByteArray {
        val out = ByteArray(length)
        val buffer = ByteBuffer.wrap(out)
        var offset = filePos
        while (buffer.hasRemaining()) {
            checkBuildCancellation()
            val read = channel.read(buffer, offset)
            if (read <= 0) break
            offset += read
        }
        return if (buffer.hasRemaining()) out.copyOf(buffer.position()) else out
    }

    private fun listDirectSubfolderNames(treeUri: Uri, label: String): List<String> {
        resolveTreeUriToLocalDir(treeUri)?.let { localDir ->
            return localDir.listFiles()
                .orEmpty()
                .filter { it.isDirectory }
                .map { it.name }
        }
        val rootDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, rootDocumentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        val cursor = context.contentResolver.query(childrenUri, projection, null, null, null)
            ?: throw IllegalStateException("Não foi possível listar a pasta selecionada de $label.")
        val folders = mutableListOf<String>()
        cursor.use {
            while (it.moveToNext()) {
                checkBuildCancellation()
                val name = it.getString(0) ?: continue
                val mimeType = it.getString(1) ?: continue
                if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                    folders.add(name)
                }
            }
        }
        return folders
    }

    private fun copyStockFolderToBuildDirs(
        treeUri: Uri,
        outputDir: File,
        superDir: File,
        extractedImagesDir: File,
        onLog: (String) -> Unit
    ) {
        resolveTreeUriToLocalDir(treeUri)?.let { localDir ->
            copyLocalStockFolderToBuildDirs(localDir, outputDir, superDir, extractedImagesDir, onLog)
            return
        }
        val rootDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
        val usePreExtracted = treeHasAllTargetPartitionImages(treeUri, rootDocumentId)
        if (usePreExtracted) {
            onLog(stomoTr("[INFO] Pasta Stock já contém as 4 imagens .img; copiando imagens e pulando super/sparsechunks...", "[INFO] Stock folder already contains all 4 .img images; copying images and skipping super/sparsechunks...", "[INFO] La carpeta Stock ya contiene las 4 imágenes .img; copiando imágenes y omitiendo super/sparsechunks..."))
        } else {
            onLog(stomoTr("[INFO] Copiando os arquivos da pasta Stock selecionada...", "[INFO] Copying files from selected Stock folder...", "[INFO] Copiando archivos de la carpeta Stock seleccionada..."))
        }
        copyStockFolderContents(
            treeUri = treeUri,
            parentDocumentId = rootDocumentId,
            relativeParent = "",
            outputDir = outputDir,
            superDir = superDir,
            extractedImagesDir = extractedImagesDir,
            usePreExtractedImages = usePreExtracted
        )
    }

    private fun copyLocalStockFolderToBuildDirs(
        sourceRoot: File,
        outputDir: File,
        superDir: File,
        extractedImagesDir: File,
        onLog: (String) -> Unit
    ) {
        val required = setOf("product_a", "system_a", "system_ext_a", "vendor_a")
        val foundPartitions = mutableSetOf<String>()
        sourceRoot.walkTopDown().forEach { file ->
            checkBuildCancellation()
            if (file.isFile) {
                resolvePreExtractedPartitionName(file.name)?.let { foundPartitions.add(it) }
            }
        }
        val usePreExtracted = foundPartitions.containsAll(required)
        if (usePreExtracted) {
            onLog(stomoTr("[INFO] Pasta local da Stock já contém as 4 imagens .img; cópia direta sem SAF e pulando super/sparsechunks...", "[INFO] Local Stock folder already contains all 4 .img images; direct copy skipping super/sparsechunks...", "[INFO] La carpeta local de Stock ya contiene las 4 imágenes .img; copia directa omitiendo super/sparsechunks..."))
        } else {
            onLog(stomoTr("[INFO] Copiando arquivos da pasta local da Stock (acesso direto)...", "[INFO] Copying files from local Stock folder (direct access)...", "[INFO] Copiando archivos de la carpeta local de Stock (acceso directo)..."))
        }

        val outputPrefix = outputDir.canonicalPath + File.separator
        val superPrefix = superDir.canonicalPath + File.separator
        sourceRoot.walkTopDown().forEach { entry ->
            checkBuildCancellation()
            if (entry == sourceRoot) return@forEach
            val relativePath = entry.relativeTo(sourceRoot).path
            val isSuperInput = entry.name.startsWith("super")
            if (entry.isDirectory) {
                if (!isSuperInput) {
                    val destDir = File(outputDir, relativePath)
                    if (!destDir.canonicalPath.startsWith(outputPrefix)) {
                        throw SecurityException("Caminho inválido na pasta Stock: $relativePath")
                    }
                    if (!destDir.isDirectory && !destDir.mkdirs()) {
                        throw IllegalStateException("Não foi possível criar ${destDir.absolutePath}.")
                    }
                }
                return@forEach
            }
            if (usePreExtracted && isSuperInput) return@forEach
            val preExtractedPartition = if (usePreExtracted) {
                resolvePreExtractedPartitionName(entry.name)
            } else {
                null
            }
            val destination = if (preExtractedPartition != null) {
                File(extractedImagesDir, "$preExtractedPartition.img")
            } else if (isSuperInput) {
                File(superDir, relativePath).also { candidate ->
                    if (!candidate.canonicalPath.startsWith(superPrefix)) {
                        throw SecurityException("Caminho inválido na pasta Stock: $relativePath")
                    }
                }
            } else {
                File(outputDir, relativePath).also { candidate ->
                    if (!candidate.canonicalPath.startsWith(outputPrefix)) {
                        throw SecurityException("Caminho inválido na pasta Stock: $relativePath")
                    }
                }
            }
            destination.parentFile?.let { parent ->
                if (!parent.isDirectory && !parent.mkdirs()) {
                    throw IllegalStateException("Não foi possível criar ${parent.absolutePath}.")
                }
            }
            FileInputStream(entry).use { input ->
                FileOutputStream(destination).use { output ->
                    copyWithCancellation(input, output)
                }
            }
        }
    }

    private fun copyStockFolderContents(
        treeUri: Uri,
        parentDocumentId: String,
        relativeParent: String,
        outputDir: File,
        superDir: File,
        extractedImagesDir: File,
        usePreExtractedImages: Boolean
    ) {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocumentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        val cursor = context.contentResolver.query(childrenUri, projection, null, null, null)
            ?: throw IllegalStateException("Não foi possível listar a pasta Stock selecionada.")
        cursor.use {
            while (it.moveToNext()) {
                checkBuildCancellation()
                val documentId = it.getString(0)
                    ?: throw IllegalStateException("A pasta Stock contém um item sem identificador.")
                val name = it.getString(1)
                    ?: throw IllegalStateException("A pasta Stock contém um item sem nome.")
                val mimeType = it.getString(2)
                    ?: throw IllegalStateException("Não foi possível identificar o tipo de $name.")
                val relativePath = if (relativeParent.isEmpty()) name else "$relativeParent/$name"
                val isDirectory = mimeType == DocumentsContract.Document.MIME_TYPE_DIR
                val isSuperInput = name.startsWith("super")

                if (isDirectory) {
                    val destination = File(outputDir, relativePath)
                    val outputPrefix = outputDir.canonicalPath + File.separator
                    if (!destination.canonicalPath.startsWith(outputPrefix)) {
                        throw SecurityException("Caminho inválido na pasta Stock: $relativePath")
                    }
                    if (!isSuperInput && !destination.isDirectory && !destination.mkdirs()) {
                        throw IllegalStateException("Não foi possível criar ${destination.absolutePath}.")
                    }
                    copyStockFolderContents(
                        treeUri = treeUri,
                        parentDocumentId = documentId,
                        relativeParent = relativePath,
                        outputDir = outputDir,
                        superDir = superDir,
                        extractedImagesDir = extractedImagesDir,
                        usePreExtractedImages = usePreExtractedImages
                    )
                } else {
                    if (usePreExtractedImages && isSuperInput) {
                        continue
                    }
                    val preExtractedPartition = if (usePreExtractedImages) {
                        resolvePreExtractedPartitionName(name)
                    } else {
                        null
                    }
                    val destination = if (preExtractedPartition != null) {
                        File(extractedImagesDir, "$preExtractedPartition.img")
                    } else {
                        val destinationRoot = if (isSuperInput) superDir else outputDir
                        val candidate = File(destinationRoot, relativePath)
                        val rootPrefix = destinationRoot.canonicalPath + File.separator
                        if (!candidate.canonicalPath.startsWith(rootPrefix)) {
                            throw SecurityException("Caminho inválido na pasta Stock: $relativePath")
                        }
                        candidate
                    }
                    destination.parentFile?.let { parent ->
                        if (!parent.isDirectory && !parent.mkdirs()) {
                            throw IllegalStateException("Não foi possível criar ${parent.absolutePath}.")
                        }
                    }
                    val documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
                    val input = context.contentResolver.openInputStream(documentUri)
                        ?: throw IllegalStateException("Não foi possível abrir $relativePath.")
                    input.use { source ->
                        FileOutputStream(destination).use { target ->
                            copyWithCancellation(source, target)
                        }
                    }
                }
            }
        }
    }

    private fun copyTreeContentsToDir(
        treeUri: Uri,
        parentDocumentId: String,
        relativeParent: String,
        destinationRoot: File,
        label: String
    ) {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocumentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        val cursor = context.contentResolver.query(childrenUri, projection, null, null, null)
            ?: throw IllegalStateException("Não foi possível listar a pasta selecionada de $label.")
        val rootPrefix = destinationRoot.canonicalPath + File.separator
        cursor.use {
            while (it.moveToNext()) {
                checkBuildCancellation()
                val documentId = it.getString(0)
                    ?: throw IllegalStateException("A pasta de $label contém um item sem identificador.")
                val name = it.getString(1)
                    ?: throw IllegalStateException("A pasta de $label contém um item sem nome.")
                val mimeType = it.getString(2)
                    ?: throw IllegalStateException("Não foi possível identificar o tipo de $name em $label.")
                val relativePath = if (relativeParent.isEmpty()) name else "$relativeParent/$name"
                val destination = File(destinationRoot, relativePath)
                if (!destination.canonicalPath.startsWith(rootPrefix)) {
                    throw SecurityException("Caminho inválido na pasta de $label: $relativePath")
                }
                if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                    if (!destination.isDirectory && !destination.mkdirs()) {
                        throw IllegalStateException("Não foi possível criar ${destination.absolutePath}.")
                    }
                    copyTreeContentsToDir(treeUri, documentId, relativePath, destinationRoot, label)
                } else {
                    destination.parentFile?.let { parent ->
                        if (!parent.isDirectory && !parent.mkdirs()) {
                            throw IllegalStateException("Não foi possível criar ${parent.absolutePath}.")
                        }
                    }
                    val documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
                    val input = context.contentResolver.openInputStream(documentUri)
                        ?: throw IllegalStateException("Não foi possível abrir $relativePath em $label.")
                    input.use { source ->
                        FileOutputStream(destination).use { target ->
                            copyWithCancellation(source, target)
                        }
                    }
                }
            }
        }
    }

    private fun copySelectedSafBaseToStage(
        treeUri: Uri,
        baseVersion: String?,
        stageDir: File
    ) {
        val rootDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, rootDocumentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        val cursor = context.contentResolver.query(childrenUri, projection, null, null, null)
            ?: throw IllegalStateException("Não foi possível listar a pasta selecionada de Stomo Base.")
        val rootPrefix = stageDir.canonicalPath + File.separator
        var selectedVersionDocId: String? = null
        cursor.use {
            while (it.moveToNext()) {
                checkBuildCancellation()
                val documentId = it.getString(0) ?: continue
                val name = it.getString(1) ?: continue
                val mimeType = it.getString(2) ?: continue
                val isDir = mimeType == DocumentsContract.Document.MIME_TYPE_DIR
                if (isDir && name.matches(Regex("android_\\d+"))) {
                    if (name == baseVersion) {
                        selectedVersionDocId = documentId
                    }
                    continue
                }
                val destination = File(stageDir, name)
                if (!destination.canonicalPath.startsWith(rootPrefix)) {
                    throw SecurityException("Caminho inválido na pasta de Stomo Base: $name")
                }
                if (isDir) {
                    if (!destination.isDirectory && !destination.mkdirs()) {
                        throw IllegalStateException("Não foi possível criar ${destination.absolutePath}.")
                    }
                    copyTreeContentsToDir(treeUri, documentId, name, stageDir, "Stomo Base")
                } else {
                    val documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
                    val input = context.contentResolver.openInputStream(documentUri)
                        ?: throw IllegalStateException("Não foi possível abrir $name em Stomo Base.")
                    input.use { source ->
                        FileOutputStream(destination).use { target ->
                            copyWithCancellation(source, target)
                        }
                    }
                }
            }
        }
        if (baseVersion != null) {
            val docId = selectedVersionDocId
                ?: throw IllegalArgumentException("Versão selecionada não encontrada em Stomo Base: $baseVersion")
            copyTreeContentsToDir(treeUri, docId, "", stageDir, "Stomo Base/$baseVersion")
        }
    }

    private fun copySelectedSafDeviceToStage(
        treeUri: Uri,
        deviceVariant: String,
        stageDir: File
    ) {
        val rootDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, rootDocumentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        val cursor = context.contentResolver.query(childrenUri, projection, null, null, null)
            ?: throw IllegalStateException("Não foi possível listar a pasta selecionada de Stomo Devices.")
        var targetDocId: String? = null
        cursor.use {
            while (it.moveToNext()) {
                checkBuildCancellation()
                val documentId = it.getString(0) ?: continue
                val name = it.getString(1) ?: continue
                val mimeType = it.getString(2) ?: continue
                if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR && name == deviceVariant) {
                    targetDocId = documentId
                    break
                }
            }
        }
        val docId = targetDocId
            ?: throw IllegalArgumentException("Variante selecionada não encontrada em Stomo Devices: $deviceVariant")
        copyTreeContentsToDir(treeUri, docId, "", stageDir, "Stomo Devices/$deviceVariant")
    }

    private fun normalizeAddonTreePermissions(targetDir: File) {
        if (!targetDir.exists()) return
        val stack = ArrayDeque<File>()
        stack.addLast(targetDir)
        while (stack.isNotEmpty()) {
            checkBuildCancellation()
            val current = stack.removeLast()
            val st = runCatching { Os.lstat(current.absolutePath) }.getOrNull() ?: continue
            if (OsConstants.S_ISLNK(st.st_mode)) continue
            if (OsConstants.S_ISDIR(st.st_mode)) {
                runCatching { Os.chmod(current.absolutePath, 0x1ED) }
                current.listFiles().orEmpty().forEach { child -> stack.addLast(child) }
            } else if (OsConstants.S_ISREG(st.st_mode)) {
                val relativePath = "/" + current.relativeTo(targetDir).path.replace(File.separatorChar, '/')
                val lowerName = current.name.lowercase(Locale.US)
                val isInAppLibDir =
                    (relativePath.contains("/app/") || relativePath.contains("/priv-app/")) &&
                        relativePath.contains("/lib/")
                val isStomoNativeSo = isInAppLibDir && lowerName in STOMO_EXECUTABLE_SO_NAMES
                val isAppNativeExecutable =
                    isInAppLibDir &&
                        lowerName.endsWith(".so") &&
                        (st.st_mode and 0x49) != 0
                val isExecutable =
                    relativePath.contains("/bin/") ||
                        relativePath.contains("/sbin/") ||
                        relativePath.contains("/xbin/") ||
                        relativePath.contains("/etc/init.d/") ||
                        relativePath.endsWith(".sh", ignoreCase = true) ||
                        isStomoNativeSo ||
                        isAppNativeExecutable
                val mode = if (isExecutable) 0x1ED else 0x1A4
                runCatching { Os.chmod(current.absolutePath, mode) }
            }
        }
    }

    private fun mergeNormalizedStageIntoExtracted(stageDir: File, onLog: (String) -> Unit) {
        if (!stageDir.isDirectory || stageDir.listFiles().orEmpty().isEmpty()) return
        normalizeAddonTreePermissions(stageDir)
        copyAddonSource(stageDir, extractedDir, includeFolderName = false, onLog = onLog)
    }

    private fun copySelectedBaseAddons(
        stomoBaseUri: Uri?,
        baseVersion: String?,
        onLog: (String) -> Unit
    ) {
        if (stomoBaseUri == null) {
            onLog(stomoTr("[INFO] Stomo Base não foi selecionado.", "[INFO] Stomo Base was not selected.", "[INFO] Stomo Base no fue seleccionado."))
            return
        }
        if (DocumentsContract.isTreeUri(stomoBaseUri)) {
            throw tamperedPackageError("Stomo Base")
        }
        if (baseVersion.isNullOrBlank()) {
            throw IllegalArgumentException(
                stomoTr(
                    "É obrigatório escolher uma versão do Android para o pacote Stomo Base.",
                    "Choosing an Android version is mandatory for the Stomo Base package.",
                    "Es obligatorio elegir una versión de Android para el paquete Stomo Base."
                )
            )
        }

        val excludedVersions = verifyEncryptedAddonUri(stomoBaseUri, "Stomo Base", onLog)
            .filter { it.matches(Regex("android_\\d+")) && it != baseVersion }
        val excludeArgs = excludedVersions.flatMap { version ->
            listOf("-x!$version", "-x!$version/*", "-x!./$version/*")
        }
        extractZipFromUri(
            uri = stomoBaseUri,
            destination = baseAddonDir,
            label = "Stomo Base",
            onLog = onLog,
            extraSevenZipArgs = excludeArgs,
            requireEncryptedKey = true
        )
        normalizeAddonTreePermissions(baseAddonDir)
        onLog(stomoTr("Copiando arquivos comuns de Stomo Base...", "Copying common Stomo Base files...", "Copiando archivos comunes de Stomo Base..."))
        baseAddonDir.listFiles().orEmpty()
            .filterNot { it.isDirectory && it.name.matches(Regex("android_\\d+")) }
            .forEach { copyAddonSource(it, extractedDir, includeFolderName = true, onLog = onLog) }
        val versionDir = selectedAddonDir(baseAddonDir, baseVersion)
        onLog(stomoTr("Copiando arquivos específicos de $baseVersion...", "Copying files specific to $baseVersion...", "Copiando archivos específicos de $baseVersion..."))
        copyAddonSource(versionDir, extractedDir, includeFolderName = false, onLog = onLog)
    }

    private fun copySelectedDeviceAddons(
        stomoDevicesUri: Uri?,
        onLog: (String) -> Unit
    ) {
        if (stomoDevicesUri == null) {
            onLog(stomoTr("[INFO] Nenhum pacote Stomo Devices foi selecionado.", "[INFO] No Stomo Devices package was selected.", "[INFO] No se seleccionó ningún paquete de Stomo Devices."))
            return
        }
        if (DocumentsContract.isTreeUri(stomoDevicesUri)) {
            throw tamperedPackageError("Stomo Devices")
        }

        extractZipFromUri(
            uri = stomoDevicesUri,
            destination = devicesAddonDir,
            label = "Stomo Devices",
            onLog = onLog,
            requireEncryptedKey = true
        )
        val partitionNames = listOf("product", "vendor", "system_ext", "system")
        val directMatches = partitionNames.filter { File(devicesAddonDir, it).isDirectory }
        val contentRoot = if (directMatches.isNotEmpty()) {
            devicesAddonDir
        } else {
            val subDirs = devicesAddonDir.listFiles().orEmpty().filter { it.isDirectory }
            if (subDirs.size == 1 && partitionNames.any { File(subDirs.first(), it).isDirectory }) {
                subDirs.first()
            } else {
                devicesAddonDir
            }
        }
        val matchedPartitions = partitionNames.filter { File(contentRoot, it).isDirectory }
        if (matchedPartitions.isEmpty()) {
            onLog(
                stomoTr(
                    "[AVISO] Nenhuma pasta de partição (product, vendor, system_ext, system) encontrada em Stomo Devices.",
                    "[WARN] No partition folders (product, vendor, system_ext, system) found in Stomo Devices.",
                    "[AVISO] No se encontraron carpetas de partición (product, vendor, system_ext, system) en Stomo Devices."
                )
            )
            return
        }
        normalizeAddonTreePermissions(contentRoot)
        matchedPartitions.forEach { partition ->
            copyAddonSource(File(contentRoot, partition), extractedDir, includeFolderName = true, onLog = onLog)
        }
        onLog(
            stomoTr(
                "[OK] Stomo Devices aplicado nas partições: ${matchedPartitions.joinToString(", ")}.",
                "[OK] Stomo Devices applied to partitions: ${matchedPartitions.joinToString(", ")}.",
                "[OK] Stomo Devices aplicado en las particiones: ${matchedPartitions.joinToString(", ")}."
            )
        )
    }

    private fun copyAddonSource(
        source: File,
        destination: File,
        includeFolderName: Boolean,
        onLog: (String) -> Unit
    ) {
        val sourcePath = shellQuote(source.absolutePath)
        val destinationPath = shellQuote(destination.absolutePath)
        val copyCommand = if (source.isDirectory && !includeFolderName) {
            "cp -a $sourcePath/. $destinationPath/."
        } else {
            "cp -a $sourcePath $destinationPath/"
        }
        runToolProcess(
            listOf(
                "/system/bin/sh",
                "-c",
                "umask 022 && mkdir -p $destinationPath && $copyCommand"
            ),
            emptyMap(),
            onLog
        )
    }

    private fun isSystemAsRoot(partitionName: String, partitionDir: File): Boolean {
        if (partitionName != "system") return false
        val nestedSystem = File(partitionDir, "system")
        return nestedSystem.isDirectory && (
            File(nestedSystem, "build.prop").isFile ||
                File(nestedSystem, "bin/init").exists() ||
                File(partitionDir, "init").exists()
            )
    }

    private fun compilePartitionImages(
        partitionTypes: Map<String, PartitionSourceInfo>,
        options: BuildOptions,
        firmwareDir: File,
        fileContexts: File?,
        rawOnlyForSuper: Boolean = false,
        onLog: (String) -> Unit
    ): Map<String, Long> {
        val imageSizes = linkedMapOf<String, Long>()
        for ((partition, source) in partitionTypes) {
            checkBuildCancellation()
            val fsType = resolveOutputFilesystem(source.fsType, options.outputFilesystem)
            val partitionName = partition.removeSuffix("_a")
            val partitionDir = File(extractedDir, partitionName)
            val rawImage = File(imageWorkDir, if (rawOnlyForSuper) "$partition.img" else "$partitionName.img")
            val imageName = "$partitionName.img"
            val outputImage = File(firmwareDir, imageName)
            rawImage.delete()
            outputImage.delete()
            if (outputImage.exists()) {
                throw IllegalStateException("Não foi possível remover a imagem anterior ${outputImage.name}.")
            }

            if (!options.shouldRebuildImage(partition)) {
                onLog(
                    if (rawOnlyForSuper) {
                        stomoTr(
                            "[INFO] $partition mantida intacta da Stock ROM dentro da partição super.",
                            "[INFO] $partition kept untouched from Stock ROM inside super partition.",
                            "[INFO] $partition mantenida intacta de la Stock ROM dentro de super."
                        )
                    } else {
                        stomoTr(
                            "[INFO] ${outputImage.name} omitida do ZIP conforme a seleção.",
                            "[INFO] ${outputImage.name} omitted from ZIP per selection.",
                            "[INFO] ${outputImage.name} omitida del ZIP según la selección."
                        )
                    }
                )
                if (partition != "product_a") {
                    deleteWorkspacePath(partitionDir, onLog)
                }
                continue
            }

            val filesystemName = when (fsType) {
                FsType.EROFS -> "erofs"
                FsType.EXT4 -> "ext4"
                FsType.F2FS -> "f2fs"
                FsType.UNKNOWN -> throw IllegalStateException(
                    stomoTr("Filesystem desconhecido ao compilar $partition.", "Unknown filesystem when building $partition.", "Sistema de archivos desconocido al compilar $partition.")
                )
            }
            if (fsType == FsType.EROFS && fileContexts == null) {
                throw IllegalStateException(stomoTr("Arquivo de contextos SELinux ausente para $partition.", "Missing SELinux file_contexts for $partition.", "Falta el archivo de contextos SELinux para $partition."))
            }
            val isSar = isSystemAsRoot(partitionName, partitionDir)
            val mountPointArg = if (isSar) "/" else partitionName
            val sourceMetadataDir = File(extractedDir, "$partitionName.romtool-metadata")
            val sourceFsConfig = File(sourceMetadataDir, "${partition}_fs_config")
            val packArguments = mutableListOf(
                "pack",
                partitionDir.absolutePath,
                filesystemName,
                rawImage.absolutePath,
                "--raw",
                "--mountpoint",
                mountPointArg,
                "--source-name",
                partition
            )
            onLog(stomoTr("[FS] $partition: origem ${source.fsType}; saída $fsType; mountpoint=$mountPointArg.", "[FS] $partition: source ${source.fsType}; output $fsType; mountpoint=$mountPointArg.", "[FS] $partition: origen ${source.fsType}; salida $fsType; mountpoint=$mountPointArg."))
            if (sourceFsConfig.isFile) {
                packArguments += listOf("--fsconfig", sourceFsConfig.absolutePath)
                onLog(stomoTr("[METADADOS] Preservando e mesclando ${sourceFsConfig.name} (capabilities + uid/gid/mode).", "[METADATA] Preserving and merging ${sourceFsConfig.name} (capabilities + uid/gid/mode).", "[METADATOS] Preservando y fusionando ${sourceFsConfig.name} (capabilities + uid/gid/mode)."))
            }
            if (options.imageSizeMode == ImageSizeMode.ORIGINAL &&
                (fsType == FsType.EXT4 || fsType == FsType.F2FS)
            ) {
                packArguments += listOf("--size", source.imageSizeBytes.toString())
            }
            if (fsType == FsType.EXT4) {
                packArguments += if (options.ext4ReadOnly) "--ro" else "--rw"
                if (options.ext4Shrink && options.imageSizeMode == ImageSizeMode.AUTOMATIC) {
                    packArguments += "--shrink"
                }
            }
            if (fsType == FsType.EROFS) {
                packArguments += listOf(
                    "--comp",
                    options.erofsCompression.romtoolValue,
                    "--level",
                    options.erofsLevel.toString()
                )
                source.erofsUuid?.let { packArguments += listOf("--uuid", it) }
            }
            fileContexts?.let { packArguments += listOf("--contexts", it.absolutePath) }
            runRomTool(packArguments, onLog)

            if (!rawImage.isFile || rawImage.length() == 0L || rawImage.length() % 4096L != 0L) {
                throw IllegalStateException(stomoTr("A imagem raw recompilada de $partition tem tamanho inválido.", "Rebuilt raw image for $partition has invalid size.", "La imagen raw recompilada de $partition tiene un tamaño inválido."))
            }
            if (FilesystemDetector.detect(rawImage) != fsType) {
                throw IllegalStateException(stomoTr("A validação do filesystem recompilado de $partition falhou.", "Filesystem validation failed for rebuilt $partition.", "Falló la validación del sistema de archivos recompilado de $partition."))
            }
            val rawLength = rawImage.length()
            if (rawOnlyForSuper) {
                imageSizes[partitionName] = rawLength
                onLog(
                    stomoTr(
                        "[OK] ${rawImage.name} preparada como raw ($rawLength bytes) para empacotamento na super.",
                        "[OK] ${rawImage.name} prepared as raw ($rawLength bytes) for full super assembly.",
                        "[OK] ${rawImage.name} preparada como raw ($rawLength bytes) para empaquetado en super."
                    )
                )
            } else {
                if (options.imageContainerFormat == ImageContainerFormat.SPARSE) {
                    runToolProcess(
                        listOf(img2simgBin, rawImage.absolutePath, outputImage.absolutePath),
                        emptyMap(),
                        onLog
                    )
                    if (!outputImage.isFile || outputImage.length() == 0L) {
                        throw IllegalStateException(stomoTr("A imagem sparse recompilada de $partition não foi gerada.", "Rebuilt sparse image for $partition was not generated.", "No se generó la imagen sparse recompilada de $partition."))
                    }
                    if (!isAndroidSparseImage(outputImage)) {
                        throw IllegalStateException(stomoTr("${outputImage.name} não contém um cabeçalho Android sparse válido.", "${outputImage.name} does not contain a valid Android sparse header.", "${outputImage.name} no contiene una cabecera Android sparse válida."))
                    }
                } else {
                    runToolProcess(
                        listOf(
                            File(romToolDir, "mv").absolutePath,
                            "-f",
                            rawImage.absolutePath,
                            outputImage.absolutePath
                        ),
                        emptyMap(),
                        onLog
                    )
                    if (!outputImage.isFile || outputImage.length() != rawLength) {
                        throw IllegalStateException(stomoTr("A imagem raw recompilada de $partition não foi movida corretamente.", "Rebuilt raw image for $partition was not moved properly.", "La imagen raw recompilada de $partition no se movió correctamente."))
                    }
                }
                imageSizes[partitionName] = rawLength
                val formatLabel = if (options.imageContainerFormat == ImageContainerFormat.SPARSE) "sparse" else "raw"
                onLog(stomoTr("[OK] ${outputImage.name} gerada como $formatLabel (${outputImage.length()} bytes).", "[OK] ${outputImage.name} built as $formatLabel (${outputImage.length()} bytes).", "[OK] ${outputImage.name} generada como $formatLabel (${outputImage.length()} bytes)."))
                if (rawImage.exists()) {
                    deleteWorkspacePath(rawImage, onLog)
                }
            }
            // product/etc/build.prop is read after all images are rebuilt to name the final ZIP.
            if (partition != "product_a") {
                deleteWorkspacePath(partitionDir, onLog)
            }
        }
        return imageSizes
    }

    private fun rebuildFullSuperSparseChunks(
        layout: SuperPartitionLayout,
        firmwareDir: File,
        onLog: (String) -> Unit
    ): List<String> {
        checkBuildCancellation()
        firmwareDir.listFiles().orEmpty()
            .filter { it.isFile && (it.name == "super.img" || it.name.startsWith("super.img_sparsechunk")) }
            .forEach { it.delete() }

        val partitionImages = linkedMapOf<String, File>()
        val rebuiltNames = mutableListOf<String>()
        val preservedNames = mutableListOf<String>()
        for (part in layout.partitions) {
            val rebuiltCandidate = File(imageWorkDir, "${part.name}.img")
            val primaryCandidate = File(superWorkDir, "${part.name}.img")
            val slotBCandidate = File(superSlotBDir, "${part.name}.img")
            when {
                rebuiltCandidate.isFile && rebuiltCandidate.length() > 0L -> {
                    partitionImages[part.name] = rebuiltCandidate
                    rebuiltNames += part.name
                }
                primaryCandidate.isFile && primaryCandidate.length() > 0L -> {
                    partitionImages[part.name] = primaryCandidate
                    preservedNames += part.name
                }
                slotBCandidate.isFile && slotBCandidate.length() > 0L -> {
                    partitionImages[part.name] = slotBCandidate
                    preservedNames += part.name
                }
            }
        }

        onLog(
            stomoTr(
                "[SUPER] Montando ${layout.superPartitionName} com tamanho original exato (${layout.superPartitionSizeBytes} bytes): ${rebuiltNames.size} modificada(s) [${rebuiltNames.joinToString(", ")}] + ${preservedNames.size} preservada(s) [${preservedNames.joinToString(", ")}].",
                "[SUPER] Assembling ${layout.superPartitionName} with exact original size (${layout.superPartitionSizeBytes} bytes): ${rebuiltNames.size} rebuilt [${rebuiltNames.joinToString(", ")}] + ${preservedNames.size} preserved [${preservedNames.joinToString(", ")}].",
                "[SUPER] Ensamblando ${layout.superPartitionName} con tamaño original exacto (${layout.superPartitionSizeBytes} bytes): ${rebuiltNames.size} modificada(s) [${rebuiltNames.joinToString(", ")}] + ${preservedNames.size} preservada(s) [${preservedNames.joinToString(", ")}]."
            )
        )

        val rebuiltSuperSparse = File(imageWorkDir, "super_rebuilt.img")
        if (rebuiltSuperSparse.exists()) rebuiltSuperSparse.delete()

        val lpmakeArgs = SuperPartitionMetadata.buildLpmakeArguments(
            layout = layout,
            partitionImages = partitionImages,
            sparseOutput = true,
            outputFile = rebuiltSuperSparse
        )
        runToolProcess(listOf(lpmakeBin) + lpmakeArgs, emptyMap(), onLog)

        if (!rebuiltSuperSparse.isFile || rebuiltSuperSparse.length() == 0L || !isAndroidSparseImage(rebuiltSuperSparse)) {
            throw IllegalStateException(
                stomoTr(
                    "Falha ao recompilar super.img sparse com lpmake.",
                    "Failed to rebuild sparse super.img with lpmake.",
                    "Error al recompilar super.img sparse con lpmake."
                )
            )
        }
        onLog(
            stomoTr(
                "[OK] super_rebuilt.img sparse montada (${rebuiltSuperSparse.length() / (1024 * 1024)} MB). Liberando imagens temporárias antes do fatiamento...",
                "[OK] Sparse super_rebuilt.img built (${rebuiltSuperSparse.length() / (1024 * 1024)} MB). Freeing temporary images before splitting...",
                "[OK] super_rebuilt.img sparse ensamblada (${rebuiltSuperSparse.length() / (1024 * 1024)} MB). Liberando imágenes temporales antes de dividir..."
            )
        )

        // Libera espaço antes de gravar os sparsechunks finais
        deleteWorkspacePath(superWorkDir, onLog)
        deleteWorkspacePath(superSlotBDir, onLog)
        imageWorkDir.listFiles().orEmpty()
            .filter { it.isFile && it.canonicalPath != rebuiltSuperSparse.canonicalPath }
            .forEach { deleteWorkspacePath(it, onLog) }

        onLog(
            stomoTr(
                "[SUPER] Dividindo super em super.img_sparsechunk.0..N (<= 256 MB) para gravação direta em fastboot...",
                "[SUPER] Splitting super into super.img_sparsechunk.0..N (<= 256 MB) for direct bootloader fastboot flashing...",
                "[SUPER] Dividiendo super en super.img_sparsechunk.0..N (<= 256 MB) para flasheo directo en fastboot..."
            )
        )
        val sparseChunkFiles = SparseImageSplitter.splitToSparseChunks(
            sparseInput = rebuiltSuperSparse,
            outputDir = firmwareDir,
            filePrefix = "super.img_sparsechunk",
            maxChunkBytes = SparseImageSplitter.DEFAULT_MOTOROLA_SPARSE_CHUNK_BYTES,
            onCheckCancelled = ::checkBuildCancellation
        )
        deleteWorkspacePath(rebuiltSuperSparse, onLog)

        if (sparseChunkFiles.isEmpty()) {
            throw IllegalStateException(
                stomoTr(
                    "Nenhum arquivo super.img_sparsechunk foi gerado a partir da super recompilada.",
                    "No super.img_sparsechunk files were generated from rebuilt super.",
                    "No se generó ningún archivo super.img_sparsechunk desde super recompilada."
                )
            )
        }
        onLog(
            stomoTr(
                "[OK] ${sparseChunkFiles.size} arquivo(s) super.img_sparsechunk gerado(s) com sucesso (${sparseChunkFiles.first().name} .. ${sparseChunkFiles.last().name}).",
                "[OK] Generated ${sparseChunkFiles.size} super.img_sparsechunk file(s) (${sparseChunkFiles.first().name} .. ${sparseChunkFiles.last().name}).",
                "[OK] Se generaron ${sparseChunkFiles.size} archivo(s) super.img_sparsechunk (${sparseChunkFiles.first().name} .. ${sparseChunkFiles.last().name})."
            )
        )
        return sparseChunkFiles.map { it.name }
    }

    private fun deleteWorkspacePath(path: File, onLog: (String) -> Unit) {
        val workspacePath = workRoot.canonicalPath
        val targetPath = path.canonicalPath
        if (targetPath != workspacePath && !targetPath.startsWith(workspacePath + File.separator)) {
            throw SecurityException("Tentativa de limpar um caminho fora do workspace: $targetPath")
        }
        if (!path.exists()) return

        forceDeletePath(path, onLog, allowDuringCancellation = true)
        if (path.exists()) {
            throw IllegalStateException("Não foi possível remover o temporário ${path.name}.")
        }
        onLog(stomoTr("[LIMPEZA] Temporário removido: ${path.name}", "[CLEANUP] Removed temporary item: ${path.name}", "[LIMPIEZA] Temporal eliminado: ${path.name}"))
    }

    private fun removeObsoleteInspectionExports(onLog: (String) -> Unit) {
        forceDeletePath(File(buildOutputDir, "decompiled"), onLog)
        forceDeletePath(File(buildOutputDir, "decompiled.tmp"), onLog)
        onLog(stomoTr("[LIMPEZA] Exportações decompiladas antigas removidas da pasta de saída.", "[CLEANUP] Removed previous unpacked exports from output folder.", "[LIMPIEZA] Exportaciones decompiladas anteriores eliminadas de la carpeta de salida."))
    }

    private fun cleanupTemporaryData(onLog: (String) -> Unit): Exception? {
        onLog(stomoTr("[LIMPEZA] Removendo arquivos temporários e caches extraídos...", "[CLEANUP] Removing temporary files and extracted caches...", "[LIMPIEZA] Eliminando archivos temporales y cachés extraídos..."))
        val failures = mutableListOf<Exception>()

        fun cleanup(label: String, action: () -> Unit) {
            try {
                action()
            } catch (error: Exception) {
                onLog(stomoTr("[ERRO] Falha ao remover $label: ${error.message}", "[ERROR] Failed to remove $label: ${error.message}", "[ERROR] Error al eliminar $label: ${error.message}"))
                failures += error
            }
        }

        cleanup(stomoTr("workspace temporário", "temporary workspace", "espacio de trabajo temporal")) { deleteWorkspacePath(workRoot, onLog) }
        cleanup(stomoTr("cache de add-ons", "add-ons cache", "caché de complementos")) { deleteStomoPath(addonRoot, onLog) }
        cleanup(stomoTr("ambiente Apktool", "Apktool environment", "entorno Apktool")) { deleteAppPrivateDirectory(scriptsDir, onLog) }
        return failures.firstOrNull()?.also { first ->
            failures.drop(1).forEach { first.addSuppressed(it) }
        }
    }

    private fun deleteAppPrivateDirectory(directory: File, onLog: (String) -> Unit) {
        val appPath = appFilesDir.canonicalPath
        val targetPath = directory.canonicalPath
        if (!targetPath.startsWith(appPath + File.separator)) {
            throw SecurityException("Tentativa de limpar um caminho fora dos arquivos do app: $targetPath")
        }
        if (!directory.exists()) return
        forceDeletePath(directory, onLog, allowDuringCancellation = true)
        if (directory.exists()) {
            throw IllegalStateException("Não foi possível remover o cache ${directory.name}.")
        }
        onLog(stomoTr("[LIMPEZA] Cache removido: ${directory.name}", "[CLEANUP] Removed cache: ${directory.name}", "[LIMPIEZA] Caché eliminada: ${directory.name}"))
    }

    private fun deleteStomoPath(path: File, onLog: (String) -> Unit) {
        val stomoPath = stomoRoot.canonicalPath
        val targetPath = path.canonicalPath
        if (!targetPath.startsWith(stomoPath + File.separator)) {
            throw SecurityException("Tentativa de limpar um caminho fora do diretório Stomo: $targetPath")
        }
        if (!path.exists()) return

        forceDeletePath(path, onLog, allowDuringCancellation = true)
        if (path.exists()) {
            throw IllegalStateException("Não foi possível remover o temporário ${path.name}.")
        }
        onLog(stomoTr("[LIMPEZA] Temporário removido: ${path.name}", "[CLEANUP] Removed temporary item: ${path.name}", "[LIMPIEZA] Temporal eliminado: ${path.name}"))
    }

    private fun prepareFileContexts(required: Boolean, onLog: (String) -> Unit): File? {
        val canonicalPriority = listOf(
            "plat_file_contexts",
            "system_ext_file_contexts",
            "product_file_contexts",
            "vendor_file_contexts",
            "odm_file_contexts",
            "file_contexts"
        )
        val contextFiles = extractedDir.walkTopDown()
            .onEnter { dir -> !dir.name.endsWith(".romtool-metadata") }
            .filter {
                it.isFile && (it.name == "file_contexts" || it.name.endsWith("_file_contexts"))
            }
            .sortedWith(
                compareBy<File>(
                    { file ->
                        val idx = canonicalPriority.indexOf(file.name)
                        if (idx >= 0) idx else canonicalPriority.size
                    },
                    { it.absolutePath }
                )
            )
            .toList()
        if (contextFiles.isEmpty()) {
            if (required) {
                throw IllegalStateException(
                    stomoTr("Nenhum arquivo de contextos SELinux foi encontrado nas partições extraídas.", "No SELinux file_contexts files found in unpacked partitions.", "No se encontró ningún archivo de contextos SELinux en las particiones extraídas.")
                )
            }
            return null
        }

        val combinedFile = File(workRoot, "erofs_file_contexts")
        val seenLines = linkedSetOf<String>()
        var hasRootRule = false
        FileOutputStream(combinedFile).bufferedWriter(Charsets.UTF_8).use { writer ->
            contextFiles.forEach { contextFile ->
                contextFile.bufferedReader(Charsets.UTF_8).useLines { lines ->
                    lines.forEach { rawLine ->
                        val trimmed = rawLine.trim()
                        if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach
                        if (trimmed.matches(Regex("^/\\s+.*"))) hasRootRule = true
                        if (seenLines.add(trimmed)) {
                            writer.appendLine(trimmed)
                        }
                    }
                }
            }
            if (!hasRootRule) {
                writer.appendLine("/ u:object_r:rootfs:s0")
            }
        }
        if (combinedFile.length() == 0L) {
            throw IllegalStateException(stomoTr("Os arquivos de contextos SELinux encontrados estão vazios.", "Found SELinux file_contexts files are empty.", "Los archivos de contextos SELinux encontrados están vacíos."))
        }
        onLog(stomoTr("[SELINUX] ${contextFiles.size} arquivos de contextos oficiais preparados para recriar as imagens.", "[SELINUX] Prepared ${contextFiles.size} official file_contexts files for image rebuild.", "[SELINUX] ${contextFiles.size} archivos de contextos oficiales preparados para reconstruir las imágenes."))
        return combinedFile
    }

    private fun isAndroidSparseImage(image: File): Boolean {
        if (image.length() < 28) return false
        val magic = ByteArray(4)
        FileInputStream(image).use { input ->
            if (input.read(magic) != magic.size) return false
        }
        return magic.contentEquals(byteArrayOf(0x3a, 0xff.toByte(), 0x26, 0xed.toByte()))
    }

    private fun findStockFileOrNull(name: String): File? =
        romOutputDir.walkTopDown().firstOrNull {
            it.isFile && it.name.equals(name, ignoreCase = true)
        }

    private fun findStockFile(name: String): File =
        findStockFileOrNull(name)
            ?: throw IllegalStateException(stomoTr("$name não encontrado na Stock ROM.", "$name not found in Stock ROM.", "$name no encontrado en la Stock ROM."))

    private fun verifyEncryptedAddonUri(
        uri: Uri,
        label: String,
        onLog: (String) -> Unit
    ): List<String> {
        if (DocumentsContract.isTreeUri(uri)) {
            throw tamperedPackageError(label)
        }
        val localArchive = resolveDocumentUriToLocalFile(uri)
        val tempArchive = if (localArchive == null) {
            File.createTempFile("stomo-verify-", ".zip", appFilesDir)
        } else {
            null
        }
        val archive = localArchive ?: tempArchive!!
        var failure: Exception? = null
        try {
            if (tempArchive != null) {
                val input = context.contentResolver.openInputStream(uri)
                    ?: throw tamperedPackageError(label)
                input.use { source ->
                    FileOutputStream(tempArchive).use { target ->
                        copyWithCancellation(source, target)
                    }
                }
            }
            return verifyEncryptedArchiveFile(archive, label, onLog, runQuickPasswordTest = true)
        } catch (error: Exception) {
            failure = error
            throw error
        } finally {
            if (tempArchive != null && tempArchive.exists() && !tempArchive.delete()) {
                val cleanupFailure = IllegalStateException("Não foi possível remover o ZIP temporário de verificação ($label).")
                failure?.addSuppressed(cleanupFailure) ?: throw cleanupFailure
            }
        }
    }

    private fun runSilentSevenZip(command: List<String>): Pair<Int, List<String>> {
        checkBuildCancellation()
        val pb = ProcessBuilder(command).redirectErrorStream(true)
        val existingLibraryPath = pb.environment()["LD_LIBRARY_PATH"]
        pb.environment()["LD_LIBRARY_PATH"] = listOfNotNull(nativeLibDir, existingLibraryPath)
            .filter { it.isNotBlank() }
            .joinToString(File.pathSeparator)
        pb.environment()["TMPDIR"] = workRoot.absolutePath
        pb.environment()["HOME"] = workRoot.absolutePath
        val process = startProcessWithFallback(pb, command)
        runningProcess.set(process)
        val lines = mutableListOf<String>()
        try {
            process.inputStream.bufferedReader().useLines { seq ->
                seq.forEach { rawLine ->
                    checkBuildCancellation()
                    lines.add(maskSecrets(rawLine, listOf(encryptedAddonKey)))
                }
            }
            return process.waitFor() to lines
        } catch (e: CancellationException) {
            process.destroyForcibly()
            throw e
        } finally {
            runningProcess.compareAndSet(process, null)
        }
    }

    private fun verifyEncryptedArchiveFile(
        archive: File,
        label: String,
        onLog: (String) -> Unit,
        runQuickPasswordTest: Boolean
    ): List<String> {
        val (listCode, listLines) = runSilentSevenZip(
            listOf(sevenZipBin, "l", "-slt", "-p$encryptedAddonKey", archive.absolutePath)
        )
        if (listCode != 0) {
            throw tamperedPackageError(label)
        }

        val topFolders = LinkedHashSet<String>()
        var inEntries = false
        var currentPath: String? = null
        var currentIsFolder = false
        var currentSize = 0L
        var currentEncrypted = false
        var encryptedFileCount = 0
        var smallestPath: String? = null
        var smallestSize = Long.MAX_VALUE

        fun flushEntry() {
            val path = currentPath ?: return
            extractTopLevelZipFolderName(path)?.let { topFolders.add(it) }
            if (!currentIsFolder && currentSize > 0L) {
                if (!currentEncrypted) {
                    throw tamperedPackageError(label)
                }
                encryptedFileCount++
                if (currentSize < smallestSize) {
                    smallestSize = currentSize
                    smallestPath = path
                }
            }
            currentPath = null
            currentIsFolder = false
            currentSize = 0L
            currentEncrypted = false
        }

        for (line in listLines) {
            if (!inEntries) {
                if (line.trim() == "----------") {
                    inEntries = true
                }
                continue
            }
            if (line.isBlank()) {
                flushEntry()
                continue
            }
            when {
                line.startsWith("Path = ") -> currentPath = line.removePrefix("Path = ")
                line.startsWith("Folder = ") -> currentIsFolder = line.removePrefix("Folder = ").trim() == "+"
                line.startsWith("Attributes = ") && line.removePrefix("Attributes = ").trim().startsWith("D") ->
                    currentIsFolder = true
                line.startsWith("Size = ") -> currentSize = line.removePrefix("Size = ").trim().toLongOrNull() ?: 0L
                line.startsWith("Encrypted = ") -> currentEncrypted = line.removePrefix("Encrypted = ").trim() == "+"
            }
        }
        flushEntry()

        if (encryptedFileCount == 0) {
            throw tamperedPackageError(label)
        }

        if (runQuickPasswordTest) {
            val samplePath = smallestPath
            val testCommand = buildList {
                add(sevenZipBin)
                add("t")
                add("-y")
                add("-p$encryptedAddonKey")
                add(archive.absolutePath)
                if (samplePath != null &&
                    !samplePath.startsWith("-") &&
                    samplePath.none { it in "*?[]\\" }
                ) {
                    add(samplePath)
                }
            }
            val (testCode, _) = runSilentSevenZip(testCommand)
            if (testCode != 0) {
                throw tamperedPackageError(label)
            }
        }

        onLog(
            stomoTr(
                "[OK] Integridade criptográfica verificada: $label.",
                "[OK] Cryptographic integrity verified: $label.",
                "[OK] Integridad criptográfica verificada: $label."
            )
        )
        return topFolders.toList()
    }

    private fun extractZipFromUri(
        uri: Uri,
        destination: File,
        label: String,
        onLog: (String) -> Unit,
        extraSevenZipArgs: List<String> = emptyList(),
        includePatterns: List<String> = emptyList(),
        requireEncryptedKey: Boolean = false
    ) {
        val localArchive = resolveDocumentUriToLocalFile(uri)
        val tempArchive = if (localArchive == null) {
            File.createTempFile("stomo-import-", ".zip", appFilesDir)
        } else {
            null
        }
        val archive = localArchive ?: tempArchive!!
        var extractionFailure: Exception? = null
        try {
            if (tempArchive != null) {
                val input = context.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException(stomoTr("Não foi possível abrir o ZIP de $label.", "Could not open ZIP for $label.", "No se pudo abrir el ZIP de $label."))
                input.use { source ->
                    FileOutputStream(tempArchive).use { target ->
                        copyWithCancellation(source, target)
                    }
                }
            }

            val modeNote = if (localArchive != null) {
                stomoTr(" (acesso direto sem cópia temporária)", " (direct access without temp copy)", " (acceso directo sin copia temporal)")
            } else {
                ""
            }
            onLog(
                stomoTr(
                    "[INFO] Extraindo $label em ${destination.absolutePath} com os modos do arquivo ZIP$modeNote.",
                    "[INFO] Extracting $label into ${destination.absolutePath} with ZIP file modes$modeNote.",
                    "[INFO] Extrayendo $label en ${destination.absolutePath} con los modos del archivo ZIP$modeNote."
                )
            )
            forceDeletePath(destination, onLog)
            if (!destination.mkdirs() && !destination.isDirectory) {
                throw IllegalStateException("Não foi possível criar ${destination.absolutePath}.")
            }
            if (requireEncryptedKey) {
                verifyEncryptedArchiveFile(archive, label, onLog, runQuickPasswordTest = false)
            }
            val command = buildList {
                add(sevenZipBin)
                add("x")
                add("-y")
                if (requireEncryptedKey) {
                    add("-p$encryptedAddonKey")
                }
                add("-o${destination.absolutePath}")
                addAll(extraSevenZipArgs)
                add(archive.absolutePath)
                addAll(includePatterns)
            }
            try {
                runToolProcess(
                    command,
                    emptyMap(),
                    onLog,
                    secretsToMask = if (requireEncryptedKey) listOf(encryptedAddonKey) else emptyList()
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (requireEncryptedKey && e !is java.io.IOException) {
                    throw tamperedPackageError(label)
                }
                throw e
            }
        } catch (error: Exception) {
            extractionFailure = error
            throw error
        } finally {
            if (tempArchive != null && tempArchive.exists() && !tempArchive.delete()) {
                val cleanupFailure = IllegalStateException("Não foi possível remover o ZIP temporário de $label.")
                extractionFailure?.addSuppressed(cleanupFailure) ?: throw cleanupFailure
            }
        }
    }

    private fun prepareStomoStorage(onLog: (String) -> Unit) {
        if (Files.isSymbolicLink(stomoRoot.toPath())) {
            throw SecurityException(
                stomoTr(
                    "Diretório Stomo não pode ser link simbólico.",
                    "Stomo workspace directory cannot be a symbolic link.",
                    "El directorio Stomo no puede ser un enlace simbólico."
                )
            )
        }
        if (!stomoRoot.isDirectory && !stomoRoot.mkdirs()) {
            throw IllegalStateException(
                stomoTr(
                    "Não foi possível preparar o diretório de trabalho em ${stomoRoot.absolutePath}.",
                    "Could not prepare workspace directory at ${stomoRoot.absolutePath}.",
                    "No se pudo preparar el directorio de trabajo en ${stomoRoot.absolutePath}."
                )
            )
        }
        onLog(
            stomoTr(
                "[OK] Modo sem root ativo em ${stomoRoot.absolutePath}.",
                "[OK] Rootless mode active at ${stomoRoot.absolutePath}.",
                "[OK] Modo sin root activo en ${stomoRoot.absolutePath}."
            )
        )
    }

    private fun selectedAddonDir(parentDir: File, name: String): File {
        val selected = File(parentDir, name)
        val parentPath = parentDir.canonicalPath + File.separator
        if (!selected.canonicalPath.startsWith(parentPath) || !selected.isDirectory) {
            throw IllegalArgumentException(stomoTr("Seleção de pacote inválida: $name", "Invalid package selection: $name", "Selección de paquete no válida: $name"))
        }
        return selected
    }

    private fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"

    private fun mergePlatformToolsIntoFirmware(
        platformToolsUri: Uri,
        firmwareDir: File,
        onLog: (String) -> Unit
    ) {
        val stageDir = File(workRoot, "platform_tools_stage")
        forceDeletePath(stageDir, onLog)
        stageDir.mkdirs()
        try {
            onLog(
                stomoTr(
                    "[INFO] Extraindo pacote Platform-Tools selecionado...",
                    "[INFO] Extracting selected Platform-Tools archive...",
                    "[INFO] Extrayendo el paquete Platform-Tools seleccionado..."
                )
            )
            extractZipFromUri(platformToolsUri, stageDir, "Platform-Tools", onLog)
            val platformToolsDir = File(stageDir, "platform-tools").takeIf { it.isDirectory }
                ?: stageDir.walkTopDown().firstOrNull {
                    it.isDirectory && it.name.equals("platform-tools", ignoreCase = true)
                }
            if (platformToolsDir == null) {
                onLog(
                    stomoTr(
                        "[AVISO] Pasta 'platform-tools' não encontrada no ZIP selecionado; inclusão ignorada.",
                        "[WARN] 'platform-tools' folder not found in selected ZIP; skipping inclusion.",
                        "[AVISO] No se encontró la carpeta 'platform-tools' en el ZIP seleccionado; inclusión omitida."
                    )
                )
                return
            }
            val entries = platformToolsDir.listFiles().orEmpty()
            if (entries.isEmpty()) {
                onLog(
                    stomoTr(
                        "[AVISO] A pasta 'platform-tools' no ZIP selecionado está vazia; inclusão ignorada.",
                        "[WARN] 'platform-tools' folder in selected ZIP is empty; skipping inclusion.",
                        "[AVISO] La carpeta 'platform-tools' en el ZIP seleccionado está vacía; inclusión omitida."
                    )
                )
                return
            }
            runToolProcess(
                listOf(
                    "/system/bin/sh",
                    "-c",
                    "cp -a ${shellQuote(platformToolsDir.absolutePath)}/. ${shellQuote(firmwareDir.absolutePath)}/ && " +
                        "find ${shellQuote(firmwareDir.absolutePath)} ! -type l -exec chmod u+rwX,a+rX {} + 2>/dev/null || true"
                ),
                emptyMap(),
                onLog
            )
            onLog(
                stomoTr(
                    "[INFO] Conteúdo de platform-tools incorporado ao pacote final da ROM (${entries.size} itens na raiz).",
                    "[INFO] Included platform-tools contents into the final ROM archive (${entries.size} root entries).",
                    "[INFO] Contenido de platform-tools incorporado al paquete final de la ROM (${entries.size} elementos en la raíz)."
                )
            )
        } finally {
            deleteWorkspacePath(stageDir, onLog)
        }
    }

    private fun zipDirectory(sourceDir: File, zipFile: File) {
        writeStoredZipDirectory(sourceDir, zipFile, ::checkBuildCancellation)
    }

    private fun copyWithCancellation(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(4 * 1024 * 1024)
        while (true) {
            checkBuildCancellation()
            val count = input.read(buffer)
            if (count < 0) return
            output.write(buffer, 0, count)
        }
    }

    private fun checkBuildCancellation() {
        pauseLock.withLock {
            while (pauseRequested && !cancellationRequested.get()) {
                try {
                    resumedCondition.await()
                } catch (error: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw CancellationException(stomoTr("Build interrompida.", "Build interrupted.", "Compilación interrumpida.")).also { it.initCause(error) }
                }
            }
        }
        if (cancellationRequested.get()) {
            throw CancellationException(stomoTr("Build cancelada pelo usuário.", "Build cancelled by user.", "Compilación cancelada por el usuario."))
        }
    }

    private fun resumeBuild() {
        setBuildPaused(false)
    }

    private fun resolveNativeLibDir(context: Context): String {
        val reportedDir = context.applicationInfo.nativeLibraryDir
            ?.takeIf { it.isNotBlank() }
            ?.let(::File)
        val candidates = LinkedHashSet<File>()
        if (reportedDir != null) {
            candidates.add(reportedDir)
        }
        val appDirs = listOfNotNull(
            context.applicationInfo.sourceDir
                ?.takeIf { it.isNotBlank() }
                ?.let { File(it).parentFile }
        ) + context.applicationInfo.splitSourceDirs
            .orEmpty()
            .mapNotNull { path -> path.takeIf(String::isNotBlank)?.let { File(it).parentFile } }
        val libRelativePaths = listOf(
            "lib/arm64",
            "lib/arm64-v8a",
            "libs/arm64",
            "libs/arm64-v8a"
        )
        for (appDir in appDirs) {
            for (rel in libRelativePaths) {
                candidates.add(File(appDir, rel))
            }
        }
        val resolved = candidates.firstOrNull { File(it, "lib7z.so").isFile }
        if (resolved != null) {
            return resolved.absolutePath
        }
        return reportedDir?.absolutePath
            ?: candidates.firstOrNull { it.isDirectory }?.absolutePath
            ?: ""
    }

    private fun readElfType(file: File): Int? = runCatching {
        FileInputStream(file).use { input ->
            val header = ByteArray(18)
            var offset = 0
            while (offset < header.size) {
                val read = input.read(header, offset, header.size - offset)
                if (read <= 0) return@runCatching null
                offset += read
            }
            if (header[0] != 0x7f.toByte() ||
                header[1] != 'E'.code.toByte() ||
                header[2] != 'L'.code.toByte() ||
                header[3] != 'F'.code.toByte()
            ) {
                return@runCatching null
            }
            val isLittleEndian = header[5].toInt() == 1
            val b0 = header[16].toInt() and 0xFF
            val b1 = header[17].toInt() and 0xFF
            if (isLittleEndian) (b1 shl 8) or b0 else (b0 shl 8) or b1
        }
    }.getOrNull()

    private fun startProcessWithFallback(
        pb: ProcessBuilder,
        command: List<String>
    ): Process {
        val executable = command.firstOrNull()?.let(::File) ?: return pb.start()
        val nativeLibDirCanonical = nativeLibDir.takeIf { it.isNotBlank() }?.let {
            runCatching { File(it).canonicalPath }.getOrDefault(it)
        }
        val executableParentCanonical = executable.parentFile?.let {
            runCatching { it.canonicalPath }.getOrDefault(it.absolutePath)
        }
        val isNativeToolBinary = executable.isFile &&
            executable.name.endsWith(".so") &&
            nativeLibDirCanonical != null &&
            executableParentCanonical == nativeLibDirCanonical
        val linker64 = File("/system/bin/linker64")

        return try {
            pb.start()
        } catch (ioError: java.io.IOException) {
            val message = ioError.message.orEmpty()
            val isPermissionDenied = message.contains("error=13", ignoreCase = true) ||
                message.contains("Permission denied", ignoreCase = true)
            if (isNativeToolBinary && isPermissionDenied) {
                val elfType = readElfType(executable)
                if (elfType == 3 && linker64.isFile) {
                    pb.command(listOf(linker64.absolutePath, executable.absolutePath) + command.drop(1))
                    return pb.start()
                }
                if (elfType == 2) {
                    throw java.io.IOException(
                        stomoTr(
                            "${executable.name} está sem permissão de execução (0755) em ${executable.parentFile?.absolutePath}. Por ser um binário estático (ET_EXEC), não pode ser executado via linker64.",
                            "${executable.name} lacks execute permission (0755) in ${executable.parentFile?.absolutePath}. Because it is a static binary (ET_EXEC), it cannot run via linker64.",
                            "${executable.name} no tiene permiso de ejecución (0755) en ${executable.parentFile?.absolutePath}. Al ser un binario estático (ET_EXEC), no puede ejecutarse mediante linker64."
                        ),
                        ioError
                    )
                }
            }
            throw ioError
        }
    }

    private companion object {
        val STOMO_EXECUTABLE_SO_NAMES = setOf(
            "lib7z.so",
            "libandroid-selinux.so",
            "libandroid-support.so",
            "libblkid.so",
            "libbusybox.so",
            "libbusybox_core.so",
            "libbz2.so",
            "libc++_shared.so",
            "libdebugfs.so",
            "libe2fsck.so",
            "libe2fsdroid.so",
            "libextract.erofs.so",
            "libextract.f2fs.so",
            "libimg2simg.so",
            "liblpmake.so",
            "liblpunpack.so",
            "libmke2fs.so",
            "libmkfs.erofs.so",
            "libmkfs.f2fs.so",
            "libpcre2-8.so",
            "libpcre2-16.so",
            "libpcre2-32.so",
            "libpcre2-posix.so",
            "libresize2fs.so",
            "libsimg2img.so",
            "libsload.f2fs.so",
            "libuuid.so",
            "libz.so",
            "libzip.so"
        )
    }
}
