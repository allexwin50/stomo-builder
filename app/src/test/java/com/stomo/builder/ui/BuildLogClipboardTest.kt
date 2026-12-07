package com.stomo.builder.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildLogClipboardTest {
    @Test
    fun keepsCompleteLogWhenItFitsClipboardLimit() {
        val lines = listOf("[INIT] Build started", "[RESULTADO] Build concluída.")

        val payload = buildLogClipboardPayload(lines, "[INFO] Truncated")

        assertEquals(lines.joinToString("\n"), payload.text)
        assertFalse(payload.truncated)
    }

    @Test
    fun limitsLargeLogToFinalLinesAndMarksItAsTruncated() {
        val lines = listOf(
            "BEGIN-" + "x".repeat(150_000),
            "[ERRO FATAL] Final failure"
        )

        val payload = buildLogClipboardPayload(lines, "[INFO] Truncated")

        assertTrue(payload.truncated)
        assertTrue(payload.text.length <= MAX_CLIPBOARD_LOG_CHARS)
        assertTrue(payload.text.startsWith("[INFO] Truncated\n"))
        assertTrue(payload.text.endsWith("[ERRO FATAL] Final failure"))
        assertFalse(payload.text.contains("BEGIN-"))
    }
}
