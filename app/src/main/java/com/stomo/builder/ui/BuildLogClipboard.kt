package com.stomo.builder.ui

internal const val MAX_CLIPBOARD_LOG_CHARS = 128 * 1024

internal data class BuildLogClipboardPayload(
    val text: String,
    val truncated: Boolean
)

internal fun buildLogClipboardPayload(
    lines: List<String>,
    truncatedHeader: String
): BuildLogClipboardPayload {
    val fullLength = lines.sumOf { it.length.toLong() } + (lines.size - 1).coerceAtLeast(0)
    if (fullLength <= MAX_CLIPBOARD_LOG_CHARS) {
        return BuildLogClipboardPayload(lines.joinToString("\n"), truncated = false)
    }

    val contentLimit = MAX_CLIPBOARD_LOG_CHARS - truncatedHeader.length - 1
    val selectedLines = ArrayDeque<String>()
    var selectedLength = 0
    for (line in lines.asReversed()) {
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
