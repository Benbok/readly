package com.example.readly.data.updates

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal data class AppRelease(val version: String, val notes: String, val url: String, val size: Long, val digest: String)
internal sealed interface UpdateCheck {
    data object Current : UpdateCheck
    data class MissingApk(val version: String) : UpdateCheck
    data class Available(val release: AppRelease) : UpdateCheck
}
internal class InvalidUpdate : IOException()
private class MissingDownload(val url: String) : IOException()
internal data class InstalledNotes(val code: Long, val text: String)

internal fun parseLatestRelease(json: String, installedVersion: String): UpdateCheck {
    val release = JSONObject(json)
    val tag = release.getString("tag_name")
    if (release.getBoolean("draft") || release.getBoolean("prerelease") || !isNewerRelease(tag, installedVersion)) {
        return UpdateCheck.Current
    }
    val version = tag.drop(1)
    val assets = release.getJSONArray("assets")
    for (index in 0 until assets.length()) {
        val asset = assets.getJSONObject(index)
        if (asset.optString("name") != "Readly-$version.apk") continue
        val url = asset.optString("browser_download_url")
        val size = asset.optLong("size", 0)
        val digest = asset.optString("digest").removePrefix("sha256:")
        if (asset.optString("state") == "uploaded" && isOfficialUpdateUrl(url, version) &&
            size in 1..MAX_APK_BYTES && asset.optString("digest").startsWith("sha256:") && HASH.matches(digest)) {
            val notes = if (release.isNull("body")) "" else release.optString("body").take(16_000)
            return UpdateCheck.Available(AppRelease(version, notes, url, size, digest))
        }
    }
    return UpdateCheck.MissingApk(version)
}

internal class AppUpdates(private val app: Context) {
    private val manager get() = app.packageManager
    private val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
    private val prefs get() = app.getSharedPreferences("release-notes", Context.MODE_PRIVATE)
    private val installed get() = manager.getPackageInfo(app.packageName, flags)

    suspend fun installedNotes(): InstalledNotes? = withContext(Dispatchers.IO) {
        val notes = readNotes() ?: return@withContext null
        if (notes.code == installed.longVersionCode) notes else null
    }

    suspend fun unseenNotes(): InstalledNotes? = withContext(Dispatchers.IO) {
        val notes = readNotes() ?: return@withContext null
        val info = installed
        notes.takeIf { shouldShowReleaseNotes(info.longVersionCode, notes.code, prefs.getLong("seen", 0), info.firstInstallTime, info.lastUpdateTime) }
    }

    fun acknowledge(notes: InstalledNotes) = prefs.edit().putLong("seen", notes.code).apply()

    private fun readNotes(): InstalledNotes? {
        return try {
            app.assets.open("release-notes.txt").bufferedReader().use { reader ->
                val code = reader.readLine()?.toLongOrNull() ?: return null
                reader.readText().trim().takeIf(String::isNotBlank)?.let { InstalledNotes(code, it) }
            }
        } catch (_: IOException) { null }
    }

    suspend fun check(): UpdateCheck = withContext(Dispatchers.IO) {
        val version = installed.versionName ?: throw IOException()
        val connection = connect("https://api.github.com/repos/Benbok/readly/releases/latest")
        val result = try {
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            when (connection.responseCode) {
                404 -> UpdateCheck.Current
                200 -> connection.inputStream.use { parseLatestRelease(readMetadata(it), version) }
                403, 429 -> null
                else -> throw IOException()
            }
        } finally { connection.disconnect() }
        if (result != null) return@withContext result
        try {
            val fallback = openDownload("https://github.com/Benbok/readly/releases/latest/download/readly-update.json", ::readMetadata)
            parseLatestRelease(fallback, version)
        } catch (missing: MissingDownload) {
            val tag = legacyReleaseTag(missing.url) ?: throw missing
            if (isNewerRelease(tag, version)) UpdateCheck.MissingApk(tag.drop(1)) else UpdateCheck.Current
        }
    }

    private fun readMetadata(stream: InputStream): String {
        val bytes = stream.readNBytes(512 * 1024 + 1)
        if (bytes.size > 512 * 1024) throw IOException()
        return bytes.toString(Charsets.UTF_8)
    }

    suspend fun download(release: AppRelease, onProgress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        if (!isOfficialUpdateUrl(release.url, release.version) || release.size !in 1..MAX_APK_BYTES || !HASH.matches(release.digest)) {
            throw InvalidUpdate()
        }
        val directory = File(app.cacheDir, "verified-updates")
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException()
        val temp = File.createTempFile("pending-", ".apk", app.cacheDir)
        try {
            val sha = MessageDigest.getInstance("SHA-256")
            val coroutine = currentCoroutineContext()
            val file = File(directory, "Readly-${release.version}.apk")
            val deadline = android.os.SystemClock.elapsedRealtime() + 180_000
            var total = 0L
            openDownload(release.url) { input ->
                temp.outputStream().buffered().use { output ->
                    val buffer = ByteArray(128 * 1024)
                    var lastPercent = -1
                    while (true) {
                        coroutine.ensureActive()
                        if (android.os.SystemClock.elapsedRealtime() > deadline) throw IOException()
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > release.size) throw InvalidUpdate()
                        sha.update(buffer, 0, n)
                        output.write(buffer, 0, n)
                        val percent = (100 * total / release.size).toInt()
                        if (lastPercent != percent) {
                            lastPercent = percent
                            onProgress(percent / 100f)
                        }
                    }
                }
            }
            val digest = sha.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            if (total != release.size || digest != release.digest) throw InvalidUpdate()
            validatePackage(temp, release.version)
            coroutine.ensureActive()
            if (!temp.renameTo(file)) throw IOException()
            directory.listFiles()?.filter { it != file && it.extension == "apk" }?.forEach { it.delete() }
            file
        } finally { temp.delete() }
    }

    private fun validatePackage(file: File, expectedVersion: String) {
        val current = installed
        val candidate = manager.getPackageArchiveInfo(file.absolutePath, flags) ?: throw InvalidUpdate()
        if (candidate.packageName != app.packageName || candidate.versionName != expectedVersion ||
            candidate.longVersionCode <= current.longVersionCode || (candidate.applicationInfo?.minSdkVersion ?: Int.MAX_VALUE) > android.os.Build.VERSION.SDK_INT ||
            !sameSigners(current, candidate)) throw InvalidUpdate()
    }

    private fun sameSigners(a: PackageInfo, b: PackageInfo): Boolean {
        val current = a.signingInfo?.apkContentsSigners?.toSet().orEmpty()
        return current.isNotEmpty() && current == b.signingInfo?.apkContentsSigners?.toSet()
    }

    private fun <T> openDownload(initial: String, read: (InputStream) -> T): T {
        var url = initial
        repeat(5) {
            if (!isUpdateDownloadHost(url)) throw InvalidUpdate()
            val connection = connect(url)
            try {
                when (connection.responseCode) {
                    200 -> return connection.inputStream.use(read)
                    404 -> throw MissingDownload(url)
                    301, 302, 303, 307, 308 -> {
                        val location = connection.getHeaderField("Location") ?: throw InvalidUpdate()
                        url = URI(url).resolve(location).toString()
                    }
                    else -> throw IOException()
                }
            } finally { connection.disconnect() }
        }
        throw InvalidUpdate()
    }

    private fun connect(url: String) = (URI(url).toURL().openConnection() as HttpsURLConnection).apply {
        instanceFollowRedirects = false
        connectTimeout = 12_000
        readTimeout = 15_000
        setRequestProperty("User-Agent", "Readly-Android")
    }
}

private const val MAX_APK_BYTES = 150L * 1024 * 1024
private val HASH = Regex("[a-f0-9]{64}")
