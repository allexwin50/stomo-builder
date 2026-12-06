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

private data class MotorolaFlashPlan(
    val steps: List<MotorolaFlashStep>
)

object MotorolaFlashScripts {
    private val rebuiltPartitions = listOf("product", "system", "system_ext", "vendor")

    fun generate(
        xmlFiles: List<File>,
        outputDir: File,
        originalPartitionSizes: Map<String, Long>,
        partitionSizes: Map<String, Long>,
        onLog: (String) -> Unit
    ) {
        require(xmlFiles.isNotEmpty()) { "Nenhum XML Motorola foi informado." }
        val plans = xmlFiles.map { it to parse(it) }
        plans.forEach { (xmlFile, plan) ->
            val name = xmlFile.nameWithoutExtension
            writeScript(
                File(outputDir, "$name.sh"),
                renderShell(plan, originalPartitionSizes, partitionSizes, onLog)
            )
            writeScript(
                File(outputDir, "$name.bat"),
                renderBatch(plan, originalPartitionSizes, partitionSizes, onLog)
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

    private fun renderShell(
        plan: MotorolaFlashPlan,
        originalPartitionSizes: Map<String, Long>,
        partitionSizes: Map<String, Long>,
        onLog: (String) -> Unit
    ): String = renderCommands(plan.steps, originalPartitionSizes, partitionSizes, onLog)

    private fun renderBatch(
        plan: MotorolaFlashPlan,
        originalPartitionSizes: Map<String, Long>,
        partitionSizes: Map<String, Long>,
        onLog: (String) -> Unit
    ): String = renderCommands(plan.steps, originalPartitionSizes, partitionSizes, onLog)

    internal fun renderCommands(
        steps: List<MotorolaFlashStep>,
        originalPartitionSizes: Map<String, Long>,
        partitionSizes: Map<String, Long>,
        onLog: (String) -> Unit
    ): String = buildString {
        steps.filterNot(::isSuperFlash).forEach { appendCommand(this, it, onLog) }
        appendLine("fastboot reboot fastboot")
        val resizeCommands = rebuiltPartitions.mapNotNull { partition ->
            val originalSize = originalPartitionSizes[partition]
                ?: throw IllegalArgumentException("Tamanho original da partição $partition ausente.")
            val size = partitionSizes[partition]
                ?: throw IllegalArgumentException("Tamanho da imagem rebuilt/$partition.img ausente.")
            require(size > 0L && size % 4096L == 0L) {
                "Tamanho inválido para a imagem rebuilt/$partition.img: $size bytes."
            }
            if (size == originalSize) null else Triple(partition, originalSize, size)
        }
        (resizeCommands.filter { (_, originalSize, size) -> size < originalSize } +
            resizeCommands.filter { (_, originalSize, size) -> size > originalSize })
            .forEach { (partition, _, size) ->
                appendLine("fastboot resize-logical-partition $partition $size")
            }
        rebuiltPartitions.forEach { partition ->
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
