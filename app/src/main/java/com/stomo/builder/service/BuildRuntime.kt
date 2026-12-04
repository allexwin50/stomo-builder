package com.stomo.builder.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class BuildProgress(
    val isBuilding: Boolean = false,
    val isCancelling: Boolean = false,
    val logVersion: Int = 0
)

object BuildRuntime {
    private val lock = Any()
    private val logLines = mutableListOf<String>()
    private val mutableProgress = MutableStateFlow(BuildProgress())
    val progress = mutableProgress.asStateFlow()

    fun start() {
        synchronized(lock) {
            logLines.clear()
            logLines.add("[INIT] Iniciando pipeline Stomo Builder...")
        }
        mutableProgress.update {
            BuildProgress(isBuilding = true, logVersion = it.logVersion + 1)
        }
    }

    fun appendLog(line: String) {
        synchronized(lock) {
            logLines.add(line)
        }
        mutableProgress.update { it.copy(logVersion = it.logVersion + 1) }
    }

    fun requestCancellation() {
        mutableProgress.update { it.copy(isCancelling = true) }
    }

    fun finish() {
        mutableProgress.update {
            it.copy(isBuilding = false, isCancelling = false)
        }
    }

    fun logsSnapshot(): List<String> = synchronized(lock) { logLines.toList() }
}
