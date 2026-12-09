package com.stomo.builder.engine

import com.stomo.builder.model.BuildOptions
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PatchScriptConfiguratorTest {
    private val source = """
        BASE_DIR="/data/DNA" # ROM extraida
        HEAP_SERVICES="-Xmx512m" # services
        HEAP_FRAMEWORK="-Xmx768m" # framework
        PATCH_CAPTURA_TELA=1 # capture
        PATCH_GAMES_SPOOF=1 # games
        PATCH_DOWNGRADE=1 # downgrade
        PATCH_ASSINATURA=1 # signature
        PATCH_ASSINATURA_FRAMEWORK=0 # framework signature
        PATCH_CONFIANCA_RUNTIME=1 # runtime
        BYPASS_PACKAGES="" # packages
        PATCH_REINSTALL_SIG_AUTO=1 # reinstall
        LIMPAR_CACHE_COMPILADA=0 # cache
        LIMPAR_CACHE_FRAMEWORK=0 # framework cache
        EXCLUDE_CAPTURA="motorola/wrap/" # excludes
        MODO_CHECK=0
        echo "script body"
    """.trimIndent()

    @Test
    fun configuresVisiblePatchFlagsAndPreservesScriptParameters() {
        val configured = PatchScriptConfigurator.configure(
            source,
            BuildOptions(),
            File("/data/work/rom")
        )

        assertTrue(configured.contains("BASE_DIR='/data/work/rom' # ROM extraida"))
        assertTrue(configured.contains("PATCH_CAPTURA_TELA='1'"))
        assertTrue(configured.contains("PATCH_GAMES_SPOOF='1'"))
        assertTrue(configured.contains("PATCH_DOWNGRADE='1'"))
        assertTrue(configured.contains("PATCH_ASSINATURA='1'"))
        assertTrue(configured.contains("PATCH_CONFIANCA_RUNTIME='1'"))
        assertTrue(configured.contains("PATCH_REINSTALL_SIG_AUTO='1'"))
        assertTrue(configured.contains("HEAP_SERVICES=\"-Xmx512m\" # services"))
        assertTrue(configured.contains("HEAP_FRAMEWORK=\"-Xmx768m\" # framework"))
        assertTrue(configured.contains("PATCH_ASSINATURA_FRAMEWORK=0 # framework signature"))
        assertTrue(configured.contains("BYPASS_PACKAGES=\"\" # packages"))
        assertTrue(configured.contains("LIMPAR_CACHE_COMPILADA=0 # cache"))
        assertTrue(configured.contains("LIMPAR_CACHE_FRAMEWORK=0 # framework cache"))
        assertTrue(configured.contains("EXCLUDE_CAPTURA=\"motorola/wrap/\" # excludes"))
        assertTrue(configured.contains("MODO_CHECK=0"))
        assertTrue(configured.endsWith("echo \"script body\""))
    }

    @Test
    fun keepsInactivePatchOptionsDisabled() {
        val configured = PatchScriptConfigurator.configure(
            source,
            BuildOptions(
                patchRuntimeTrust = false,
                patchReinstallAuto = true,
                patchGamesSpoof = false
            ),
            File("/data/work/rom")
        )

        assertTrue(configured.contains("PATCH_GAMES_SPOOF='0'"))
        assertTrue(configured.contains("PATCH_CONFIANCA_RUNTIME='0'"))
        assertTrue(configured.contains("PATCH_REINSTALL_SIG_AUTO='1'"))
        assertTrue(configured.contains("PATCH_ASSINATURA_FRAMEWORK=0 # framework signature"))
        assertTrue(configured.contains("BYPASS_PACKAGES=\"\" # packages"))
        assertTrue(configured.contains("LIMPAR_CACHE_COMPILADA=0 # cache"))
        assertTrue(configured.contains("LIMPAR_CACHE_FRAMEWORK=0 # framework cache"))
        assertTrue(configured.contains("EXCLUDE_CAPTURA=\"motorola/wrap/\" # excludes"))
        assertTrue(configured.contains("HEAP_SERVICES=\"-Xmx512m\" # services"))
        assertTrue(configured.contains("HEAP_FRAMEWORK=\"-Xmx768m\" # framework"))
        assertTrue(configured.contains("MODO_CHECK=0"))
    }

    @Test
    fun changesOnlyWorkspaceAndExistingPatchFlags() {
        val configured = PatchScriptConfigurator.configure(
            source,
            BuildOptions(),
            File("/data/work/rom")
        )
        val changedLines = source.lines().zip(configured.lines())
            .filter { (original, updated) -> original != updated }
        val changedAssignments = changedLines.map { (_, updated) ->
            Regex("""^([A-Z_]+)=""").find(updated)?.groupValues?.get(1)
                ?: error("Unexpected non-assignment line change: $updated")
        }.toSet()

        assertEquals(7, changedLines.size)
        assertEquals(
            setOf(
                "BASE_DIR",
                "PATCH_CAPTURA_TELA",
                "PATCH_GAMES_SPOOF",
                "PATCH_DOWNGRADE",
                "PATCH_ASSINATURA",
                "PATCH_CONFIANCA_RUNTIME",
                "PATCH_REINSTALL_SIG_AUTO"
            ),
            changedAssignments
        )
    }

    @Test
    fun configuresTheBundledScriptWithoutChangingPatchMethods() {
        val scriptFile = listOf(
            File("src/main/assets/scripts/00-patch_stomo_unificado.sh"),
            File("app/src/main/assets/scripts/00-patch_stomo_unificado.sh")
        ).firstOrNull { it.isFile }
            ?: error("Bundled unified patch script is missing.")
        val original = scriptFile.readText()
        val configured = PatchScriptConfigurator.configure(
            original,
            BuildOptions(patchGamesSpoof = false),
            File("/data/STOMO/workspace/extracted")
        )

        assertTrue(original.contains("BASE_DIR=\"/data/DNA\""))
        assertTrue(configured.contains("BASE_DIR='/data/STOMO/workspace/extracted'"))
        assertTrue(configured.contains("PATCH_GAMES_SPOOF='0'"))
        assertTrue(configured.contains("LIMPAR_CACHE_COMPILADA=0"))
        assertTrue(configured.contains("LIMPAR_CACHE_FRAMEWORK=0"))
        assertTrue(configured.contains("PATCH_ASSINATURA_FRAMEWORK=0"))
        assertTrue(configured.contains("GamesPropsUtils;->setProps"))
        assertTrue(configured.contains("GamesPropsConfig"))
    }
}
