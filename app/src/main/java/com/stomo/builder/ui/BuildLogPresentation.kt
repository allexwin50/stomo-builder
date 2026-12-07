package com.stomo.builder.ui

internal fun shouldShowBuildLogInConsole(line: String): Boolean =
    line.startsWith(">>>") ||
        line.startsWith("[INIT]") ||
        line.startsWith("[ERRO", ignoreCase = true) ||
        line.startsWith("ERRO:", ignoreCase = true) ||
        line.startsWith("ERROR:", ignoreCase = true) ||
        line.startsWith("[AVISO", ignoreCase = true) ||
        line.startsWith("[RESULTADO]") ||
        line.startsWith("[LOG]") ||
        line.startsWith("=== BUILD STOMO CONCLUÍDA")
