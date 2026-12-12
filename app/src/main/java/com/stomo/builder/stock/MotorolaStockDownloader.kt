package com.stomo.builder.stock

/*
 * Motorola / Lenovo Software Fix (LMSA) lookup protocol adapted from
 * Moto Firmware Downloader (MFD) by JoshRob (MIT License):
 * https://github.com/JoshRob297/moto-firmware-downloader
 */

import android.content.Context
import android.os.Build
import com.stomo.builder.i18n.stomoTr
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class MotorolaFirmwareItem(
    val modelName: String,
    val marketName: String,
    val carrier: String,
    val queriedCarrier: String,
    val platform: String,
    val fingerPrint: String,
    val romName: String,
    val romUri: String,
    val publishDate: String,
    val sizeBytes: Long,
    val isFastboot: Boolean
)

data class StockDownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long
) {
    val percent: Int?
        get() = if (totalBytes > 0L) ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100) else null
}

internal enum class DeviceIdentifierKind {
    IMEI,
    SERIAL
}

internal data class ClassifiedDeviceIdentifier(
    val kind: DeviceIdentifierKind,
    val value: String
)

class MotoSessionExpiredException(message: String) : IllegalStateException(message)

internal object MotorolaStockProtocol {
    const val BASE_URL = "https://lsa.lenovo.com"
    const val API_URL = "$BASE_URL/Interface"
    const val LOGIN_REDIRECT_URI = "https://lsa.lenovo.com/Tips/lenovoIdSuccess.html"
    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    const val CLIENT_VERSION = "7.6.2.10"
    const val WINDOWS_INFO = "Microsoft Windows 10 Pro, 64-bit"

    val GLOBAL_CARRIERS = listOf(
        "retla", "retbr", "reteu", "retus", "retin",
        "retapac", "retcn", "att", "vzw", "tmo",
        "altmx", "amxla", "tefbr", "timbr", "claro"
    )

    val DEFAULT_LOCAL_CARRIERS = listOf("retbr", "retla")

    private val xtCodePattern = Regex("""(?i)\b(XT\d{3,5}(?:-[A-Z0-9]+)?)\b""")
    private val hex32Pattern = Regex("""^[a-fA-F0-9]{32}$""")
    private val jwtSegmentPattern = Regex("""^[A-Za-z0-9_-]+$""")
    private val authParamPattern = Regex("""(?i)(?:Authorization|auth|token)=([^&\s"<>]+)""")
    private val safeFileNamePattern = Regex("""[^A-Za-z0-9._-]""")

    fun isJwt(token: String): Boolean {
        val trimmed = token.trim()
        val parts = trimmed.split(".")
        return parts.size == 3 &&
            parts[0].startsWith("eyJ") &&
            jwtSegmentPattern.matches(parts[0]) &&
            jwtSegmentPattern.matches(parts[1]) &&
            parts[2].isNotBlank()
    }

    fun isValidSessionToken(token: String?): Boolean {
        val trimmed = token?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        return isJwt(trimmed) || hex32Pattern.matches(trimmed)
    }

    fun extractAuthTokenFromInput(rawInput: String?): String? {
        val input = rawInput?.trim()?.trim('"', '\'').orEmpty()
        if (input.isEmpty()) return null

        val match = authParamPattern.find(input)
        if (match != null) {
            val decoded = runCatching {
                URLDecoder.decode(match.groupValues[1], StandardCharsets.UTF_8.name())
            }.getOrDefault(match.groupValues[1]).trim().removePrefix("Bearer ").trim()
            if (isValidSessionToken(decoded)) return decoded
        }

        val withoutBearer = input.removePrefix("Bearer ").trim()
        if (isValidSessionToken(withoutBearer)) return withoutBearer
        return null
    }

    fun extractXtModelCode(vararg sources: String?): String? {
        for (source in sources) {
            if (source.isNullOrBlank()) continue
            val match = xtCodePattern.find(source)
            if (match != null) return match.groupValues[1].uppercase()
        }
        return null
    }

    fun classifyDeviceIdentifier(raw: String?): ClassifiedDeviceIdentifier? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val digitsOnly = trimmed.replace(Regex("""[\s-]"""), "")
        if (digitsOnly.matches(Regex("""^\d{14,16}$"""))) {
            return ClassifiedDeviceIdentifier(DeviceIdentifierKind.IMEI, digitsOnly)
        }
        if (trimmed.matches(Regex("""^[A-Za-z0-9]{6,32}$"""))) {
            return ClassifiedDeviceIdentifier(DeviceIdentifierKind.SERIAL, trimmed.uppercase())
        }
        return null
    }

    fun lastSegmentForLog(url: String): String {
        return try {
            val path = URI(url).path.orEmpty()
            val last = path.substringAfterLast('/')
            val name = if (last.contains('.')) last.substringBeforeLast('.') else last
            "${name}interface"
        } catch (_: Exception) {
            "interface"
        }
    }

    fun rewriteLoginRedirectUri(rawLoginUrl: String): String {
        val encodedRedirect = URLEncoder.encode(LOGIN_REDIRECT_URI, StandardCharsets.UTF_8.name())
        val redirectRegex = Regex("""([?&]redirect_uri=)[^&]*""")
        return if (redirectRegex.containsMatchIn(rawLoginUrl)) {
            rawLoginUrl.replace(redirectRegex, "$1$encodedRedirect")
        } else {
            val separator = if ('?' in rawLoginUrl) "&" else "?"
            "$rawLoginUrl${separator}redirect_uri=$encodedRedirect"
        }
    }

    fun createClientRequestFingerprint(
        url: String,
        authToken: String,
        serverPublicKeyBase64: String,
        timestampMs: Long = System.currentTimeMillis()
    ): String? {
        if (authToken.isBlank() || serverPublicKeyBase64.isBlank()) return null
        return try {
            val plain = "$timestampMs|$authToken|${lastSegmentForLog(url)}"
            val derBytes = Base64.getDecoder().decode(serverPublicKeyBase64.trim())
            if (derBytes.isEmpty()) return null
            val publicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(derBytes))
            val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
            cipher.init(Cipher.ENCRYPT_MODE, publicKey)
            val encrypted = cipher.doFinal(plain.toByteArray(StandardCharsets.UTF_8))
            Base64.getEncoder().encodeToString(encrypted)
        } catch (_: Exception) {
            null
        }
    }

    fun buildFirmwareDedupKey(item: MotorolaFirmwareItem): String {
        val parts = listOf(
            item.marketName.trim(),
            item.romName.trim(),
            item.publishDate.trim(),
            item.sizeBytes.takeIf { it > 0L }?.toString().orEmpty()
        ).filter { it.isNotEmpty() }
        return if (parts.size >= 2) {
            "build:" + parts.joinToString("|").lowercase()
        } else {
            "uri:" + item.romUri.substringBefore('?').lowercase()
        }
    }

    fun deduplicateFirmwares(items: List<MotorolaFirmwareItem>): List<MotorolaFirmwareItem> {
        val seenUris = LinkedHashSet<String>()
        val seenBuilds = LinkedHashSet<String>()
        val unique = mutableListOf<MotorolaFirmwareItem>()
        for (item in items) {
            val baseUri = item.romUri.substringBefore('?').lowercase()
            if (baseUri.isNotEmpty() && !seenUris.add(baseUri)) continue
            val identity = buildFirmwareDedupKey(item)
            if (!seenBuilds.add(identity)) continue
            unique += item
        }
        return unique
    }

    fun sanitizeDownloadFileName(rawName: String, romUri: String): String {
        val fromUri = runCatching { URI(romUri).path.substringAfterLast('/') }.getOrDefault("")
        val candidate = rawName.trim().ifEmpty { fromUri }.ifEmpty { "motorola_stock_rom.zip" }
        val cleaned = safeFileNamePattern.replace(candidate.substringAfterLast('/'), "_")
            .trim('.', '_')
            .ifEmpty { "motorola_stock_rom.zip" }
        return if (cleaned.endsWith(".zip", ignoreCase = true)) cleaned else "$cleaned.zip"
    }
}

class MotorolaStockDownloader(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val secureRandom = SecureRandom()
    private val cookies = ConcurrentHashMap<String, String>()

    private val guid: String = prefs.getString(KEY_GUID, null)
        ?: UUID.randomUUID().toString().also { prefs.edit().putString(KEY_GUID, it).apply() }

    private val clientUuid: String = prefs.getString(KEY_CLIENT_UUID, null)
        ?: UUID.randomUUID().toString().also { prefs.edit().putString(KEY_CLIENT_UUID, it).apply() }

    @Volatile
    private var sessionToken: String = prefs.getString(KEY_SESSION_TOKEN, "").orEmpty()

    @Volatile
    private var rsaPublicKey: String = prefs.getString(KEY_RSA_KEY, "").orEmpty()

    fun hasSavedSession(): Boolean = MotorolaStockProtocol.isValidSessionToken(sessionToken)

    fun clearSession() {
        sessionToken = ""
        prefs.edit().remove(KEY_SESSION_TOKEN).apply()
    }

    fun detectDeviceXtModel(recentLogs: List<String> = emptyList()): String {
        val logMatches = recentLogs.asReversed().mapNotNull { MotorolaStockProtocol.extractXtModelCode(it) }
        val propCandidates = listOf(
            readSystemProperty("ro.boot.hardware.sku"),
            readSystemProperty("ro.product.model"),
            readSystemProperty("ro.product.odm.model"),
            readSystemProperty("ro.product.vendor.model"),
            Build.MODEL
        )
        return MotorolaStockProtocol.extractXtModelCode(*(propCandidates + logMatches).toTypedArray()).orEmpty()
    }

    fun detectDeviceCarrier(): String =
        readSystemProperty("ro.carrier").lowercase().trim()

    suspend fun prepareLoginUrl(): String = withContext(Dispatchers.IO) {
        runCatching {
            val initConn = (URL("${MotorolaStockProtocol.BASE_URL}/lmsa-web/index.jsp").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 15_000
                setRequestProperty("User-Agent", MotorolaStockProtocol.USER_AGENT)
            }
            try {
                initConn.responseCode
                captureCookies(initConn)
            } finally {
                initConn.disconnect()
            }
        }

        fetchRsaKey()
        val response = apiRequest(
            path = "/dictionary/getApiInfo.jhtml",
            dparams = JSONObject().put("key", "TIP_URL"),
            includeAuth = false
        )
        if (response.status !in 200..299) {
            throw IllegalStateException(
                stomoTr(
                    "Não foi possível obter o link de login da Motorola (HTTP ${response.status}).",
                    "Could not fetch Motorola login link (HTTP ${response.status}).",
                    "No se pudo obtener el enlace de inicio de sesión de Motorola (HTTP ${response.status})."
                )
            )
        }
        val json = runCatching { JSONObject(response.body) }.getOrNull()
        val rawContent = json?.optString("content").orEmpty().ifBlank { json?.optString("msg").orEmpty() }
        val rawUrl = when {
            rawContent.startsWith("http", ignoreCase = true) -> rawContent
            rawContent.startsWith("{") -> runCatching { JSONObject(rawContent).optString("login_url") }.getOrDefault("")
            else -> ""
        }
        if (!rawUrl.startsWith("https://", ignoreCase = true)) {
            throw IllegalStateException(
                stomoTr(
                    "Link de login da Motorola inválido ou indisponível no momento.",
                    "Motorola login link is invalid or unavailable right now.",
                    "El enlace de inicio de sesión de Motorola es inválido o no está disponible."
                )
            )
        }
        MotorolaStockProtocol.rewriteLoginRedirectUri(rawUrl)
    }

    suspend fun completeLoginFromCallback(rawUriOrToken: String): Boolean = withContext(Dispatchers.IO) {
        val token = MotorolaStockProtocol.extractAuthTokenFromInput(rawUriOrToken) ?: return@withContext false
        if (rsaPublicKey.isBlank()) {
            fetchRsaKey()
        }
        val previousToken = sessionToken
        sessionToken = token
        val valid = try {
            val probe = apiRequest(
                path = "/rescueDevice/getRomMatchParams.jhtml",
                dparams = JSONObject().put("modelName", "XT2435-1"),
                includeAuth = true
            )
            val data = runCatching { JSONObject(probe.body) }.getOrNull()
            probe.status in 200..299 && data != null && !isAuthFailure(probe.status, data)
        } catch (_: Exception) {
            false
        }
        if (valid) {
            prefs.edit().putString(KEY_SESSION_TOKEN, token).apply()
            true
        } else {
            sessionToken = previousToken
            false
        }
    }

    suspend fun searchFirmwares(
        modelCode: String,
        rawIdentifier: String,
        globalSearch: Boolean,
        onStatus: (String) -> Unit = {}
    ): List<MotorolaFirmwareItem> = withContext(Dispatchers.IO) {
        if (!hasSavedSession()) {
            throw MotoSessionExpiredException(
                stomoTr(
                    "Faça login na conta Motorola antes de buscar a Stock ROM.",
                    "Sign in to your Motorola account before searching for Stock ROM.",
                    "Inicia sesión en tu cuenta Motorola antes de buscar la Stock ROM."
                )
            )
        }
        val normalizedModel = modelCode.trim().uppercase()
        require(normalizedModel.isNotBlank()) {
            stomoTr(
                "Informe o código do modelo (ex: XT2401-1).",
                "Enter the model code (e.g. XT2401-1).",
                "Ingresa el código del modelo (ej: XT2401-1)."
            )
        }
        val classified = MotorolaStockProtocol.classifyDeviceIdentifier(rawIdentifier)
            ?: throw IllegalArgumentException(
                stomoTr(
                    "IMEI inválido. Digite 14 a 15 dígitos (disque *#06# para consultar).",
                    "Invalid IMEI. Enter 14 to 15 digits (dial *#06# to check).",
                    "IMEI inválido. Ingresa 14 a 15 dígitos (marca *#06# para consultarlo)."
                )
            )

        if (rsaPublicKey.isBlank()) {
            fetchRsaKey()
        }

        val detectedCarrier = detectDeviceCarrier()
        val carriers = if (globalSearch) {
            (listOfNotNull(detectedCarrier.takeIf { it.isNotBlank() }) + MotorolaStockProtocol.GLOBAL_CARRIERS).distinct()
        } else {
            (listOfNotNull(detectedCarrier.takeIf { it.isNotBlank() }) + MotorolaStockProtocol.DEFAULT_LOCAL_CARRIERS).distinct()
        }

        onStatus(
            if (globalSearch) {
                stomoTr(
                    "Buscando ROMs globais para $normalizedModel (${carriers.size} canais)...",
                    "Searching global ROMs for $normalizedModel (${carriers.size} channels)...",
                    "Buscando ROMs globales para $normalizedModel (${carriers.size} canales)..."
                )
            } else {
                stomoTr(
                    "Consultando Stock ROM para $normalizedModel...",
                    "Querying Stock ROM for $normalizedModel...",
                    "Consultando Stock ROM para $normalizedModel..."
                )
            }
        )

        val collected = coroutineScope {
            carriers.map { carrier ->
                async {
                    queryFirmwareByCarrier(normalizedModel, classified, carrier)
                }
            }.awaitAll().filterNotNull()
        }

        MotorolaStockProtocol.deduplicateFirmwares(collected)
    }

    suspend fun downloadFirmware(
        firmware: MotorolaFirmwareItem,
        outputDir: File,
        onProgress: (StockDownloadProgress) -> Unit
    ): File = withContext(Dispatchers.IO) {
        validatePublicHttpsDownloadUrl(firmware.romUri)
        if (!outputDir.isDirectory && !outputDir.mkdirs()) {
            throw IllegalStateException(
                stomoTr(
                    "Não foi possível criar a pasta de saída ${outputDir.absolutePath}.",
                    "Could not create output folder ${outputDir.absolutePath}.",
                    "No se pudo crear la carpeta de salida ${outputDir.absolutePath}."
                )
            )
        }
        val fileName = MotorolaStockProtocol.sanitizeDownloadFileName(firmware.romName, firmware.romUri)
        val destination = File(outputDir, fileName)
        val partFile = File(outputDir, "$fileName.part")
        if (partFile.exists()) partFile.delete()

        val conn = openSafeDownloadConnection(firmware.romUri)
        try {
            val status = conn.responseCode
            if (status !in 200..299) {
                throw IllegalStateException(
                    stomoTr(
                        "Falha ao baixar a Stock ROM (HTTP $status).",
                        "Failed to download Stock ROM (HTTP $status).",
                        "Error al descargar la Stock ROM (HTTP $status)."
                    )
                )
            }
            val totalBytes = conn.contentLengthLong.takeIf { it > 0L } ?: firmware.sizeBytes
            var downloaded = 0L
            var lastTickTime = System.currentTimeMillis()
            var lastTickBytes = 0L
            var currentSpeed = 0L

            BufferedInputStream(conn.inputStream, 64 * 1024).use { input ->
                FileOutputStream(partFile).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        val elapsed = now - lastTickTime
                        if (elapsed >= 350L) {
                            currentSpeed = ((downloaded - lastTickBytes) * 1000L) / elapsed
                            lastTickTime = now
                            lastTickBytes = downloaded
                            onProgress(StockDownloadProgress(downloaded, totalBytes, currentSpeed))
                        }
                    }
                    output.flush()
                }
            }
            onProgress(StockDownloadProgress(downloaded, totalBytes, currentSpeed))

            if (!hasZipEocdSignature(partFile)) {
                partFile.delete()
                throw IllegalStateException(
                    stomoTr(
                        "O arquivo baixado não é um pacote ZIP válido.",
                        "The downloaded file is not a valid ZIP archive.",
                        "El archivo descargado no es un paquete ZIP válido."
                    )
                )
            }
            if (destination.exists()) destination.delete()
            if (!partFile.renameTo(destination)) {
                partFile.copyTo(destination, overwrite = true)
                partFile.delete()
            }
            destination
        } catch (cancelled: CancellationException) {
            partFile.delete()
            throw cancelled
        } catch (error: Exception) {
            partFile.delete()
            throw error
        } finally {
            conn.disconnect()
        }
    }

    private fun queryFirmwareByCarrier(
        modelCode: String,
        identifier: ClassifiedDeviceIdentifier,
        carrier: String
    ): MotorolaFirmwareItem? {
        val endpoints = if (identifier.kind == DeviceIdentifierKind.SERIAL) {
            listOf("/rescueDevice/getNewResourceBySN.jhtml", "/rescueDevice/getNewResource.jhtml")
        } else {
            listOf("/rescueDevice/getNewResourceByImei.jhtml")
        }

        for (endpoint in endpoints) {
            val encryptBytes = ByteArray(4).also { secureRandom.nextBytes(it) }
            val encryptCode = encryptBytes.joinToString("") { "%02X".format(it) }
            val dparams = JSONObject()
                .put("modelCode", modelCode)
                .put("roCarrier", carrier)
                .put("encryptCode", encryptCode)
                .put("sku", modelCode)
                .put("carrierSku", modelCode)
            if (identifier.kind == DeviceIdentifierKind.SERIAL) {
                dparams.put("serialno", identifier.value)
            } else {
                dparams.put("imei", identifier.value)
            }

            val response = apiRequest(endpoint, dparams, includeAuth = true)
            val data = runCatching { JSONObject(response.body) }.getOrNull() ?: continue
            if (isAuthFailure(response.status, data)) {
                clearSession()
                throw MotoSessionExpiredException(
                    stomoTr(
                        "Sessão Motorola expirada. Faça login novamente.",
                        "Motorola session expired. Please sign in again.",
                        "Sesión de Motorola expirada. Inicia sesión nuevamente."
                    )
                )
            }
            if (data.optString("code") == "0000") {
                val content = data.opt("content")
                val firstItem = when (content) {
                    is JSONArray -> if (content.length() > 0) content.optJSONObject(0) else null
                    is JSONObject -> content
                    else -> null
                } ?: continue

                val romRes = firstItem.optJSONObject("romResource") ?: continue
                val romUri = romRes.optString("uri").trim()
                if (!romUri.startsWith("https://", ignoreCase = true)) continue

                return MotorolaFirmwareItem(
                    modelName = firstItem.optString("modelName").ifBlank { modelCode },
                    marketName = firstItem.optString("marketName").ifBlank { modelCode },
                    carrier = firstItem.optString("carrier").ifBlank { carrier },
                    queriedCarrier = carrier,
                    platform = firstItem.optString("platform"),
                    fingerPrint = firstItem.optString("fingerPrint"),
                    romName = romRes.optString("name").ifBlank {
                        MotorolaStockProtocol.sanitizeDownloadFileName("", romUri)
                    },
                    romUri = romUri,
                    publishDate = romRes.optString("publishDate"),
                    sizeBytes = romRes.optLong("size").takeIf { it > 0L } ?: romRes.optLong("fileSize", 0L),
                    isFastboot = firstItem.optBoolean("fastboot", true)
                )
            }
        }
        return null
    }

    private fun fetchRsaKey() {
        val response = apiRequest("/common/rsa.jhtml", JSONObject(), includeAuth = false)
        if (response.status !in 200..299) return
        val data = runCatching { JSONObject(response.body) }.getOrNull() ?: return
        val key = data.optString("desc").trim()
        if (key.length > 20) {
            rsaPublicKey = key
            prefs.edit().putString(KEY_RSA_KEY, key).apply()
        }
    }

    private data class RawApiResponse(val status: Int, val body: String)

    private fun apiRequest(
        path: String,
        dparams: JSONObject,
        includeAuth: Boolean
    ): RawApiResponse {
        val url = if (path.startsWith("http")) path else MotorolaStockProtocol.API_URL + path
        val payload = JSONObject()
            .put("client", JSONObject().put("version", MotorolaStockProtocol.CLIENT_VERSION))
            .put("language", "en-US")
            .put("windowsInfo", MotorolaStockProtocol.WINDOWS_INFO)
            .put("dparams", dparams)
            .toString()

        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 20_000
            readTimeout = 25_000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Request-Tag", "lmsa")
            setRequestProperty("User-Agent", MotorolaStockProtocol.USER_AGENT)
            setRequestProperty("Guid", guid)
            setRequestProperty("clientUUID", clientUuid)
            setRequestProperty("clientVersion", MotorolaStockProtocol.CLIENT_VERSION)
            setRequestProperty("language", "en-US")
            setRequestProperty(
                "windowsInfo",
                Base64.getEncoder().encodeToString(
                    MotorolaStockProtocol.WINDOWS_INFO.toByteArray(StandardCharsets.UTF_8)
                )
            )
            val cookieHeader = cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
            if (cookieHeader.isNotBlank()) setRequestProperty("Cookie", cookieHeader)
            if (includeAuth && sessionToken.isNotBlank()) {
                setRequestProperty("Authorization", sessionToken)
                val fp = MotorolaStockProtocol.createClientRequestFingerprint(url, sessionToken, rsaPublicKey)
                if (fp != null) setRequestProperty("X-Device-Fingerprint", fp)
            }
        }
        try {
            conn.outputStream.use { it.write(payload.toByteArray(StandardCharsets.UTF_8)) }
            val status = conn.responseCode
            captureCookies(conn)
            conn.getHeaderField("Authorization")?.trim()?.takeIf { MotorolaStockProtocol.isValidSessionToken(it) }?.let {
                sessionToken = it
                prefs.edit().putString(KEY_SESSION_TOKEN, it).apply()
            }
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            return RawApiResponse(status, body)
        } finally {
            conn.disconnect()
        }
    }

    private fun captureCookies(conn: HttpURLConnection) {
        val headers = conn.headerFields["Set-Cookie"] ?: conn.headerFields["set-cookie"] ?: return
        for (raw in headers) {
            val pair = raw.substringBefore(';').trim()
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val key = pair.substring(0, eq).trim()
                val value = pair.substring(eq + 1).trim()
                if (key.isNotEmpty() && value.isNotEmpty()) cookies[key] = value
            }
        }
    }

    private fun isAuthFailure(status: Int, data: JSONObject): Boolean {
        if (status == 401 || status == 403) return true
        val code = data.optString("code")
        if (code == "401" || code == "403" || code == "1001") return true
        val msg = data.optString("msg") + " " + data.optString("desc")
        return Regex("""(?i)invalid token|expired|unauthorized|session""").containsMatchIn(msg)
    }

    private fun openSafeDownloadConnection(initialUrl: String): HttpURLConnection {
        var currentUrl = initialUrl
        repeat(5) {
            validatePublicHttpsDownloadUrl(currentUrl)
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = 25_000
                readTimeout = 45_000
                setRequestProperty("User-Agent", MotorolaStockProtocol.USER_AGENT)
            }
            val status = conn.responseCode
            if (status in listOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location").orEmpty()
                conn.disconnect()
                if (location.isBlank()) throw IllegalStateException("Redirecionamento vazio no download.")
                currentUrl = URL(URL(currentUrl), location).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Muitos redirecionamentos durante o download.")
    }

    private fun validatePublicHttpsDownloadUrl(rawUrl: String) {
        val uri = URI(rawUrl)
        if (!uri.scheme.equals("https", ignoreCase = true)) {
            throw SecurityException("Apenas downloads HTTPS são permitidos.")
        }
        val host = uri.host?.trim().orEmpty()
        if (host.isEmpty()) throw SecurityException("Host de download inválido.")
        val addresses = InetAddress.getAllByName(host)
        for (addr in addresses) {
            if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress ||
                addr.isSiteLocalAddress || addr.isMulticastAddress
            ) {
                throw SecurityException("Endereço de download privado bloqueado: $host")
            }
        }
    }

    private fun hasZipEocdSignature(file: File): Boolean {
        if (!file.isFile || file.length() < 22L) return false
        val readSize = minOf(file.length(), 65_536L).toInt()
        val tail = ByteArray(readSize)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(file.length() - readSize)
            raf.readFully(tail)
        }
        for (i in tail.size - 4 downTo 0) {
            if (tail[i] == 0x50.toByte() &&
                tail[i + 1] == 0x4B.toByte() &&
                tail[i + 2] == 0x05.toByte() &&
                tail[i + 3] == 0x06.toByte()
            ) {
                return true
            }
        }
        return false
    }

    private fun readSystemProperty(key: String): String = try {
        val process = ProcessBuilder("/system/bin/getprop", key).redirectErrorStream(true).start()
        val value = process.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText().trim() }
        process.waitFor()
        value
    } catch (_: Exception) {
        ""
    }

    companion object {
        private const val PREFS_NAME = "moto_stock_downloader_prefs"
        private const val KEY_GUID = "guid"
        private const val KEY_CLIENT_UUID = "client_uuid"
        private const val KEY_SESSION_TOKEN = "session_token"
        private const val KEY_RSA_KEY = "rsa_public_key"
    }
}

object MotoAuthCallbackBus {
    private val _pendingCallbackUri = MutableStateFlow<String?>(null)
    val pendingCallbackUri: StateFlow<String?> = _pendingCallbackUri.asStateFlow()

    fun emit(rawUri: String?) {
        val candidate = rawUri?.trim().orEmpty()
        if (candidate.isNotBlank() && MotorolaStockProtocol.extractAuthTokenFromInput(candidate) != null) {
            _pendingCallbackUri.value = candidate
        }
    }

    fun consume(): String? {
        val current = _pendingCallbackUri.value
        _pendingCallbackUri.value = null
        return current
    }
}
