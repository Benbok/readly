package com.example.readly.data.companion

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64
import java.util.UUID

internal const val COMPANION_INSTALLATION_FILE = "readlybot-installation-v1"
internal const val COMPANION_INSTALLATION_HEADER = "X-Readly-Installation"
internal const val COMPANION_MODEL_HEADER = "X-Readly-Model"
internal const val COMPANION_MODEL_MAX_CHARACTERS = 80
internal const val COMPANION_MODEL_MAX_BYTES = 240

private const val COMPANION_INSTALLATION_LENGTH = 36
private val canonicalInstallationId = Regex(
    "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}",
)

internal fun isCanonicalCompanionInstallationId(value: String): Boolean =
    value.matches(canonicalInstallationId)

/**
 * Stores one random installation identifier in the app's private no-backup directory.
 * It survives disconnects and app restarts, while uninstall or clear-data removes it.
 */
internal class CompanionInstallationStore(
    private val directory: File,
    private val generate: () -> UUID = UUID::randomUUID,
) {
    private val file = File(directory, COMPANION_INSTALLATION_FILE)

    fun get(): String = synchronized(lock) {
        read()?.let { return it }
        val created = generate().toString()
        check(isCanonicalCompanionInstallationId(created)) { "Generated installation id is not a canonical UUID v4" }
        write(created)
        if (read() != created) throw IOException("Could not persist installation id")
        created
    }

    private fun read(): String? {
        if (!file.isFile || file.length() != COMPANION_INSTALLATION_LENGTH.toLong()) return null
        val text = try {
            file.readBytes().decodeToString()
        } catch (_: IOException) {
            return null
        }
        return text.takeIf(::isCanonicalCompanionInstallationId)
    }

    private fun write(value: String) {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Cannot create installation directory")
        }
        val temp = File(directory, "$COMPANION_INSTALLATION_FILE.tmp")
        var moved = false
        try {
            temp.writeBytes(value.encodeToByteArray())
            try {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (_: IOException) {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            moved = true
        } finally {
            if (!moved) temp.delete()
        }
    }

    private companion object {
        val lock = Any()
    }
}

internal fun sanitizeCompanionModel(raw: String?): String? {
    if (raw == null) return null
    val cleaned = buildString {
        raw.codePoints().forEach { codePoint ->
            val type = Character.getType(codePoint)
            val printable = when (type) {
                Character.CONTROL.toInt(), Character.FORMAT.toInt(), Character.UNASSIGNED.toInt(),
                Character.PRIVATE_USE.toInt(), Character.SURROGATE.toInt() -> false
                else -> true
            }
            if (!printable || Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) append(' ')
            else appendCodePoint(codePoint)
        }
    }.replace(Regex(" +"), " ").trim()
    if (cleaned.isEmpty()) return null
    if (cleaned.codePointCount(0, cleaned.length) > COMPANION_MODEL_MAX_CHARACTERS) return null
    if (cleaned.encodeToByteArray().size > COMPANION_MODEL_MAX_BYTES) return null
    return cleaned
}

/** Unpadded base64url of the sanitized model label, or null when the name is unsuitable. */
internal fun companionModelHeader(raw: String?): String? =
    sanitizeCompanionModel(raw)?.let {
        Base64.getUrlEncoder().withoutPadding().encodeToString(it.encodeToByteArray())
    }

internal fun companionPairingHeaders(installation: String, model: String?): Map<String, String> {
    require(isCanonicalCompanionInstallationId(installation)) { "Installation id must be a canonical UUID v4" }
    return buildMap {
        put(COMPANION_INSTALLATION_HEADER, installation)
        companionModelHeader(model)?.let { put(COMPANION_MODEL_HEADER, it) }
    }
}

internal fun companionClient(
    origin: String,
    installationDirectory: File,
    model: String?,
    fingerprint: String? = null,
): CompanionClient {
    val installations = CompanionInstallationStore(installationDirectory)
    return CompanionClient(
        origin = origin,
        fingerprint = fingerprint,
        pairingHeaders = { companionPairingHeaders(installations.get(), model) },
    )
}
