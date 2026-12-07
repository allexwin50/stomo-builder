package com.stomo.builder.engine

import com.stomo.builder.model.BuildOptions
import java.io.File

internal object PatchScriptConfigurator {
    fun configure(source: String, options: BuildOptions, baseDir: File): String {
        val values = linkedMapOf(
            "BASE_DIR" to baseDir.absolutePath,
            "HEAP_SERVICES" to "-Xmx512m",
            "HEAP_FRAMEWORK" to "-Xmx768m",
            "PATCH_CAPTURA_TELA" to flag(options.patchScreenCapture),
            "PATCH_GAMES_SPOOF" to flag(options.patchGamesSpoof),
            "PATCH_DOWNGRADE" to flag(options.patchDowngrade),
            "PATCH_ASSINATURA" to flag(options.patchSignatureInstall),
            "PATCH_ASSINATURA_FRAMEWORK" to "0",
            "PATCH_CONFIANCA_RUNTIME" to flag(options.patchRuntimeTrust),
            "BYPASS_PACKAGES" to "",
            "PATCH_REINSTALL_SIG_AUTO" to flag(options.patchReinstallAuto),
            "LIMPAR_CACHE_COMPILADA" to "0",
            "LIMPAR_CACHE_FRAMEWORK" to "0",
            "EXCLUDE_CAPTURA" to "motorola/wrap/",
            "MODO_CHECK" to "0"
        )

        var configured = source
        values.forEach { (name, value) ->
            val assignment = Regex("(?m)^(${Regex.escape(name)}=)(\\S+)(.*)$")
            val matches = assignment.findAll(configured).count()
            require(matches == 1) {
                "A configuração $name deve aparecer exatamente uma vez no script."
            }
            configured = assignment.replace(configured) { match ->
                "${match.groupValues[1]}${shellQuote(value)}${match.groupValues[3]}"
            }
        }
        return configured
    }

    private fun flag(enabled: Boolean): String = if (enabled) "1" else "0"

    private fun shellQuote(value: String): String {
        require('\n' !in value && '\r' !in value) {
            "Os valores das opções não podem conter quebras de linha."
        }
        return "'${value.replace("'", "'\\''")}'"
    }
}
