package com.example.readly.data.manga

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import com.example.readly.data.library.normalizedLibraryTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

internal enum class MangaImportFailure { EMPTY, CORRUPTED_FILE, TOO_LARGE, IO_ERROR }

internal class MangaImportException(val reason: MangaImportFailure, cause: Throwable? = null) : IOException(cause)

internal class DuplicateMangaException(val existing: MangaSeries) : IOException()

internal class MangaRepository(context: Context) {
    private val app = context.applicationContext
    private val rootDir = File(app.noBackupFilesDir, "manga")
    private val prefs = app.getSharedPreferences("readly_manga", Context.MODE_PRIVATE)

    companion object {
        private val mutations = Mutex()
        private val dataLock = Any()
        private const val MAX_DEPTH = 4
        private const val MAX_CHAPTERS = 500
        private const val MAX_PAGES_PER_CHAPTER = 2000
        private const val MAX_PAGE_BYTES = 48L * 1024 * 1024
        private const val MAX_TOTAL_BYTES = 2L * 1024 * 1024 * 1024
        private const val MANIFEST_FILE = "manifest.json"
        private const val COVER_FILE = "cover.jpg"
        private const val TMP_PREFIX = "tmp-"
    }

    private data class DiscoveredImage(
        val documentId: String,
        val displayName: String,
        val folderSegments: List<String>,
        val sizeBytes: Long,
    )

    fun seriesList(): List<MangaSeries> = synchronized(dataLock) {
        prefs.all.keys
            .filter { it.startsWith("series:") }
            .mapNotNull { loadSeries(it.removePrefix("series:")) }
            .sortedWith(compareByDescending<MangaSeries> { it.lastRead }.thenBy { it.title.lowercase() })
    }

    fun series(id: String): MangaSeries? = synchronized(dataLock) {
        loadSeries(id)
    }

    suspend fun renameSeries(id: String, input: String): Boolean = withContext(Dispatchers.IO) {
        val title = normalizedLibraryTitle(input) ?: return@withContext false
        synchronized(dataLock) {
            if (!prefs.contains("series:$id")) return@synchronized false
            val series = loadSeries(id) ?: return@synchronized false
            series.title == title || prefs.edit().putString("displayTitle:$id", title).commit()
        }
    }

    fun coverFile(seriesId: String): File = File(File(rootDir, seriesId), COVER_FILE)

    fun pageFile(seriesId: String, chapterId: String, fileName: String): File =
        File(File(File(rootDir, seriesId), chapterId), fileName)

    fun savePosition(
        seriesId: String,
        chapterId: String,
        position: MangaPosition,
        updateLastChapter: Boolean = false,
    ) = synchronized(dataLock) {
        if (!prefs.contains("series:$seriesId")) return@synchronized
        val progress = readProgress(seriesId)
        val positions = progress.optJSONObject("positions") ?: JSONObject()
        positions.put(
            chapterId,
            JSONObject()
                .put("pageIndex", position.pageIndex.coerceAtLeast(0))
                .put("offsetFraction", position.offsetFraction.coerceIn(0f, 1f).toDouble()),
        )
        progress
            .put("positions", positions)
            .put("lastRead", System.currentTimeMillis())
        if (updateLastChapter || progress.optString("lastChapterId").isBlank()) {
            progress.put("lastChapterId", chapterId)
        }
        prefs.edit().putString("progress:$seriesId", progress.toString()).apply()
    }

    fun setChapterCompleted(seriesId: String, chapterId: String, completed: Boolean) = synchronized(dataLock) {
        if (!prefs.contains("series:$seriesId")) return@synchronized
        val progress = readProgress(seriesId)
        val current = buildSet {
            val arr = progress.optJSONArray("completed") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val id = arr.optString(i)
                if (id.isNotEmpty()) add(id)
            }
        }.toMutableSet()
        if (completed) current += chapterId else current -= chapterId
        val nextArr = JSONArray()
        current.sorted().forEach(nextArr::put)
        progress.put("completed", nextArr)
        prefs.edit().putString("progress:$seriesId", progress.toString()).apply()
    }

    suspend fun cleanupTempDirs() = withContext(Dispatchers.IO) {
        mutations.withLock {
            val children = rootDir.listFiles() ?: return@withLock
            children.filter { it.isDirectory && it.name.startsWith(TMP_PREFIX) }.forEach {
                it.deleteRecursively()
            }
        }
    }

    suspend fun deleteSeries(seriesId: String): Boolean = withContext(Dispatchers.IO) {
        require(isSafeId(seriesId))
        mutations.withLock {
            synchronized(dataLock) {
                if (!prefs.edit().remove("series:$seriesId").remove("progress:$seriesId")
                        .remove("displayTitle:$seriesId").commit()) {
                    throw IOException()
                }
                File(rootDir, seriesId).deleteRecursively()
            }
        }
    }

    suspend fun importFolder(treeUri: Uri, untitledFallback: String): MangaSeries = withContext(Dispatchers.IO) {
        mutations.withLock {
            val context = currentCoroutineContext()
            val sourceKey = "tree:$treeUri"
            seriesList().firstOrNull { it.sourceKey == sourceKey }?.let {
                throw DuplicateMangaException(it)
            }
            if (!rootDir.exists() && !rootDir.mkdirs()) {
                throw MangaImportException(MangaImportFailure.IO_ERROR)
            }
            val seriesId = UUID.randomUUID().toString()
            val tempDir = File(rootDir, "$TMP_PREFIX$seriesId")
            val finalDir = File(rootDir, seriesId)
            var published = false
            try {
                if (!tempDir.mkdirs()) throw MangaImportException(MangaImportFailure.IO_ERROR)
                val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
                val rootTitle = queryDisplayName(treeUri, rootDocId)
                    ?.takeIf(String::isNotBlank)
                    ?: untitledFallback

                val discovered = mutableListOf<DiscoveredImage>()
                scanTree(treeUri, rootDocId, emptyList(), 0, discovered, context)
                val groups = groupChapterEntries(
                    rootTitle = rootTitle,
                    entries = discovered,
                    folderSegments = DiscoveredImage::folderSegments,
                    fileName = DiscoveredImage::displayName,
                )
                if (groups.isEmpty()) throw MangaImportException(MangaImportFailure.EMPTY)
                if (groups.size > MAX_CHAPTERS) throw MangaImportException(MangaImportFailure.TOO_LARGE)

                var totalBytes = 0L
                val chapters = mutableListOf<MangaChapter>()
                var firstPageSpec: Triple<File, Int, Int>? = null
                val buffer = ByteArray(32 * 1024)

                for ((chapterIndex, group) in groups.withIndex()) {
                    context.ensureActive()
                    if (group.items.size > MAX_PAGES_PER_CHAPTER) {
                        throw MangaImportException(MangaImportFailure.TOO_LARGE)
                    }
                    val chapterId = chapterIndex.toString()
                    val chapterDir = File(tempDir, chapterId)
                    if (!chapterDir.mkdir()) throw MangaImportException(MangaImportFailure.IO_ERROR)
                    val pages = mutableListOf<MangaPage>()

                    for ((pageIndex, item) in group.items.withIndex()) {
                        context.ensureActive()
                        if (item.sizeBytes > MAX_PAGE_BYTES || totalBytes + item.sizeBytes > MAX_TOTAL_BYTES) {
                            throw MangaImportException(MangaImportFailure.TOO_LARGE)
                        }
                        val fileName = "$pageIndex.page"
                        val outFile = File(chapterDir, fileName)
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, item.documentId)
                        var written = 0L
                        val stream = app.contentResolver.openInputStream(docUri)
                            ?: throw MangaImportException(MangaImportFailure.CORRUPTED_FILE)
                        stream.use { input ->
                            outFile.outputStream().use { output ->
                                while (true) {
                                    context.ensureActive()
                                    val count = input.read(buffer)
                                    if (count == -1) break
                                    written += count
                                    if (written > MAX_PAGE_BYTES || totalBytes + written > MAX_TOTAL_BYTES) {
                                        throw MangaImportException(MangaImportFailure.TOO_LARGE)
                                    }
                                    output.write(buffer, 0, count)
                                }
                            }
                        }
                        if (written <= 0L) throw MangaImportException(MangaImportFailure.CORRUPTED_FILE)
                        val bounds = readImageBounds(outFile)
                            ?: throw MangaImportException(MangaImportFailure.CORRUPTED_FILE)
                        totalBytes += written
                        if (firstPageSpec == null) {
                            firstPageSpec = Triple(outFile, bounds.outWidth, bounds.outHeight)
                        }
                        pages += MangaPage(
                            index = pageIndex,
                            width = bounds.outWidth,
                            height = bounds.outHeight,
                            fileName = fileName,
                        )
                    }
                    chapters += MangaChapter(
                        id = chapterId,
                        title = group.title,
                        order = chapterIndex,
                        pages = pages,
                    )
                }

                val coverSpec = firstPageSpec ?: throw MangaImportException(MangaImportFailure.EMPTY)
                var coverSaved: String? = null
                val coverBitmap = MangaPageDecoder.decodeCover(coverSpec.first, coverSpec.second, coverSpec.third)
                if (coverBitmap != null) {
                    try {
                        val coverOut = File(tempDir, COVER_FILE)
                        if (coverOut.outputStream().use { coverBitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }) {
                            coverSaved = COVER_FILE
                        }
                    } finally {
                        coverBitmap.recycle()
                    }
                }

                val manifest = JSONObject()
                    .put("id", seriesId)
                    .put("title", rootTitle)
                    .put("sourceKey", sourceKey)
                    .put("coverFileName", coverSaved ?: JSONObject.NULL)
                    .put(
                        "chapters",
                        JSONArray().apply {
                            chapters.forEach { chapter ->
                                put(
                                    JSONObject()
                                        .put("id", chapter.id)
                                        .put("title", chapter.title)
                                        .put("order", chapter.order)
                                        .put(
                                            "pages",
                                            JSONArray().apply {
                                                chapter.pages.forEach { page ->
                                                    put(
                                                        JSONObject()
                                                            .put("index", page.index)
                                                            .put("width", page.width)
                                                            .put("height", page.height)
                                                            .put("fileName", page.fileName),
                                                    )
                                                }
                                            },
                                        ),
                                )
                            }
                        },
                    )
                File(tempDir, MANIFEST_FILE).writeText(manifest.toString(), Charsets.UTF_8)

                if (!tempDir.renameTo(finalDir)) {
                    throw MangaImportException(MangaImportFailure.IO_ERROR)
                }
                val committed = synchronized(dataLock) {
                    prefs.edit().putBoolean("series:$seriesId", true).commit()
                }
                if (!committed) {
                    finalDir.deleteRecursively()
                    throw MangaImportException(MangaImportFailure.IO_ERROR)
                }
                published = true
                MangaSeries(
                    id = seriesId,
                    title = rootTitle,
                    sourceKey = sourceKey,
                    chapters = chapters,
                    coverFileName = coverSaved,
                    lastChapterId = null,
                    chapterPositions = emptyMap(),
                    completedChapterIds = emptySet(),
                    lastRead = 0L,
                )
            } catch (dup: DuplicateMangaException) {
                throw dup
            } catch (error: MangaImportException) {
                throw error
            } catch (security: SecurityException) {
                throw MangaImportException(MangaImportFailure.IO_ERROR, security)
            } catch (io: IOException) {
                throw MangaImportException(MangaImportFailure.IO_ERROR, io)
            } finally {
                if (!published) {
                    tempDir.deleteRecursively()
                }
            }
        }
    }

    private fun scanTree(
        treeUri: Uri,
        parentDocId: String,
        segments: List<String>,
        depth: Int,
        out: MutableList<DiscoveredImage>,
        context: kotlin.coroutines.CoroutineContext,
    ) {
        if (depth > MAX_DEPTH) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        val subfolders = mutableListOf<Pair<String, String>>()
        app.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            while (cursor.moveToNext()) {
                context.ensureActive()
                val docId = if (idIdx >= 0) cursor.getString(idIdx) else null
                val name = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) else null
                val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                if (docId.isNullOrBlank() || name.isNullOrBlank() || isIgnoredMangaSegment(name)) continue
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    subfolders += docId to name
                } else if (isMangaImageName(name)) {
                    out += DiscoveredImage(docId, name, segments, size.coerceAtLeast(0L))
                    if (out.size > MAX_CHAPTERS * MAX_PAGES_PER_CHAPTER) {
                        throw MangaImportException(MangaImportFailure.TOO_LARGE)
                    }
                }
            }
        }
        subfolders.sortWith { a, b -> NaturalOrderComparator.compare(a.second, b.second) }
        for ((childId, childName) in subfolders) {
            context.ensureActive()
            scanTree(treeUri, childId, segments + childName, depth + 1, out, context)
        }
    }

    private fun queryDisplayName(treeUri: Uri, docId: String): String? {
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        return try {
            app.contentResolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun readImageBounds(file: File): BitmapFactory.Options? =
        BitmapFactory.Options().apply {
            inJustDecodeBounds = true
            BitmapFactory.decodeFile(file.path, this)
        }.takeIf { it.outWidth > 0 && it.outHeight > 0 }

    private fun loadSeries(id: String): MangaSeries? {
        if (!isSafeId(id)) return null
        val manifestFile = File(File(rootDir, id), MANIFEST_FILE)
        if (!manifestFile.isFile) return null
        return try {
            val json = JSONObject(manifestFile.readText(Charsets.UTF_8))
            val chaptersArr = json.optJSONArray("chapters") ?: return null
            val chapters = buildList {
                for (i in 0 until chaptersArr.length()) {
                    val ch = chaptersArr.getJSONObject(i)
                    val pagesArr = ch.optJSONArray("pages") ?: continue
                    val pages = buildList {
                        for (j in 0 until pagesArr.length()) {
                            val p = pagesArr.getJSONObject(j)
                            add(
                                MangaPage(
                                    index = p.getInt("index"),
                                    width = p.getInt("width"),
                                    height = p.getInt("height"),
                                    fileName = p.getString("fileName"),
                                ),
                            )
                        }
                    }
                    if (pages.isNotEmpty()) {
                        add(
                            MangaChapter(
                                id = ch.getString("id"),
                                title = ch.getString("title"),
                                order = ch.optInt("order", i),
                                pages = pages,
                            ),
                        )
                    }
                }
            }
            if (chapters.isEmpty()) return null
            val progress = readProgress(id)
            val positionsJson = progress.optJSONObject("positions")
            val positions = buildMap {
                if (positionsJson != null) {
                    val keys = positionsJson.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val entry = positionsJson.optJSONObject(key) ?: continue
                        put(
                            key,
                            MangaPosition(
                                chapterId = key,
                                pageIndex = entry.optInt("pageIndex", 0).coerceAtLeast(0),
                                offsetFraction = entry.optDouble("offsetFraction", 0.0).toFloat().coerceIn(0f, 1f),
                            ),
                        )
                    }
                }
            }
            val completedArr = progress.optJSONArray("completed")
            val completed = buildSet {
                if (completedArr != null) {
                    for (i in 0 until completedArr.length()) {
                        val cid = completedArr.optString(i)
                        if (cid.isNotEmpty()) add(cid)
                    }
                }
            }
            val cover = if (json.isNull("coverFileName")) null else json.optString("coverFileName").takeIf { it.isNotBlank() }
            val lastChapterId = progress.optString("lastChapterId").takeIf { it.isNotBlank() }
            MangaSeries(
                id = id,
                title = prefs.getString("displayTitle:$id", null) ?: json.getString("title"),
                sourceKey = json.optString("sourceKey"),
                chapters = chapters,
                coverFileName = cover,
                lastChapterId = lastChapterId,
                chapterPositions = positions,
                completedChapterIds = completed,
                lastRead = progress.optLong("lastRead", 0L),
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun readProgress(id: String): JSONObject =
        try {
            JSONObject(prefs.getString("progress:$id", "{}") ?: "{}")
        } catch (_: Exception) {
            JSONObject()
        }

    private fun isSafeId(id: String): Boolean =
        runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)
}
