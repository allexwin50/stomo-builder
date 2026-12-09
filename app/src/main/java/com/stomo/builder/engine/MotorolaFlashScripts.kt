package com.stomo.builder.engine

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File

internal data class MotorolaFlashStep(
    val operation: String,
    val partition: String?,
    val filename: String?,
    val variable: String?
)

internal data class MotorolaFlashPlan(
    val steps: List<MotorolaFlashStep>
)

object MotorolaFlashScripts {
    private val rebuiltPartitions = listOf("product", "system", "system_ext", "vendor")

    internal fun generate(
        xmlFiles: List<File>,
        outputDir: File,
        partitionSizes: Map<String, Long>,
        identity: RomBuildIdentity,
        onLog: (String) -> Unit
    ) {
        require(xmlFiles.isNotEmpty()) { "Nenhum XML Motorola foi informado." }
        val plans = xmlFiles.map { it to parse(it) }
        plans.forEach { (xmlFile, plan) ->
            val name = xmlFile.nameWithoutExtension
            writeScript(
                File(outputDir, "$name.sh"),
                renderShell(plan, partitionSizes, identity, onLog)
            )
            writeScript(
                File(outputDir, "$name.bat"),
                renderBatch(plan, partitionSizes, identity, onLog)
            )
        }
    }

    private fun parse(xmlFile: File): MotorolaFlashPlan {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)

        val steps = mutableListOf<MotorolaFlashStep>()
        xmlFile.inputStream().use { input ->
            parser.setInput(input, null)
            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == XmlPullParser.START_TAG) {
                    when (parser.name) {
                        "step" -> steps += MotorolaFlashStep(
                            operation = parser.getAttributeValue(null, "operation")?.lowercase().orEmpty(),
                            partition = parser.getAttributeValue(null, "partition"),
                            filename = parser.getAttributeValue(null, "filename"),
                            variable = parser.getAttributeValue(null, "var")
                        )
                    }
                }
                parser.next()
            }
        }
        if (steps.isEmpty()) throw IllegalArgumentException("Nenhum comando <step> encontrado em ${xmlFile.name}.")
        return MotorolaFlashPlan(steps)
    }

    internal fun renderShell(
        plan: MotorolaFlashPlan,
        partitionSizes: Map<String, Long>,
        identity: RomBuildIdentity,
        onLog: (String) -> Unit
    ): String = buildString {
        appendLine("#!/bin/sh")
        appendInstallerHeader(identity, batch = false)
        append(renderCommands(plan.steps, partitionSizes, onLog))
    }

    internal fun renderBatch(
        plan: MotorolaFlashPlan,
        partitionSizes: Map<String, Long>,
        identity: RomBuildIdentity,
        onLog: (String) -> Unit
    ): String = buildString {
        appendLine("@echo off")
        appendInstallerHeader(identity, batch = true)
        renderCommands(plan.steps, partitionSizes, onLog)
            .lineSequence()
            .filter(String::isNotBlank)
            .forEach(::appendLine)
    }

    private fun StringBuilder.appendInstallerHeader(identity: RomBuildIdentity, batch: Boolean) {
        val lines = listOf(
            "STOMO OS",
            "Android version: ${identity.androidVersion}",
            "Device name: ${identity.deviceName}",
            "Device codename: ${identity.deviceCodename}",
            "Maintainer: ${identity.maintainer.ifEmpty { "Not specified" }}"
        ).map(::safeHeaderText)
        if (batch) {
            lines.forEach { appendLine("@echo $it") }
            appendLine("@echo.")
        } else {
            lines.forEach { appendLine("printf '%s\\n' '${shellQuote(it)}'") }
        }
    }

    private fun safeHeaderText(value: String): String = value.map { character ->
        if (character in 'A'..'Z' || character in 'a'..'z' || character in '0'..'9' ||
            character in " ._+-:") {
            character
        } else {
            '_'
        }
    }.joinToString("")

    private fun shellQuote(value: String): String = value.replace("'", "'\\''")

    internal fun renderCommands(
        steps: List<MotorolaFlashStep>,
        partitionSizes: Map<String, Long>,
        onLog: (String) -> Unit
    ): String = buildString {
        steps.filterNot { isSuperFlash(it) || isRebuiltPartitionStep(it) }
            .forEach { appendCommand(this, it, onLog) }
        appendLine("fastboot reboot fastboot")
        require(partitionSizes.keys.all { it in rebuiltPartitions }) {
            "A lista de imagens recompiladas contém uma partição desconhecida."
        }
        val partitionSizesBySlot = rebuiltPartitions.mapNotNull { partition ->
            val size = partitionSizes[partition] ?: return@mapNotNull null
            require(size > 0L && size % 4096L == 0L) {
                "Tamanho inválido para a imagem rebuilt/$partition.img: $size bytes."
            }
            partition to size
        }
        val slots = listOf("a", "b")
        partitionSizesBySlot.forEach { (partition, _) ->
            slots.forEach { slot ->
                appendLine("fastboot delete-logical-partition ${partition}_$slot")
            }
        }
        partitionSizesBySlot.forEach { (partition, _) ->
            slots.forEach { slot ->
                appendLine("fastboot create-logical-partition ${partition}_$slot 0")
            }
        }
        partitionSizesBySlot.forEach { (partition, _) ->
            appendCommand(
                this,
                MotorolaFlashStep("flash", partition, "$partition.img", null),
                onLog
            )
        }
        appendLine("fastboot reboot")
    }

    private fun isSuperFlash(step: MotorolaFlashStep): Boolean =
        step.operation == "flash" &&
            (step.partition.equals("super", ignoreCase = true) ||
                step.filename.orEmpty().substringAfterLast('/').startsWith("super.img"))

    private fun isRebuiltPartitionStep(step: MotorolaFlashStep): Boolean {
        if (step.operation != "flash" && step.operation != "erase") return false
        val partition = step.partition.orEmpty().substringAfterLast('/')
            .removeSuffix("_a").removeSuffix("_b")
        val filename = step.filename.orEmpty().substringAfterLast('/')
            .removeSuffix(".img").removeSuffix("_a").removeSuffix("_b")
        return partition in rebuiltPartitions ||
            (step.operation == "flash" && filename in rebuiltPartitions)
    }

    private fun appendCommand(
        output: StringBuilder,
        step: MotorolaFlashStep,
        onLog: (String) -> Unit
    ) {
        when (step.operation) {
            "flash" -> {
                val partition = requireSafeToken(step.partition, "partition")
                val filename = requireSafeRelativePath(step.filename)
                output.appendLine("fastboot flash $partition $filename")
            }
            "erase" -> {
                val partition = requireSafeToken(step.partition, "partition")
                output.appendLine("fastboot erase $partition")
            }
            "oem" -> {
                val args = step.variable.orEmpty().trim().split(Regex("\\s+")).filter(String::isNotEmpty)
                if (args.isEmpty()) throw IllegalArgumentException("Etapa OEM sem o atributo var.")
                output.appendLine("fastboot oem ${args.joinToString(" ") { requireSafeToken(it, "oem var") }}")
            }
            "getvar" -> {
                val variable = requireSafeToken(step.variable, "var")
                output.appendLine("fastboot getvar $variable")
            }
            else -> onLog("[AVISO] Operação Motorola ignorada: ${step.operation.ifEmpty { "(vazia)" }}")
        }
    }

    private fun writeScript(file: File, body: String) {
        file.writeText(body)
        if (file.extension.equals("sh", ignoreCase = true)) file.setExecutable(true)
    }

    private fun requireSafeToken(value: String?, label: String): String {
        val token = value?.trim().orEmpty()
        if (token.isEmpty() || !token.matches(Regex("[A-Za-z0-9_.-]+"))) {
            throw IllegalArgumentException("Atributo $label inválido no XML Motorola: $value")
        }
        return token
    }

    private fun requireSafeRelativePath(value: String?): String {
        val path = value?.trim().orEmpty()
        if (path.isEmpty() || !path.matches(Regex("[A-Za-z0-9_./-]+")) ||
            path.startsWith('/') || path.split('/').any { it == ".." }) {
            throw IllegalArgumentException("Caminho de imagem inválido no XML Motorola: $value")
        }
        return path
    }
}
package com.stomo.builder.engine

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File

internal data class MotorolaFlashStep(
    val operation: String,
    val partition: String?,
    val filename: String?,
    val variable: String?
)

internal data class MotorolaFlashPlan(
    val steps: List<MotorolaFlashStep>
)

object MotorolaFlashScripts {
    private val rebuiltPartitions = listOf("product", "system", "system_ext", "vendor")

    internal fun generate(
        xmlFiles: List<File>,
        outputDir: File,
        partitionSizes: Map<String, Long>,
        identity: RomBuildIdentity,
        onLog: (String) -> Unit
    ) {
        require(xmlFiles.isNotEmpty()) { "Nenhum XML Motorola foi informado." }
        val plans = xmlFiles.map { it to parse(it) }
        plans.forEach { (xmlFile, plan) ->
            val name = xmlFile.nameWithoutExtension
            writeScript(
                File(outputDir, "$name.sh"),
                renderShell(plan, partitionSizes, identity, onLog)
            )
            writeScript(
                File(outputDir, "$name.bat"),
                renderBatch(plan, partitionSizes, identity, onLog)
            )
        }
    }

    private fun parse(xmlFile: File): MotorolaFlashPlan {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)

        val steps = mutableListOf<MotorolaFlashStep>()
        xmlFile.inputStream().use { input ->
            parser.setInput(input, null)
            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == XmlPullParser.START_TAG) {
                    when (parser.name) {
                        "step" -> steps += MotorolaFlashStep(
                            operation = parser.getAttributeValue(null, "operation")?.lowercase().orEmpty(),
                            partition = parser.getAttributeValue(null, "partition"),
                            filename = parser.getAttributeValue(null, "filename"),
                            variable = parser.getAttributeValue(null, "var")
                        )
                    }
                }
                parser.next()
            }
        }
        if (steps.isEmpty()) throw IllegalArgumentException("Nenhum comando <step> encontrado em ${xmlFile.name}.")
        return MotorolaFlashPlan(steps)
    }

    internal fun renderShell(
        plan: MotorolaFlashPlan,
        partitionSizes: Map<String, Long>,
        identity: RomBuildIdentity,
        onLog: (String) -> Unit
    ): String = buildString {
        appendLine("#!/bin/sh")
        appendInstallerHeader(identity, batch = false)
        append(renderCommands(plan.steps, partitionSizes, onLog))
    }

    internal fun renderBatch(
        plan: MotorolaFlashPlan,
        partitionSizes: Map<String, Long>,
        identity: RomBuildIdentity,
        onLog: (String) -> Unit
    ): String = buildString {
        appendLine("@echo off")
        appendInstallerHeader(identity, batch = true)
        renderCommands(plan.steps, partitionSizes, onLog)
            .lineSequence()
            .filter(String::isNotBlank)
            .forEach(::appendLine)
    }

    private fun StringBuilder.appendInstallerHeader(identity: RomBuildIdentity, batch: Boolean) {
        val lines = listOf(
            "STOMO OS",
            "Android version: ${identity.androidVersion}",
            "Device name: ${identity.deviceName}",
            "Device codename: ${identity.deviceCodename}",
            "Maintainer: ${identity.maintainer.ifEmpty { "Not specified" }}"
        ).map(::safeHeaderText)
        if (batch) {
            lines.forEach { appendLine("@echo $it") }
            appendLine("@echo.")
        } else {
            lines.forEach { appendLine("printf '%s\\n' '${shellQuote(it)}'") }
        }
    }

    private fun safeHeaderText(value: String): String = value.map { character ->
        if (character in 'A'..'Z' || character in 'a'..'z' || character in '0'..'9' ||
            character in " ._+-:") {
            character
        } else {
            '_'
        }
    }.joinToString("")

    private fun shellQuote(value: String): String = value.replace("'", "'\\''")

    internal fun renderCommands(
        steps: List<MotorolaFlashStep>,
        partitionSizes: Map<String, Long>,
        onLog: (String) -> Unit
    ): String = buildString {
        steps.filterNot { isSuperFlash(it) || isRebuiltPartitionStep(it) }
            .forEach { appendCommand(this, it, onLog) }
        appendLine("fastboot reboot fastboot")
        require(partitionSizes.keys.all { it in rebuiltPartitions }) {
            "A lista de imagens recompiladas contém uma partição desconhecida."
        }
        val partitionSizesBySlot = rebuiltPartitions.mapNotNull { partition ->
            val size = partitionSizes[partition] ?: return@mapNotNull null
            require(size > 0L && size % 4096L == 0L) {
                "Tamanho inválido para a imagem rebuilt/$partition.img: $size bytes."
            }
            partition to size
        }
        val slots = listOf("a", "b")
        partitionSizesBySlot.forEach { (partition, _) ->
            slots.forEach { slot ->
                appendLine("fastboot delete-logical-partition ${partition}_$slot")
            }
        }
        partitionSizesBySlot.forEach { (partition, size) ->
            appendLine("fastboot create-logical-partition ${partition}_a $size")
            appendLine("fastboot create-logical-partition ${partition}_b 0")
        }
        partitionSizesBySlot.forEach { (partition, _) ->
            appendCommand(
                this,
                MotorolaFlashStep("flash", partition, "$partition.img", null),
                onLog
            )
        }
        appendLine("fastboot reboot")
    }

    private fun isSuperFlash(step: MotorolaFlashStep): Boolean =
        step.operation == "flash" &&
            (step.partition.equals("super", ignoreCase = true) ||
                step.filename.orEmpty().substringAfterLast('/').startsWith("super.img"))

    private fun isRebuiltPartitionStep(step: MotorolaFlashStep): Boolean {
        if (step.operation != "flash" && step.operation != "erase") return false
        val partition = step.partition.orEmpty().substringAfterLast('/')
            .removeSuffix("_a").removeSuffix("_b")
        val filename = step.filename.orEmpty().substringAfterLast('/')
            .removeSuffix(".img").removeSuffix("_a").removeSuffix("_b")
        return partition in rebuiltPartitions ||
            (step.operation == "flash" && filename in rebuiltPartitions)
    }

    private fun appendCommand(
        output: StringBuilder,
        step: MotorolaFlashStep,
        onLog: (String) -> Unit
    ) {
        when (step.operation) {
            "flash" -> {
                val partition = requireSafeToken(step.partition, "partition")
                val filename = requireSafeRelativePath(step.filename)
                output.appendLine("fastboot flash $partition $filename")
            }
            "erase" -> {
                val partition = requireSafeToken(step.partition, "partition")
                output.appendLine("fastboot erase $partition")
            }
            "oem" -> {
                val args = step.variable.orEmpty().trim().split(Regex("\\s+")).filter(String::isNotEmpty)
                if (args.isEmpty()) throw IllegalArgumentException("Etapa OEM sem o atributo var.")
                output.appendLine("fastboot oem ${args.joinToString(" ") { requireSafeToken(it, "oem var") }}")
            }
            "getvar" -> {
                val variable = requireSafeToken(step.variable, "var")
                output.appendLine("fastboot getvar $variable")
            }
            else -> onLog("[AVISO] Operação Motorola ignorada: ${step.operation.ifEmpty { "(vazia)" }}")
        }
    }

    private fun writeScript(file: File, body: String) {
        file.writeText(body)
        if (file.extension.equals("sh", ignoreCase = true)) file.setExecutable(true)
    }

    private fun requireSafeToken(value: String?, label: String): String {
        val token = value?.trim().orEmpty()
        if (token.isEmpty() || !token.matches(Regex("[A-Za-z0-9_.-]+"))) {
            throw IllegalArgumentException("Atributo $label inválido no XML Motorola: $value")
        }
        return token
    }

    private fun requireSafeRelativePath(value: String?): String {
        val path = value?.trim().orEmpty()
        if (path.isEmpty() || !path.matches(Regex("[A-Za-z0-9_./-]+")) ||
            path.startsWith('/') || path.split('/').any { it == ".." }) {
            throw IllegalArgumentException("Caminho de imagem inválido no XML Motorola: $value")
        }
        return path
    }
}
