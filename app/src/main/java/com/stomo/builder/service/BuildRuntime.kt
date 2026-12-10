package com.stomo.builder.service

import com.stomo.builder.i18n.stomoTr

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class BuildProgress(
    val isBuilding: Boolean = false,
    val isCancelling: Boolean = false,
    val isPaused: Boolean = false,
    val logVersion: Int = 0
)

object BuildRuntime {
    private val lock = Any()
    private val logLines = mutableListOf<String>()
    private var currentLogFileName = newLogFileName()
    private val mutableProgress = MutableStateFlow(BuildProgress())
    val progress = mutableProgress.asStateFlow()

    fun start(
        initMessage: String = stomoTr(
            "[INIT] Iniciando compilação da Stomo...",
            "[INIT] Starting Stomo compilation...",
            "[INIT] Iniciando compilación de Stomo..."
        )
    ) {
        synchronized(lock) {
            currentLogFileName = newLogFileName()
            logLines.clear()
            logLines.add(initMessage)
        }
        mutableProgress.update {
            BuildProgress(isBuilding = true, logVersion = it.logVersion + 1)
        }
    }

    fun appendLog(line: String) {
        val normalized = line.trimEnd()
        if (normalized.isBlank()) return
        val added = synchronized(lock) {
            if (logLines.lastOrNull() == normalized) {
                false
            } else {
                logLines.add(normalized)
                true
            }
        }
        if (added) {
            mutableProgress.update { it.copy(logVersion = it.logVersion + 1) }
        }
    }

    fun requestCancellation() {
        mutableProgress.update { it.copy(isCancelling = true, isPaused = false) }
    }

    fun setPaused(paused: Boolean): Boolean {
        while (true) {
            val current = mutableProgress.value
            if (!current.isBuilding || current.isCancelling) {
                return false
            }
            if (current.isPaused == paused ||
                mutableProgress.compareAndSet(current, current.copy(isPaused = paused))
            ) {
                return true
            }
        }
    }

    fun finish() {
        mutableProgress.update {
            it.copy(isBuilding = false, isCancelling = false, isPaused = false)
        }
    }

    fun logsSnapshot(): List<String> = synchronized(lock) { logLines.toList() }

    fun logFileName(): String = synchronized(lock) { currentLogFileName }

    private fun newLogFileName(): String =
        "StomoBuilder_${SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())}.log"
}
