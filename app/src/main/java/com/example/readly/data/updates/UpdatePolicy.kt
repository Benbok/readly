package com.example.readly.data.updates

import java.net.URI

internal val stableVersion = Regex("(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)")

internal fun isNewerRelease(tag: String, installed: String): Boolean {
    if (!tag.startsWith('v')) return false
    fun parts(s: String): List<Int>? {
        if (!stableVersion.matches(s)) return null
        return s.split('.').map { it.toIntOrNull() ?: return null }
    }
    val candidate = parts(tag.drop(1)) ?: return false
    val current = parts(installed) ?: return false
    return candidate.zip(current).firstOrNull { (a, b) -> a != b }?.let { (a, b) -> a > b } ?: false
}

internal fun isOfficialUpdateUrl(url: String, version: String): Boolean = stableVersion.matches(version) &&
    url == "https://github.com/Benbok/readly/releases/download/v$version/Readly-$version.apk"

internal fun legacyReleaseTag(url: String): String? {
    val prefix = "https://github.com/Benbok/readly/releases/download/v"
    val suffix = "/readly-update.json"
    if (!url.startsWith(prefix) || !url.endsWith(suffix)) return null
    val version = url.removePrefix(prefix).removeSuffix(suffix)
    return if (stableVersion.matches(version)) "v$version" else null
}

internal fun isUpdateDownloadHost(url: String): Boolean {
    val uri = runCatching { URI(url) }.getOrNull() ?: return false
    return uri.scheme == "https" && uri.userInfo == null && uri.fragment == null && uri.port in listOf(-1, 443) &&
        uri.host in setOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")
}

internal fun shouldShowReleaseNotes(current: Long, packaged: Long, seen: Long, installedAt: Long, updatedAt: Long) =
    current == packaged && seen < current && updatedAt > installedAt
