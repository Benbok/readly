package com.example.readly.data.companion

import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** A disposable metadata snapshot and lazy cover cache. Neither stores the bearer credential. */
internal class CompanionCatalogCache(file: File) {
    private val file = AtomicFile(file)
    private val covers = File(file.parentFile, "${file.nameWithoutExtension}-covers")
    private val shelvesFile = AtomicFile(File(file.parentFile, "${file.nameWithoutExtension}-shelves.json"))

    @Synchronized
    fun read(address: CompanionAddress, token: String): CompanionPage? = try {
        val bytes = file.openRead().use { it.readNBytes(MAX_BYTES + 1) }
        if (bytes.size > MAX_BYTES) throw IOException("Oversized catalog cache")
        val root = JSONObject(bytes.decodeToString())
        if (root.getInt("version") != 1 || root.getString("session") != sessionKey(address, token)) null
        else {
            val rows = root.getJSONArray("items")
            if (rows.length() > MAX_ROWS) throw IOException("Too many cached rows")
            val items = (0 until rows.length()).map { parseCompanionItem(rows.getJSONObject(it)) }
            val next = if (root.isNull("next_before")) null else root.getLong("next_before")
            val supportsPdf = if (!root.has("supports_pdf") || root.isNull("supports_pdf")) null
            else root.opt("supports_pdf") as? Boolean ?: throw IOException()
            CompanionPage(items, next, supportsPdf).requireValidWindow()
        }
    } catch (_: IOException) {
        null
    } catch (_: JSONException) {
        null
    }

    @Synchronized
    fun write(address: CompanionAddress, token: String, snapshot: CompanionPage) {
        val rows = snapshot.items.take(MAX_ROWS)
        val next = if (rows.size < snapshot.items.size) rows.last().id else snapshot.next
        val payload = JSONObject().put("version", 1).put("session", sessionKey(address, token))
            .put("next_before", next ?: JSONObject.NULL)
            .put("supports_pdf", snapshot.supportsPdf ?: JSONObject.NULL)
            .put("items", JSONArray().apply {
                rows.forEach { item ->
                    put(JSONObject().put("id", item.id).put("name", item.name).put("format", item.format)
                        .put("size", item.size ?: JSONObject.NULL).put("ready", item.ready)
                        .put("title", item.title).put("author", item.author).put("has_cover", item.hasCover))
                }
            }).toString().encodeToByteArray()
        if (payload.size > MAX_BYTES) return
        file.writeBytes(payload)
    }

    @Synchronized
    fun readShelves(address: CompanionAddress, token: String): CompanionShelves? = try {
        val bytes = shelvesFile.openRead().use { it.readNBytes(MAX_SHELVES_BYTES + 1) }
        if (bytes.size > MAX_SHELVES_BYTES) throw IOException("Oversized shelves cache")
        val root = JSONObject(bytes.decodeToString())
        if (root.getInt("version") != 1 || root.getString("session") != sessionKey(address, token)) null
        else parseCompanionShelves(root)
    } catch (_: IOException) {
        null
    } catch (_: JSONException) {
        null
    }

    @Synchronized
    fun writeShelves(address: CompanionAddress, token: String, snapshot: CompanionShelves) {
        val shelves = snapshot.shelves.take(MAX_COMPANION_SHELVES)
        val payload = JSONObject().put("version", 1).put("session", sessionKey(address, token))
            .put("unassigned_count", snapshot.unassignedCount)
            .put("shelves", JSONArray().apply {
                shelves.forEach { shelf ->
                    put(JSONObject().put("id", shelf.id).put("name", shelf.name).put("count", shelf.count))
                }
            }).toString().encodeToByteArray()
        if (payload.size > MAX_SHELVES_BYTES) return
        shelvesFile.writeBytes(payload)
    }

    @Synchronized
    fun clearShelves() {
        shelvesFile.delete()
    }

    @Synchronized
    fun readCover(address: CompanionAddress, token: String, id: Long): ByteArray? {
        val entry = coverFile(address, token, id)
        return try {
            entry.openRead().use { it.readNBytes(MAX_COMPANION_COVER_BYTES + 1) }
                .takeIf { it.size in 1..MAX_COMPANION_COVER_BYTES }
                ?.also { entry.baseFile.setLastModified(System.currentTimeMillis()) }
        } catch (_: IOException) {
            null
        }
    }

    suspend fun writeCover(address: CompanionAddress, token: String, id: Long, bytes: ByteArray) {
        if (bytes.size !in 1..MAX_COMPANION_COVER_BYTES) return
        val context = currentCoroutineContext()
        synchronized(this) {
            // Check under the same lock as clear(), so a cancelled write cannot recreate the cache.
            context.ensureActive()
            val entry = coverFile(address, token, id)
            entry.writeBytes(bytes)
            // Count interrupted atomic writes too, so they cannot accumulate across restarts.
            covers.listFiles().orEmpty().asSequence()
                .filter { it.isFile && it != entry.baseFile }
                .sortedByDescending { it.lastModified() }
                .drop(MAX_DISK_COVERS - 1)
                .forEach { it.delete() }
        }
    }

    @Synchronized
    fun clear() {
        file.delete()
        shelvesFile.delete()
        covers.listFiles()?.forEach { it.delete() }
        covers.delete()
    }

    private fun coverFile(address: CompanionAddress, token: String, id: Long) =
        AtomicFile(File(covers, "${sessionKey(address, token)}-$id.cover"))

    private fun AtomicFile.writeBytes(bytes: ByteArray) {
        val stream = startWrite()
        try {
            stream.write(bytes)
            finishWrite(stream)
        } catch (error: Exception) {
            failWrite(stream)
            throw error
        }
    }

    private fun sessionKey(address: CompanionAddress, token: String): String =
        MessageDigest.getInstance("SHA-256").digest("${address.setupAddress}|$token".encodeToByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private companion object {
        const val MAX_ROWS = 300
        const val MAX_BYTES = 2 * 1024 * 1024
        const val MAX_SHELVES_BYTES = 2 * 1024 * 1024
        const val MAX_DISK_COVERS = 64
    }
}
