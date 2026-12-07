package com.stomo.builder.engine

import java.io.File
import java.util.Properties

internal object RomArchiveNaming {
    private val filesystemLabels = listOf(
        FsType.EROFS to "EROFS",
        FsType.EXT4 to "EXT4",
        FsType.F2FS to "F2FS"
    )

    fun createFilename(
        buildPropFile: File,
        filesystemTypes: Iterable<FsType>,
        timestamp: String
    ): String {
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

        fun requiredProperty(key: String): String {
            val value = properties.getProperty(key)?.trim().orEmpty()
            if (value.isEmpty()) {
                throw IllegalStateException("Propriedade $key ausente ou vazia em product/etc/build.prop.")
            }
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
        return listOf(
            "Stomo",
            requiredProperty("ro.product.product.model"),
            requiredProperty("ro.product.product.name"),
            requiredProperty("ro.product.build.version.release"),
            "build-tip-$filesystemTag",
            requiredProperty("ro.product.build.id"),
            timestamp
        ).joinToString("-") + ".zip"
    }
}
