package com.stomo.builder.engine

import java.io.File
import java.util.Properties

internal data class RomBuildIdentity(
    val androidVersion: String,
    val deviceName: String,
    val deviceCodename: String,
    val maintainer: String
)

internal data class RomArchiveMetadata(
    val filename: String,
    val identity: RomBuildIdentity
)

internal object RomArchiveNaming {
    private val filesystemLabels = listOf(
        FsType.EROFS to "EROFS",
        FsType.EXT4 to "EXT4",
        FsType.F2FS to "F2FS"
    )

    fun createFilename(
        buildPropFile: File,
        filesystemTypes: Iterable<FsType>,
        timestamp: String,
        maintainer: String = ""
    ): String = createMetadata(buildPropFile, filesystemTypes, timestamp, maintainer).filename

    fun createMetadata(
        buildPropFile: File,
        filesystemTypes: Iterable<FsType>,
        timestamp: String,
        maintainer: String
    ): RomArchiveMetadata {
        val resolvedBuildProp = if (buildPropFile.isFile) {
            buildPropFile
        } else {
            buildPropFile.parentFile?.parentFile?.let { productDir ->
                productDir.walkTopDown()
                    .filter { it.isFile && it.name == "build.prop" }
                    .firstOrNull { it.absolutePath.endsWith("/etc/build.prop") }
            } ?: buildPropFile
        }
        if (!resolvedBuildProp.isFile) {
            throw IllegalStateException("build.prop não encontrado na partição product: ${buildPropFile.absolutePath}")
        }
        val properties = Properties()
        resolvedBuildProp.bufferedReader(Charsets.UTF_8).use { properties.load(it) }

        fun rawRequiredProperty(key: String): String {
            val value = properties.getProperty(key)?.trim().orEmpty()
            if (value.isEmpty()) {
                throw IllegalStateException("Propriedade $key ausente ou vazia em product/etc/build.prop.")
            }
            return value
        }

        fun filenameProperty(key: String): String {
            val value = rawRequiredProperty(key)
            val safeValue = value.map { character ->
                if (character.code < 0x20 || character.code == 0x7f ||
                    character in "/\\:*?\"<>|") {
                    '_'
                } else {
                    character
                }
            }.joinToString("").replace(Regex("\\s+"), "_").trim('.', ' ')
            if (safeValue.isEmpty() || safeValue == "." || safeValue == "..") {
                throw IllegalStateException("Propriedade $key não contém um valor válido para nome de arquivo.")
            }
            return safeValue
        }

        require(maintainer.isEmpty() || maintainer.matches(Regex("[A-Za-z0-9_-]+"))) {
            "O mantenedor deve conter somente letras sem acento, números, hífen ou sublinhado."
        }
        val detectedTypes = filesystemTypes.toSet()
        if (detectedTypes.isEmpty() || FsType.UNKNOWN in detectedTypes) {
            throw IllegalStateException("Não foi possível determinar o filesystem da ROM.")
        }
        val filesystemTag = filesystemLabels
            .filter { (fsType, _) -> fsType in detectedTypes }
            .joinToString("-") { (_, label) -> label }

        if (!timestamp.matches(Regex("\\d{8}_\\d{6}"))) {
            throw IllegalArgumentException("Data/hora inválida para o nome da ROM: $timestamp")
        }

        val deviceName = rawRequiredProperty("ro.product.product.model")
        val productName = rawRequiredProperty("ro.product.product.name")
        val androidVersion = rawRequiredProperty("ro.product.build.version.release")
        val deviceCodename = sequenceOf(
            "ro.product.device",
            "ro.product.product.device",
            "ro.build.product"
        ).mapNotNull { properties.getProperty(it)?.trim()?.takeIf(String::isNotEmpty) }
            .firstOrNull()
            ?: productName
        val identity = RomBuildIdentity(
            androidVersion = androidVersion,
            deviceName = deviceName,
            deviceCodename = deviceCodename,
            maintainer = maintainer
        )
        val filenameParts = mutableListOf(
            "Stomo",
            filenameProperty("ro.product.product.model"),
            filenameProperty("ro.product.product.name"),
            filenameProperty("ro.product.build.version.release"),
            "build-tip-$filesystemTag",
            filenameProperty("ro.product.build.id")
        )
        if (maintainer.isNotEmpty()) filenameParts += "Maintainer-$maintainer"
        filenameParts += timestamp
        return RomArchiveMetadata(filenameParts.joinToString("-") + ".zip", identity)
    }
}
