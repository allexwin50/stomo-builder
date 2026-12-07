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
    val steps: List<MotorolaFlashStep>,
    val expectedProduct: String? = null
)

object MotorolaFlashScripts {
    private val rebuiltPartitions = listOf("product", "system", "system_ext", "vendor")

    fun generate(
        xmlFiles: List<File>,
        outputDir: File,
        partitionSizes: Map<String, Long>,
        onLog: (String) -> Unit
    ) {
        require(xmlFiles.isNotEmpty()) { "Nenhum XML Motorola foi informado." }
        val plans = xmlFiles.map { it to parse(it) }
        plans.forEach { (xmlFile, plan) ->
            val name = xmlFile.nameWithoutExtension
            writeScript(
                File(outputDir, "$name.sh"),
                renderShell(plan, partitionSizes, onLog)
            )
            writeScript(
                File(outputDir, "$name.bat"),
                renderBatch(plan, partitionSizes, onLog)
            )
        }
    }

    private fun parse(xmlFile: File): MotorolaFlashPlan {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)

        val steps = mutableListOf<MotorolaFlashStep>()
        var expectedProduct: String? = null
        xmlFile.inputStream().use { input ->
            parser.setInput(input, null)
            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == XmlPullParser.START_TAG) {
                    when (parser.name) {
                        "phone_model" -> expectedProduct =
                            parser.getAttributeValue(null, "model")?.trim()?.takeIf(String::isNotEmpty)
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
        return MotorolaFlashPlan(steps, expectedProduct)
    }

    private fun renderShell(
        plan: MotorolaFlashPlan,
        partitionSizes: Map<String, Long>,
        onLog: (String) -> Unit
    ): String =
        "#!/bin/sh\nset -e\n" +
            renderCommands(plan.steps, partitionSizes, onLog, expectedProduct = plan.expectedProduct)

    internal fun renderBatch(
        plan: MotorolaFlashPlan,
        partitionSizes: Map<String, Long>,
        onLog: (String) -> Unit
    ): String = buildString {
        appendLine("@echo off")
        renderCommands(
            plan.steps,
            partitionSizes,
            onLog,
            batch = true,
            expectedProduct = plan.expectedProduct
        )
            .lineSequence()
            .filter(String::isNotBlank)
            .forEach { command ->
                appendLine(command)
                appendLine("if errorlevel 1 exit /b 1")
            }
    }

    internal fun renderCommands(
        steps: List<MotorolaFlashStep>,
        partitionSizes: Map<String, Long>,
        onLog: (String) -> Unit,
        batch: Boolean = false,
        expectedProduct: String? = null
    ): String = buildString {
        expectedProduct?.let { model ->
            val safeModel = requireSafeToken(model, "model").lowercase()
            if (batch) {
                appendLine("set \"DEVICE_PRODUCT=\"")
                appendLine("for /f \"tokens=2 delims=:\" %%A in ('fastboot getvar product 2^>^&1 ^| findstr /C:\"product:\"') do set \"DEVICE_PRODUCT=%%A\"")
                appendLine("set \"DEVICE_PRODUCT=%DEVICE_PRODUCT: =%\"")
                appendLine("if /I not \"%DEVICE_PRODUCT%\"==\"$safeModel\" (echo Incompatible device. Expected $safeModel, detected %DEVICE_PRODUCT%. & exit /b 1)")
            } else {
                appendLine("device_product=$(fastboot getvar product 2>&1 | sed -n 's/.*product: *//p' | tr -d '\\r' | tr '[:upper:]' '[:lower:]')")
                appendLine("[ \"$device_product\" = \"$safeModel\" ] || { echo \"Incompatible device: expected $safeModel, detected ${'$'}{device_product:-unknown}.\" >&2; exit 1; }")
            }
        }
        steps.filterNot(::isSuperFlash).forEach { appendCommand(this, it, onLog) }
        appendLine("fastboot reboot fastboot")
        val partitionSizesByName = rebuiltPartitions.map { partition ->
            val size = partitionSizes[partition]
                ?: throw IllegalArgumentException("Tamanho da imagem rebuilt/$partition.img ausente.")
            require(size > 0L && size % 4096L == 0L) {
                "Tamanho inválido para a imagem rebuilt/$partition.img: $size bytes."
            }
            partition to size
        }

        if (batch) {
            appendLine("set \"CURRENT_SLOT=\"")
            appendLine("for /f \"tokens=2 delims=:\" %%A in ('fastboot getvar current-slot 2^>^&1 ^| findstr /C:\"current-slot:\"') do set \"CURRENT_SLOT=%%A\"")
            appendLine("set \"CURRENT_SLOT=%CURRENT_SLOT: =%\"")
            appendLine("if /I not \"%CURRENT_SLOT%\"==\"a\" if /I not \"%CURRENT_SLOT%\"==\"b\" (echo Could not determine active slot. Aborting. & exit /b 1)")
        } else {
            appendLine("current_slot=$(fastboot getvar current-slot 2>&1 | sed -n 's/.*current-slot: *//p' | tr -d '\\r')")
            appendLine("case \"$current_slot\" in a|b) ;; *) echo \"Could not determine active slot. Aborting.\" >&2; exit 1 ;; esac")
        }

        partitionSizesByName.forEach { (partition, size) ->
            val slot = if (batch) "%CURRENT_SLOT%" else "$current_slot"
            appendLine("fastboot resize-logical-partition ${partition}_$slot $size")
        }
        partitionSizesByName.forEach { (partition, _) ->
            val slot = if (batch) "%CURRENT_SLOT%" else "$current_slot"
            appendLine("fastboot flash ${partition}_$slot $partition.img")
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
