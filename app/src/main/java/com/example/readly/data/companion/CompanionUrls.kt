package com.example.readly.data.companion

import java.net.URI
import java.util.Base64

/** Single source of truth for formats accepted by the companion catalog and upload API. */
internal val COMPANION_FORMATS = setOf("epub", "fb2", "cbz", "cbr", "pdf")

internal fun companionCatalogPath(before: Long?, includePdf: Boolean = true, shelf: Long? = null): String {
    require(shelf == null || shelf >= 0L) { "Invalid shelf" }
    val query = mutableListOf<String>()
    if (includePdf) query += "include_pdf=1"
    if (shelf != null) query += "shelf=$shelf"
    if (before != null) query += "before=$before"
    return "/v1/catalog" + if (query.isEmpty()) "" else "?" + query.joinToString("&")
}

internal fun encodeCompanionUploadName(title: String, format: String): String {
    require(format in COMPANION_FORMATS)
    val suffix = ".$format"
    val clean = buildString {
        title.codePoints().forEach { codePoint ->
            val type = Character.getType(codePoint)
            val printable = when (type) {
                Character.CONTROL.toInt(), Character.FORMAT.toInt(), Character.UNASSIGNED.toInt(),
                Character.PRIVATE_USE.toInt(), Character.SURROGATE.toInt() -> false
                else -> true
            }
            val unsafeAscii = codePoint <= 127 && codePoint.toChar() in "/\\:\""
            if (!printable || Character.isSpaceChar(codePoint) || unsafeAscii) append(' ')
            else appendCodePoint(codePoint)
        }
    }.replace(Regex(" +"), " ").trim(' ', '.').ifEmpty { "Readly" }
    val bytes = (clean + suffix).encodeToByteArray()
    val filename = if (bytes.size <= 200) bytes else {
        var end = 200 - suffix.length
        while ((bytes[end].toInt() and 0xc0) == 0x80) end--
        bytes.copyOf(end) + suffix.encodeToByteArray()
    }
    return Base64.getUrlEncoder().withoutPadding().encodeToString(filename)
}

internal fun companionDisplayTitle(name: String, format: String, fallback: String = name.trim()): String {
    val trimmed = name.trim()
    val suffix = ".$format"
    val stripped = if (trimmed.endsWith(suffix, ignoreCase = true)) {
        trimmed.dropLast(suffix.length).trim()
    } else {
        trimmed
    }
    return stripped.ifBlank { fallback }
}

internal fun companionCatalogTitle(item: CompanionItem): String =
    item.title?.trim()?.takeIf { it.isNotEmpty() } ?: companionDisplayTitle(item.name, item.format)

internal fun companionCatalogAuthor(item: CompanionItem): String? =
    item.author?.trim()?.takeIf { it.isNotEmpty() }

internal data class CompanionAddress(val origin: String, val fingerprint: String?) {
    val setupAddress: String get() = fingerprint?.let { "$origin#sha256=$it" } ?: origin
}

internal fun parseCompanionAddress(input: String): CompanionAddress? {
    val trimmed = input.trim()
    val origin = normalizeServerAddress(trimmed.substringBefore('#')) ?: return null
    if ('#' !in trimmed) return CompanionAddress(origin, null)
    val fingerprint = Regex("sha256=([0-9a-fA-F]{64})").matchEntire(trimmed.substringAfter('#'))
        ?.groupValues?.get(1)?.lowercase() ?: return null
    return CompanionAddress(origin, fingerprint)
}

/**
 * Normalizes a server address to a fixed `https://host[:port]` origin.
 * Cleartext schemes, credentials, paths, queries and fragments are rejected: the companion
 * API is reached only over HTTPS, and every request stays on this origin.
 */
fun normalizeServerAddress(input: String): String? {
    val trimmed = input.trim()
    if (trimmed.isEmpty()) return null
    val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
    val uri = try {
        URI(withScheme)
    } catch (_: Exception) {
        return null
    }
    if (!uri.scheme.equals("https", ignoreCase = true)) return null
    if (uri.userInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
    val path = uri.rawPath
    if (!path.isNullOrEmpty() && path != "/") return null
    val host = uri.host?.takeIf { it.isNotBlank() }?.lowercase() ?: return null
    val port = uri.port
    if (port != -1 && port !in 1..65535) return null
    val bareHost = host.removePrefix("[").removeSuffix("]")
    val printableHost = if (':' in bareHost) "[$bareHost]" else bareHost
    return "https://$printableHost" + if (port == -1) "" else ":$port"
}

private val TELEGRAM_NAME = Regex("[A-Za-z0-9_]{5,32}")
private val TELEGRAM_START = Regex("[A-Za-z0-9_\\-]{1,64}")

/**
 * Validates a `telegram_url` received from the server and rebuilds it from the checked parts.
 * Only a fixed `https://t.me/<bot>?start=<one-time id>` deep link ever reaches ACTION_VIEW;
 * any other origin, scheme, path or payload is rejected.
 */
fun validateTelegramDeepLink(raw: String): String? {
    val uri = try {
        URI(raw.trim())
    } catch (_: Exception) {
        return null
    }
    if (!uri.scheme.equals("https", ignoreCase = true)) return null
    if (!uri.rawAuthority.equals("t.me", ignoreCase = true) || uri.rawFragment != null) return null
    val name = uri.rawPath?.removePrefix("/")?.takeIf { it.matches(TELEGRAM_NAME) } ?: return null
    val query = uri.rawQuery ?: return null
    val starts = query.split('&').mapNotNull { pair ->
        val key = pair.substringBefore('=')
        if (key == "start") pair.substringAfter('=', "") else null
    }
    if (starts.size != 1) return null
    val start = starts.single().takeIf { it.matches(TELEGRAM_START) } ?: return null
    return "https://t.me/$name?start=$start"
}
