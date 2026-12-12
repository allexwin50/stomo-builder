package com.stomo.builder.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildLogClipboardTest {
    @Test
    fun copiesOnlySuccessSummaryWhenBuildSucceeds() {
        val lines = listOf(
            "[INIT] Iniciando compilação da Stomo...",
            ">>> [1/11] Preparando a Stock ROM...",
            ">>> [11/11] Empacotando o arquivo ZIP final da ROM...",
            "[RESULTADO] Compilação concluída com sucesso.",
            "[RESULTADO] Arquivo salvo em: Download/STOMO_BUILD/Stomo-edge.zip",
            "[RESULTADO] Tempo total de compilação: 2m 10s",
            "[LOG] Registro completo salvo em: Download/STOMO_BUILD/StomoBuilder_20261211_120000_000.log"
        )

        val payload = buildLogClipboardPayload(lines, "[INFO] Truncated")

        assertEquals(
            listOf(
                "[RESULTADO] Compilação concluída com sucesso.",
                "[RESULTADO] Arquivo salvo em: Download/STOMO_BUILD/Stomo-edge.zip",
                "[RESULTADO] Tempo total de compilação: 2m 10s"
            ).joinToString("\n"),
            payload.text
        )
        assertFalse(payload.truncated)
    }

    @Test
    fun copiesOnlyRootErrorAndFatalLineWhenBuildFails() {
        val lines = listOf(
            "[INIT] Iniciando compilação da Stomo...",
            ">>> [9/11] Recompilando as 4 imagens finais...",
            "- system: recompilando como erofs...",
            "ERRO: mkfs.erofs falhou",
            "[ERRO FATAL] sh falhou com código 1.",
            "[RESULTADO] Compilação interrompida por erro.",
            "[RESULTADO] Tempo total de compilação: 45s",
            "[LOG] Registro completo salvo em: Download/STOMO_BUILD/StomoBuilder_20261211_120000_000.log"
        )

        val payload = buildLogClipboardPayload(lines, "[INFO] Truncated")

        assertEquals(
            "ERRO: mkfs.erofs falhou\n[ERRO FATAL] sh falhou com código 1.",
            payload.text
        )
        assertFalse(payload.truncated)
    }

    @Test
    fun copiesOnlyFatalLineWhenNoPreviousErrorExists() {
        val lines = listOf(
            "[INIT] Iniciando compilação da Stomo...",
            ">>> [1/11] Preparando a Stock ROM...",
            "[ERRO FATAL] Nenhum super.img encontrado na Stock.",
            "[RESULTADO] Compilação interrompida por erro.",
            "[LOG] Registro completo salvo em: Download/STOMO_BUILD/StomoBuilder_20261211_120000_000.log"
        )

        val payload = buildLogClipboardPayload(lines, "[INFO] Truncated")

        assertEquals("[ERRO FATAL] Nenhum super.img encontrado na Stock.", payload.text)
        assertFalse(payload.truncated)
    }

    @Test
    fun limitsOversizedErrorLineAndMarksItAsTruncated() {
        val lines = listOf(
            "[INIT] Build started",
            "[ERRO FATAL] " + "x".repeat(150_000) + " Final failure"
        )

        val payload = buildLogClipboardPayload(lines, "[INFO] Truncated")

        assertTrue(payload.truncated)
        assertTrue(payload.text.length <= MAX_CLIPBOARD_LOG_CHARS)
        assertTrue(payload.text.startsWith("[INFO] Truncated\n"))
        assertTrue(payload.text.endsWith("Final failure"))
    }
}
