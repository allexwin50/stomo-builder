package com.stomo.builder.engine

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import com.stomo.builder.model.BuildOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

data class AddonPackageCatalog(
    val androidVersions: List<String>,
    val deviceVariants: List<String>
)

private data class PartitionSourceInfo(
    val originalSize: Long,
    val fsType: FsType
)

class StomoEngine(private val context: Context) {

    private val appFilesDir = context.filesDir
    private val nativeLibDir = context.applicationInfo.nativeLibraryDir
    private val scriptsDir = File(appFilesDir, "scripts")
    private val stomoRoot = File("/data/STOMO/com.stomo.builder")
    private val workRoot = File(stomoRoot, "workspace")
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
    val buildOutputDir = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
        "STOMO_BUILD"
    )
    val decompiledImagesDir = File(buildOutputDir, "decompiled")

    private val zipBin = File(nativeLibDir, "libzip.so").absolutePath
    private val sevenZipBin = File(nativeLibDir, "lib7z.so").absolutePath
    private val simg2imgBin = File(nativeLibDir, "libsimg2img.so").absolutePath
    private val img2simgBin = File(nativeLibDir, "libimg2simg.so").absolutePath
    private val lpunpackBin = File(nativeLibDir, "liblpunpack.so").absolutePath
    private val extractErofsBin = File(nativeLibDir, "libfsckerofs.so").absolutePath
    private val mkfsErofsBin = File(nativeLibDir, "libmkfserofs.so").absolutePath
    private val mke2fsBin = File(nativeLibDir, "libmke2fs.so").absolutePath
    private val apktoolJar = File(scriptsDir, "apktool.jar")

    suspend fun prepareAddonPackages(
        stomoBaseUri: Uri?,
        stomoDevicesUri: Uri?,
        onLog: (String) -> Unit
    ): AddonPackageCatalog = withContext(Dispatchers.IO) {
        cancellationRequested.set(false)
        requireRoot(onLog)
        prepareStomoStorage(onLog)
        runRootProcess(
            listOf("rm", "-rf", addonRoot.absolutePath),
            emptyMap(),
            onLog,
            allowDuringCancellation = true
        )
        if (!addonRoot.mkdirs() && !addonRoot.isDirectory) {
            throw IllegalStateException("Não foi possível criar ${addonRoot.absolutePath}.")
        }
        if (stomoBaseUri != null) {
            extractZipFromUri(stomoBaseUri, baseAddonDir, "Stomo Base", onLog)
        }
        if (stomoDevicesUri != null) {
            extractZipFromUri(stomoDevicesUri, devicesAddonDir, "Stomo Devices", onLog)
        }

        AddonPackageCatalog(
            androidVersions = baseAddonDir.listFiles()
                .orEmpty()
                .filter { it.isDirectory && it.name.matches(Regex("android_\\d+")) }
                .map { it.name }
                .sorted(),
            deviceVariants = devicesAddonDir.listFiles()
                .orEmpty()
                .filter { it.isDirectory }
                .map { it.name }
                .sorted()
        )
    }

    suspend fun prepareEnvironment(onLog: (String) -> Unit) = withContext(Dispatchers.IO) {
        scriptsDir.mkdirs()
        val assetsToCopy = listOf(
            "bin/apktool.jar" to "apktool.jar",
            "bin/mke2fs.conf" to "mke2fs.conf",
            "scripts/00-patch_stomo_unificado.sh" to "00-patch_stomo_unificado.sh",
            "scripts/01-debloater.sh" to "01-debloater.sh",
            "scripts/02-optimizations.sh" to "02-optimizations.sh",
            "scripts/03-fix_wallpapers.sh" to "03-fix_wallpapers.sh",
            "scripts/04-export_decompiled.sh" to "04-export_decompiled.sh"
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
            path == "/data/STOMO" ||
                path == buildOutputDir.absolutePath ||
                path == decompiledImagesDir.absolutePath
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
                "file://$path",
                "-t",
                "resource/folder"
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

            runRootProcess(listOf("rm", "-rf", workRoot.absolutePath), emptyMap(), onLog)
            superWorkDir.mkdirs()
            stockRawDir.mkdirs()
            extractedDir.mkdirs()
            romOutputDir.mkdirs()
            imageWorkDir.mkdirs()

            onLog(">>> [1/11] Extraindo a Stock: arquivos originais e sparsechunks de super...")
            unzipStockToBuildDirs(stockUri, romOutputDir, stockRawDir, onLog)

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
                    ?: throw IllegalStateException("Nenhum super.img ou sparsechunk encontrado na Stock.")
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

            onLog(">>> [4/11] Extraindo o conteúdo das quatro imagens e preservando metadados...")
            val targetPartitions = listOf("product_a", "system_a", "system_ext_a", "vendor_a")
            val partitionTypes = linkedMapOf<String, PartitionSourceInfo>()
            for (partition in targetPartitions) {
                checkBuildCancellation()
                val imageFile = File(superWorkDir, "$partition.img")
                if (!imageFile.isFile) {
                    throw IllegalStateException("$partition.img não encontrada no slot _a de super.")
                }
                val originalSize = imageFile.length()
                val fsType = FilesystemDetector.detect(imageFile)
                val partitionDir = File(extractedDir, partition.removeSuffix("_a")).apply { mkdirs() }
                onLog("[FS] $partition.img -> $fsType")
                when (fsType) {
                    FsType.EROFS -> runRootProcess(
                        listOf(
                            extractErofsBin,
                            "--extract=${partitionDir.absolutePath}",
                            "--preserve",
                            "--xattrs",
                            "--overwrite",
                            imageFile.absolutePath
                        ),
                        emptyMap(),
                        onLog
                    )
                    FsType.EXT4 -> extractWithRootMount(imageFile, partitionDir, onLog)
                    FsType.F2FS -> throw IllegalStateException(
                        "A recompilação de imagens F2FS ainda não é suportada: $partition."
                    )
                    FsType.UNKNOWN -> throw IllegalStateException("Tipo de filesystem desconhecido em $partition.img.")
                }
                partitionTypes[partition] = PartitionSourceInfo(originalSize, fsType)
                deleteWorkspacePath(imageFile, onLog)
            }
            deleteWorkspacePath(superWorkDir, onLog)
            val fileContexts = if (partitionTypes.values.any { it.fsType == FsType.EROFS }) {
                prepareErofsFileContexts(onLog)
            } else {
                null
            }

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
                options.patchRuntimeTrust ||
                options.patchFrameworkSignature
            if (hasJarPatches) {
                runScript("00-patch_stomo_unificado.sh", scriptEnv, onLog, asRoot = true)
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

            onLog("[INFO] Exportando as partições decompiladas para inspeção...")
            exportDecompiledPartitions(onLog)

            val flashXml = findStockFile("flashfile.xml")
            val serviceXml = findStockFile("servicefile.xml")
            if (flashXml.parentFile.canonicalPath != serviceXml.parentFile.canonicalPath) {
                throw IllegalStateException("flashfile.xml e servicefile.xml devem estar na mesma pasta da Stock.")
            }
            val firmwareDir = flashXml.parentFile

            onLog(">>> [9/11] Recompilando as quatro imagens como sparse...")
            compilePartitionImages(partitionTypes, firmwareDir, fileContexts, onLog)
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val finalFilename = RomArchiveNaming.createFilename(
                buildPropFile = File(extractedDir, "product/etc/build.prop"),
                filesystemTypes = partitionTypes.values.map { it.fsType },
                timestamp = timestamp
            )
            onLog("[INFO] Nome da ROM definido com o build.prop e filesystem(s) detectado(s): $finalFilename")
            deleteWorkspacePath(extractedDir, onLog)
            deleteWorkspacePath(imageWorkDir, onLog)

            onLog(">>> [10/11] Patcheando os vbmetas...")
            if (options.patchVbmeta) {
                romOutputDir.walkTopDown()
                    .filter { it.isFile && it.name.startsWith("vbmeta") && it.name.endsWith(".img") }
                    .forEach { vbmeta ->
                        checkBuildCancellation()
                        val patched = VbmetaPatcher.patch(vbmeta)
                        onLog(if (patched) "[OK] VBMeta patcheado: ${vbmeta.name}" else "[AVISO] VBMeta ignorado: ${vbmeta.name}")
                    }
            } else {
                onLog("[INFO] Patch de VBMeta desativado.")
            }

            onLog("Gerando scripts Fastboot .sh/.bat a partir dos XML da Stock...")
            MotorolaFlashScripts.generate(listOf(flashXml, serviceXml), firmwareDir, onLog)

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
        allowDuringCancellation: Boolean = false
    ) {
        val rootEnv = env + mapOf(
            "LD_LIBRARY_PATH" to nativeLibDir,
            "PATH" to listOf(
                "/system/bin",
                "/system/xbin",
                "/system_ext/bin",
                "/product/bin",
                "/vendor/bin",
                "/vendor/xbin",
                "/apex/com.android.art/bin",
                "/apex/com.android.runtime/bin",
                nativeLibDir
            ).joinToString(File.pathSeparator)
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

    private fun extractWithRootMount(imgFile: File, outDir: File, onLog: (String) -> Unit) {
        onLog("[INFO] Montando ${imgFile.name} como somente leitura para preservar metadados...")
        val tmpMnt = File(workRoot, "mnt_${imgFile.nameWithoutExtension}").apply { mkdirs() }
        val mountPath = shellQuote(tmpMnt.absolutePath)
        val copyPath = shellQuote(outDir.absolutePath)
        val imagePath = shellQuote(imgFile.absolutePath)
        val script = """
            mount -o ro,loop $imagePath $mountPath || exit 1
            rm -rf $copyPath
            copy_status=${'$'}?
            if [ ${'$'}copy_status -eq 0 ]; then
                cp -a $mountPath $copyPath
                copy_status=${'$'}?
            fi
            umount $mountPath
            umount_status=${'$'}?
            [ ${'$'}copy_status -eq 0 ] || exit ${'$'}copy_status
            exit ${'$'}umount_status
        """.trimIndent()
        runRootProcess(listOf("/system/bin/sh", "-c", script), emptyMap(), onLog)
        deleteWorkspacePath(tmpMnt, onLog)
    }

    private fun unzipStockToBuildDirs(
        stockUri: Uri,
        outputDir: File,
        superDir: File,
        onLog: (String) -> Unit
    ) {
        if (DocumentsContract.isTreeUri(stockUri)) {
            copyStockFolderToBuildDirs(stockUri, outputDir, superDir, onLog)
            return
        }
        extractZipFromUri(stockUri, outputDir, "Stock ROM", onLog)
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

    private fun copyStockFolderToBuildDirs(
        treeUri: Uri,
        outputDir: File,
        superDir: File,
        onLog: (String) -> Unit
    ) {
        onLog("[INFO] Copiando os arquivos da pasta Stock selecionada...")
        val rootDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
        copyStockFolderContents(treeUri, rootDocumentId, "", outputDir, superDir)
    }

    private fun copyStockFolderContents(
        treeUri: Uri,
        parentDocumentId: String,
        relativeParent: String,
        outputDir: File,
        superDir: File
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
                val destinationRoot = if (isSuperInput) superDir else outputDir
                val destination = File(destinationRoot, relativePath)
                val destinationPath = destinationRoot.canonicalPath + File.separator
                if (!destination.canonicalPath.startsWith(destinationPath)) {
                    throw SecurityException("Caminho inválido na pasta Stock: $relativePath")
                }

                if (isDirectory) {
                    if (!isSuperInput && !destination.isDirectory && !destination.mkdirs()) {
                        throw IllegalStateException("Não foi possível criar ${destination.absolutePath}.")
                    }
                    copyStockFolderContents(
                        treeUri,
                        documentId,
                        relativePath,
                        outputDir,
                        superDir
                    )
                } else {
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

    private fun copySelectedBaseAddons(
        stomoBaseUri: Uri?,
        baseVersion: String?,
        onLog: (String) -> Unit
    ) {
        if (stomoBaseUri != null) {
            onLog("Copiando arquivos comuns de Stomo Base...")
            baseAddonDir.listFiles().orEmpty()
                .filterNot { it.isDirectory && it.name.matches(Regex("android_\\d+")) }
                .forEach { copyAddonSource(it, extractedDir, includeFolderName = true, onLog = onLog) }
            if (baseVersion != null) {
                val versionDir = selectedAddonDir(baseAddonDir, baseVersion)
                onLog("Copiando arquivos específicos de $baseVersion...")
                copyAddonSource(versionDir, extractedDir, includeFolderName = false, onLog = onLog)
            }
        } else {
            onLog("[INFO] Stomo Base não foi selecionado.")
        }
    }

    private fun copySelectedDeviceAddons(
        stomoDevicesUri: Uri?,
        deviceVariant: String?,
        onLog: (String) -> Unit
    ) {
        if (stomoDevicesUri != null && deviceVariant != null) {
            val deviceDir = selectedAddonDir(devicesAddonDir, deviceVariant)
            onLog("Copiando arquivos exclusivos de $deviceVariant...")
            copyAddonSource(deviceDir, extractedDir, includeFolderName = false, onLog = onLog)
        } else {
            onLog("[INFO] Nenhuma variante Stomo Devices foi selecionada.")
        }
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

    private fun compilePartitionImages(
        partitionTypes: Map<String, PartitionSourceInfo>,
        firmwareDir: File,
        fileContexts: File?,
        onLog: (String) -> Unit
    ) {
        for ((partition, source) in partitionTypes) {
            checkBuildCancellation()
            val (originalSize, fsType) = source
            val partitionDir = File(extractedDir, partition.removeSuffix("_a"))
            val rawImage = File(imageWorkDir, "$partition.raw.img")
            val imageName = "${partition.removeSuffix("_a")}.img"
            val sparseImage = File(firmwareDir, imageName)
            rawImage.delete()
            sparseImage.delete()

            when (fsType) {
                FsType.EROFS -> {
                    val contextsFile = fileContexts
                        ?: throw IllegalStateException("Arquivo de contextos SELinux ausente para $partition.")
                    runRootProcess(
                        listOf(
                            mkfsErofsBin,
                            "-z", "lz4",
                            "--file-contexts=${contextsFile.absolutePath}",
                            "--mount-point=${partition.removeSuffix("_a")}",
                            rawImage.absolutePath,
                            partitionDir.absolutePath
                        ),
                        emptyMap(),
                        onLog
                    )
                    if (rawImage.length() < originalSize) {
                        runRootProcess(
                            listOf("truncate", "-s", originalSize.toString(), rawImage.absolutePath),
                            emptyMap(),
                            onLog
                        )
                    }
                }
                FsType.EXT4 -> {
                    val blockSize = 4096L
                    val originalBlockCount = originalSize / blockSize
                    if (originalBlockCount == 0L || originalSize % blockSize != 0L) {
                        throw IllegalStateException("Tamanho inválido para recriar a partição EXT4 $partition.")
                    }
                    var entryCount = 0L
                    val minimumSizeBytes = partitionDir.walkTopDown().fold(16L * 1024 * 1024) { total, entry ->
                        entryCount++
                        total + (if (entry.isFile) entry.length() else 0L) + blockSize
                    }
                    val requiredBlockCount = (minimumSizeBytes + blockSize - 1) / blockSize
                    val blockCount = maxOf(originalBlockCount, requiredBlockCount)
                    val inodeCount = maxOf(16L, entryCount + maxOf(1024L, entryCount / 10))
                    runRootProcess(
                        listOf(
                            mke2fsBin,
                            "-F",
                            "-t", "ext4",
                            "-b", blockSize.toString(),
                            "-N", inodeCount.toString(),
                            "-m", "0",
                            "-d", partitionDir.absolutePath,
                            "-E", "root_owner=0:0",
                            rawImage.absolutePath,
                            blockCount.toString()
                        ),
                        mapOf("MKE2FS_CONFIG" to File(scriptsDir, "mke2fs.conf").absolutePath),
                        onLog
                    )
                }
                FsType.F2FS -> throw IllegalStateException(
                    "A recompilação de imagens F2FS ainda não é suportada: $partition."
                )
                FsType.UNKNOWN -> throw IllegalStateException("Filesystem desconhecido ao compilar $partition.")
            }

            if (!rawImage.isFile || rawImage.length() == 0L || rawImage.length() % 4096L != 0L) {
                throw IllegalStateException("A imagem raw recompilada de $partition tem tamanho inválido.")
            }
            if (FilesystemDetector.detect(rawImage) != fsType) {
                throw IllegalStateException("A validação do filesystem recompilado de $partition falhou.")
            }
            runRootProcess(
                listOf(img2simgBin, rawImage.absolutePath, sparseImage.absolutePath),
                emptyMap(),
                onLog
            )
            if (!sparseImage.isFile || sparseImage.length() == 0L) {
                throw IllegalStateException("A imagem sparse recompilada de $partition não foi gerada.")
            }
            if (!isAndroidSparseImage(sparseImage)) {
                throw IllegalStateException("${sparseImage.name} não contém um cabeçalho Android sparse válido.")
            }
            onLog("[OK] ${sparseImage.name} gerada (${sparseImage.length()} bytes sparse).")
            deleteWorkspacePath(rawImage, onLog)
            // product/etc/build.prop is read after all images are rebuilt to name the final ZIP.
            if (partition != "product_a") {
                deleteWorkspacePath(partitionDir, onLog)
            }
        }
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

    private fun exportDecompiledPartitions(onLog: (String) -> Unit) {
        val parent = decompiledImagesDir.parentFile
            ?: throw IllegalStateException("Diretório de exportação das imagens inválido.")
        val stagingDir = File(parent, "${decompiledImagesDir.name}.tmp")
        val sourceDirs = listOf("product", "system", "system_ext", "vendor")
            .map { File(extractedDir, it) }
        if (sourceDirs.any { !it.isDirectory }) {
            onLog("[AVISO] Não foi possível exportar as partições extraídas: pastas incompletas.")
            return
        }
        try {
            runRootProcess(
                listOf(
                    "/system/bin/sh",
                    File(scriptsDir, "04-export_decompiled.sh").absolutePath,
                    extractedDir.absolutePath,
                    stagingDir.absolutePath,
                    decompiledImagesDir.absolutePath
                ),
                emptyMap(),
                onLog
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            onLog(
                "[AVISO] Não foi possível exportar as partições decompiladas: " +
                    "${error.message ?: "erro desconhecido"}"
            )
            return
        }
        onLog("[OK] Partições extraídas disponíveis em ${decompiledImagesDir.absolutePath}")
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
        if (!directory.deleteRecursively() || directory.exists()) {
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

    private fun prepareErofsFileContexts(onLog: (String) -> Unit): File {
        val contextFiles = extractedDir.walkTopDown()
            .filter {
                it.isFile && (it.name == "file_contexts" || it.name.endsWith("_file_contexts"))
            }
            .sortedBy { it.absolutePath }
            .toList()
        if (contextFiles.isEmpty()) {
            throw IllegalStateException(
                "Nenhum arquivo de contextos SELinux foi encontrado nas partições extraídas."
            )
        }

        val combinedFile = File(workRoot, "erofs_file_contexts")
        FileOutputStream(combinedFile).bufferedWriter(Charsets.UTF_8).use { writer ->
            contextFiles.forEach { contextFile ->
                contextFile.bufferedReader(Charsets.UTF_8).useLines { lines ->
                    lines.forEach { line ->
                        writer.appendLine(line)
                    }
                }
            }
        }
        if (combinedFile.length() == 0L) {
            throw IllegalStateException("Os arquivos de contextos SELinux encontrados estão vazios.")
        }
        onLog("[SELINUX] ${contextFiles.size} arquivos de contextos preparados para recriar EROFS.")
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

    private fun findStockFile(name: String): File =
        romOutputDir.walkTopDown().firstOrNull {
            it.isFile && it.name.equals(name, ignoreCase = true)
        } ?: throw IllegalStateException("$name não encontrado na Stock ROM.")

    private fun extractZipFromUri(
        uri: Uri,
        destination: File,
        label: String,
        onLog: (String) -> Unit
    ) {
        val archive = File.createTempFile("stomo-import-", ".zip", appFilesDir)
        var extractionFailure: Exception? = null
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Não foi possível abrir o ZIP de $label.")
            input.use { source ->
                FileOutputStream(archive).use { target ->
                    copyWithCancellation(source, target)
                }
            }

            onLog("[INFO] Extraindo $label em ${destination.absolutePath} com os modos do arquivo ZIP.")
            runRootProcess(listOf("rm", "-rf", destination.absolutePath), emptyMap(), onLog)
            if (!destination.mkdirs() && !destination.isDirectory) {
                throw IllegalStateException("Não foi possível criar ${destination.absolutePath}.")
            }
            runRootProcess(
                listOf(
                    sevenZipBin,
                    "x",
                    "-y",
                    "-o${destination.absolutePath}",
                    archive.absolutePath
                ),
                emptyMap(),
                onLog
            )
        } catch (error: Exception) {
            extractionFailure = error
            throw error
        } finally {
            if (archive.exists() && !archive.delete()) {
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
        val buffer = ByteArray(256 * 1024)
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
