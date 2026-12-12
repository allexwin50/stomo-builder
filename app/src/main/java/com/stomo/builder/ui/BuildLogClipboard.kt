package com.stomo.builder.ui

internal const val MAX_CLIPBOARD_LOG_CHARS = 128 * 1024

internal data class BuildLogClipboardPayload(
    val text: String,
    val truncated: Boolean
)

private val genericProcessFailurePattern = Regex(
    """(?i)(?:falhou com c[oó]digo|failed with exit code|fall[oó] con c[oó]digo)\s+-?\d+"""
)

private fun isFatalBuildLine(line: String): Boolean =
    line.startsWith("[ERRO FATAL]", ignoreCase = true) ||
        line.startsWith("[FATAL ERROR]", ignoreCase = true) ||
        line.startsWith("[ERROR FATAL]", ignoreCase = true)

private fun isFailureResultLine(line: String): Boolean =
    line.startsWith("[RESULTADO] Compilação interrompida", ignoreCase = true) ||
        line.startsWith("[RESULT] Build failed", ignoreCase = true) ||
        line.startsWith("[RESULTADO] Compilación detenida", ignoreCase = true)

private fun isSuccessStartLine(line: String): Boolean =
    line.startsWith("[RESULTADO] Compilação concluída", ignoreCase = true) ||
        line.startsWith("[RESULT] Build completed", ignoreCase = true) ||
        line.startsWith("[RESULTADO] Compilación completada", ignoreCase = true) ||
        line.startsWith("=== BUILD STOMO CONCLUÍDA", ignoreCase = true) ||
        line.startsWith("=== STOMO BUILD COMPLETE", ignoreCase = true) ||
        line.startsWith("=== COMPILACIÓN STOMO COMPLETADA", ignoreCase = true)

private fun isSuccessSummaryLine(line: String): Boolean =
    isSuccessStartLine(line) ||
        line.startsWith("[RESULTADO] Arquivo salvo em:", ignoreCase = true) ||
        line.startsWith("[RESULT] Saved to:", ignoreCase = true) ||
        line.startsWith("[RESULTADO] Archivo guardado en:", ignoreCase = true) ||
        isElapsedTimeLine(line)

private fun isCancelledResultLine(line: String): Boolean =
    line.startsWith("[RESULTADO] Compilação cancelada", ignoreCase = true) ||
        line.startsWith("[RESULT] Build cancelled", ignoreCase = true) ||
        line.startsWith("[RESULTADO] Compilación cancelada", ignoreCase = true)

private fun isElapsedTimeLine(line: String): Boolean =
    line.startsWith("[RESULTADO] Tempo total de compilação:", ignoreCase = true) ||
        line.startsWith("[RESULT] Total build time:", ignoreCase = true) ||
        line.startsWith("[RESULTADO] Tiempo total de compilación:", ignoreCase = true)

private fun isTrailingMetaLine(line: String): Boolean =
    line.startsWith("[LOG]", ignoreCase = true) || isElapsedTimeLine(line)

private fun isInformationalLine(line: String): Boolean =
    line.startsWith(">>>") ||
        line.startsWith("[INIT]", ignoreCase = true) ||
        line.startsWith("[OK]", ignoreCase = true) ||
        line.startsWith("[INFO]", ignoreCase = true) ||
        line.startsWith("[LIMPEZA]", ignoreCase = true) ||
        line.startsWith("[CLEANUP]", ignoreCase = true) ||
        line.startsWith("[LIMPIEZA]", ignoreCase = true) ||
        isTrailingMetaLine(line)

private fun selectClipboardLines(lines: List<String>): List<String> {
    val nonBlank = lines.map(String::trimEnd).filter(String::isNotBlank)
    if (nonBlank.isEmpty()) return emptyList()

    val lastFatalIndex = nonBlank.indexOfLast(::isFatalBuildLine)
    val lastFailureResultIndex = nonBlank.indexOfLast(::isFailureResultLine)
    val lastSuccessIndex = nonBlank.indexOfLast(::isSuccessStartLine)
    val lastCancelledIndex = nonBlank.indexOfLast(::isCancelledResultLine)

    // 1. Failure: copy only the error generated before/at the compilation failure.
    val failureAnchor = maxOf(lastFatalIndex, lastFailureResultIndex)
    if (failureAnchor >= 0 && failureAnchor >= lastSuccessIndex) {
        if (lastFatalIndex >= 0) {
            val selected = mutableListOf<String>()
            val startSearch = (lastFatalIndex - 5).coerceAtLeast(0)
            val preErrors = mutableListOf<String>()
            for (index in lastFatalIndex - 1 downTo startSearch) {
                val candidate = nonBlank[index]
                if (candidate.startsWith(">>>")) break
                if (isErrorBuildLogLine(candidate) && !isFailureResultLine(candidate)) {
                    preErrors.add(0, candidate)
                }
            }
            if (preErrors.isNotEmpty()) {
                selected.addAll(preErrors)
            } else if (genericProcessFailurePattern.containsMatchIn(nonBlank[lastFatalIndex])) {
                val previous = nonBlank.getOrNull(lastFatalIndex - 1)
                if (previous != null && !isInformationalLine(previous)) {
                    selected.add(previous)
                }
            }
            val fatalLine = nonBlank[lastFatalIndex]
            if (selected.lastOrNull() != fatalLine) {
                selected.add(fatalLine)
            }
            return selected
        }

        val searchEnd = (lastFailureResultIndex - 1).coerceAtLeast(0)
        for (index in searchEnd downTo 0) {
            val candidate = nonBlank[index]
            if (isErrorBuildLogLine(candidate) && !isFailureResultLine(candidate)) {
                return listOf(candidate)
            }
        }
        return listOf(nonBlank[lastFailureResultIndex])
    }

    // 2. Success: copy only the final build success summary.
    if (lastSuccessIndex >= 0 && lastSuccessIndex >= lastCancelledIndex) {
        val summary = mutableListOf<String>()
        for (index in lastSuccessIndex until nonBlank.size) {
            val line = nonBlank[index]
            if (line.startsWith("[LOG]", ignoreCase = true)) break
            if (isSuccessSummaryLine(line)) {
                summary.add(line)
            }
        }
        if (summary.isNotEmpty()) return summary
    }

    // 3. Cancelled: copy the cancellation result (and elapsed time if present).
    if (lastCancelledIndex >= 0) {
        val cancelled = mutableListOf(nonBlank[lastCancelledIndex])
        val next = nonBlank.getOrNull(lastCancelledIndex + 1)
        if (next != null && isElapsedTimeLine(next)) {
            cancelled.add(next)
        }
        return cancelled
    }

    // 4. In progress / fallback: copy the last error line if any, otherwise the last meaningful line.
    val lastError = nonBlank.lastOrNull { isErrorBuildLogLine(it) && !isTrailingMetaLine(it) }
    if (lastError != null) return listOf(lastError)
    val lastNonMeta = nonBlank.lastOrNull { !isTrailingMetaLine(it) } ?: nonBlank.last()
    return listOf(lastNonMeta)
}

internal fun buildLogClipboardPayload(
    lines: List<String>,
    truncatedHeader: String
): BuildLogClipboardPayload {
    val targetLines = selectClipboardLines(lines)
    val fullLength = targetLines.sumOf { it.length.toLong() } + (targetLines.size - 1).coerceAtLeast(0)
    if (fullLength <= MAX_CLIPBOARD_LOG_CHARS) {
        return BuildLogClipboardPayload(targetLines.joinToString("\n"), truncated = false)
    }

    val contentLimit = MAX_CLIPBOARD_LOG_CHARS - truncatedHeader.length - 1
    val selectedLines = ArrayDeque<String>()
    var selectedLength = 0
    for (line in targetLines.asReversed()) {
        val separatorLength = if (selectedLines.isEmpty()) 0 else 1
        val availableLength = contentLimit - selectedLength - separatorLength
        if (availableLength <= 0) break

        if (line.length <= availableLength) {
            selectedLines.addFirst(line)
            selectedLength += line.length + separatorLength
        } else {
            selectedLines.addFirst(line.takeLast(availableLength))
            break
        }
    }

    return BuildLogClipboardPayload(
        text = "$truncatedHeader\n${selectedLines.joinToString("\n")}",
        truncated = true
    )
}
