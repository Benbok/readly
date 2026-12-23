package com.example.readly.data.companion

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.net.Proxy
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class CompanionItem(
    val id: Long,
    val name: String,
    val format: String,
    val size: Long?,
    val ready: Boolean,
    val title: String? = null,
    val author: String? = null,
    val hasCover: Boolean = false,
)
internal data class CompanionPage(
    val items: List<CompanionItem>,
    val next: Long?,
    val supportsPdf: Boolean? = null,
)

// ReadlyBot queries strictly below this cursor, so a non-null cursor must name
// the last row we actually received. A smaller value would silently skip books.
internal fun CompanionPage.requireValidWindow(before: Long? = null): CompanionPage {
    if (items.any { it.id <= 0 || (before != null && it.id >= before) } ||
        items.zipWithNext().any { (a, b) -> a.id <= b.id } ||
        (next != null && next != items.lastOrNull()?.id)
    ) throw IOException("Invalid catalog cursor")
    return this
}

internal data class CompanionUpload(val id: Long, val created: Boolean)
internal class Pairing(val id: String, val secret: String, val code: String, val link: String)
internal class CompanionStatus(val status: Int) : IOException()

private val tokenPattern = Regex("[A-Za-z0-9_-]{16,128}")
internal const val MAX_COMPANION_BYTES = 1024L * 1024 * 1024
internal const val MAX_COMPANION_UPLOAD_BYTES = 48_000_000L

internal interface CompanionConnection {
    suspend fun startPairing(): Pairing
    suspend fun exchange(pairing: Pairing): String?
    suspend fun revoke(token: String)
    suspend fun catalog(token: String, before: Long?): CompanionPage
    // Defaults keep older connections working as legacy servers without shelf metadata.
    suspend fun catalog(token: String, before: Long?, shelf: Long?): CompanionPage = catalog(token, before)
    suspend fun shelves(token: String): CompanionShelves? = null
    suspend fun cover(token: String, itemId: Long): ByteArray?
    suspend fun download(token: String, item: CompanionItem, file: File, progress: (Long, Long) -> Unit)
    suspend fun upload(token: String, file: File, title: String, format: String, progress: (Long, Long) -> Unit): CompanionUpload
}

internal class CompanionClient(
    private val origin: String,
    fingerprint: String? = null,
    private val pairingHeaders: () -> Map<String, String> = { emptyMap() },
) : CompanionConnection {
    init { require(normalizeServerAddress(origin) == origin) }
    private val pinnedTls = fingerprint?.let(::pinnedContext)

    override suspend fun startPairing(): Pairing = json(
        "/v1/pairings", "POST", allowed = setOf(200, 201), headers = pairingHeaders,
    ).let {
        val id = it.getString("id").takeIf(tokenPattern::matches) ?: throw IOException()
        val secret = it.getString("secret").takeIf(tokenPattern::matches) ?: throw IOException()
        val code = it.getString("code").takeIf { code -> code.length in 4..12 && code.all(Char::isDigit) } ?: throw IOException()
        val link = validateTelegramDeepLink(it.getString("telegram_url"))?.takeIf { link -> link.endsWith("?start=$id") }
            ?: throw IOException()
        Pairing(id, secret, code, link)
    }

    override suspend fun exchange(pairing: Pairing): String? = try {
        json("/v1/pairings/${pairing.id}/exchange", "POST", pairing.secret).getString("token")
            .takeIf(tokenPattern::matches) ?: throw IOException()
    } catch (ex: CompanionStatus) {
        if (ex.status == 202) null else throw ex
    }

    override suspend fun catalog(token: String, before: Long?): CompanionPage = catalog(token, before, null)

    override suspend fun catalog(token: String, before: Long?, shelf: Long?): CompanionPage = try {
        json(companionCatalogPath(before, shelf = shelf), "GET", token).let(::parseCompanionCatalog)
    } catch (ex: CompanionStatus) {
        if (ex.status != 400 || shelf != null) throw ex
        // Older servers may reject the include_pdf query; fall back to their legacy catalog.
        // Filtered requests must never retry unfiltered, or another shelf's rows would leak.
        json(companionCatalogPath(before, includePdf = false), "GET", token).let(::parseCompanionCatalog)
    }

    override suspend fun shelves(token: String): CompanionShelves? = try {
        json(companionShelvesPath(), "GET", token).let(::parseCompanionShelves)
    } catch (ex: CompanionStatus) {
        // Older servers have no shelves endpoint and keep serving the unfiltered catalog.
        if (ex.status == 404 || ex.status == 405 || ex.status == 501) null else throw ex
    }

    override suspend fun cover(token: String, itemId: Long): ByteArray? = withContext(Dispatchers.IO) {
        if (itemId <= 0) return@withContext null
        request("/v1/covers/$itemId", "GET", token) { connection ->
            when (connection.responseCode) {
                404 -> null
                200 -> {
                    if (!isCompanionCoverContentType(connection.contentType)) throw IOException()
                    connection.inputStream.use { input -> readCompanionCover(input, connection.contentLengthLong) }
                }
                else -> throw CompanionStatus(connection.responseCode)
            }
        }
    }

    override suspend fun revoke(token: String) = withContext(Dispatchers.IO) {
        request("/v1/session", "DELETE", token) { if (it.responseCode != 204) throw CompanionStatus(it.responseCode) }
    }

    override suspend fun download(token: String, item: CompanionItem, file: File, progress: (Long, Long) -> Unit) = withContext(Dispatchers.IO) {
        request("/v1/files/${item.id}", "GET", token) { connection ->
            if (connection.responseCode != 200) throw CompanionStatus(connection.responseCode)
            val length = connection.contentLengthLong
            if (length !in 1..MAX_COMPANION_BYTES || (item.size != null && item.size != length) ||
                (file.parentFile?.usableSpace ?: 0) < length * 2) throw IOException()
            connection.inputStream.use { input ->
                file.outputStream().use { output ->
                    copyCompanionBody(input, output, length) { copied -> ensureActive(); progress(copied, length) }
                }
            }
        }
    }

    override suspend fun upload(token: String, file: File, title: String, format: String, progress: (Long, Long) -> Unit): CompanionUpload = withContext(Dispatchers.IO) {
        val size = file.length()
        if (size !in 1..MAX_COMPANION_UPLOAD_BYTES) throw IOException()
        request("/v1/uploads", "PUT", token) { connection ->
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/octet-stream")
            connection.setRequestProperty("X-Readly-Name", encodeCompanionUploadName(title, format))
            connection.setFixedLengthStreamingMode(size)
            file.inputStream().use { input ->
                connection.outputStream.use { output ->
                    copyCompanionBody(input, output, size) { copied -> ensureActive(); progress(copied, size) }
                }
            }
            val status = connection.responseCode
            if (status != 200 && status != 201) throw CompanionStatus(status)
            val id = readJson(connection).getLong("id").takeIf { it > 0 } ?: throw IOException()
            CompanionUpload(id, created = status == 201)
        }
    }

    private suspend fun json(
        path: String,
        method: String = "GET",
        token: String? = null,
        allowed: Set<Int> = setOf(200),
        headers: () -> Map<String, String> = { emptyMap() },
    ) = withContext(Dispatchers.IO) {
        request(path, method, token, headers()) {
            if (it.responseCode !in allowed) throw CompanionStatus(it.responseCode)
            readJson(it)
        }
    }

    private fun readJson(connection: HttpsURLConnection): JSONObject = connection.inputStream.use { input ->
        val bytes = input.readNBytes(256 * 1024 + 1)
        if (bytes.size > 256 * 1024) throw IOException()
        JSONObject(bytes.decodeToString())
    }

    private fun <T> request(
        path: String,
        method: String,
        token: String?,
        headers: Map<String, String> = emptyMap(),
        block: (HttpsURLConnection) -> T,
    ): T {
        val url = URI(origin + path).toURL()
        val connection = (if (pinnedTls == null) url.openConnection() else url.openConnection(Proxy.NO_PROXY)) as HttpsURLConnection
        try {
            pinnedTls?.let { connection.sslSocketFactory = it.socketFactory }
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 8_000
            connection.readTimeout = 15_000
            connection.requestMethod = method
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (token != null) connection.setRequestProperty("Authorization", "Bearer $token")
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            if (method == "POST") {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(0)
                connection.outputStream.close()
            }
            return block(connection)
        } finally {
            connection.disconnect()
        }
    }
}

internal fun parseCompanionCatalog(root: JSONObject): CompanionPage {
    val rows = root.getJSONArray("items")
    if (rows.length() > 100) throw IOException()
    val items = (0 until rows.length()).map { index -> parseCompanionItem(rows.getJSONObject(index)) }
    val supportsPdf = if (!root.has("supports_pdf") || root.isNull("supports_pdf")) null
    else root.opt("supports_pdf") as? Boolean ?: throw IOException()
    return CompanionPage(items, if (root.isNull("next_before")) null else root.getLong("next_before"), supportsPdf)
}

internal fun parseCompanionItem(row: JSONObject): CompanionItem {
    val id = row.getLong("id").takeIf { it > 0 } ?: throw IOException()
    val format = row.getString("format").takeIf { it in COMPANION_FORMATS } ?: throw IOException()
    return CompanionItem(
        id = id,
        name = row.getString("name").take(240),
        format = format,
        size = if (row.isNull("size")) null else row.getLong("size"),
        ready = row.getBoolean("ready"),
        title = optionalCatalogText(row, "title"),
        author = optionalCatalogText(row, "author"),
        hasCover = (row.opt("has_cover") as? Boolean) ?: false,
    )
}

private fun optionalCatalogText(row: JSONObject, key: String): String? {
    if (!row.has(key) || row.isNull(key)) return null
    val value = row.opt(key) as? String ?: return null
    return value.trim().take(240).ifEmpty { null }
}

private fun pinnedContext(fingerprint: String): SSLContext {
    require(fingerprint.matches(Regex("[a-f0-9]{64}")))
    val expected = fingerprint.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    val manager = object : X509TrustManager {
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            throw CertificateException("Client certificates are not supported")
        }
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val leaf = chain?.firstOrNull() ?: throw CertificateException("No server certificate")
            leaf.checkValidity()
            if (!MessageDigest.isEqual(expected, MessageDigest.getInstance("SHA-256").digest(leaf.encoded))) {
                throw CertificateException("ReadlyBot certificate does not match the setup address")
            }
        }
    }
    // Per connection. HttpsURLConnection continues to enforce hostname verification.
    return SSLContext.getInstance("TLS").apply { init(null, arrayOf(manager), null) }
}

internal fun copyCompanionBody(input: InputStream, output: OutputStream, length: Long, progress: (Long) -> Unit) {
    if (length !in 1..MAX_COMPANION_BYTES) throw IOException()
    val buffer = ByteArray(64 * 1024)
    var copied = 0L
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        copied += count
        if (copied > length) throw IOException()
        output.write(buffer, 0, count)
        progress(copied)
    }
    if (copied != length) throw IOException()
}
