package com.example.readly.data.library

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.github.junrar.Archive
import com.github.junrar.ArchiveOptions
import com.github.junrar.exception.RarException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.ZipFile

/** Archive paths are used only for sorting. All output filenames are generated locally. */
internal object ComicArchive {
    private const val MAX_ENTRIES = 10_000
    private const val MAX_PAGES = 2_000
    private const val MAX_PAGE_BYTES = 48L * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 1024L * 1024 * 1024
    private val images = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
    private val parts = Regex("[0-9]+|[^0-9]+")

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

    suspend fun unpack(source: File, folder: File, cover: File, format: BookFormat): Int {
        if (!folder.mkdir()) throw IOException()
        val pages = when (format) {
            BookFormat.CBR -> unpackRar(source, folder)
            BookFormat.CBZ -> unpackZip(source, folder)
            else -> error("Not a comic archive: $format")
        }
        return finishPages(pages, folder, cover)
    }

    private suspend fun unpackZip(source: File, folder: File): MutableList<Page> {
        val context = currentCoroutineContext()
        val pages = mutableListOf<Page>()
        var total = 0L
        val buffer = ByteArray(32 * 1024)
        ZipFile(source).use { zip ->
            if (zip.size() > MAX_ENTRIES || zip.getEntry("META-INF/container.xml") != null) throw IOException()
            val names = mutableSetOf<String>()
            for (entry in zip.entries()) {
                context.ensureActive()
                val name = entry.name.replace('\\', '/')
                if (entry.isDirectory || !isPage(name)) continue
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
        return pages
    }

    private suspend fun unpackRar(source: File, folder: File): MutableList<Page> {
        val pages = mutableListOf<Page>()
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
        return pages
    }

    private fun finishPages(pages: MutableList<Page>, folder: File, cover: File): Int {
        if (pages.isEmpty()) throw IOException()
        pages.sortWith { a, b ->
            for (index in 0 until minOf(a.sortParts.size, b.sortParts.size)) {
                val left = a.sortParts[index]
                val right = b.sortParts[index]
                val comparison = if (left.first() in '0'..'9' && right.first() in '0'..'9') {
                    val x = left.trimStart('0')
                    val y = right.trimStart('0')
                    x.length.compareTo(y.length).takeIf { it != 0 } ?: x.compareTo(y)
                } else left.compareTo(right)
                if (comparison != 0) return@sortWith comparison
            }
            a.sortParts.size.compareTo(b.sortParts.size).takeIf { it != 0 } ?: a.name.compareTo(b.name)
        }
        pages.forEachIndexed { index, page ->
            if (!page.file.renameTo(pageFile(folder, index))) throw IOException()
        }
        val bitmap = decode(pageFile(folder, 0), 576) ?: throw IOException()
        try {
            if (!cover.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }) throw IOException()
        } finally {
            bitmap.recycle()
        }
        return pages.size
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
