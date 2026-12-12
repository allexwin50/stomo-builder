package com.stomo.builder.update

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import com.stomo.builder.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class AppUpdateInfo(
    val latestVersion: String,
    val currentVersion: String,
    val tagName: String,
    val apkUrl: String?,
    val apkFileName: String,
    val releaseUrl: String,
    val releaseNotes: String
)

object AppUpdateManager {
    private const val GITHUB_LATEST_RELEASE_API =
        "https://api.github.com/repos/allexwin50/stomo-builder/releases/latest"
    private const val GITHUB_RELEASES_FALLBACK_URL =
        "https://github.com/allexwin50/stomo-builder/releases/latest"
    private const val UPDATE_CHANNEL_ID = "stomo_update_channel"
    private const val UPDATE_NOTIFICATION_ID = 1002
    private const val MAX_REDIRECTS = 5

    fun getInstalledVersionName(context: Context): String {
        return try {
            val packageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            packageInfo.versionName?.trim().orEmpty().ifBlank { "0.0.0" }
        } catch (_: Exception) {
            "0.0.0"
        }
    }

    internal fun normalizeVersion(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V").substringBefore("-").trim()

    internal fun isNewerVersion(candidateRaw: String, currentRaw: String): Boolean {
        val candidateParts = normalizeVersion(candidateRaw)
            .split(".")
            .map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val currentParts = normalizeVersion(currentRaw)
            .split(".")
            .map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        if (candidateParts.all { it == 0 }) return false
        val maxSize = maxOf(candidateParts.size, currentParts.size)
        for (i in 0 until maxSize) {
            val c = candidateParts.getOrElse(i) { 0 }
            val cur = currentParts.getOrElse(i) { 0 }
            if (c != cur) return c > cur
        }
        return false
    }

    suspend fun checkLatestRelease(context: Context): AppUpdateInfo? = withContext(Dispatchers.IO) {
        val currentVersion = normalizeVersion(getInstalledVersionName(context))
        fetchLatestReleaseFromApi(currentVersion)
            ?: fetchLatestReleaseFromWebFallback(currentVersion)
    }

    private fun fetchLatestReleaseFromApi(currentVersion: String): AppUpdateInfo? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(GITHUB_LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6_000
                readTimeout = 8_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "StomoEngine/$currentVersion")
            }
            if (connection.responseCode !in 200..299) return null

            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            if (json.optBoolean("draft", false)) return null

            val tagName = json.optString("tag_name").trim()
            if (tagName.isBlank() || !isNewerVersion(tagName, currentVersion)) {
                return null
            }

            val latestVersion = normalizeVersion(tagName)
            val releaseUrl = json.optString("html_url").trim().ifBlank { GITHUB_RELEASES_FALLBACK_URL }
            val releaseNotes = json.optString("body").trim()

            var preferredApkUrl: String? = null
            var preferredApkName: String? = null
            var fallbackApkUrl: String? = null
            var fallbackApkName: String? = null

            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name").trim()
                    val downloadUrl = asset.optString("browser_download_url").trim()
                    if (name.endsWith(".apk", ignoreCase = true) && downloadUrl.isNotBlank()) {
                        if (name.contains("release", ignoreCase = true) && preferredApkUrl == null) {
                            preferredApkUrl = downloadUrl
                            preferredApkName = name
                        } else if (fallbackApkUrl == null) {
                            fallbackApkUrl = downloadUrl
                            fallbackApkName = name
                        }
                    }
                }
            }

            val apkUrl = preferredApkUrl ?: fallbackApkUrl
            val rawApkName = preferredApkName ?: fallbackApkName ?: "StomoEngine-v$latestVersion-release.apk"
            val safeApkName = rawApkName.replace(Regex("[^A-Za-z0-9._-]"), "_")

            AppUpdateInfo(
                latestVersion = latestVersion,
                currentVersion = currentVersion,
                tagName = tagName,
                apkUrl = apkUrl,
                apkFileName = safeApkName,
                releaseUrl = releaseUrl,
                releaseNotes = releaseNotes
            )
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun fetchLatestReleaseFromWebFallback(currentVersion: String): AppUpdateInfo? {
        var redirectConn: HttpURLConnection? = null
        var assetsConn: HttpURLConnection? = null
        return try {
            redirectConn = (URL(GITHUB_RELEASES_FALLBACK_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = 6_000
                readTimeout = 8_000
                setRequestProperty("User-Agent", "StomoEngine/$currentVersion")
            }
            val status = redirectConn.responseCode
            val resolvedUrl = if (status in 300..399) {
                redirectConn.getHeaderField("Location").orEmpty()
            } else {
                redirectConn.url?.toString().orEmpty()
            }
            val tagName = Regex("/releases/tag/([^/?#]+)").find(resolvedUrl)?.groupValues?.get(1)?.trim().orEmpty()
            if (tagName.isBlank() || !isNewerVersion(tagName, currentVersion)) {
                return null
            }

            val latestVersion = normalizeVersion(tagName)
            val releaseUrl = "https://github.com/allexwin50/stomo-builder/releases/tag/$tagName"

            var apkUrl: String? = null
            var apkName = "StomoEngine-v$latestVersion-release.apk"
            val expandedUrl = "https://github.com/allexwin50/stomo-builder/releases/expanded_assets/$tagName"
            assetsConn = (URL(expandedUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6_000
                readTimeout = 8_000
                setRequestProperty("User-Agent", "StomoEngine/$currentVersion")
            }
            if (assetsConn.responseCode in 200..299) {
                val html = assetsConn.inputStream.bufferedReader().use { it.readText() }
                val matches = Regex("href=\"([^\"]+/releases/download/[^\"]+\\.apk)\"").findAll(html).toList()
                val preferred = matches.firstOrNull { it.groupValues[1].contains("release", ignoreCase = true) }
                    ?: matches.firstOrNull()
                if (preferred != null) {
                    val href = preferred.groupValues[1]
                    apkUrl = if (href.startsWith("http", ignoreCase = true)) href else "https://github.com$href"
                    apkName = href.substringAfterLast('/')
                }
            }

            val safeApkName = apkName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            AppUpdateInfo(
                latestVersion = latestVersion,
                currentVersion = currentVersion,
                tagName = tagName,
                apkUrl = apkUrl,
                apkFileName = safeApkName,
                releaseUrl = releaseUrl,
                releaseNotes = ""
            )
        } catch (_: Exception) {
            null
        } finally {
            redirectConn?.disconnect()
            assetsConn?.disconnect()
        }
    }

    suspend fun downloadUpdateApk(
        context: Context,
        update: AppUpdateInfo,
        onProgress: (Int?) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val apkUrl = update.apkUrl
            ?: throw IllegalStateException("APK URL not available in GitHub release.")

        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        updatesDir.listFiles()?.forEach { existing ->
            if (existing.isFile && existing.name != update.apkFileName) {
                existing.delete()
            }
        }

        val targetFile = File(updatesDir, update.apkFileName)
        val partFile = File(updatesDir, "${update.apkFileName}.part")
        partFile.delete()

        val connection = openFollowingRedirects(apkUrl, update.currentVersion)
        try {
            val responseCode = connection.responseCode
            if (responseCode !in 200..299) {
                throw IllegalStateException("HTTP $responseCode")
            }

            val contentLength = connection.contentLengthLong
            var downloaded = 0L
            var lastReportedPercent = -1

            onProgress(if (contentLength > 0L) 0 else null)
            showDownloadNotification(context, update, if (contentLength > 0L) 0 else null)

            connection.inputStream.use { input ->
                FileOutputStream(partFile).use { output ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        downloaded += count
                        if (contentLength > 0L) {
                            val percent = ((downloaded * 100L) / contentLength).toInt().coerceIn(0, 100)
                            if (percent != lastReportedPercent) {
                                lastReportedPercent = percent
                                onProgress(percent)
                                showDownloadNotification(context, update, percent)
                            }
                        }
                    }
                    output.flush()
                }
            }

            if (targetFile.exists()) {
                targetFile.delete()
            }
            if (!partFile.renameTo(targetFile)) {
                partFile.copyTo(targetFile, overwrite = true)
                partFile.delete()
            }

            showInstallReadyNotification(context, update, targetFile)
            targetFile
        } catch (error: Exception) {
            partFile.delete()
            cancelUpdateNotification(context)
            throw error
        } finally {
            connection.disconnect()
        }
    }

    fun buildInstallIntent(context: Context, apkFile: File): Intent {
        val apkUri: Uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun launchApkInstaller(context: Context, apkFile: File) {
        context.startActivity(buildInstallIntent(context, apkFile))
    }

    private fun openFollowingRedirects(initialUrl: String, currentVersion: String): HttpURLConnection {
        var currentUrl = initialUrl
        var redirects = 0
        while (redirects <= MAX_REDIRECTS) {
            val connection = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = 10_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "StomoEngine/$currentVersion")
            }
            val code = connection.responseCode
            if (code in listOf(
                    HttpURLConnection.HTTP_MOVED_PERM,
                    HttpURLConnection.HTTP_MOVED_TEMP,
                    HttpURLConnection.HTTP_SEE_OTHER,
                    307,
                    308
                )
            ) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (location.isNullOrBlank()) {
                    throw IllegalStateException("Redirect location missing.")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
                redirects++
            } else {
                return connection
            }
        }
        throw IllegalStateException("Too many redirects while downloading update.")
    }

    private fun ensureUpdateChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                UPDATE_CHANNEL_ID,
                context.getString(R.string.update_notification_channel),
                NotificationManager.IMPORTANCE_LOW
            )
            manager.createNotificationChannel(channel)
        }
    }

    private fun showDownloadNotification(context: Context, update: AppUpdateInfo, percent: Int?) {
        runCatching {
            ensureUpdateChannel(context)
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            val builder = NotificationCompat.Builder(context, UPDATE_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(context.getString(R.string.update_downloading_title, update.latestVersion))
                .setContentText(
                    if (percent != null) {
                        context.getString(R.string.update_downloading_progress, percent)
                    } else {
                        context.getString(R.string.update_downloading_indeterminate)
                    }
                )
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setProgress(100, percent ?: 0, percent == null)
            manager.notify(UPDATE_NOTIFICATION_ID, builder.build())
        }
    }

    private fun showInstallReadyNotification(context: Context, update: AppUpdateInfo, apkFile: File) {
        runCatching {
            ensureUpdateChannel(context)
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            val installIntent = buildInstallIntent(context, apkFile)
            val pendingIntent = PendingIntent.getActivity(
                context,
                UPDATE_NOTIFICATION_ID,
                installIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val builder = NotificationCompat.Builder(context, UPDATE_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(context.getString(R.string.update_ready_title, update.latestVersion))
                .setContentText(context.getString(R.string.update_ready_text))
                .setAutoCancel(true)
                .setOngoing(false)
                .setContentIntent(pendingIntent)
            manager.notify(UPDATE_NOTIFICATION_ID, builder.build())
        }
    }

    fun cancelUpdateNotification(context: Context) {
        runCatching {
            context.getSystemService(NotificationManager::class.java)?.cancel(UPDATE_NOTIFICATION_ID)
        }
    }
}
