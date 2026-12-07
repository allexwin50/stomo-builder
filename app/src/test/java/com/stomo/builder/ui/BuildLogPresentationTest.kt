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
}
