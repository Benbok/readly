package com.example.readly

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import com.example.readly.data.booktext.BookTextIndex
import com.example.readly.data.library.Book
import com.example.readly.data.library.BookRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.readium.r2.shared.publication.Locator
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal object BookChatTestFixtures {
    suspend fun importBook(context: Context, title: String, chapters: List<List<String>>, withContents: Boolean = false): Book {
        val resolver = context.contentResolver
        val source = requireNotNull(
            resolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, "readly-chat-${UUID.randomUUID()}.epub")
                    put(MediaStore.Downloads.MIME_TYPE, "application/epub+zip")
                },
            ),
        )
        try {
            ZipOutputStream(requireNotNull(resolver.openOutputStream(source))).use { zip ->
                val mime = "application/epub+zip".toByteArray()
                zip.putNextEntry(ZipEntry("mimetype").apply {
                    method = ZipEntry.STORED
                    size = mime.size.toLong()
                    crc = CRC32().apply { update(mime) }.value
                })
                zip.write(mime)
                zip.closeEntry()
                fun entry(name: String, content: String) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(content.trimIndent().toByteArray())
                    zip.closeEntry()
                }
                entry(
                    "META-INF/container.xml",
                    """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""",
                )
                val items = chapters.indices.joinToString("") { "<item id=\"chapter$it\" href=\"chapter$it.xhtml\" media-type=\"application/xhtml+xml\"/>" }
                val spine = chapters.indices.joinToString("") { "<itemref idref=\"chapter$it\"/>" }
                val nav = if (withContents) {
                    val links = chapters.indices.joinToString("") { "<li><a href=\"chapter$it.xhtml\">Глава ${it + 1}</a></li>" }
                    entry("nav.xhtml", """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Оглавление</title></head><body><nav epub:type="toc"><ol>$links</ol></nav></body></html>""")
                    """<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>"""
                } else ""
                entry(
                    "book.opf",
                    """<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="book-id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="book-id">urn:readly:chat:$title</dc:identifier><dc:title>$title</dc:title><dc:language>ru</dc:language><meta property="dcterms:modified">2026-01-01T00:00:00Z</meta></metadata><manifest>$items$nav</manifest><spine>$spine</spine></package>""",
                )
                chapters.forEachIndexed { index, paragraphs ->
                    val body = paragraphs.joinToString("") { "<p>${escape(it)}</p>" }
                    entry(
                        "chapter$index.xhtml",
                        """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Chapter ${index + 1}</title></head><body>$body</body></html>""",
                    )
                }
            }
            return BookRepository(context).importBook(source)
        } finally {
            runCatching { resolver.delete(source, null, null) }
        }
    }

    private fun escape(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")

    fun jumpLocator(index: BookTextIndex, resource: Int, block: Int, highlight: String? = null): Locator {
        val base = requireNotNull(index.indexedBlock(resource, block)?.locator)
        return base.copy(
            locations = base.locations.copy(otherLocations = base.locations.otherLocations + ("cssSelector" to index.indexedBlock(resource, block)!!.selector)),
            text = Locator.Text(highlight = highlight),
        )
    }

    fun wordLocator(index: BookTextIndex, resource: Int, block: Int, offset: Int, word: String): Locator {
        val base = jumpLocator(index, resource, block, word)
        return base.copy(locations = base.locations.copy(otherLocations = base.locations.otherLocations + ("readlyWordOffset" to offset)))
    }

    suspend fun waitUntil(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!condition()) delay(20)
        }
    }
}
