package com.stomo.builder.ui

private val errorLogPattern = Regex(
    """(?i)\[ERRO(?:R)?(?:\s[^\]]*)?]|\bERRO\b|\bERROR\b|\bEXCEPTION\b|\bFAILED\b|\bFAILURE\b|\bFALHA\b|\bFATAL\b|^\s*E:"""
)

internal fun isErrorBuildLogLine(line: String): Boolean = errorLogPattern.containsMatchIn(line)

internal fun shouldShowBuildLogInConsole(line: String): Boolean =
    line.startsWith(">>>") ||
        line.startsWith("[INIT]") ||
        isErrorBuildLogLine(line) ||
        line.startsWith("[AVISO", ignoreCase = true) ||
        line.startsWith("[RESULTADO]") ||
        line.startsWith("[LOG]") ||
        line.startsWith("=== BUILD STOMO CONCLUÍDA")
