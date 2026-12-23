package com.example.readly.data.library

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import com.example.readly.data.pdf.PdfBriefStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.coverFitting
import org.readium.r2.shared.publication.services.isRestricted
import android.util.Size
import org.readium.r2.shared.util.getOrElse
import org.readium.r2.shared.util.use
import org.readium.r2.shared.util.asset.AssetRetriever
import org.readium.r2.shared.util.http.DefaultHttpClient
import org.readium.r2.shared.util.toUrl
import org.readium.r2.streamer.PublicationOpener
import org.readium.r2.streamer.parser.DefaultPublicationParser
import java.io.File
import java.io.DataInputStream
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.zip.ZipFile

enum class BookFormat(val extension: String) { EPUB("epub"), CBR("cbr"), FB2("fb2"), CBZ("cbz"), PDF("pdf") }

internal enum class LibrarySection { BOOKS, COMICS_MANGA, READLYBOT }
internal val BookFormat.isComic: Boolean get() = this == BookFormat.CBR || this == BookFormat.CBZ
internal val BookFormat.section: LibrarySection
    get() = if (isComic) LibrarySection.COMICS_MANGA else LibrarySection.BOOKS
internal val LibrarySection.shelfScope: ShelfScope?
    get() = when (this) {
        LibrarySection.BOOKS -> ShelfScope.BOOKS
        LibrarySection.COMICS_MANGA -> ShelfScope.COMICS_MANGA
        LibrarySection.READLYBOT -> null
    }

data class Book(val id: String, val title: String, val author: String, val format: BookFormat = BookFormat.EPUB)

class DuplicateBookException(val existing: Book) : IOException()
internal class ComicImportException(cause: IOException) : IOException(cause)
internal class Fb2ImportException(cause: IOException) : IOException(cause)

internal val bookDataLock = Any()

data class ReadingMark(val locator: Locator, val note: String?) {
    val quote: String? get() = locator.text.highlight
}

class BookRepository(context: Context) {
    private val app = context.applicationContext
    private val storage = app.getSharedPreferences("readly", Context.MODE_PRIVATE)
    private val folder = File(app.noBackupFilesDir, "library")
    private val http = DefaultHttpClient()
    private val assets = AssetRetriever(app.contentResolver, http)
    private val opener = PublicationOpener(DefaultPublicationParser(app, http, assets, pdfFactory = null))

    fun books(): List<Book> = storage.all.keys.filter { it.startsWith("book:") }
        .mapNotNull { book(it.removePrefix("book:")) }
        .sortedBy { it.title.lowercase() }

    internal fun catalog(): List<LibraryEntry> = books().map { book ->
        val id = book.id
        val saved = position(id)
        val comicProgress = if (book.format.isComic && hasComicPosition(id)) {
            (comicPosition(id) + 1).toDouble() / comicPageCount(id).coerceAtLeast(1)
        } else null
        LibraryEntry(
            book = book,
            lastRead = storage.getLong("lastRead:$id", 0L),
            progress = comicProgress ?: pdfPosition(id)?.let { (it + 1.0) / pdfPageCount(id).coerceAtLeast(1) }
                ?: saved?.let { it.locations.totalProgression ?: 0.0 },
            favorite = storage.getBoolean("favorite:$id", false),
            completed = storage.getBoolean("completed:$id", false),
        )
    }

    internal fun setFavorite(id: String, favorite: Boolean) = synchronized(bookDataLock) {
        if (storage.contains("book:$id")) storage.edit().putBoolean("favorite:$id", favorite).apply()
    }

    internal fun setCompleted(id: String, completed: Boolean) = synchronized(bookDataLock) {
        if (storage.contains("book:$id")) storage.edit().putBoolean("completed:$id", completed).apply()
    }

    /** A manual unmark wins until the reader reaches the end again from an earlier position. */
    internal fun completeAtEnd(id: String, reachedFromEarlier: Boolean) = synchronized(bookDataLock) {
        if (storage.contains("book:$id") &&
            (reachedFromEarlier || !storage.contains("completed:$id")) &&
            !storage.getBoolean("completed:$id", false)
        ) storage.edit().putBoolean("completed:$id", true).apply()
    }

    fun book(id: String): Book? {
        val data = storage.getString("book:$id", null) ?: return null
        val json = JSONObject(data)
        val format = BookFormat.entries.firstOrNull { it.name == json.optString("format") } ?: BookFormat.EPUB
        if (!file(id, format).isFile) return null
        val title = storage.getString("displayTitle:$id", null) ?: json.getString("title")
        return Book(id, title, json.getString("author"), format)
    }

    internal suspend fun renameBook(id: String, input: String): Boolean = withContext(Dispatchers.IO) {
        val title = normalizedLibraryTitle(input) ?: return@withContext false
        synchronized(bookDataLock) {
            val book = book(id) ?: return@synchronized false
            book.title == title || storage.edit().putString("displayTitle:$id", title).commit()
        }
    }

    fun cover(id: String): File = File(folder, "$id.jpg")

    internal fun originalFile(id: String): File? = book(id)?.let { file(it.id, it.format) }

    private fun file(id: String, format: BookFormat = BookFormat.EPUB) = File(folder, "$id.${format.extension}")
    private fun fb2Rendition(id: String) = File(folder, "$id-fb2.epub")
    private fun comicFolder(id: String) = File(folder, "$id-pages")

    internal fun comicPageCount(id: String): Int = storage.getString("book:$id", null)
        ?.let { JSONObject(it).optInt("pageCount") } ?: 0

    internal fun comicPosition(id: String): Int = storage.getInt("comicPosition:$id", 0)
    internal fun hasComicPosition(id: String): Boolean = storage.contains("comicPosition:$id")

    internal fun pdfPageCount(id: String): Int = storage.getString("book:$id", null)
        ?.let { JSONObject(it) }?.takeIf { it.optString("format") == BookFormat.PDF.name }
        ?.optInt("pageCount") ?: 0

    internal fun pdfPosition(id: String): Int? = storage.getInt("pdfPosition:$id", -1).takeIf { it >= 0 }

    internal fun savePdfPosition(id: String, page: Int) = synchronized(bookDataLock) {
        val count = pdfPageCount(id)
        if (page !in 0 until count) return@synchronized
        val earlier = pdfPosition(id)?.let { it < page } == true
        val edit = storage.edit().putInt("pdfPosition:$id", page)
            .putLong("lastRead:$id", System.currentTimeMillis())
        if (page == count - 1 && (earlier || !storage.contains("completed:$id"))) {
            edit.putBoolean("completed:$id", true)
        }
        edit.apply()
    }

    internal suspend fun pdfPage(id: String, page: Int, target: Int): Bitmap = withContext(Dispatchers.IO) {
        if (page !in 0 until pdfPageCount(id)) throw IOException()
        renderPdfPage(app, file(id, BookFormat.PDF), page, target).bitmap
    }

    internal suspend fun pdfOutline(id: String): List<com.example.readly.domain.pdf.PdfOutlineItem> =
        withContext(Dispatchers.IO) {
            val count = pdfPageCount(id)
            if (count <= 0) return@withContext emptyList()
            readPdfOutline(app, file(id, BookFormat.PDF)).filter { it.page in 0 until count }
        }

    internal suspend fun pdfPageHighlights(
        id: String,
        page: Int,
        terms: List<String>,
    ): List<com.example.readly.domain.pdf.NormalizedPdfRect> = withContext(Dispatchers.IO) {
        if (page !in 0 until pdfPageCount(id) || !supportsPdfTextSearch()) return@withContext emptyList()
        pdfSearchBounds(app, file(id, BookFormat.PDF), page, terms)
    }

    internal fun comicBookmarks(id: String): List<Int> {
        val entries = JSONArray(storage.getString("comicBookmarks:$id", "[]"))
        return buildSet {
            for (index in 0 until entries.length()) {
                val page = entries.optInt(index, -1)
                if (page >= 0) add(page)
            }
        }.sorted()
    }

    internal fun addComicBookmark(id: String, page: Int, pageCount: Int): List<Int> = synchronized(bookDataLock) {
        if (page !in 0 until pageCount || !storage.contains("book:$id")) return@synchronized comicBookmarks(id)
        val updated = (comicBookmarks(id) + page).distinct().sorted()
        saveComicBookmarks(id, updated)
        updated
    }

    internal fun removeComicBookmark(id: String, page: Int): List<Int> = synchronized(bookDataLock) {
        if (!storage.contains("book:$id")) return@synchronized emptyList()
        val updated = comicBookmarks(id).filterNot { it == page }
        saveComicBookmarks(id, updated)
        updated
    }

    private fun saveComicBookmarks(id: String, pages: List<Int>) {
        val array = JSONArray()
        pages.forEach(array::put)
        storage.edit().putString("comicBookmarks:$id", array.toString()).apply()
    }

    internal fun saveComicPosition(id: String, page: Int, pageCount: Int, reachedFromEarlier: Boolean) {
        synchronized(bookDataLock) {
            if (page !in 0 until pageCount || !storage.contains("book:$id")) return
            val edit = storage.edit().putInt("comicPosition:$id", page)
                .putLong("lastRead:$id", System.currentTimeMillis())
            if (page == pageCount - 1 && (reachedFromEarlier || !storage.contains("completed:$id"))) {
                edit.putBoolean("completed:$id", true)
            }
            edit.apply()
        }
    }

    internal fun comicInfoRtl(id: String): Boolean? {
        val data = storage.getString("book:$id", null) ?: return null
        val json = JSONObject(data)
        return if (json.has("rtl")) json.optBoolean("rtl") else null
    }

    internal fun comicRtlOverride(id: String): Boolean? =
        if (storage.contains("comicRtl:$id")) storage.getBoolean("comicRtl:$id", false) else null

    internal fun saveComicRtlOverride(id: String, rtl: Boolean) = synchronized(bookDataLock) {
        if (storage.contains("book:$id")) storage.edit().putBoolean("comicRtl:$id", rtl).apply()
    }

    internal fun comicChapters(id: String): List<ComicChapter> = synchronized(bookDataLock) {
        val data = storage.getString("book:$id", null) ?: return@synchronized emptyList()
        val json = JSONObject(data)
        if (json.has("chapters")) {
            return@synchronized parseChapters(json.optJSONArray("chapters"))
        }
        val format = BookFormat.entries.firstOrNull { it.name == json.optString("format") } ?: return@synchronized emptyList()
        if (!format.isComic) return@synchronized emptyList()
        val archiveFile = file(id, format)
        if (!archiveFile.isFile) return@synchronized emptyList()
        val indexed = ComicArchive.readChapters(archiveFile, format)
        json.put("chapters", serializeChapters(indexed))
        storage.edit().putString("book:$id", json.toString()).apply()
        indexed
    }

    private fun serializeChapters(chapters: List<ComicChapter>): JSONArray = JSONArray().apply {
        chapters.forEach { chapter ->
            put(
                JSONObject()
                    .put("title", chapter.title)
                    .put("startPage", chapter.startPage)
                    .put("pageCount", chapter.pageCount),
            )
        }
    }

    private fun parseChapters(array: JSONArray?): List<ComicChapter> {
        if (array == null) return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val entry = array.optJSONObject(index) ?: continue
                val title = entry.optString("title").takeIf { it.isNotBlank() } ?: continue
                val startPage = entry.optInt("startPage", -1)
                val pageCount = entry.optInt("pageCount", 0)
                if (startPage >= 0 && pageCount > 0) {
                    add(ComicChapter(title = title, startPage = startPage, pageCount = pageCount))
                }
            }
        }
    }

    internal suspend fun comicPage(id: String, index: Int, target: Int, sharperThan: Int = 0): Bitmap? = withContext(Dispatchers.IO) {
        ComicArchive.decode(ComicArchive.pageFile(comicFolder(id), index), target, sharperThan)
    }

    suspend fun importBook(uri: Uri, declaredType: String? = null): Book = withContext(Dispatchers.IO) {
        mutations.withLock {
            verifyReadableUri(uri)
            val filename = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
                .orEmpty().ifBlank { uri.lastPathSegment?.substringAfterLast('/').orEmpty() }
            storeImport(filename, declaredType, { app.contentResolver.getType(uri) }) {
                app.contentResolver.openInputStream(uri) ?: throw IOException()
            }
        }
    }

    internal suspend fun importDownloadedFile(file: File, filename: String): Book = withContext(Dispatchers.IO) {
        mutations.withLock { storeImport(filename) { file.inputStream() } }
    }

    private suspend fun storeImport(
        filename: String,
        declaredType: String? = null,
        resolverType: () -> String? = { null },
        openInput: () -> java.io.InputStream,
    ): Book {
        folder.mkdirs()
        val id = UUID.randomUUID().toString()
        val temp = File(folder, "$id.pending")
        var control = file(id)
        val pages = comicFolder(id)
        val artwork = cover(id)
        val rendition = fb2Rendition(id)
        var saved = false
        var format = BookFormat.EPUB
        try {
            val extension = filename.substringAfterLast('.', "")
            val namedFormat = BookFormat.entries.firstOrNull { it.extension.equals(extension, ignoreCase = true) }
            format = namedFormat ?: BookFormat.EPUB
            val name = filename.substringBeforeLast('.')
            openInput().use { input ->
                temp.outputStream().use { output ->
                    if (format != BookFormat.FB2) input.copyTo(output) else {
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count == -1) break
                            total += count
                            if (total > Fb2Epub.MAX_SOURCE_BYTES) throw IOException("FB2 exceeds import size limit")
                            output.write(buffer, 0, count)
                        }
                    }
                }
            }
            val size = temp.length()
            format = namedFormat ?: detectFormat(temp)
                ?: formatForMime(resolverType())
                ?: formatForMime(declaredType)
                ?: BookFormat.EPUB
            if (format == BookFormat.FB2 && size > Fb2Epub.MAX_SOURCE_BYTES) {
                throw IOException("FB2 exceeds import size limit")
            }
            control = file(id, format)
            books().firstOrNull { existing ->
                val original = file(existing.id, existing.format)
                original.length() == size && sameBytes(temp, original, size)
            }?.let { throw DuplicateBookException(it) }
            var pageCount = 0
            var comicInfo: ComicInfo? = null
            var comicChapters: List<ComicChapter> = emptyList()
            val imported = when (format) {
                BookFormat.PDF -> {
                    if (!temp.renameTo(control)) throw IOException()
                    val first = renderPdfPage(app, control, 0, 576)
                    pageCount = first.pageCount
                    try {
                        artwork.outputStream().use {
                            if (!first.bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it)) throw IOException()
                        }
                    } finally {
                        first.bitmap.recycle()
                    }
                    Book(id, name.ifBlank { app.getString(com.example.readly.R.string.pdf_untitled) }, "", format)
                }
                BookFormat.CBR, BookFormat.CBZ -> {
                    val unpacked = ComicArchive.unpack(temp, pages, artwork, format)
                    pageCount = unpacked.pageCount
                    comicInfo = unpacked.info
                    comicChapters = unpacked.chapters
                    if (!temp.renameTo(control)) throw IOException()
                    val fallback = name.ifBlank { app.getString(com.example.readly.R.string.comic_untitled) }
                    val title = comicInfo?.displayTitle(fallback) ?: fallback
                    val author = comicInfo?.displayAuthor().orEmpty()
                    Book(id, title, author, format)
                }
                BookFormat.EPUB, BookFormat.FB2 -> {
                    val document = if (format == BookFormat.FB2) {
                        Fb2Epub.convert(temp, rendition, id, name.ifBlank { app.getString(com.example.readly.R.string.fb2_untitled) })
                        rendition
                    } else {
                        ZipFile(temp).use { zip ->
                            if (zip.getEntry("META-INF/container.xml") == null) throw IOException()
                        }
                        control
                    }
                    if (!temp.renameTo(control)) throw IOException()
                    openFile(document).use { publication ->
                        val title = publication.metadata.title?.takeIf(String::isNotBlank) ?: name
                        val author = publication.metadata.authors.joinToString { it.name }
                        publication.coverFitting(Size(384, 576))?.let { bitmap ->
                            artwork.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                        }
                        Book(id, title, author, format)
                    }
                }
            }
            val json = JSONObject().put("title", imported.title).put("author", imported.author)
                .put("format", format.name)
            if (format == BookFormat.PDF) json.put("pageCount", pageCount)
            if (format.isComic) {
                json.put("pageCount", pageCount)
                json.put("chapters", serializeChapters(comicChapters))
                comicInfo?.series?.let { json.put("series", it) }
                comicInfo?.number?.let { json.put("number", it) }
                comicInfo?.mangaRtl?.let { json.put("rtl", it) }
            }
            saved = storage.edit().putString("book:$id", json.toString()).commit()
            if (!saved) throw IOException()
            return imported
        } catch (duplicate: DuplicateBookException) {
            throw duplicate
        } catch (error: IOException) {
            if (format.isComic) throw ComicImportException(error)
            if (format == BookFormat.FB2) throw Fb2ImportException(error)
            if (format == BookFormat.PDF && error !is PdfLockedException) throw PdfImportException(error)
            throw error
        } finally {
            temp.delete()
            if (!saved) {
                control.delete()
                rendition.delete()
                artwork.delete()
                pages.deleteRecursively()
            }
        }
    }

    private fun sameBytes(first: File, second: File, size: Long): Boolean =
        DataInputStream(first.inputStream().buffered()).use { left ->
            DataInputStream(second.inputStream().buffered()).use { right ->
                val a = ByteArray(64 * 1024)
                val b = ByteArray(a.size)
                var remaining = size
                while (remaining > 0) {
                    val count = minOf(remaining, a.size.toLong()).toInt()
                    left.readFully(a, 0, count)
                    right.readFully(b, 0, count)
                    for (i in 0 until count) if (a[i] != b[i]) return false
                    remaining -= count
                }
                left.read() == -1 && right.read() == -1
            }
        }

    /** The catalogue and deletion marker change together; interrupted cleanup can be retried. */
    suspend fun deleteBook(id: String): Boolean = withContext(Dispatchers.IO) {
        require(isBookId(id))
        mutations.withLock {
            synchronized(bookDataLock) {
                if (storage.contains("book:$id")) {
                    val editor = storage.edit()
                        .remove("book:$id").remove("position:$id").remove("marks:$id")
                        .remove("comicPosition:$id").remove("comicBookmarks:$id").remove("comicRtl:$id")
                        .remove("pdfPosition:$id")
                        .remove("displayTitle:$id")
                        .remove("lastRead:$id").remove("favorite:$id").remove("completed:$id")
                        .putBoolean("deleted:$id", true)
                    removeBookShelfAssignmentFromEditor(storage, editor, id)
                    if (!editor.commit()) throw IOException()
                }
                !storage.getBoolean("deleted:$id", false) || cleanDeleted(id)
            }
        }
    }

    suspend fun retryDeletedCleanup() = withContext(Dispatchers.IO) {
        mutations.withLock {
            synchronized(bookDataLock) {
                storage.all.keys.asSequence().filter { it.startsWith("deleted:") }
                    .map { it.removePrefix("deleted:") }.filter(::isBookId).forEach { cleanDeleted(it) }
            }
        }
    }

    private fun cleanDeleted(id: String): Boolean {
        val artifacts = BookFormat.entries.map { file(id, it) } +
            listOf(fb2Rendition(id), cover(id), File(folder, "$id.pending")) + chatDerivedFiles(app, id) +
            PdfBriefStore.files(app, id)
        return try {
            artifacts.forEach { Files.deleteIfExists(it.toPath()) }
            if (!comicFolder(id).deleteRecursively()) return false
            storage.edit().remove("deleted:$id").commit()
        } catch (_: IOException) {
            false
        }
    }

    private fun isBookId(id: String) = runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)

    private fun verifyReadableUri(uri: Uri) {
        if (uri.scheme != "content") throw IOException()
    }

    suspend fun open(id: String): Publication = withContext(Dispatchers.IO) {
        val book = book(id) ?: throw IOException()
        when (book.format) {
            BookFormat.EPUB -> openFile(file(id))
            BookFormat.FB2 -> openFile(fb2Rendition(id))
            BookFormat.CBR, BookFormat.CBZ, BookFormat.PDF -> throw IOException()
        }
    }

    private suspend fun openFile(file: File): Publication {
        val asset = assets.retrieve(file.toUrl()).getOrElse { throw IOException() }
        val publication = opener.open(asset, allowUserInteraction = false).getOrElse {
            asset.close()
            throw IOException()
        }
        if (publication.isRestricted || publication.readingOrder.isEmpty()) {
            publication.close()
            throw IOException()
        }
        return publication
    }

    fun position(id: String): Locator? = storage.getString("position:$id", null)
        ?.let { Locator.fromJSON(JSONObject(it)) }

    fun savePosition(id: String, locator: Locator) {
        synchronized(bookDataLock) {
            if (storage.contains("book:$id")) storage.edit()
                .putString("position:$id", locator.toJSON().toString())
                .putLong("lastRead:$id", System.currentTimeMillis())
                .apply()
        }
    }

    fun marks(id: String): List<ReadingMark> {
        val entries = JSONArray(storage.getString("marks:$id", "[]"))
        return (0 until entries.length()).mapNotNull { index ->
            val entry = entries.getJSONObject(index)
            Locator.fromJSON(entry.getJSONObject("locator"))?.let {
                ReadingMark(it, if (entry.has("note")) entry.getString("note") else null)
            }
        }
    }

    fun addMark(id: String, mark: ReadingMark) {
        synchronized(bookDataLock) {
            if (!storage.contains("book:$id")) return
            val entries = JSONArray(storage.getString("marks:$id", "[]"))
            val entry = JSONObject().put("locator", mark.locator.toJSON())
            if (mark.note != null) entry.put("note", mark.note)
            storage.edit().putString("marks:$id", entries.put(entry).toString()).apply()
        }
    }

    fun settings(): JSONObject = JSONObject(storage.getString("settings", "{}"))

    fun saveSettings(settings: JSONObject) {
        storage.edit().putString("settings", settings.toString()).apply()
    }

    fun comicSettings(): JSONObject = JSONObject(storage.getString("comicSettings", "{}"))

    fun saveComicSettings(settings: JSONObject) {
        storage.edit().putString("comicSettings", settings.toString()).apply()
    }

    fun pdfSettings(): JSONObject = JSONObject(storage.getString("pdfSettings", "{}"))

    fun savePdfSettings(settings: JSONObject) {
        storage.edit().putString("pdfSettings", settings.toString()).apply()
    }

    private companion object {
        val mutations = Mutex()
        fun detectFormat(source: File): BookFormat? {
            val header = ByteArray(minOf(source.length(), 4096L).toInt())
            DataInputStream(source.inputStream()).use { it.readFully(header) }
            val prefix = header.toString(Charsets.ISO_8859_1)
            if (prefix.startsWith("%PDF-")) return BookFormat.PDF
            if (prefix.startsWith("Rar!\u001a\u0007\u0000") || prefix.startsWith("Rar!\u001a\u0007\u0001\u0000")) {
                return BookFormat.CBR
            }
            if (prefix.startsWith("PK")) return ComicArchive.detectZipFormat(source)
            val xml = when {
                prefix.startsWith("\u00ff\u00fe") || prefix.startsWith("\u00fe\u00ff") -> header.toString(Charsets.UTF_16)
                else -> header.toString(Charsets.UTF_8)
            }.removePrefix("\uFEFF").trimStart()
            if (!xml.startsWith('<')) return null
            val parser = android.util.Xml.newPullParser()
            return try {
                parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
                parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
                parser.setInput(xml.reader())
                if (parser.nextTag() == org.xmlpull.v1.XmlPullParser.START_TAG && parser.name == "FictionBook") BookFormat.FB2 else null
            } catch (_: org.xmlpull.v1.XmlPullParserException) {
                null
            }
        }

        fun formatForMime(mime: String?): BookFormat? = when (mime?.substringBefore(';')?.trim()?.lowercase(java.util.Locale.ROOT)) {
            "application/epub+zip" -> BookFormat.EPUB
            "application/pdf" -> BookFormat.PDF
            "application/vnd.comicbook+zip", "application/x-cbz", "application/cbz" -> BookFormat.CBZ
            "application/vnd.comicbook-rar", "application/x-cbr", "application/cbr", "application/vnd.rar",
            "application/x-rar-compressed", "application/x-rar", "application/rar" -> BookFormat.CBR
            "application/x-fictionbook+xml", "application/x-fictionbook", "application/fb2+xml" -> BookFormat.FB2
            else -> null
        }
    }
}
