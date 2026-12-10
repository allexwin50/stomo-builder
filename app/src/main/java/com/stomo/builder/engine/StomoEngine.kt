package com.stomo.builder.engine

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.ZipInputStream
import kotlin.concurrent.withLock

data class AddonPackageCatalog(
    val androidVersions: List<String>,
    val deviceVariants: List<String>
)

private data class PartitionSourceInfo(
    val fsType: FsType,
    val erofsUuid: String?,
    val imageSizeBytes: Long
)

class StomoEngine(private val context: Context) {

    private val appFilesDir = context.filesDir
    private val nativeLibDir = context.applicationInfo.nativeLibraryDir
    private val scriptsDir = File(appFilesDir, "scripts")
    val projectDir = File("/data/STOMO/com.stomo.builder")
    private val stomoRoot = projectDir
    private val workRoot = File(projectDir, "workspace")
    private val addonRoot = File(stomoRoot, "addons")
    private val baseAddonDir = File(addonRoot, "base")
    private val devicesAddonDir = File(addonRoot, "devices")
    val extractedDir = File(workRoot, "extracted")
    private val romOutputDir = File(workRoot, "rom_output")
    private val stockRawDir = File(workRoot, "stock_raw")
    private val superWorkDir = File(workRoot, "super_work")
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

    suspend fun prepareAddonPackages(
        stomoBaseUri: Uri?,
        stomoDevicesUri: Uri?,
        onLog: (String) -> Unit
    ): AddonPackageCatalog = withContext(Dispatchers.IO) {
        cancellationRequested.set(false)
        val androidVersions = when {
            stomoBaseUri == null -> emptyList()
            DocumentsContract.isTreeUri(stomoBaseUri) ->
                listDirectSubfolderNames(stomoBaseUri, "Stomo Base")
                    .filter { it.matches(Regex("android_\\d+")) }
                    .sorted()
            else ->
                listTopLevelZipFolders(stomoBaseUri, "Stomo Base")
                    .filter { it.matches(Regex("android_\\d+")) }
                    .sorted()
        }

        val deviceVariants = when {
            stomoDevicesUri == null -> emptyList()
            DocumentsContract.isTreeUri(stomoDevicesUri) ->
                listDirectSubfolderNames(stomoDevicesUri, "Stomo Devices").sorted()
            else ->
                listTopLevelZipFolders(stomoDevicesUri, "Stomo Devices").sorted()
        }

        AddonPackageCatalog(
            androidVersions = androidVersions,
            deviceVariants = deviceVariants
        )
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
            context.assets.open(assetPath).use { input ->
                FileOutputStream(outFile).use { output -> input.copyTo(output) }
            }
            if (destName.endsWith(".sh")) outFile.setExecutable(true)
        }
        onLog("[OK] Ambiente interno pronto em ${workRoot.absolutePath}")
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
            "Nome de arquivo de log inválido."
        }
        val logContent = lines.joinToString(separator = "\n", postfix = "\n")
        try {
            prepareStomoStorage {}
            writeBuildLog(File(stomoRoot, "logs"), fileName, logContent)
        } catch (rootStorageError: CancellationException) {
            throw rootStorageError
        } catch (rootStorageError: Exception) {
            try {
                writeBuildLog(File(context.filesDir, "build-logs"), fileName, logContent)
            } catch (fallbackError: Exception) {
                rootStorageError.addSuppressed(fallbackError)
                throw IllegalStateException(
                    "Não foi possível salvar o log em /data/STOMO nem no armazenamento privado do app.",
                    rootStorageError
                )
            }
        }
    }

    private fun writeBuildLog(directory: File, fileName: String, content: String): File {
        if (!directory.isDirectory && !directory.mkdirs()) {
            throw IllegalStateException("Não foi possível criar o diretório de logs ${directory.absolutePath}.")
        }
        val logFile = File(directory, fileName)
        FileOutputStream(logFile).bufferedWriter(Charsets.UTF_8).use { it.write(content) }
        return logFile
    }

    suspend fun openDirectory(path: String) = withContext(Dispatchers.IO) {
        require(
            path == projectDir.absolutePath ||
                path == buildOutputDir.absolutePath
        ) {
            "Diretório fora dos caminhos permitidos."
        }
        val output = mutableListOf<String>()
        runRootProcess(
            listOf(
                "/system/bin/am",
                "start",
                "-a",
                "android.intent.action.VIEW",
                "-d",
                Uri.fromFile(File(path)).toString(),
                "-t",
                DocumentsContract.Document.MIME_TYPE_DIR
            ),
            emptyMap(),
            { line -> output.add(line) }
        )
        val launchError = output.firstOrNull {
            it.contains("Error:", ignoreCase = true) ||
                it.contains("unable to resolve", ignoreCase = true)
        }
        if (launchError != null) {
            throw IllegalStateException(launchError)
        }
    }

    suspend fun runFullBuild(
        stockUri: Uri,
        stomoBaseUri: Uri?,
        stomoDevicesUri: Uri?,
        stomoBaseVersion: String?,
        stomoDeviceVariant: String?,
        options: BuildOptions,
        onLog: (String) -> Unit
    ): File = withContext(Dispatchers.IO) {
        var buildFailure: Exception? = null
        var completedZip: File? = null
        try {
            prepareEnvironment(onLog)
            requireRoot(onLog)
            prepareStomoStorage(onLog)
            removeObsoleteInspectionExports(onLog)

            runRootProcess(listOf("rm", "-rf", workRoot.absolutePath), emptyMap(), onLog)
            superWorkDir.mkdirs()
            stockRawDir.mkdirs()
            extractedDir.mkdirs()
            romOutputDir.mkdirs()
            imageWorkDir.mkdirs()
            prepareRomToolLinks(onLog)

            val targetPartitions = listOf("product_a", "system_a", "system_ext_a", "vendor_a")
            onLog(">>> [1/11] Preparando a Stock: arquivos originais e imagens de partição...")
            unzipStockToBuildDirs(stockUri, romOutputDir, stockRawDir, superWorkDir, onLog)

            val hasPreExtractedImages = targetPartitions.all { File(superWorkDir, "$it.img").isFile }
            if (hasPreExtractedImages) {
                onLog("[INFO] Imagens .img já extraídas detectadas na Stock (product, system, system_ext, vendor).")
                onLog(">>> [2/11] Pulando mesclagem de sparsechunks (imagens .img já prontas).")
                onLog(">>> [3/11] Pulando extração de super.img (imagens .img já prontas).")
                deleteWorkspacePath(stockRawDir, onLog)
            } else {
                onLog(">>> [2/11] Mesclando os sparsechunks de super...")
                val sparseChunks = stockRawDir.walkTopDown()
                    .filter { it.isFile && it.name.startsWith("super.img_sparsechunk") }
                    .sortedBy { it.name.substringAfterLast(".").toIntOrNull() ?: 0 }
                    .toList()
                val superImg = File(superWorkDir, "super.img")
                if (sparseChunks.isNotEmpty()) {
                    onLog("Encontrados ${sparseChunks.size} sparsechunks. Mesclando com simg2img...")
                    runProcess(
                        listOf(simg2imgBin) + sparseChunks.map { it.absolutePath } + superImg.absolutePath,
                        emptyMap(),
                        onLog
                    )
                } else {
                    val rawSuper = stockRawDir.walkTopDown().firstOrNull { it.name == "super.img" }
                        ?: throw IllegalStateException(
                            "Nenhum super.img, sparsechunk ou conjunto completo de imagens .img (product/system/system_ext/vendor) foi encontrado na Stock."
                        )
                    rawSuper.copyTo(superImg, overwrite = true)
                }
                deleteWorkspacePath(stockRawDir, onLog)

                onLog(">>> [3/11] Extraindo de super somente as partições _a...")
                runProcess(
                    listOf(lpunpackBin, "--slot=0", superImg.absolutePath, superWorkDir.absolutePath),
                    emptyMap(),
                    onLog
                )
                deleteWorkspacePath(superImg, onLog)
            }

            onLog(">>> [4/11] Extraindo o conteúdo das quatro imagens e preservando metadados...")
            val partitionTypes = linkedMapOf<String, PartitionSourceInfo>()
            for (partition in targetPartitions) {
                checkBuildCancellation()
                var imageFile = File(superWorkDir, "$partition.img")
                if (!imageFile.isFile) {
                    throw IllegalStateException("$partition.img não encontrada no slot _a de super.")
                }
                if (isAndroidSparseImage(imageFile)) {
                    val rawImage = File(superWorkDir, "$partition.raw.img")
                    onLog("[INFO] Convertendo imagem sparse $partition.img para raw antes da extração...")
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
                    throw IllegalStateException("Tipo de filesystem desconhecido em $partition.img.")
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
                deleteWorkspacePath(imageFile, onLog)
            }
            deleteWorkspacePath(superWorkDir, onLog)
            onLog(
                "[INFO] Filesystem de saída: ${options.outputFilesystem.name}; " +
                    if (options.outputFilesystem == OutputFilesystem.AUTOMATIC) {
                        "as quatro imagens manterão o formato detectado."
                    } else {
                        "as quatro imagens serão convertidas para ${options.outputFilesystem.name}."
                    }
            )
            onLog(">>> [5/11] Executando os scripts ativos conforme as opções...")
            val scriptEnv = options.toEnvironmentMap().toMutableMap().apply {
                put("STOMO_WORK_DIR", extractedDir.absolutePath)
                put("STOMO_APKTOOL_JAR", apktoolJar.absolutePath)
                put("STOMO_ZIP_BIN", zipBin)
            }
            if (options.enableDebloater) {
                runScript("01-debloater.sh", scriptEnv, onLog, asRoot = true)
            } else {
                onLog("[INFO] 01-debloater.sh desativado pelas opções.")
            }

            val hasJarPatches = options.patchScreenCapture ||
                options.patchGamesSpoof ||
                options.patchDowngrade ||
                options.patchSignatureInstall ||
                options.patchRuntimeTrust
            if (hasJarPatches) {
                runPatchScript(options, scriptEnv, onLog)
            } else {
                onLog("[INFO] 00-patch_stomo_unificado.sh desativado pelas opções.")
            }

            val hasOptimizations = options.optBuildProp ||
                options.optSysconfig ||
                options.optXmlGames ||
                options.optRemoveOemCrypto
            if (hasOptimizations) {
                runScript("02-optimizations.sh", scriptEnv, onLog, asRoot = true)
            } else {
                onLog("[INFO] 02-optimizations.sh desativado pelas opções.")
            }

            onLog(">>> [6/11] Copiando os arquivos comuns e a versão selecionada de Stomo Base...")
            copySelectedBaseAddons(stomoBaseUri, stomoBaseVersion, onLog)

            onLog(">>> [7/11] Copiando os arquivos da variante selecionada de Stomo Devices...")
            copySelectedDeviceAddons(stomoDevicesUri, stomoDeviceVariant, onLog)

            if (options.fixWallpapers) {
                onLog(">>> [8/11] Executando fix-wallpapers após as cópias...")
                runScript("03-fix_wallpapers.sh", scriptEnv, onLog, asRoot = true)
            } else {
                onLog("[INFO] 03-fix_wallpapers.sh desativado pelas opções.")
            }

            val flashXml = findStockFileOrNull("flashfile.xml")
            val serviceXml = findStockFileOrNull("servicefile.xml")
            val hasStockXmls = flashXml != null && serviceXml != null
            val firmwareDir = if (hasStockXmls) {
                if (flashXml!!.parentFile.canonicalPath != serviceXml!!.parentFile.canonicalPath) {
                    throw IllegalStateException("flashfile.xml e servicefile.xml devem estar na mesma pasta da Stock.")
                }
                flashXml.parentFile
            } else if (hasPreExtractedImages) {
                onLog("[AVISO] flashfile.xml/servicefile.xml não encontrados; usando a raiz de saída para as imagens recompiladas.")
                romOutputDir
            } else {
                val missing = if (flashXml == null) "flashfile.xml" else "servicefile.xml"
                throw IllegalStateException("$missing não encontrado na Stock ROM.")
            }

            onLog(">>> [9/11] Recompilando as quatro imagens...")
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
                onLog = onLog
            )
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
            onLog("[INFO] Nome da ROM definido com o build.prop e filesystem(s) de saída: $finalFilename")
            deleteWorkspacePath(extractedDir, onLog)
            deleteWorkspacePath(imageWorkDir, onLog)

            onLog(">>> [10/11] Patcheando os vbmetas...")
            if (options.patchVbmeta) {
                val vbmetaFiles = romOutputDir.walkTopDown()
                    .filter { it.isFile && it.name.startsWith("vbmeta") && it.name.endsWith(".img") }
                    .map { it.absolutePath }
                    .toList()
                if (vbmetaFiles.isNotEmpty()) {
                    runRomTool(
                        listOf("vbmeta", options.vbmetaPatchMode.romtoolValue) + vbmetaFiles,
                        onLog,
                        noVbmetaBackup = true
                    )
                } else {
                    onLog("[AVISO] Nenhum vbmeta*.img foi encontrado para patch.")
                }
            } else {
                onLog("[INFO] Patch de VBMeta desativado.")
            }

            if (hasStockXmls) {
                onLog("Gerando scripts Fastboot .sh/.bat a partir dos XML da Stock...")
                MotorolaFlashScripts.generate(
                    listOf(flashXml!!, serviceXml!!),
                    firmwareDir,
                    rebuiltPartitionSizes,
                    archiveMetadata.identity,
                    onLog
                )
            } else {
                onLog("[AVISO] Scripts Fastboot .sh/.bat ignorados porque flashfile.xml/servicefile.xml não estavam presentes.")
            }

            onLog(">>> [11/11] Recriando o ZIP da ROM...")
            if (!buildOutputDir.isDirectory && !buildOutputDir.mkdirs()) {
                throw IllegalStateException("Não foi possível criar o diretório de saída Downloads/STOMO_BUILD.")
            }
            val finalZip = File(buildOutputDir, finalFilename)
            onLog("Empacotando sem compressão a Stock sem super, as quatro imagens novas e os scripts em ${finalZip.absolutePath}...")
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
            ?: throw IllegalStateException("A build terminou sem gerar o ZIP final.")
        onLog("=== BUILD STOMO CONCLUÍDA! Salvo em Downloads/${finalZip.name} ===")
        finalZip
    }

    private fun runScript(
        scriptName: String,
        env: Map<String, String>,
        onLog: (String) -> Unit,
        asRoot: Boolean
    ) {
        val scriptFile = File(scriptsDir, scriptName)
        val command = listOf("/system/bin/sh", scriptFile.absolutePath, extractedDir.absolutePath)
        if (asRoot) runRootProcess(command, env, onLog) else runProcess(command, env, onLog)
    }

    private fun runPatchScript(
        options: BuildOptions,
        env: Map<String, String>,
        onLog: (String) -> Unit
    ) {
        val source = File(scriptsDir, "00-patch_stomo_unificado.sh")
        val configured = File(scriptsDir, ".00-patch_stomo_unificado.runtime.sh")
        try {
            configured.writeText(
                PatchScriptConfigurator.configure(
                    source.readText(),
                    options,
                    extractedDir
                )
            )
            runRootProcess(
                listOf("ln", "-sf", zipBin, File(scriptsDir, "zip").absolutePath),
                emptyMap(),
                onLog
            )
            runRootProcess(
                listOf("/system/bin/sh", configured.absolutePath),
                env,
                onLog,
                additionalPathEntries = listOf(romToolDir.absolutePath)
            )
        } finally {
            if (configured.exists() && !configured.delete()) {
                onLog("[AVISO] Não foi possível remover o script temporário ${configured.absolutePath}.")
            }
        }
    }

    private fun runProcess(
        command: List<String>,
        env: Map<String, String>,
        onLog: (String) -> Unit,
        allowDuringCancellation: Boolean = false,
        includeNativeLibraryPath: Boolean = true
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
        val process = pb.start()
        runningProcess.set(process)
        try {
            if (cancellationRequested.get() && !allowDuringCancellation) process.destroyForcibly()
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    if (!allowDuringCancellation) checkBuildCancellation()
                    onLog(line)
                }
            }
            val exitCode = process.waitFor()
            if (!allowDuringCancellation) checkBuildCancellation()
            if (exitCode != 0) {
                val processName = File(command.first()).name
                onLog("[ERRO] Processo retornou código $exitCode: $processName")
                throw IllegalStateException("$processName falhou com código $exitCode.")
            }
        } catch (e: CancellationException) {
            process.destroyForcibly()
            throw e
        } catch (e: Exception) {
            if (cancellationRequested.get()) {
                throw CancellationException("Build cancelada pelo usuário.").also { it.initCause(e) }
            }
            throw e
        } finally {
            runningProcess.compareAndSet(process, null)
        }
    }

    private fun runRootProcess(
        command: List<String>,
        env: Map<String, String>,
        onLog: (String) -> Unit,
        allowDuringCancellation: Boolean = false,
        additionalPathEntries: List<String> = emptyList()
    ) {
        val rootPath = listOf(
            "/system/bin",
            "/system/xbin",
            "/system_ext/bin",
            "/product/bin",
            "/vendor/bin",
            "/vendor/xbin",
            "/apex/com.android.art/bin",
            "/apex/com.android.runtime/bin"
        ) + additionalPathEntries + nativeLibDir
        val rootEnv = env + mapOf(
            "LD_LIBRARY_PATH" to nativeLibDir,
            "PATH" to rootPath.distinct().joinToString(File.pathSeparator)
        )
        val shellCommand = buildString {
            rootEnv.forEach { (key, value) ->
                require(key.matches(Regex("[A-Za-z_][A-Za-z0-9_]*")))
                append("export ")
                append(key)
                append("=")
                append(shellQuote(value))
                append("; ")
            }
            append(command.joinToString(" ") { shellQuote(it) })
        }
        runProcess(
            listOf("su", "-c", shellCommand),
            emptyMap(),
            onLog,
            allowDuringCancellation,
            includeNativeLibraryPath = false
        )
    }

    private fun prepareRomToolLinks(onLog: (String) -> Unit) {
        val missingBinaries = romToolBinaries.values
            .distinct()
            .filter { !File(nativeLibDir, it).isFile }
        if (missingBinaries.isNotEmpty()) {
            throw IllegalStateException(
                "Ferramentas ROM nativas ausentes no APK: ${missingBinaries.joinToString()}."
            )
        }

        val script = buildString {
            append("mkdir -p ").append(shellQuote(romToolDir.absolutePath))
            romToolBinaries.forEach { (tool, library) ->
                val destination = File(romToolDir, tool).absolutePath
                val source = File(nativeLibDir, library).absolutePath
                append(" && ln -sf ").append(shellQuote(source))
                    .append(" ").append(shellQuote(destination))
            }
            val busybox = File(romToolDir, "busybox").absolutePath
            listOf(
                "awk", "basename", "cat", "comm", "cp", "date", "dd", "dirname", "du",
                "find", "grep", "head", "md5sum", "mkdir", "mv", "nproc", "od", "rm",
                "sed", "sort", "stat", "tail", "touch", "tr", "unzip", "wc", "xargs"
            )
                .forEach { applet ->
                    append(" && ln -sf ").append(shellQuote(busybox))
                        .append(" ").append(shellQuote(File(romToolDir, applet).absolutePath))
                }
        }
        runRootProcess(listOf("/system/bin/sh", "-c", script), emptyMap(), onLog)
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
            if (noVbmetaBackup) put("ROMTOOL_NO_BACKUP", "1")
        }
        runRootProcess(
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
            ?: throw IllegalStateException("romtool.sh não informou o filesystem de ${imageFile.name}.")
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
            ?: throw IllegalStateException("Não foi possível abrir o ZIP de $label.")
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
            onLog("[INFO] Pasta Stock já contém as 4 imagens .img; copiando imagens e pulando super/sparsechunks...")
        } else {
            onLog("[INFO] Copiando os arquivos da pasta Stock selecionada...")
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
            onLog("[INFO] Pasta local da Stock já contém as 4 imagens .img; cópia direta sem SAF e pulando super/sparsechunks...")
        } else {
            onLog("[INFO] Copiando arquivos da pasta local da Stock (acesso direto)...")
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

    private fun mergeNormalizedStageIntoExtracted(stageDir: File, onLog: (String) -> Unit) {
        val stagePath = shellQuote(stageDir.absolutePath)
        val destPath = shellQuote(extractedDir.absolutePath)
        val cmd = buildString {
            append("if [ -d ").append(stagePath).append(" ] && [ -n \"\$(ls -A ").append(stagePath).append(" 2>/dev/null)\" ]; then ")
            append("chown -R 0:0 ").append(stagePath)
            append(" && find ").append(stagePath).append(" -type d -exec chmod 0755 {} +")
            append(" && find ").append(stagePath).append(" -type f -exec chmod 0644 {} +")
            append(" && find ").append(stagePath).append(" -type f \\( -path '*/bin/*' -o -path '*/xbin/*' -o -name '*.sh' \\) -exec chmod 0755 {} +")
            append(" && mkdir -p ").append(destPath)
            append(" && cp -a ").append(stagePath).append("/. ").append(destPath).append("/.")
            append("; fi")
        }
        runRootProcess(listOf("/system/bin/sh", "-c", cmd), emptyMap(), onLog)
    }

    private fun copySelectedBaseAddons(
        stomoBaseUri: Uri?,
        baseVersion: String?,
        onLog: (String) -> Unit
    ) {
        if (stomoBaseUri == null) {
            onLog("[INFO] Stomo Base não foi selecionado.")
            return
        }
        if (DocumentsContract.isTreeUri(stomoBaseUri)) {
            val stageDir = File(workRoot, "stage_base")
            runRootProcess(listOf("rm", "-rf", stageDir.absolutePath), emptyMap(), onLog)
            if (!stageDir.mkdirs() && !stageDir.isDirectory) {
                throw IllegalStateException("Não foi possível criar ${stageDir.absolutePath}.")
            }
            try {
                val localDir = resolveTreeUriToLocalDir(stomoBaseUri)
                if (localDir != null) {
                    onLog("Copiando diretamente da pasta local Stomo Base (arquivos comuns${baseVersion?.let { " + $it" } ?: ""})...")
                    localDir.listFiles().orEmpty()
                        .filterNot { it.isDirectory && it.name.matches(Regex("android_\\d+")) }
                        .forEach { copyAddonSource(it, stageDir, includeFolderName = true, onLog = onLog) }
                    if (baseVersion != null) {
                        val versionDir = selectedAddonDir(localDir, baseVersion)
                        copyAddonSource(versionDir, stageDir, includeFolderName = false, onLog = onLog)
                    }
                } else {
                    onLog("Copiando somente os arquivos selecionados da pasta Stomo Base...")
                    copySelectedSafBaseToStage(stomoBaseUri, baseVersion, stageDir)
                }
                mergeNormalizedStageIntoExtracted(stageDir, onLog)
            } finally {
                deleteWorkspacePath(stageDir, onLog)
            }
            return
        }

        val excludedVersions = runCatching {
            listTopLevelZipFolders(stomoBaseUri, "Stomo Base")
                .filter { it.matches(Regex("android_\\d+")) && it != baseVersion }
        }.getOrDefault(emptyList())
        val excludeArgs = excludedVersions.flatMap { version ->
            listOf("-x!$version", "-x!$version/*", "-x!./$version/*")
        }
        extractZipFromUri(
            uri = stomoBaseUri,
            destination = baseAddonDir,
            label = "Stomo Base",
            onLog = onLog,
            extraSevenZipArgs = excludeArgs
        )
        onLog("Copiando arquivos comuns de Stomo Base...")
        baseAddonDir.listFiles().orEmpty()
            .filterNot { it.isDirectory && it.name.matches(Regex("android_\\d+")) }
            .forEach { copyAddonSource(it, extractedDir, includeFolderName = true, onLog = onLog) }
        if (baseVersion != null) {
            val versionDir = selectedAddonDir(baseAddonDir, baseVersion)
            onLog("Copiando arquivos específicos de $baseVersion...")
            copyAddonSource(versionDir, extractedDir, includeFolderName = false, onLog = onLog)
        }
    }

    private fun copySelectedDeviceAddons(
        stomoDevicesUri: Uri?,
        deviceVariant: String?,
        onLog: (String) -> Unit
    ) {
        if (stomoDevicesUri == null || deviceVariant == null) {
            onLog("[INFO] Nenhuma variante Stomo Devices foi selecionada.")
            return
        }
        if (DocumentsContract.isTreeUri(stomoDevicesUri)) {
            val stageDir = File(workRoot, "stage_device")
            runRootProcess(listOf("rm", "-rf", stageDir.absolutePath), emptyMap(), onLog)
            if (!stageDir.mkdirs() && !stageDir.isDirectory) {
                throw IllegalStateException("Não foi possível criar ${stageDir.absolutePath}.")
            }
            try {
                val localDir = resolveTreeUriToLocalDir(stomoDevicesUri)
                if (localDir != null) {
                    val deviceDir = selectedAddonDir(localDir, deviceVariant)
                    onLog("Copiando diretamente da pasta local Stomo Devices ($deviceVariant)...")
                    copyAddonSource(deviceDir, stageDir, includeFolderName = false, onLog = onLog)
                } else {
                    onLog("Copiando somente a variante $deviceVariant da pasta Stomo Devices...")
                    copySelectedSafDeviceToStage(stomoDevicesUri, deviceVariant, stageDir)
                }
                mergeNormalizedStageIntoExtracted(stageDir, onLog)
            } finally {
                deleteWorkspacePath(stageDir, onLog)
            }
            return
        }

        extractZipFromUri(
            uri = stomoDevicesUri,
            destination = devicesAddonDir,
            label = "Stomo Devices ($deviceVariant)",
            onLog = onLog,
            includePatterns = listOf(deviceVariant, "$deviceVariant/*")
        )
        if (!File(devicesAddonDir, deviceVariant).isDirectory) {
            extractZipFromUri(stomoDevicesUri, devicesAddonDir, "Stomo Devices", onLog)
        }
        val deviceDir = selectedAddonDir(devicesAddonDir, deviceVariant)
        onLog("Copiando arquivos exclusivos de $deviceVariant...")
        copyAddonSource(deviceDir, extractedDir, includeFolderName = false, onLog = onLog)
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
        runRootProcess(
            listOf(
                "/system/bin/sh",
                "-c",
                "mkdir -p $destinationPath && $copyCommand"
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
        onLog: (String) -> Unit
    ): Map<String, Long> {
        val imageSizes = linkedMapOf<String, Long>()
        for ((partition, source) in partitionTypes) {
            checkBuildCancellation()
            val fsType = resolveOutputFilesystem(source.fsType, options.outputFilesystem)
            val partitionName = partition.removeSuffix("_a")
            val partitionDir = File(extractedDir, partitionName)
            val rawImage = File(imageWorkDir, "$partitionName.img")
            val imageName = "$partitionName.img"
            val outputImage = File(firmwareDir, imageName)
            rawImage.delete()
            outputImage.delete()
            if (outputImage.exists()) {
                throw IllegalStateException("Não foi possível remover a imagem anterior ${outputImage.name}.")
            }

            if (!options.shouldRebuildImage(partition)) {
                onLog("[INFO] ${outputImage.name} omitida do ZIP conforme a seleção.")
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
                    "Filesystem desconhecido ao compilar $partition."
                )
            }
            if (fsType == FsType.EROFS && fileContexts == null) {
                throw IllegalStateException("Arquivo de contextos SELinux ausente para $partition.")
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
            onLog("[FS] $partition: origem ${source.fsType}; saída $fsType; mountpoint=$mountPointArg.")
            if (sourceFsConfig.isFile) {
                packArguments += listOf("--fsconfig", sourceFsConfig.absolutePath)
                onLog("[METADADOS] Preservando e mesclando ${sourceFsConfig.name} (capabilities + uid/gid/mode).")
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
                throw IllegalStateException("A imagem raw recompilada de $partition tem tamanho inválido.")
            }
            if (FilesystemDetector.detect(rawImage) != fsType) {
                throw IllegalStateException("A validação do filesystem recompilado de $partition falhou.")
            }
            val rawLength = rawImage.length()
            if (options.imageContainerFormat == ImageContainerFormat.SPARSE) {
                runRootProcess(
                    listOf(img2simgBin, rawImage.absolutePath, outputImage.absolutePath),
                    emptyMap(),
                    onLog
                )
                if (!outputImage.isFile || outputImage.length() == 0L) {
                    throw IllegalStateException("A imagem sparse recompilada de $partition não foi gerada.")
                }
                if (!isAndroidSparseImage(outputImage)) {
                    throw IllegalStateException("${outputImage.name} não contém um cabeçalho Android sparse válido.")
                }
            } else {
                runRootProcess(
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
                    throw IllegalStateException("A imagem raw recompilada de $partition não foi movida corretamente.")
                }
            }
            imageSizes[partitionName] = rawLength
            val formatLabel = if (options.imageContainerFormat == ImageContainerFormat.SPARSE) "sparse" else "raw"
            onLog("[OK] ${outputImage.name} gerada como $formatLabel (${outputImage.length()} bytes).")
            if (rawImage.exists()) {
                deleteWorkspacePath(rawImage, onLog)
            }
            // product/etc/build.prop is read after all images are rebuilt to name the final ZIP.
            if (partition != "product_a") {
                deleteWorkspacePath(partitionDir, onLog)
            }
        }
        return imageSizes
    }

    private fun deleteWorkspacePath(path: File, onLog: (String) -> Unit) {
        val workspacePath = workRoot.canonicalPath
        val targetPath = path.canonicalPath
        if (targetPath != workspacePath && !targetPath.startsWith(workspacePath + File.separator)) {
            throw SecurityException("Tentativa de limpar um caminho fora do workspace: $targetPath")
        }
        if (!path.exists()) return

        runRootProcess(
            listOf("rm", "-rf", path.absolutePath),
            emptyMap(),
            onLog,
            allowDuringCancellation = true
        )
        if (path.exists()) {
            throw IllegalStateException("Não foi possível remover o temporário ${path.name}.")
        }
        onLog("[LIMPEZA] Temporário removido: ${path.name}")
    }

    private fun removeObsoleteInspectionExports(onLog: (String) -> Unit) {
        runRootProcess(
            listOf(
                "rm",
                "-rf",
                File(buildOutputDir, "decompiled").absolutePath,
                File(buildOutputDir, "decompiled.tmp").absolutePath
            ),
            emptyMap(),
            onLog
        )
        onLog("[LIMPEZA] Exportações decompiladas antigas removidas da pasta de saída.")
    }

    private fun cleanupTemporaryData(onLog: (String) -> Unit): Exception? {
        onLog("[LIMPEZA] Removendo arquivos temporários e caches extraídos...")
        val failures = mutableListOf<Exception>()

        fun cleanup(label: String, action: () -> Unit) {
            try {
                action()
            } catch (error: Exception) {
                onLog("[ERRO] Falha ao remover $label: ${error.message}")
                failures += error
            }
        }

        cleanup("workspace temporário") { deleteWorkspacePath(workRoot, onLog) }
        cleanup("cache de add-ons") { deleteStomoPath(addonRoot, onLog) }
        cleanup("ambiente Apktool") { deleteAppPrivateDirectory(scriptsDir, onLog) }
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
        runRootProcess(
            listOf("rm", "-rf", directory.absolutePath),
            emptyMap(),
            onLog,
            allowDuringCancellation = true
        )
        if (directory.exists()) {
            throw IllegalStateException("Não foi possível remover o cache ${directory.name}.")
        }
        onLog("[LIMPEZA] Cache removido: ${directory.name}")
    }

    private fun deleteStomoPath(path: File, onLog: (String) -> Unit) {
        val stomoPath = stomoRoot.canonicalPath
        val targetPath = path.canonicalPath
        if (!targetPath.startsWith(stomoPath + File.separator)) {
            throw SecurityException("Tentativa de limpar um caminho fora de /data/STOMO: $targetPath")
        }
        if (!path.exists()) return

        runRootProcess(
            listOf("rm", "-rf", path.absolutePath),
            emptyMap(),
            onLog,
            allowDuringCancellation = true
        )
        if (path.exists()) {
            throw IllegalStateException("Não foi possível remover o temporário ${path.name}.")
        }
        onLog("[LIMPEZA] Temporário removido: ${path.name}")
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
                    "Nenhum arquivo de contextos SELinux foi encontrado nas partições extraídas."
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
            throw IllegalStateException("Os arquivos de contextos SELinux encontrados estão vazios.")
        }
        onLog("[SELINUX] ${contextFiles.size} arquivos de contextos oficiais preparados para recriar as imagens.")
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
            ?: throw IllegalStateException("$name não encontrado na Stock ROM.")

    private fun extractZipFromUri(
        uri: Uri,
        destination: File,
        label: String,
        onLog: (String) -> Unit,
        extraSevenZipArgs: List<String> = emptyList(),
        includePatterns: List<String> = emptyList()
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
                    ?: throw IllegalStateException("Não foi possível abrir o ZIP de $label.")
                input.use { source ->
                    FileOutputStream(tempArchive).use { target ->
                        copyWithCancellation(source, target)
                    }
                }
            }

            val modeNote = if (localArchive != null) " (acesso direto sem cópia temporária)" else ""
            onLog("[INFO] Extraindo $label em ${destination.absolutePath} com os modos do arquivo ZIP$modeNote.")
            runRootProcess(listOf("rm", "-rf", destination.absolutePath), emptyMap(), onLog)
            if (!destination.mkdirs() && !destination.isDirectory) {
                throw IllegalStateException("Não foi possível criar ${destination.absolutePath}.")
            }
            val command = buildList {
                add(sevenZipBin)
                add("x")
                add("-y")
                add("-o${destination.absolutePath}")
                addAll(extraSevenZipArgs)
                add(archive.absolutePath)
                addAll(includePatterns)
            }
            runRootProcess(command, emptyMap(), onLog)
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
        val uid = context.applicationInfo.uid
        val path = shellQuote(stomoRoot.absolutePath)
        runRootProcess(
            listOf(
                "/system/bin/sh",
                "-c",
                "if [ -L $path ]; then echo 'Diretório Stomo não pode ser link simbólico.' >&2; exit 1; fi; " +
                    "mkdir -p $path && " +
                    "chown $uid:$uid $path && " +
                    "chmod 0700 $path && " +
                    "context=\$(/system/bin/ls -Zd ${shellQuote(appFilesDir.absolutePath)}) && " +
                    "context=\${context%% *} && " +
                    "[ -n \"\$context\" ] && " +
                    "chcon \"\$context\" $path"
            ),
            emptyMap(),
            onLog
        )
    }

    private fun requireRoot(onLog: (String) -> Unit) {
        try {
            runRootProcess(
                listOf("/system/bin/sh", "-c", "test \"$(id -u)\" = 0"),
                emptyMap(),
                onLog
            )
            onLog("[OK] Root obrigatório concedido.")
        } catch (error: Exception) {
            throw SecurityException("O acesso root é obrigatório para extrair e compilar a ROM.", error)
        }
    }

    private fun selectedAddonDir(parentDir: File, name: String): File {
        val selected = File(parentDir, name)
        val parentPath = parentDir.canonicalPath + File.separator
        if (!selected.canonicalPath.startsWith(parentPath) || !selected.isDirectory) {
            throw IllegalArgumentException("Seleção de pacote inválida: $name")
        }
        return selected
    }

    private fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"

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
                    throw CancellationException("Build interrompida.").also { it.initCause(error) }
                }
            }
        }
        if (cancellationRequested.get()) {
            throw CancellationException("Build cancelada pelo usuário.")
        }
    }

    private fun resumeBuild() {
        setBuildPaused(false)
    }
}
