package com.stomo.builder.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildLogPresentationTest {
    @Test
    fun consoleKeepsStagesAndImportantOutcomesButHidesVerboseProgress() {
        assertTrue(shouldShowBuildLogInConsole(">>> [7/11] Copiando arquivos..."))
        assertTrue(shouldShowBuildLogInConsole("[AVISO] Nenhum vbmeta encontrado."))
        assertTrue(shouldShowBuildLogInConsole("[ERRO FATAL] Falha na build."))
        assertTrue(shouldShowBuildLogInConsole("ERRO: conteúdo da imagem difere."))
        assertTrue(shouldShowBuildLogInConsole("[RESULTADO] Build concluída."))
        assertFalse(shouldShowBuildLogInConsole("Processing app/SystemUI.apk ..."))
        assertFalse(shouldShowBuildLogInConsole("[INFO] Arquivos temporários removidos."))
    }

    @Test
    fun showsAndHighlightsErrorEntries() {
        listOf(
            "[ERRO] Falha ao compilar.",
            "[ERRO FATAL] Falha na build.",
            "ERROR: image validation failed",
            "Exception while unpacking image",
            "FALHA ao verificar imagem"
        ).forEach { line ->
            assertTrue(shouldShowBuildLogInConsole(line))
            assertTrue(isErrorBuildLogLine(line))
        }
        assertFalse(isErrorBuildLogLine("[AVISO] Nenhum vbmeta encontrado."))
    }

    @Test
    fun keepsSuccessfulBuildActionSummaryVisibleWithoutErrorStyling() {
        val line = "Concluido: 2 ok, 0 pulado(s)/com erro."

        assertTrue(shouldShowBuildLogInConsole(line))
        assertFalse(isErrorBuildLogLine(line))
    }
}
