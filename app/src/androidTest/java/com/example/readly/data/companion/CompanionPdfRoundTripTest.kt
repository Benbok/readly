package com.example.readly.data.companion

import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.readly.data.library.BookFormat
import com.example.readly.data.library.BookRepository
import com.example.readly.data.library.DuplicateBookException
import com.example.readly.data.library.PdfSearchRepository
import com.example.readly.data.library.ShelfItemKey
import com.example.readly.data.library.ShelfScope
import com.example.readly.data.library.UserShelfStore
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class CompanionPdfRoundTripTest {
    @Test fun remoteShelfFiltersOriginalWithoutAssigningTheLocalCopy(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val port = args.getString("pdfCompanionPort")?.toIntOrNull()
        val hash = args.getString("pdfCompanionCertificateSha256")
        val session = args.getString("pdfCompanionFixtureSession")
        val shelfName = args.getString("companionFixtureShelfName")
        assumeTrue("Requires isolated HTTPS shelf fixture", port != null && hash != null &&
            session != null && shelfName != null)
        val access = requireNotNull(session)
        val name = requireNotNull(shelfName)
        val client = CompanionClient("https://127.0.0.1:$port", requireNotNull(hash))
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val repo = BookRepository(app)
        val userShelves = UserShelfStore(app)
        val localShelf = userShelves.createShelf(ShelfScope.BOOKS, name)
        val before = userShelves.read()
        val incoming = File.createTempFile("shelf-import-", ".pending", app.cacheDir)
        var imported: String? = null
        try {
            val remote = requireNotNull(client.shelves(access)).shelves.single { it.name == name }
            assertEquals(1, remote.count)
            val item = client.catalog(access, null, remote.id).items.single()
            assertTrue(item.ready)
            assertFalse(client.catalog(access, null, 0L).items.any { it.id == item.id })
            client.download(access, item, incoming) { _, _ -> }
            val book = repo.importDownloadedFile(incoming, item.name)
            imported = book.id
            assertEquals(BookFormat.FB2, book.format)
            assertNull(userShelves.read().shelfFor(ShelfItemKey.book(book.id), ShelfScope.BOOKS))
            assertEquals(before, userShelves.read())
        } finally {
            imported?.let { repo.deleteBook(it) }
            userShelves.deleteShelf(localShelf.id)
            incoming.delete()
        }
    }

    @Test fun uploadsOriginalAndImportsIdenticalPdfFromReadlyBot(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val port = args.getString("pdfCompanionPort")?.toIntOrNull()
        val hash = args.getString("pdfCompanionCertificateSha256")
        val session = args.getString("pdfCompanionFixtureSession")
        assumeTrue("Requires isolated HTTPS fixture", port != null && hash != null && session != null)
        val client = CompanionClient("https://127.0.0.1:$port", requireNotNull(hash))
        val token = requireNotNull(session)
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val books = BookRepository(app)
        val local = File.createTempFile("pdf-export-", ".pdf", app.cacheDir)
        val incoming = File.createTempFile("pdf-import-", ".pending", app.cacheDir)
        var imported: String? = null
        try {
            val unique = "Roundtrip ${UUID.randomUUID()}"
            val document = PdfDocument()
            try {
                val page = document.startPage(PdfDocument.PageInfo.Builder(480, 480, 1).create())
                page.canvas.drawText(unique, 20f, 40f, Paint().apply { textSize = 13f })
                document.finishPage(page)
                local.outputStream().use(document::writeTo)
            } finally { document.close() }
            val book = books.importDownloadedFile(local, "Архивный документ.pdf")
            imported = book.id
            val original = checkNotNull(books.originalFile(book.id))
            val upload = client.upload(token, original, book.title, book.format.extension) { _, _ -> }
            assertTrue(upload.created)
            val item = client.catalog(token, null).items.single { it.id == upload.id }
            assertEquals("pdf", item.format)
            assertEquals("Архивный документ.pdf", item.name)
            client.download(token, item, incoming) { _, _ -> }
            assertArrayEquals(local.readBytes(), incoming.readBytes())
            val duplicate = runCatching { books.importDownloadedFile(incoming, "Переименован.pdf") }.exceptionOrNull()
            assertEquals(book.id, (duplicate as DuplicateBookException).existing.id)
            assertTrue(books.deleteBook(book.id))
            val restored = books.importDownloadedFile(incoming, item.name)
            imported = restored.id
            assertEquals(BookFormat.PDF, restored.format)
            assertEquals(1, books.pdfPageCount(restored.id))
            val search = PdfSearchRepository(app, books)
            if (search.available) assertEquals(0, search.search(restored.id, unique).last().hits.single().page)
        } finally {
            imported?.let { books.deleteBook(it) }
            local.delete()
            incoming.delete()
        }
    }
}
