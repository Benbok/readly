package com.example.readly

import android.content.Context
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.readly.data.library.BookFormat
import com.example.readly.data.library.BookRepository
import com.example.readly.data.library.DuplicateBookException
import com.example.readly.data.library.ShelfItemKey
import com.example.readly.data.library.ShelfScope
import com.example.readly.data.library.UserShelfStore
import com.example.readly.data.library.searchLibrary
import com.example.readly.data.manga.MangaPosition
import com.example.readly.data.manga.MangaRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class LibraryRenameTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val books = BookRepository(app)

    @Test fun renameForEveryFileFormatKeepsBytesAndIdentity() = runBlocking {
        val tag = UUID.randomUUID().toString()
        val epub = BookChatTestFixtures.importBook(app, "Original $tag", listOf(listOf("Test page")))
        val ids = mutableListOf(epub.id)
        val sources = mutableListOf<File>()
        val shelves = UserShelfStore(app)
        val shelf = shelves.createShelf(ShelfScope.BOOKS, "Test ${tag.take(8)}")
        try {
            shelves.assignItem(ShelfItemKey.book(epub.id), ShelfScope.BOOKS, shelf.id)
            val imported = listOf(epub) + BookFormat.entries.filterNot { it == BookFormat.EPUB }.map { format ->
                val file = File(app.cacheDir, "$tag.${format.extension}").also(sources::add)
                when (format) {
                    BookFormat.FB2 -> file.writeText("""<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0"><body><section><p>$tag</p></section></body></FictionBook>""")
                    BookFormat.CBR -> file.writeBytes(ComicFixture.rar(tag))
                    BookFormat.CBZ -> java.util.zip.ZipOutputStream(file.outputStream()).use { zip ->
                        zip.putNextEntry(java.util.zip.ZipEntry("$tag/1.png"))
                        android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888).let { image ->
                            try { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, zip) } finally { image.recycle() }
                        }
                        zip.closeEntry()
                    }
                    BookFormat.PDF -> {
                        val pdf = PdfDocument()
                        try {
                            val page = pdf.startPage(PdfDocument.PageInfo.Builder(300, 400, 1).create())
                            page.canvas.drawText(tag, 20f, 40f, Paint())
                            pdf.finishPage(page)
                            file.outputStream().use(pdf::writeTo)
                        } finally { pdf.close() }
                    }
                    else -> error("Unexpected format")
                }
                books.importDownloadedFile(file, file.name).also { ids.add(it.id) }
            }
            for (book in imported) {
                val original = requireNotNull(books.originalFile(book.id))
                val bytes = original.readBytes()
                books.setFavorite(book.id, true)
                if (book.format == BookFormat.PDF) books.savePdfPosition(book.id, 0)
                if (book.format == BookFormat.CBR || book.format == BookFormat.CBZ) {
                    books.saveComicPosition(book.id, 0, books.comicPageCount(book.id), false)
                }
                val before = books.catalog().single { it.book.id == book.id }
                val name = "Моё название ${book.format.name} $tag"
                assertFalse(books.renameBook(book.id, "   "))
                assertTrue(books.renameBook(book.id, "  $name  "))
                val reopened = BookRepository(app)
                val found = reopened.catalog().searchLibrary(name).single()
                assertEquals(before.copy(book = book.copy(title = name)), found)
                assertEquals(original, reopened.originalFile(book.id))
                assertArrayEquals(bytes, original.readBytes())
                val duplicate = runCatching { reopened.importDownloadedFile(original, "copy.${book.format.extension}") }.exceptionOrNull()
                assertEquals(found.book, (duplicate as DuplicateBookException).existing)
            }
            assertEquals(shelf.id, shelves.read().shelfFor(ShelfItemKey.book(epub.id), ShelfScope.BOOKS)?.id)
        } finally {
            ids.forEach { books.deleteBook(it) }
            shelves.deleteShelf(shelf.id)
            sources.forEach(File::delete)
        }
    }

    @Test fun renameMangaKeepsManifestAndReaderPosition() = runBlocking {
        val id = UUID.randomUUID().toString()
        val root = File(app.noBackupFilesDir, "manga/$id").apply { mkdirs() }
        val original = """{"title":"Original manga","sourceKey":"fixture-$id","chapters":[{"id":"0","title":"First chapter","pages":[{"index":0,"width":32,"height":48,"fileName":"0.page"}]}]}"""
        val manifest = File(root, "manifest.json").apply { writeText(original) }
        val prefs = app.getSharedPreferences("readly_manga", Context.MODE_PRIVATE)
        assertTrue(prefs.edit().putBoolean("series:$id", true).commit())
        val repo = MangaRepository(app)
        try {
            repo.savePosition(id, "0", MangaPosition("0", 0, 0.4f), updateLastChapter = true)
            repo.setChapterCompleted(id, "0", true)
            val before = requireNotNull(repo.series(id))
            assertFalse(repo.renameSeries(id, "\u00a0"))
            assertTrue(repo.renameSeries(id, "  Новое название  "))
            assertEquals(before.copy(title = "Новое название"), MangaRepository(app).seriesList().single { it.id == id })
            assertEquals(original, manifest.readText())
            assertTrue(repo.deleteSeries(id))
            assertFalse(repo.renameSeries(id, "Не восстанавливать"))
        } finally {
            repo.deleteSeries(id)
        }
    }
}
