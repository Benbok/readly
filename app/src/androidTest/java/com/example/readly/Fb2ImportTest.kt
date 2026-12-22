package com.example.readly

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.readly.data.library.BookRepository
import com.example.readly.data.library.DuplicateBookException
import com.example.readly.data.library.ReadingMark
import com.example.readly.feature.reader.ReaderActivity
import com.example.readly.feature.reader.WordReading
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.services.positions
import java.io.File
import java.io.IOException
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class Fb2ImportTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val repository = BookRepository(context)
    private val sources = mutableListOf<Uri>()
    private val importedIds = mutableListOf<String>()

    @org.junit.After
    fun cleanUp(): Unit = runBlocking {
        importedIds.forEach { repository.deleteBook(it) }
        sources.forEach { resolver.delete(it, null, null) }
    }

    @Test
    fun importsCyrillicBookIntoSharedReaderAndPreservesPosition(): Unit = runBlocking {
        val xml = "$fixture\n<!-- ${UUID.randomUUID()} -->"
        val book = repository.importBook(source(xml)).also { importedIds += it.id }
        assertEquals("Свет & тишина", book.title)
        assertEquals("Анна Петрова", book.author)
        assertEquals("FB2", book.format.name)
        assertTrue(repository.cover(book.id).length() > 0)
        assertEquals(book, assertThrows(DuplicateBookException::class.java) {
            runBlocking { repository.importBook(source(xml)) }
        }.existing)
        assertEquals(1, resolver.delete(sources.removeAt(0), null, null))

        val publication = repository.open(book.id)
        val position = try {
            assertEquals(listOf("Первая глава", "Вторая глава"), publication.tableOfContents.map { it.title })
            assertEquals(listOf("Внутри главы"), publication.tableOfContents.first().children.map { it.title })
            val first = WordReading(publication, start = null)
            assertEquals("Первая", first.next()?.text)
            assertEquals("глава", first.next()?.text)
            publication.positions().last()
        } finally {
            publication.close()
        }
        repository.savePosition(book.id, position)
        repository.addMark(book.id, ReadingMark(position, "Заметка"))
        val reopened = BookRepository(context)
        assertEquals(book, reopened.book(book.id))
        assertEquals(position, reopened.position(book.id))
        assertEquals("Заметка", reopened.marks(book.id).single().note)

        val previousSettings = repository.settings()
        repository.saveSettings(org.json.JSONObject())
        try {
            val intent = Intent(context, ReaderActivity::class.java).putExtra(ReaderActivity.BOOK_ID, book.id)
            ActivityScenario.launch<ReaderActivity>(intent).use {
                val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
                withTimeout(15_000) {
                    while (true) {
                        val root = ui.rootInActiveWindow
                        if (root != null) {
                            val pending = ArrayDeque(listOf(root))
                            var found = false
                            while (pending.isNotEmpty()) {
                                val node = pending.removeFirst()
                                if (node.text?.toString() == "Маяк виден вдали.") { found = true; break }
                                repeat(node.childCount) { node.getChild(it)?.let(pending::addLast) }
                            }
                            if (found) break
                        }
                        delay(150)
                    }
                }
            }
        } finally {
            repository.saveSettings(previousSettings)
        }
        assertTrue(repository.deleteBook(book.id))
        assertNull(repository.book(book.id))
        val library = File(context.noBackupFilesDir, "library")
        assertFalse(library.list().orEmpty().any { it.startsWith(book.id) })
    }

    @Test
    fun rejectsBrokenAndEmptyBooksWithoutLeavingFiles(): Unit = runBlocking {
        val library = File(context.noBackupFilesDir, "library")
        val before = library.list().orEmpty().toSet()
        val invalid = listOf("<FictionBook><body>", "<FictionBook><body><section/></body></FictionBook>",
            "<!DOCTYPE FictionBook><FictionBook><body><section><p>Text</p></section></body></FictionBook>")
        invalid.forEach { xml ->
            assertThrows(IOException::class.java) { runBlocking { repository.importBook(source(xml)) } }
        }
        assertEquals(before, library.list().orEmpty().toSet())
    }

    @Test
    fun detectsPrefixedFb2WithoutExtension(): Unit = runBlocking {
        val uri = source(fixture.replace("Первая глава", "Глава ${UUID.randomUUID()}"), "bin")
        val book = repository.importBook(uri, "application/x-rar").also { importedIds += it.id }
        assertEquals(com.example.readly.data.library.BookFormat.FB2, book.format)
    }

    private fun source(xml: String, extension: String = "fb2"): Uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
        ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "Тест-ФБ2-${UUID.randomUUID()}.$extension")
            put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
        })).also { uri ->
        sources += uri
        requireNotNull(resolver.openOutputStream(uri)).use { it.write(xml.toByteArray(charset("windows-1251"))) }
    }

    private val fixture = """
        <?xml version="1.0" encoding="windows-1251"?>
        <fb:FictionBook xmlns:fb="http://www.gribuser.ru/xml/fictionbook/2.0" xmlns:l="http://www.w3.org/1999/xlink">
          <fb:description><fb:title-info>
            <fb:author><fb:first-name>Анна</fb:first-name><fb:last-name>Петрова</fb:last-name></fb:author>
            <fb:book-title>Свет &amp; тишина</fb:book-title><fb:lang>ru</fb:lang>
            <fb:coverpage><fb:image l:href="#обложка"/></fb:coverpage>
          </fb:title-info></fb:description>
          <fb:body>
            <fb:section><fb:title><fb:p>Первая глава</fb:p></fb:title><fb:p>Утро <fb:emphasis>тихое</fb:emphasis>.</fb:p>
              <fb:section><fb:title><fb:p>Внутри главы</fb:p></fb:title><fb:p>Взошло солнце.</fb:p></fb:section>
            </fb:section>
            <fb:section><fb:title><fb:p>Вторая глава</fb:p></fb:title><fb:p>Маяк виден вдали.</fb:p></fb:section>
          </fb:body>
          <fb:binary id="обложка" content-type="image/png">iVBORw0KGgoAAAANSUhEUgAAACAAAAAwCAIAAAD/zu84AAAAMUlEQVR4nO3NQQkAAAgEMMtcH3PYP4ApfAiD/VeZPlUCgUAgEAgEAoFAIBAIBII8ChZJNzpMtkAl+QAAAABJRU5ErkJggg==</fb:binary>
        </fb:FictionBook>
    """.trimIndent()
}
