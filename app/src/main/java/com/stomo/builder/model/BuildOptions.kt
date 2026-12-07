package com.stomo.builder.model

import java.io.Serializable

data class BuildOptions(
    val patchScreenCapture: Boolean = true,
    val patchGamesSpoof: Boolean = true,
    val patchDowngrade: Boolean = true,
    val patchSignatureInstall: Boolean = true,
    val patchRuntimeTrust: Boolean = true,
    val patchReinstallAuto: Boolean = true,
    val patchFrameworkSignature: Boolean = false,
    val bypassPackages: String = "",
    val cleanCompiledCache: Boolean = false,
    val cleanFrameworkCache: Boolean = false,
    val excludeCapture: String = "motorola/wrap/",
    val servicesHeap: String = "-Xmx512m",
    val frameworkHeap: String = "-Xmx768m",
    val patchCheckOnly: Boolean = false,
    val enableDebloater: Boolean = true,
    val debloatCarrier: Boolean = true,
    val optBuildProp: Boolean = true,
    val optSysconfig: Boolean = true,
    val optXmlGames: Boolean = true,
    val optRemoveOemCrypto: Boolean = true,
    val fixWallpapers: Boolean = true,
    val patchVbmeta: Boolean = true
) : Serializable {
    fun toEnvironmentMap(): Map<String, String> = mapOf(
        "PATCH_CAPTURA_TELA" to if (patchScreenCapture) "1" else "0",
        "PATCH_GAMES_SPOOF" to if (patchGamesSpoof) "1" else "0",
        "PATCH_DOWNGRADE" to if (patchDowngrade) "1" else "0",
        "PATCH_ASSINATURA" to if (patchSignatureInstall) "1" else "0",
        "PATCH_CONFIANCA_RUNTIME" to if (patchRuntimeTrust) "1" else "0",
        "PATCH_REINSTALL_SIG_AUTO" to if (patchReinstallAuto) "1" else "0",
        "PATCH_ASSINATURA_FRAMEWORK" to if (patchFrameworkSignature) "1" else "0",
        "BYPASS_PACKAGES" to bypassPackages.trim(),
        "OPT_DEBLOAT_CARRIER" to if (debloatCarrier) "1" else "0",
        "OPT_BUILD_PROP" to if (optBuildProp) "1" else "0",
        "OPT_SYSCONFIG" to if (optSysconfig) "1" else "0",
        "OPT_XML_GAMES" to if (optXmlGames) "1" else "0",
        "OPT_REMOVE_OEMCRYPTO" to if (optRemoveOemCrypto) "1" else "0"
    )
}
