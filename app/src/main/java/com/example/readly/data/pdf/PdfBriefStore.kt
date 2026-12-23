package com.example.readly.data.pdf

import android.content.Context
import com.example.readly.data.library.BookFormat
import com.example.readly.data.library.BookRepository
import com.example.readly.data.library.bookDataLock
import com.example.readly.domain.pdf.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.UUID
import kotlin.coroutines.CoroutineContext

internal class PdfBriefCapacityExceeded(message: String) : IOException(message)

internal class PdfBriefStore(private val directory: File, private val exists: (String) -> Boolean) {
    constructor(context: Context, books: BookRepository) : this(context.noBackupFilesDir, { books.book(it)?.format == BookFormat.PDF })

    suspend fun document(id: String): PdfBriefState = locked { readDocument(id) }

    suspend fun templates(): List<PdfBriefTemplate> = locked { readTemplates() }

    suspend fun roles(): List<PdfBriefRole> = locked { readRoles() }

    suspend fun saveRole(id: String, role: String): PdfBriefState = locked {
        require(role.length <= PDF_ROLE_LIMIT)
        readDocument(id).copy(role = role, roleId = null).also { writeDocument(id, it, this) }
    }

    suspend fun selectRole(id: String, roleId: String?): PdfBriefState = locked {
        val role = roleId?.let { key ->
            readRoles().firstOrNull { it.id == key } ?: throw IOException("Unknown PDF role")
        }
        readDocument(id).copy(role = role?.instruction.orEmpty(), roleId = roleId)
            .also { writeDocument(id, it, this) }
    }

    suspend fun saveNamedRole(role: PdfBriefRole): List<PdfBriefRole> = locked {
        require(role.valid())
        val before = readRoles()
        val after = if (before.any { it.id == role.id }) before.map { if (it.id == role.id) role else it }
            else before + role
        if (after.size > MAX_ROLES) throw IOException("PDF role limit reached")
        write(rolesFile(), JSONObject().put("v", 1).put("roles", encode(after) {
            JSONObject().put("id", it.id).put("title", it.title).put("instruction", it.instruction)
        }), this)
        after
    }

    suspend fun saveBrief(id: String, brief: SavedPdfBrief): PdfBriefState = locked {
        val before = readDocument(id)
        val previous = before.saved.firstOrNull { it.matchesVersion(brief.template, brief.role) }
        val content = mergePdfBriefContent(previous?.content, brief.content)
        if (content.sections.isEmpty()) throw IOException("Empty PDF brief")
        if (content.sections.size > MAX_SAVED_SECTIONS || content.sections.sumOf { it.points.size } > MAX_SAVED_POINTS) {
            throw PdfBriefCapacityExceeded("PDF brief content limit")
        }
        val next = if (previous == null) {
            val recordId = if (before.saved.any { it.recordId == brief.recordId }) UUID.randomUUID().toString() else brief.recordId
            brief.copy(content = content, recordId = recordId)
        } else {
            val merged = previous.copy(template = brief.template, content = content,
                hasOmissions = previous.hasOmissions || brief.hasOmissions)
            if (merged == previous) return@locked before
            merged.copy(updatedAt = maxOf(previous.updatedAt, brief.updatedAt))
        }
        val saved = listOf(next) + before.saved.filterNot { it.recordId == next.recordId }
        if (saved.size > MAX_BRIEFS) throw PdfBriefCapacityExceeded("PDF brief count limit")
        before.copy(saved = saved).also { writeDocument(id, it, this) }
    }

    suspend fun saveTemplate(template: PdfBriefTemplate): List<PdfBriefTemplate> = locked {
        require(template.valid())
        val before = readTemplates()
        val after = if (before.any { it.id == template.id }) before.map { if (it.id == template.id) template else it }
            else before + template
        if (after.size > MAX_TEMPLATES) throw IOException("PDF template limit reached")
        write(templatesFile(), JSONObject().put("v", 1).put("templates", encode(after) { it.json() }), this)
        after
    }

    private suspend fun <T> locked(action: CoroutineContext.() -> T): T = withContext(Dispatchers.IO) {
        synchronized(bookDataLock) {
            coroutineContext.ensureActive()
            try { action(coroutineContext) } catch (error: JSONException) { throw IOException("Invalid PDF brief storage", error) }
        }
    }

    private fun documentFile(id: String): File {
        require(UUID.fromString(id).toString() == id)
        if (!exists(id)) throw IOException("PDF removed")
        return File(directory, "pdf-briefs-$id.json")
    }

    private fun templatesFile() = File(directory, "pdf-brief-templates.json")
    private fun rolesFile() = File(directory, "pdf-brief-roles.json")

    private fun readDocument(id: String): PdfBriefState {
        val json = read(documentFile(id)) ?: return PdfBriefState()
        if (json.getString("document") != id) throw IOException("PDF brief belongs to another document")
        return PdfBriefState(json.getString("role"), decode(json.getJSONArray("saved"), MAX_BRIEFS) { it.savedBrief() },
            json.optString("roleId").takeIf { it.isNotBlank() })
    }

    private fun readRoles(): List<PdfBriefRole> = read(rolesFile())?.let {
        decode(it.getJSONArray("roles"), MAX_ROLES) { item ->
            PdfBriefRole(item.getString("id"), item.getString("title"), item.getString("instruction"))
                .also { role -> if (!role.valid()) throw IOException("Invalid PDF role") }
        }
    }.orEmpty()

    private fun readTemplates(): List<PdfBriefTemplate> = read(templatesFile())?.let {
        decode(it.getJSONArray("templates"), MAX_TEMPLATES) { item -> item.template() }
    }.orEmpty()

    private fun writeDocument(id: String, state: PdfBriefState, scope: CoroutineContext) = write(documentFile(id),
        JSONObject().put("v", 1).put("document", id).put("role", state.role)
            .apply { state.roleId?.let { put("roleId", it) } }
            .put("saved", encode(state.saved) { it.json() }), scope)

    private fun read(file: File): JSONObject? {
        val bytes = try { Files.newInputStream(file.toPath()).use { it.readNBytes(MAX_FILE_BYTES + 1) } }
            catch (_: NoSuchFileException) { return null }
        if (bytes.size > MAX_FILE_BYTES) throw IOException("PDF brief storage too large")
        return JSONObject(bytes.decodeToString()).also { if (it.getInt("v") != 1) throw IOException("Unknown PDF brief format") }
    }

    private fun write(file: File, data: JSONObject, scope: CoroutineContext) {
        val bytes = data.toString().encodeToByteArray()
        if (bytes.size > MAX_FILE_BYTES) throw PdfBriefCapacityExceeded("PDF brief storage too large")
        val stage = File("${file.path}.new")
        try {
            stage.outputStream().use { it.write(bytes); it.fd.sync() }
            scope.ensureActive()
            Files.move(stage.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally { Files.deleteIfExists(stage.toPath()) }
    }

    private fun PdfBriefTemplate.json() = JSONObject().put("id", id).put("title", title).put("instruction", instruction)
    private fun JSONObject.template() = PdfBriefTemplate(getString("id"), getString("title"), getString("instruction"))
        .also { if (!it.valid()) throw IOException("Invalid PDF template") }

    private fun SavedPdfBrief.json() = JSONObject().put("template", template.json()).put("role", role).put("date", createdAt)
        .put("recordId", recordId).put("hasOmissions", hasOmissions).put("updatedAt", updatedAt)
        .put("limitations", content.limitations).put("sections", encode(content.sections) { section ->
            JSONObject().put("title", section.title).put("points", encode(section.points) { point ->
                JSONObject().put("text", point.text).put("pages", JSONArray(point.pages))
            })
        })

    private fun JSONObject.savedBrief(): SavedPdfBrief {
        val template = getJSONObject("template").template()
        val date = getLong("date")
        var pointCount = 0
        val sections = decode(getJSONArray("sections"), MAX_SAVED_SECTIONS) { section ->
            val points = decode(section.getJSONArray("points"), MAX_SAVED_POINTS - pointCount) { point ->
                val pages = point.getJSONArray("pages")
                if (pages.length() !in 1..2) throw IOException("Invalid PDF page refs")
                PdfBriefPoint(point.getString("text"), List(pages.length()) {
                    pages.getInt(it).also { number -> if (number < 1) throw IOException("Invalid PDF page number") }
                })
            }
            pointCount += points.size
            PdfBriefSection(section.getString("title"), points)
        }
        return SavedPdfBrief(template, getString("role"), date, PdfBriefContent(sections, getString("limitations")),
            recordId = optString("recordId", "legacy:${template.id}"), hasOmissions = optBoolean("hasOmissions"),
            updatedAt = optLong("updatedAt", date))
    }

    private fun <T> encode(list: List<T>, item: (T) -> JSONObject) = JSONArray().apply { list.forEach { put(item(it)) } }
    private fun <T> decode(array: JSONArray, limit: Int, item: (JSONObject) -> T): List<T> {
        if (array.length() > limit) throw IOException("PDF brief storage limit")
        return List(array.length()) { item(array.getJSONObject(it)) }
    }

    companion object {
        private const val MAX_FILE_BYTES = 3 * 1024 * 1024
        private const val MAX_TEMPLATES = 32
        private const val MAX_ROLES = 32
        private const val MAX_BRIEFS = 64
        private const val MAX_SAVED_SECTIONS = 128
        private const val MAX_SAVED_POINTS = 1_000

        fun files(context: Context, id: String): List<File> {
            val base = File(context.noBackupFilesDir, "pdf-briefs-$id.json")
            return listOf(base, File("${base.path}.new"))
        }
    }
}
