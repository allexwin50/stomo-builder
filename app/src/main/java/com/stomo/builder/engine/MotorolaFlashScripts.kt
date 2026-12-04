package com.stomo.builder.engine

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File

private data class MotorolaFlashStep(
    val operation: String,
    val partition: String?,
    val filename: String?,
    val variable: String?
)

private data class MotorolaFlashPlan(
    val model: String?,
    val steps: List<MotorolaFlashStep>
)

object MotorolaFlashScripts {
    private val customPartitions = listOf("product_a", "system_a", "system_ext_a", "vendor_a")
    private val dataPartitions = setOf("userdata", "metadata")

    fun generate(xmlFiles: List<File>, outputDir: File, onLog: (String) -> Unit) {
        require(xmlFiles.isNotEmpty()) { "Nenhum XML Motorola foi informado." }
        val plans = xmlFiles.map { it to parse(it) }
        plans.forEach { (xmlFile, plan) ->
            val name = xmlFile.nameWithoutExtension
            writeScript(File(outputDir, "$name.sh"), renderShell(plan, onLog))
            writeScript(File(outputDir, "$name.bat"), renderBatch(plan, onLog))
        }
        val wipeSteps = plans.flatMap { (_, plan) ->
            plan.steps.filter(::isDataWipe)
        }
        if (wipeSteps.isNotEmpty()) {
            val wipePlan = MotorolaFlashPlan(
                model = plans.firstNotNullOfOrNull { it.second.model },
                steps = wipeSteps
            )
            writeScript(
                File(outputDir, "wipe-data.sh"),
                renderShell(wipePlan, onLog, wipeSteps, includeCustomPartitions = false)
            )
            writeScript(
                File(outputDir, "wipe-data.bat"),
                renderBatch(wipePlan, onLog, wipeSteps, includeCustomPartitions = false)
            )
            onLog("[INFO] Wipe de userdata/metadata disponível separadamente em wipe-data.sh e wipe-data.bat.")
        }
    }

    private fun parse(xmlFile: File): MotorolaFlashPlan {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)

        var model: String? = null
        val steps = mutableListOf<MotorolaFlashStep>()
        xmlFile.inputStream().use { input ->
            parser.setInput(input, null)
            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == XmlPullParser.START_TAG) {
                    when (parser.name) {
                        "phone_model" -> model = parser.getAttributeValue(null, "model")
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
        return MotorolaFlashPlan(model, steps)
    }

    private fun renderShell(
        plan: MotorolaFlashPlan,
        onLog: (String) -> Unit,
        steps: List<MotorolaFlashStep> = plan.steps.filterNot(::isDataWipe),
        includeCustomPartitions: Boolean = true
    ): String = buildString {
        appendLine("#!/usr/bin/env bash")
        appendLine("set -eu")
        appendLine("cd \"\$(dirname \"\$0\")\"")
        appendLine("FASTBOOT=\"\${FASTBOOT:-fastboot}\"")
        appendLine("command -v \"\$FASTBOOT\" >/dev/null 2>&1 || { echo \"fastboot não encontrado\" >&2; exit 1; }")
        appendLine(modelCheckShell(plan.model))
        val orderedSteps = if (includeCustomPartitions) withCustomPartitionFlashes(steps) else steps
        orderedSteps.forEach { appendCommand(this, it, onLog) }
    }

    private fun renderBatch(
        plan: MotorolaFlashPlan,
        onLog: (String) -> Unit,
        steps: List<MotorolaFlashStep> = plan.steps.filterNot(::isDataWipe),
        includeCustomPartitions: Boolean = true
    ): String = buildString {
        appendLine("@echo off")
        appendLine("setlocal")
        appendLine("cd /d \"%~dp0\"")
        appendLine("if not defined FASTBOOT set \"FASTBOOT=fastboot\"")
        appendLine("where \"%FASTBOOT%\" >nul 2>nul || (echo fastboot nao encontrado & exit /b 1)")
        appendLine(modelCheckBatch(plan.model))
        val orderedSteps = if (includeCustomPartitions) withCustomPartitionFlashes(steps) else steps
        orderedSteps.forEach { appendCommand(this, it, onLog, batch = true) }
        appendLine("endlocal")
    }

    private fun appendCommand(
        output: StringBuilder,
        step: MotorolaFlashStep,
        onLog: (String) -> Unit,
        batch: Boolean = false
    ) {
        val fastboot = if (batch) "%FASTBOOT%" else "\"\$FASTBOOT\""
        val failFast = if (batch) " || exit /b 1" else ""
        when (step.operation) {
            "flash" -> {
                val partition = requireSafeToken(step.partition, "partition")
                val filename = requireSafeRelativePath(step.filename)
                output.appendLine("$fastboot flash ${quote(partition, batch)} ${quote(filename, batch)}$failFast")
            }
            "erase" -> {
                val partition = requireSafeToken(step.partition, "partition")
                output.appendLine("$fastboot erase ${quote(partition, batch)}$failFast")
            }
            "oem" -> {
                val args = step.variable.orEmpty().trim().split(Regex("\\s+")).filter(String::isNotEmpty)
                if (args.isEmpty()) throw IllegalArgumentException("Etapa OEM sem o atributo var.")
                output.appendLine(
                    "$fastboot oem ${args.joinToString(" ") { quote(requireSafeToken(it, "oem var"), batch) }}$failFast"
                )
            }
            "getvar" -> {
                val variable = requireSafeToken(step.variable, "var")
                output.appendLine("$fastboot getvar ${quote(variable, batch)}$failFast")
            }
            else -> onLog("[AVISO] Operação Motorola ignorada: ${step.operation.ifEmpty { "(vazia)" }}")
        }
    }

    private fun modelCheckShell(model: String?): String {
        if (model.isNullOrBlank()) return ""
        val safeModel = requireSafeToken(model, "model")
        return """
            product=("${'$'}FASTBOOT" getvar product 2>&1 | sed -n 's/.*product: *//p' | tr -d '\r')
            if [ "${'$'}product" != '${safeModel}' ]; then
                echo "Dispositivo incompativel: esperado ${safeModel}, detectado ${'$'}{product:-desconhecido}" >&2
                exit 1
            fi
        """.trimIndent()
    }

    private fun modelCheckBatch(model: String?): String {
        if (model.isNullOrBlank()) return ""
        val safeModel = requireSafeToken(model, "model")
        return """
            set "PRODUCT="
            for /f "tokens=2 delims=:" %%A in ('%FASTBOOT% getvar product 2^>^&1 ^| findstr /C:"product:"') do set "PRODUCT=%%A"
            set "PRODUCT=%PRODUCT: =%"
            if /I not "%PRODUCT%"=="$safeModel" (
              echo Dispositivo incompativel: esperado $safeModel, detectado %PRODUCT%
              exit /b 1
            )
        """.trimIndent()
    }

    private fun isSuperFlash(step: MotorolaFlashStep): Boolean =
        step.operation == "flash" &&
            (step.partition.equals("super", ignoreCase = true) ||
                step.filename.orEmpty().substringAfterLast('/').startsWith("super.img"))

    private fun withCustomPartitionFlashes(steps: List<MotorolaFlashStep>): List<MotorolaFlashStep> {
        val customSteps = customPartitions.map {
            MotorolaFlashStep("flash", it, "$it.img", null)
        }
        val firstSuper = steps.indexOfFirst(::isSuperFlash)
        if (firstSuper >= 0) {
            return buildList {
                addAll(steps.take(firstSuper))
                addAll(customSteps)
                addAll(steps.drop(firstSuper).filterNot(::isSuperFlash))
            }
        }
        val modeClear = steps.indexOfFirst {
            it.operation == "oem" && it.variable.orEmpty().startsWith("fb_mode_clear")
        }
        val insertion = if (modeClear >= 0) modeClear else steps.size
        return buildList {
            addAll(steps.take(insertion))
            addAll(customSteps)
            addAll(steps.drop(insertion))
        }
    }

    private fun isDataWipe(step: MotorolaFlashStep): Boolean =
        step.operation == "erase" && step.partition in dataPartitions

    private fun writeScript(file: File, body: String) {
        val content = if (file.extension.equals("sh", ignoreCase = true) &&
            file.nameWithoutExtension == "wipe-data") {
            val prompt = """
                echo "ATENCAO: isso apagara userdata e metadata."
                printf "Digite WIPE para continuar: "
                read confirmation
                [ "${'$'}confirmation" = "WIPE" ] || { echo "Cancelado."; exit 1; }
            """.trimIndent()
            body.replace("set -eu\n", "set -eu\n$prompt\n")
        } else if (file.extension.equals("bat", ignoreCase = true) &&
            file.nameWithoutExtension == "wipe-data") {
            val prompt = """
                echo ATENCAO: isso apagara userdata e metadata.
                set /p "CONFIRM=Digite WIPE para continuar: "
                if /I not "%CONFIRM%"=="WIPE" (echo Cancelado. & exit /b 1)
            """.trimIndent()
            body.replace("setlocal\n", "setlocal\n$prompt\n")
        } else {
            body
        }
        file.writeText(content)
        if (file.extension.equals("sh", ignoreCase = true)) file.setExecutable(true)
    }

    private fun quote(value: String, batch: Boolean): String =
        if (batch) "\"$value\"" else "'${value.replace("'", "'\\''")}'"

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
