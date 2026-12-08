package com.stomo.builder.ui

private val errorLogPattern = Regex(
    """(?i)\[ERRO(?:R)?(?:\s[^\]]*)?]|\bERRO\b|\bERROR\b|\bEXCEPTION\b|\bFAILED\b|\bFAILURE\b|\bFALHA\b|\bFATAL\b|^\s*E:"""
)
private val successfulBuildActionSummaryPattern = Regex(
    """(?i)^\s*Conclu[ií]do:\s*\d+\s+ok,\s*\d+\s+pulados?\(s\)/com erro\.?\s*$"""
)

internal fun isErrorBuildLogLine(line: String): Boolean =
    !successfulBuildActionSummaryPattern.matches(line) && errorLogPattern.containsMatchIn(line)

internal fun shouldShowBuildLogInConsole(line: String): Boolean =
    line.startsWith(">>>") ||
        line.startsWith("[INIT]") ||
        successfulBuildActionSummaryPattern.matches(line) ||
        isErrorBuildLogLine(line) ||
        line.startsWith("[AVISO", ignoreCase = true) ||
        line.startsWith("[RESULTADO]") ||
        line.startsWith("[LOG]") ||
        line.startsWith("=== BUILD STOMO CONCLUÍDA")
