package com.stomo.builder.engine

import android.content.Context
import android.net.Uri
import android.os.Environment
import com.stomo.builder.model.BuildOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class AddonPackageCatalog(
    val androidVersions: List<String>,
    val deviceVariants: List<String>
)

class StomoEngine(private val context: Context) {

    private val appFilesDir = context.filesDir
    private val nativeLibDir = context.applicationInfo.nativeLibraryDir
    private val scriptsDir = File(appFilesDir, "scripts")
    private val workRoot = File(appFilesDir, "stomo_workspace")
    private val addonRoot = File(appFilesDir, "stomo_addons")
    private val baseAddonDir = File(addonRoot, "base")
    private val devicesAddonDir = File(addonRoot, "devices")
    val extractedDir = File(workRoot, "extracted")
    private val stockRawDir = File(workRoot, "stock_raw")
    private val superWorkDir = File(workRoot, "super_work")
    private val cancellationRequested = AtomicBoolean(false)
    private val runningProcess = AtomicReference<Process?>(null)

    private val zipBin = File(nativeLibDir, "libzip.so").absolutePath
    private val simg2imgBin = File(nativeLibDir, "libsimg2img.so").absolutePath
    private val lpunpackBin = File(nativeLibDir, "liblpunpack.so").absolutePath
    private val extractErofsBin = File(nativeLibDir, "libextract_erofs.so").absolutePath
    private val sevenZipBin = File(nativeLibDir, "lib7z.so").absolutePath
    private val apktoolJar = File(scriptsDir, "apktool.jar")

    suspend fun prepareAddonPackages(
        stomoBaseUri: Uri?,
        stomoDevicesUri: Uri?
    ): AddonPackageCatalog = withContext(Dispatchers.IO) {
        cancellationRequested.set(false)
        addonRoot.deleteRecursively()
        if (stomoBaseUri != null) {
            baseAddonDir.mkdirs()
            unzipFromUri(stomoBaseUri, baseAddonDir)
        }
        if (stomoDevicesUri != null) {
            devicesAddonDir.mkdirs()
            unzipFromUri(stomoDevicesUri, devicesAddonDir)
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
        runningProcess.get()?.destroyForcibly()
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
        cancellationRequested.set(false)
        prepareEnvironment(onLog)

        workRoot.deleteRecursively()
        stockRawDir.mkdirs()
        superWorkDir.mkdirs()
        extractedDir.mkdirs()

            // 1. Extrair Stock ROM
            onLog(">>> [1/7] Extraindo Stock ROM selecionada...")
            onLog("Extraindo apenas super.img/sparsechunks e imagens vbmeta necessárias...")
            unzipFromUri(stockUri, stockRawDir) { entry ->
                val fileName = entry.name.substringAfterLast('/')
                !entry.isDirectory && (
                    fileName == "super.img" ||
                        fileName.startsWith("super.img_sparsechunk") ||
                        (fileName.startsWith("vbmeta") && fileName.endsWith(".img"))
                    )
            }

        // 2. Mesclar super_sparsechunks
        onLog(">>> [2/7] Localizando e mesclando super_sparsechunks...")
        val sparseChunks = stockRawDir.walkTopDown()
            .filter { it.isFile && it.name.startsWith("super.img_sparsechunk") }
            .sortedBy { it.name.substringAfterLast(".").toIntOrNull() ?: 0 }
            .toList()

        val superImg = File(superWorkDir, "super.img")
        if (sparseChunks.isNotEmpty()) {
            onLog("Encontrados ${sparseChunks.size} sparsechunks. Mesclando com simg2img...")
            val cmd = mutableListOf(simg2imgBin)
            cmd.addAll(sparseChunks.map { it.absolutePath })
            cmd.add(superImg.absolutePath)
            runProcess(cmd, emptyMap(), onLog)
        } else {
            val rawSuper = stockRawDir.walkTopDown().firstOrNull { it.name == "super.img" }
                ?: throw IllegalStateException("Nenhum super_sparsechunk ou super.img encontrado na Stock!")
            rawSuper.copyTo(superImg, overwrite = true)
        }

        // 3. Extrair imagens do slot _a da super.img
        onLog(">>> [3/7] Extraindo partições _a (product, system, system_ext, vendor)...")
        runProcess(listOf(lpunpackBin, superImg.absolutePath, superWorkDir.absolutePath), emptyMap(), onLog)

        // 4. Detectar Filesystem e extrair conteudo
        onLog(">>> [4/7] Identificando sistema de arquivos e extraindo imagens...")
        val targetPartitions = listOf("product_a", "system_a", "system_ext_a", "vendor_a")
        for (part in targetPartitions) {
            val imgFile = File(superWorkDir, "$part.img")
            if (!imgFile.exists()) {
                throw IllegalStateException("$part.img não encontrada na super.img.")
            }
            val cleanName = part.removeSuffix("_a")
            val partOutDir = File(extractedDir, cleanName).apply { mkdirs() }
            val fsType = FilesystemDetector.detect(imgFile)
            onLog("[FS] $part.img -> $fsType")

            when (fsType) {
                FsType.EROFS -> {
                    runProcess(
                        listOf(extractErofsBin, "-i", imgFile.absolutePath, "-o", partOutDir.absolutePath, "-x"),
                        emptyMap(),
                        onLog
                    )
                }
                FsType.EXT4 -> {
                    if (File(sevenZipBin).exists()) {
                        runProcess(listOf(sevenZipBin, "x", imgFile.absolutePath, "-o${partOutDir.absolutePath}", "-y"), emptyMap(), onLog)
                    } else {
                        extractWithRootMount(imgFile, partOutDir, onLog)
                    }
                }
                FsType.F2FS -> {
                    extractWithRootMount(imgFile, partOutDir, onLog)
                }
                FsType.UNKNOWN -> throw IllegalStateException("Tipo de imagem desconhecido em $part.img.")
            }
        }

        // 5. Mesclar conteúdo comum e as variantes selecionadas
        if (stomoBaseUri != null) {
            onLog(">>> [5/7] Mesclando conteúdo comum de Stomo Base...")
            baseAddonDir.listFiles().orEmpty()
                .filterNot { it.isDirectory && it.name.matches(Regex("android_\\d+")) }
                .forEach { mergeContents(it, extractedDir) }

            stomoBaseVersion?.let { version ->
                val versionDir = selectedAddonDir(baseAddonDir, version)
                onLog("Mesclando arquivos de $version...")
                mergeContents(versionDir, extractedDir)
            }
        }
        if (stomoDevicesUri != null && stomoDeviceVariant != null) {
            val deviceDir = selectedAddonDir(devicesAddonDir, stomoDeviceVariant)
            onLog(">>> [5/7] Mesclando arquivos exclusivos de $stomoDeviceVariant...")
            mergeContents(deviceDir, extractedDir)
        }

        // 6. Rodar scripts adaptados
        val baseEnv = options.toEnvironmentMap().toMutableMap().apply {
            put("STOMO_WORK_DIR", extractedDir.absolutePath)
            put("STOMO_APKTOOL_JAR", apktoolJar.absolutePath)
            put("STOMO_ZIP_BIN", zipBin)
        }

        if (options.enableDebloater) {
            onLog(">>> [6/7] Rodando 01-debloater.sh...")
            runScript("01-debloater.sh", baseEnv, onLog)
        }

        onLog(">>> [6/7] Rodando 00-patch_stomo_unificado.sh...")
        runScript("00-patch_stomo_unificado.sh", baseEnv, onLog)

        onLog(">>> [6/7] Rodando 02-optimizations.sh...")
        runScript("02-optimizations.sh", baseEnv, onLog)

        if (options.fixWallpapers) {
            onLog(">>> [6/7] Rodando 03-fix_wallpapers.sh...")
            runScript("03-fix_wallpapers.sh", baseEnv, onLog)
        }

        // 7. Patch nos vbmetas e exportacao
        val vbmetaOutDir = File(extractedDir, "vbmeta_patched").apply { mkdirs() }
        if (options.patchVbmeta) {
            onLog(">>> [7/7] Aplicando patch nos arquivos vbmeta...")
            stockRawDir.walkTopDown()
                .filter { it.isFile && it.name.startsWith("vbmeta") && it.name.endsWith(".img") }
                .forEach { vb ->
                    val destVb = File(vbmetaOutDir, vb.name)
                    vb.copyTo(destVb, overwrite = true)
                    val ok = VbmetaPatcher.patch(destVb)
                    onLog(if (ok) "[OK] VBMeta patcheado: ${vb.name}" else "[--] Ignorado: ${vb.name}")
                }
        }

        val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        val finalZip = File(downloadsDir, "StomoROM_Build_$stamp.zip")
        onLog(">>> Empacotando resultado final em ${finalZip.absolutePath}...")
        try {
            zipDirectory(extractedDir, finalZip)
        } catch (e: CancellationException) {
            finalZip.delete()
            throw e
        }

        onLog("=== BUILD STOMO CONCLUÍDA! Salvo em Downloads/${finalZip.name} ===")
        finalZip
    }

    private fun runScript(scriptName: String, env: Map<String, String>, onLog: (String) -> Unit) {
        val scriptFile = File(scriptsDir, scriptName)
        runProcess(listOf("/system/bin/sh", scriptFile.absolutePath, extractedDir.absolutePath), env, onLog)
    }

    private fun runProcess(command: List<String>, env: Map<String, String>, onLog: (String) -> Unit) {
        checkBuildCancellation()
        val pb = ProcessBuilder(command).redirectErrorStream(true)
        pb.environment().putAll(env)
        val existingLibraryPath = pb.environment()["LD_LIBRARY_PATH"]
        pb.environment()["LD_LIBRARY_PATH"] = listOfNotNull(nativeLibDir, existingLibraryPath)
            .filter { it.isNotBlank() }
            .joinToString(File.pathSeparator)
        val process = pb.start()
        runningProcess.set(process)
        try {
            if (cancellationRequested.get()) process.destroyForcibly()
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    checkBuildCancellation()
                    onLog(line)
                }
            }
            val exitCode = process.waitFor()
            checkBuildCancellation()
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

    private fun extractWithRootMount(imgFile: File, outDir: File, onLog: (String) -> Unit) {
        onLog("[INFO] Montando ${imgFile.name} via su...")
        val tmpMnt = File(workRoot, "mnt_${imgFile.nameWithoutExtension}").apply { mkdirs() }
        val cmd = "mount -o ro,loop ${imgFile.absolutePath} ${tmpMnt.absolutePath} && cp -a ${tmpMnt.absolutePath}/. ${outDir.absolutePath}/ && umount ${tmpMnt.absolutePath}"
        runProcess(listOf("su", "-c", cmd), emptyMap(), onLog)
    }

    private fun unzipFromUri(
        uri: Uri,
        destDir: File,
        shouldExtract: (ZipEntry) -> Boolean = { true }
    ) {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Não foi possível abrir o arquivo ZIP selecionado.")
        input.use {
            ZipInputStream(it.buffered()).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    checkBuildCancellation()
                    if (!shouldExtract(entry)) {
                        zis.closeEntry()
                        entry = zis.nextEntry
                        continue
                    }
                    val outFile = File(destDir, entry.name)
                    val destinationPath = destDir.canonicalPath + File.separator
                    if (!outFile.canonicalPath.startsWith(destinationPath)) {
                        throw SecurityException("Zip Path Traversal bloqueado: ${entry.name}")
                    }
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { fos ->
                            copyWithCancellation(zis, fos)
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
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

    private fun mergeContents(sourceDir: File, destDir: File) {
        checkBuildCancellation()
        if (sourceDir.isFile) {
            sourceDir.inputStream().use { input ->
                File(destDir, sourceDir.name).outputStream().use { output ->
                    copyWithCancellation(input, output)
                }
            }
            return
        }
        sourceDir.walkTopDown().forEach { source ->
            checkBuildCancellation()
            if (source == sourceDir) return@forEach
            val target = File(destDir, source.relativeTo(sourceDir).path)
            if (source.isDirectory) {
                target.mkdirs()
            } else {
                target.parentFile?.mkdirs()
                source.inputStream().use { input ->
                    target.outputStream().use { output ->
                        copyWithCancellation(input, output)
                    }
                }
            }
        }
    }

    private fun zipDirectory(sourceDir: File, zipFile: File) {
        ZipOutputStream(FileOutputStream(zipFile).buffered()).use { zos ->
            sourceDir.walkTopDown().filter { it.isFile }.forEach { file ->
                checkBuildCancellation()
                val relPath = file.relativeTo(sourceDir).path
                zos.putNextEntry(ZipEntry(relPath))
                file.inputStream().use { copyWithCancellation(it, zos) }
                zos.closeEntry()
            }
        }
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
        if (cancellationRequested.get()) {
            throw CancellationException("Build cancelada pelo usuário.")
        }
    }
}
