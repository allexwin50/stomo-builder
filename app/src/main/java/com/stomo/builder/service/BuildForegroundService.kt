package com.stomo.builder.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.stomo.builder.MainActivity
import com.stomo.builder.R
import com.stomo.builder.engine.StomoEngine
import com.stomo.builder.i18n.stomoTr
import com.stomo.builder.model.BuildOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale
import kotlinx.coroutines.withContext

class BuildForegroundService : Service() {
    companion object {
        const val ACTION_START = "com.stomo.builder.action.START_BUILD"
        const val ACTION_CANCEL = "com.stomo.builder.action.CANCEL_BUILD"
        const val ACTION_TOGGLE_PAUSE = "com.stomo.builder.action.TOGGLE_PAUSE"
        const val EXTRA_STOCK_URI = "stock_uri"
        const val EXTRA_BASE_URI = "base_uri"
        const val EXTRA_DEVICES_URI = "devices_uri"
        const val EXTRA_BASE_VERSION = "base_version"
        const val EXTRA_DEVICE_VARIANT = "device_variant"
        const val EXTRA_PLATFORM_TOOLS_URI = "platform_tools_uri"
        const val EXTRA_OPTIONS = "build_options"

        private const val CHANNEL_ID = "stomo_build_channel"
        private const val NOTIFICATION_ID = 1001
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var buildJob: Job? = null
    private var engine: StomoEngine? = null
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile
    private var pauseRequested = false
    @Volatile
    private var cancellationRequested = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return when (intent?.action) {
            ACTION_CANCEL -> {
                cancellationRequested = true
                pauseRequested = false
                BuildRuntime.requestCancellation()
                engine?.cancelBuild()
                START_NOT_STICKY
            }
            ACTION_TOGGLE_PAUSE -> {
                val shouldPause = !BuildRuntime.progress.value.isPaused
                if (BuildRuntime.setPaused(shouldPause)) {
                    pauseRequested = shouldPause
                    engine?.setBuildPaused(shouldPause)
                    BuildRuntime.appendLog(
                        if (shouldPause) {
                            stomoTr(
                                "[INFO] Compilação pausada no próximo ponto seguro.",
                                "[INFO] Build paused at the next safe checkpoint.",
                                "[INFO] Compilación pausada en el próximo punto seguro."
                            )
                        } else {
                            stomoTr(
                                "[INFO] Compilação retomada.",
                                "[INFO] Build resumed.",
                                "[INFO] Compilación reanudada."
                            )
                        }
                    )
                }
                START_NOT_STICKY
            }
            ACTION_START -> {
                startBuild(intent)
                START_REDELIVER_INTENT
            }
            else -> {
                BuildRuntime.appendLog(stomoTr("[ERRO] Solicitação de build inválida.", "[ERROR] Invalid build request.", "[ERROR] Solicitud de compilación no válida."))
                BuildRuntime.finish()
                stopSelf()
                START_NOT_STICKY
            }
        }
    }

    private fun startBuild(intent: Intent) {
        if (buildJob?.isActive == true) return
        cancellationRequested = false
        pauseRequested = false

        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification(getString(R.string.notification_build_running), true))
        acquireWakeLock()
        if (!BuildRuntime.progress.value.isBuilding) BuildRuntime.start(getString(R.string.log_build_init))

        val buildStartElapsedMs = SystemClock.elapsedRealtime()
        buildJob = serviceScope.launch {
            val activeEngine = StomoEngine(applicationContext)
            activeEngine.resetBuildCancellation()
            activeEngine.setBuildPaused(pauseRequested)
            engine = activeEngine
            try {
                if (cancellationRequested) throw CancellationException(stomoTr("Build cancelada pelo usuário.", "Build cancelled by user.", "Compilación cancelada por el usuario."))
                val stockUri = intent.getStringExtra(EXTRA_STOCK_URI)
                    ?.let(android.net.Uri::parse)
                    ?: throw IllegalArgumentException(stomoTr("Stock ROM não informada.", "Stock ROM not provided.", "Stock ROM no proporcionada."))
                val options = intent.getBuildOptions()
                    ?: throw IllegalArgumentException(stomoTr("Opções da build não informadas.", "Build options not provided.", "Opciones de compilación no proporcionadas."))
                val output = activeEngine.runFullBuild(
                    stockUri = stockUri,
                    stomoBaseUri = intent.getStringExtra(EXTRA_BASE_URI)?.let(android.net.Uri::parse),
                    stomoDevicesUri = intent.getStringExtra(EXTRA_DEVICES_URI)?.let(android.net.Uri::parse),
                    stomoBaseVersion = intent.getStringExtra(EXTRA_BASE_VERSION),
                    stomoDeviceVariant = intent.getStringExtra(EXTRA_DEVICE_VARIANT),
                    platformToolsUri = intent.getStringExtra(EXTRA_PLATFORM_TOOLS_URI)?.let(android.net.Uri::parse),
                    options = options,
                    onLog = ::onBuildLog
                )
                onBuildLog(
                    stomoTr(
                        "[RESULTADO] Compilação concluída com sucesso.",
                        "[RESULT] Build completed successfully.",
                        "[RESULTADO] Compilación completada con éxito."
                    )
                )
                onBuildLog(
                    stomoTr(
                        "[RESULTADO] Arquivo salvo em: Download/STOMO_BUILD/${output.name}",
                        "[RESULT] Saved to: Download/STOMO_BUILD/${output.name}",
                        "[RESULTADO] Archivo guardado en: Download/STOMO_BUILD/${output.name}"
                    )
                )
                showCompletionNotification(getString(R.string.notification_build_complete), true)
            } catch (e: CancellationException) {
                onBuildLog(stomoTr("[RESULTADO] Compilação cancelada pelo usuário.", "[RESULT] Build cancelled by user.", "[RESULTADO] Compilación cancelada por el usuario."))
                showCompletionNotification(getString(R.string.notification_build_cancelled), false)
            } catch (e: Exception) {
                onBuildLog(stomoTr("[ERRO FATAL] ${e.message}", "[FATAL ERROR] ${e.message}", "[ERROR FATAL] ${e.message}"))
                onBuildLog(stomoTr("[RESULTADO] Compilação interrompida por erro.", "[RESULT] Build failed.", "[RESULTADO] Compilación detenida por error."))
                showCompletionNotification(getString(R.string.notification_build_failed), false)
            } finally {
                val totalElapsedMs = SystemClock.elapsedRealtime() - buildStartElapsedMs
                onBuildLog(getString(R.string.log_build_elapsed_time, formatBuildDuration(totalElapsedMs)))
                withContext(NonCancellable) {
                    try {
                        val logFile = activeEngine.persistBuildLog(
                            BuildRuntime.logFileName(),
                            BuildRuntime.logsSnapshot()
                        )
                        val logDisplayPath = if (logFile.parentFile?.canonicalPath == activeEngine.buildOutputDir.canonicalPath) {
                            "Download/STOMO_BUILD/${logFile.name}"
                        } else {
                            logFile.absolutePath
                        }
                        BuildRuntime.appendLog(stomoTr("[LOG] Registro completo salvo em: $logDisplayPath", "[LOG] Full log saved to: $logDisplayPath", "[LOG] Registro completo guardado en: $logDisplayPath"))
                    } catch (e: Exception) {
                        BuildRuntime.appendLog(stomoTr("[ERRO] Não foi possível salvar o registro da build: ${e.message}", "[ERROR] Could not save build log: ${e.message}", "[ERROR] No se pudo guardar el registro de compilación: ${e.message}"))
                    }
                }
                engine = null
                releaseWakeLock()
                BuildRuntime.finish()
                stopForeground(STOP_FOREGROUND_DETACH)
                stopSelf()
            }
        }
    }

    private fun onBuildLog(line: String) {
        BuildRuntime.appendLog(line)
        if (line.startsWith(">>>") || line.startsWith("[RESULTADO]") || line.startsWith("[RESULT]")) {
            getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, buildNotification(line, true))
        }
    }

    private fun buildNotification(message: String, ongoing: Boolean) =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(message)
            .setSmallIcon(R.drawable.ic_stat_stomo_builder)
            .setOngoing(ongoing)
            .setOnlyAlertOnce(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .apply {
                if (ongoing) {
                    addAction(
                        android.R.drawable.ic_menu_close_clear_cancel,
                        getString(R.string.notification_cancel),
                        PendingIntent.getService(
                            this@BuildForegroundService,
                            1,
                            Intent(this@BuildForegroundService, BuildForegroundService::class.java)
                                .setAction(ACTION_CANCEL),
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                        )
                    )
                }
            }
            .build()

    private fun showCompletionNotification(message: String, success: Boolean) {
        val title = getString(
            if (success) R.string.notification_title_complete else R.string.notification_title_stopped
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(message)
            .setSmallIcon(R.drawable.ic_stat_stomo_builder)
            .setOngoing(false)
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    @Suppress("DEPRECATION")
    private fun Intent.getBuildOptions(): BuildOptions? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getSerializableExtra(EXTRA_OPTIONS, BuildOptions::class.java)
        } else {
            getSerializableExtra(EXTRA_OPTIONS) as? BuildOptions
        }

    private fun acquireWakeLock() {
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "StomoBuilder:RomBuild")
            .apply {
                setReferenceCounted(false)
                acquire()
            }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun formatBuildDuration(elapsedMs: Long): String {
        val totalSeconds = (elapsedMs / 1000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return when {
            hours > 0L -> String.format(Locale.US, "%dh %02dm %02ds", hours, minutes, seconds)
            minutes > 0L -> String.format(Locale.US, "%dm %02ds", minutes, seconds)
            else -> String.format(Locale.US, "%ds", seconds)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }
}
