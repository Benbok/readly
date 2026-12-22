package com.example.readly.data.library

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.github.junrar.Archive
import com.github.junrar.ArchiveOptions
import com.github.junrar.exception.RarException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

internal data class ComicChapter(val title: String, val startPage: Int, val pageCount: Int) {
    val endPage: Int get() = startPage + pageCount - 1
}

internal data class UnpackedComic(
    val pageCount: Int,
    val info: ComicInfo? = null,
    val chapters: List<ComicChapter> = emptyList(),
)

/** Archive paths are used only for sorting. All output filenames are generated locally. */
internal object ComicArchive {
    private const val MAX_ENTRIES = 10_000
    private const val MAX_PAGES = 2_000
    private const val MAX_PAGE_BYTES = 48L * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 1024L * 1024 * 1024
    private val images = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
    private val parts = Regex("[0-9]+|[^0-9]+")
    private val leadingIndexPrefix = Regex("^\\d{1,5}\\s*[-–—._]\\s*(.+)$")

    private data class Page(val name: String, val file: File) {
        val sortParts = parts.findAll(name.lowercase()).map { it.value }.toList()
    }

    fun detectZipFormat(source: File): BookFormat? = ZipFile(source).use { zip ->
        when {
            zip.getEntry("META-INF/container.xml") != null -> BookFormat.EPUB
            zip.size() <= MAX_ENTRIES && zip.entries().asSequence().any {
                !it.isDirectory && isPage(it.name.replace('\\', '/'))
            } -> BookFormat.CBZ
            else -> null
        }
    }

    private fun isPage(name: String): Boolean =
        !name.split('/').any { it.isEmpty() || it.startsWith('.') || it == "__MACOSX" } &&
            name.substringAfterLast('/').substringAfterLast('.', "").lowercase() in images

    private fun isComicInfo(name: String): Boolean {
        val parts = name.split('/')
        return !parts.any { it.isEmpty() || it.startsWith('.') || it == "__MACOSX" } &&
            parts.last().equals("ComicInfo.xml", ignoreCase = true)
    }

    suspend fun unpack(source: File, folder: File, cover: File, format: BookFormat): UnpackedComic {
        if (!folder.mkdir()) throw IOException()
        val (pages, info) = when (format) {
            BookFormat.CBR -> unpackRar(source, folder)
            BookFormat.CBZ -> unpackZip(source, folder)
            else -> error("Not a comic archive: $format")
        }
        val chapters = finishPages(pages, folder, cover)
        return UnpackedComic(pages.size, info, chapters)
    }

    /** Reads only archive entry headers (no decompression) to index chapters for legacy imports. */
    fun readChapters(source: File, format: BookFormat): List<ComicChapter> = try {
        val names = when (format) {
            BookFormat.CBZ -> ZipFile(source).use { zip ->
                if (zip.size() > MAX_ENTRIES) return emptyList()
                zip.entries().asSequence()
                    .filter { !it.isDirectory }
                    .map { it.name.replace('\\', '/') }
                    .filter(::isPage)
                    .toList()
            }
            BookFormat.CBR -> {
                val options = ArchiveOptions.builder().maxDictionarySize(32L * 1024 * 1024).build()
                Archive(source, options).use { archive ->
                    if (archive.hasBrokenHeaders() || archive.isPasswordProtected) return emptyList()
                    val headers = archive.fileHeaders
                    if (headers.size > MAX_ENTRIES) return emptyList()
                    headers.asSequence()
                        .filter { !it.isDirectory && it.redirection == null }
                        .map { it.fileName.replace('\\', '/') }
                        .filter(::isPage)
                        .toList()
                }
            }
            else -> emptyList()
        }
        extractChapters(sortNames(names))
    } catch (_: Exception) {
        emptyList()
    }

    internal fun sortNames(names: List<String>): List<String> =
        names.map { name -> name to parts.findAll(name.lowercase()).map { it.value }.toList() }
            .sortedWith { (nameA, partsA), (nameB, partsB) -> compareSortParts(nameA, partsA, nameB, partsB) }
            .map { it.first }

    internal fun extractChapters(sortedPagePaths: List<String>): List<ComicChapter> {
        if (sortedPagePaths.isEmpty()) return emptyList()
        val folderSegmentsList = sortedPagePaths.map { path ->
            val normalized = path.replace('\\', '/')
            val slash = normalized.lastIndexOf('/')
            if (slash <= 0) emptyList()
            else normalized.substring(0, slash).split('/').filter { it.isNotEmpty() }
        }
        val uniqueFolders = folderSegmentsList.toSet()
        if (uniqueFolders.size < 2) return emptyList()

        // Strip shared top-level wrapper folder when every page sits inside it.
        var commonPrefix = 0
        val minDepth = folderSegmentsList.minOf { it.size }
        while (commonPrefix < minDepth) {
            val candidate = folderSegmentsList[0][commonPrefix]
            if (folderSegmentsList.all { it[commonPrefix] == candidate }) commonPrefix++ else break
        }

        val chapters = mutableListOf<ComicChapter>()
        var currentKey: List<String>? = null
        var startPage = 0
        var count = 0

        for (index in folderSegmentsList.indices) {
            val key = folderSegmentsList[index].drop(commonPrefix)
            if (currentKey == null) {
                currentKey = key
                startPage = index
                count = 1
            } else if (key == currentKey) {
                count++
            } else {
                chapters += ComicChapter(formatChapterTitle(currentKey), startPage, count)
                currentKey = key
                startPage = index
                count = 1
            }
        }
        if (currentKey != null) {
            chapters += ComicChapter(formatChapterTitle(currentKey), startPage, count)
        }
        return chapters
    }

    private fun formatChapterTitle(segments: List<String>): String {
        if (segments.isEmpty()) return "—"
        return segments.joinToString(" / ") { segment ->
            val trimmed = segment.trim()
            val match = leadingIndexPrefix.matchEntire(trimmed)
            val rest = match?.groupValues?.getOrNull(1)?.trim()
            if (rest != null && rest.any(Char::isLetter)) rest else trimmed
        }
    }

    private fun compareSortParts(nameA: String, partsA: List<String>, nameB: String, partsB: List<String>): Int {
        for (index in 0 until minOf(partsA.size, partsB.size)) {
            val left = partsA[index]
            val right = partsB[index]
            val comparison = if (left.first() in '0'..'9' && right.first() in '0'..'9') {
                val x = left.trimStart('0')
                val y = right.trimStart('0')
                x.length.compareTo(y.length).takeIf { it != 0 } ?: x.compareTo(y)
            } else left.compareTo(right)
            if (comparison != 0) return comparison
        }
        return partsA.size.compareTo(partsB.size).takeIf { it != 0 } ?: nameA.compareTo(nameB)
    }

    private suspend fun unpackZip(source: File, folder: File): Pair<MutableList<Page>, ComicInfo?> {
        val context = currentCoroutineContext()
        val pages = mutableListOf<Page>()
        var info: ComicInfo? = null
        var infoDepth = Int.MAX_VALUE
        var total = 0L
        val buffer = ByteArray(32 * 1024)
        ZipFile(source).use { zip ->
            if (zip.size() > MAX_ENTRIES || zip.getEntry("META-INF/container.xml") != null) throw IOException()
            val names = mutableSetOf<String>()
            for (entry in zip.entries()) {
                context.ensureActive()
                val name = entry.name.replace('\\', '/')
                if (entry.isDirectory) continue
                if (isComicInfo(name)) {
                    val depth = name.count { it == '/' }
                    if (depth < infoDepth || (depth == infoDepth && info == null)) {
                        readZipComicInfo(zip, entry, buffer, context)?.let {
                            info = it
                            infoDepth = depth
                        }
                    }
                    continue
                }
                if (!isPage(name)) continue
                val size = entry.size
                if (!names.add(name) || pages.size >= MAX_PAGES || size !in 1..MAX_PAGE_BYTES ||
                    total + size > MAX_TOTAL_BYTES) throw IOException()
                val file = File(folder, "raw-${pages.size}")
                var written = 0L
                val stream = zip.getInputStream(entry) ?: throw IOException()
                CheckedInputStream(stream, CRC32()).use { input ->
                    file.outputStream().use { output ->
                        while (true) {
                            context.ensureActive()
                            val count = input.read(buffer)
                            if (count == -1) break
                            written += count
                            if (written > size) throw IOException()
                            output.write(buffer, 0, count)
                        }
                    }
                    if (written != size || input.checksum.value != entry.crc || dimensions(file) == null) {
                        throw IOException()
                    }
                }
                total += written
                pages += Page(name, file)
            }
        }
        return pages to info
    }

    private fun readZipComicInfo(
        zip: ZipFile,
        entry: ZipEntry,
        buffer: ByteArray,
        context: kotlin.coroutines.CoroutineContext,
    ): ComicInfo? {
        if (entry.size > ComicInfo.MAX_BYTES) return null
        return try {
            val stream = zip.getInputStream(entry) ?: return null
            val out = ByteArrayOutputStream()
            CheckedInputStream(stream, CRC32()).use { input ->
                while (true) {
                    context.ensureActive()
                    val count = input.read(buffer)
                    if (count == -1) break
                    if (out.size() + count > ComicInfo.MAX_BYTES) return null
                    out.write(buffer, 0, count)
                }
                if (entry.size >= 0 && (out.size().toLong() != entry.size || input.checksum.value != entry.crc)) {
                    return null
                }
            }
            ComicInfo.parse(out.toByteArray())
        } catch (_: IOException) {
            context.ensureActive()
            null
        }
    }

    private suspend fun unpackRar(source: File, folder: File): Pair<MutableList<Page>, ComicInfo?> {
        val pages = mutableListOf<Page>()
        var info: ComicInfo? = null
        var infoDepth = Int.MAX_VALUE
        val context = currentCoroutineContext()
        val options = ArchiveOptions.builder().maxDictionarySize(32L * 1024 * 1024).build()
        var total = 0L
        try {
            Archive(source, options).use { archive ->
                if (archive.hasBrokenHeaders() || archive.isPasswordProtected) throw IOException()
                val entries = archive.fileHeaders
                if (entries.size > MAX_ENTRIES) throw IOException()
                for (entry in entries) {
                    context.ensureActive()
                    if (entry.isDirectory || entry.redirection != null) continue
                    val name = entry.fileName.replace('\\', '/')
                    if (isComicInfo(name)) {
                        val depth = name.count { it == '/' }
                        if (!entry.isSplitBefore && !entry.isSplitAfter &&
                            entry.unpSize in 1..ComicInfo.MAX_BYTES &&
                            (depth < infoDepth || (depth == infoDepth && info == null))
                        ) {
                            try {
                                val out = ByteArrayOutputStream()
                                archive.extractFile(entry, object : OutputStream() {
                                    private fun count(length: Int) {
                                        context.ensureActive()
                                        if (out.size() + length > ComicInfo.MAX_BYTES) throw IOException()
                                    }

                                    override fun write(value: Int) {
                                        count(1)
                                        out.write(value)
                                    }

                                    override fun write(bytes: ByteArray, offset: Int, length: Int) {
                                        count(length)
                                        out.write(bytes, offset, length)
                                    }
                                })
                                if (out.size().toLong() == entry.unpSize) {
                                    ComicInfo.parse(out.toByteArray())?.let {
                                        info = it
                                        infoDepth = depth
                                    }
                                }
                            } catch (_: Exception) {
                                context.ensureActive()
                            }
                        }
                        continue
                    }
                    if (!isPage(name)) continue
                    val size = entry.unpSize
                    if (pages.size >= MAX_PAGES || entry.isSplitBefore || entry.isSplitAfter ||
                        size !in 1..MAX_PAGE_BYTES || total + size > MAX_TOTAL_BYTES) throw IOException()
                    val file = File(folder, "raw-${pages.size}")
                    var written = 0L
                    file.outputStream().use { output ->
                        archive.extractFile(entry, object : OutputStream() {
                            private fun count(length: Int) {
                                context.ensureActive()
                                written += length
                                if (written > size) throw IOException()
                            }

                            override fun write(value: Int) {
                                count(1)
                                output.write(value)
                            }

                            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                                count(length)
                                output.write(bytes, offset, length)
                            }
                        })
                    }
                    if (written != size || dimensions(file) == null) throw IOException()
                    total += written
                    pages += Page(name, file)
                }
            }
        } catch (error: RarException) {
            context.ensureActive()
            throw IOException(error)
        }
        return pages to info
    }

    private fun finishPages(pages: MutableList<Page>, folder: File, cover: File): List<ComicChapter> {
        if (pages.isEmpty()) throw IOException()
        pages.sortWith { a, b -> compareSortParts(a.name, a.sortParts, b.name, b.sortParts) }
        pages.forEachIndexed { index, page ->
            if (!page.file.renameTo(pageFile(folder, index))) throw IOException()
        }
        val bitmap = decode(pageFile(folder, 0), 576) ?: throw IOException()
        try {
            if (!cover.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }) throw IOException()
        } finally {
            bitmap.recycle()
        }
        return extractChapters(pages.map { it.name })
    }

    fun pageFile(folder: File, index: Int) = File(folder, "$index.page")

    fun decode(file: File, target: Int, sharperThan: Int = 0): Bitmap? {
        val bounds = dimensions(file) ?: return null
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (longest / sample > target * 2 ||
            (bounds.outWidth / sample).toLong() * (bounds.outHeight / sample) > 8_000_000L
        ) sample *= 2
        if (longest / sample <= sharperThan) return null
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun dimensions(file: File): BitmapFactory.Options? = BitmapFactory.Options().apply {
        inJustDecodeBounds = true
        BitmapFactory.decodeFile(file.path, this)
    }.takeIf { it.outWidth > 0 && it.outHeight > 0 }
}
