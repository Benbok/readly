package com.example.readly

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.readly.data.library.BookRepository
import com.example.readly.data.library.DuplicateBookException
import com.example.readly.data.library.LibrarySection
import com.example.readly.data.library.PdfSearchRepository
import com.example.readly.data.library.PdfTextRepository
import com.example.readly.data.library.section
import com.example.readly.domain.pdf.PdfDocumentText
import com.example.readly.data.pdf.PdfBriefStore
import com.example.readly.domain.pdf.PdfBriefContent
import com.example.readly.domain.pdf.PdfBriefPoint
import com.example.readly.domain.pdf.PdfBriefSection
import com.example.readly.domain.pdf.PdfBriefTemplate
import com.example.readly.domain.pdf.SavedPdfBrief
import com.example.readly.feature.reader.PdfReaderActivity
import com.example.readly.feature.reader.ReaderActivity
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PdfImportTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository = BookRepository(context)

    @Test fun importsExtensionlessPdfIntoBooksAndReusesItsOriginal() = runBlocking {
        val fixture = fixture()
        var id: String? = null
        try {
            val book = repository.importDownloadedFile(fixture, "Документ")
            id = book.id
            assertEquals("PDF", book.format.name)
            assertEquals(LibrarySection.BOOKS, book.format.section)
            assertEquals("Документ", book.title)
            assertTrue(repository.cover(book.id).length() > 0)
            val duplicate = runCatching { repository.importDownloadedFile(fixture, "Переименован.pdf") }.exceptionOrNull()
            assertEquals(book.id, (duplicate as DuplicateBookException).existing.id)
        } finally {
            id?.let { repository.deleteBook(it) }
            fixture.delete()
        }
    }

    @Test fun rejectsCorruptPdfWithoutLeavingCatalogEntry() = runBlocking {
        val name = "damaged-${UUID.randomUUID()}"
        val fixture = File(context.cacheDir, "$name.pdf").apply { writeText("%PDF-1.7\nnot a document") }
        try {
            val failure = runCatching { repository.importDownloadedFile(fixture, "$name.pdf") }.exceptionOrNull()
            assertTrue(failure is IOException)
            assertEquals("PdfImportException", failure?.javaClass?.simpleName)
            assertFalse(repository.books().any { it.title == name })
        } finally {
            fixture.delete()
        }
    }

    @Test fun androidOffersReadlyForPdfViewAndSend() {
        val uri = Uri.parse("content://provider/document/opaque")
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/pdf")
        val send = Intent(Intent.ACTION_SEND).setType("application/pdf")
        for (intent in listOf(view, send)) {
            intent.setPackage(context.packageName)
            assertEquals(MainActivity::class.java.name,
                context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.name)
        }
    }

    @Test fun searchReadsTextInIsolatedRendererAndDistinguishesScans() = runBlocking {
        val search = PdfSearchRepository(context, repository)
        assumeTrue(search.available)
        val text = fixture(pages = 14)
        val imageOnly = fixture(hasText = false)
        val ids = mutableListOf<String>()
        try {
            val id = repository.importDownloadedFile(text, "text.pdf").id.also(ids::add)
            val batches = search.search(id, "pAGE 14").toList()
            assertEquals(listOf(12, 14), batches.map { it.checked })
            assertTrue(batches.first().hits.isEmpty())
            val result = batches.last()
            assertEquals(listOf(13), result.hits.map { it.page })
            assertTrue(result.hits.single().snippet.contains("Page 14"))
            assertTrue(result.hasText)
            val scanId = repository.importDownloadedFile(imageOnly, "scan.pdf").id.also(ids::add)
            val scan = search.search(scanId, "page").last()
            assertFalse(scan.hasText)
            assertTrue(scan.hits.isEmpty())
            assertFalse(scan.partial)
        } finally {
            ids.forEach { repository.deleteBook(it) }
            text.delete()
            imageOnly.delete()
        }
    }

    @Test fun assistantExtractsAllBatchesAndSkipsOnlyPagesWithoutText() = runBlocking {
        assumeTrue(PdfSearchRepository(context, repository).available)
        val input = fixture(pages = 14, textPages = setOf(1, 14))
        val scan = fixture(hasText = false, pages = 2)
        val ids = mutableListOf<String>()
        try {
            val reader = PdfTextRepository(context, repository)
            val mixedId = repository.importDownloadedFile(input, "mixed.pdf").id.also(ids::add)
            val mixed = reader.read(mixedId) as PdfDocumentText.Ready
            assertEquals(14, mixed.pageCount)
            assertEquals(listOf(1, 14), mixed.pages.map { it.number })
            mixed.pages.forEach { assertTrue(it.text.contains("Page ${it.number}")) }
            val scanId = repository.importDownloadedFile(scan, "scan.pdf").id.also(ids::add)
            assertEquals(PdfDocumentText.NoText, reader.read(scanId))
        } finally {
            ids.forEach { repository.deleteBook(it) }
            input.delete()
            scan.delete()
        }
    }

    @Test fun assistantButtonAppearsEvenWhenOnlyTheLastPageHasTextAndStaysHiddenForScans() {
        assumeTrue(PdfSearchRepository(context, repository).available)
        val input = fixture(pages = 3, textPages = setOf(3))
        // Include a text-free PDF with different bytes even if one was already imported manually.
        val scan = fixture(hasText = false, pages = 1)
        val ids = mutableListOf<String>()
        try {
            val textId = runBlocking { repository.importDownloadedFile(input, "late-text.pdf").id }.also(ids::add)
            val scanId = runBlocking { repository.importDownloadedFile(scan, "scan-only.pdf").id }.also(ids::add)
            fun open(id: String): ActivityScenario<PdfReaderActivity> = ActivityScenario.launch(
                Intent(context, PdfReaderActivity::class.java).putExtra(ReaderActivity.BOOK_ID, id),
            )
            val action = context.getString(R.string.pdf_briefs_title)
            open(textId).use {
                waitForPdfLabel(action, click = true)
                waitForPdfLabel(context.getString(R.string.pdf_brief_free_question), click = true)
                waitForPdfLabel(context.getString(R.string.pdf_ask_send_note))
                waitForPdfLabel(context.getString(R.string.pdf_ask_text_pages, 1, 3))
                waitForPdfLabel(context.getString(R.string.chat_preview_toggle), click = true)
                waitForPdfLabel(context.getString(R.string.pdf_ask_preview_hide))
            }
            open(scanId).use {
                val search = context.getString(R.string.pdf_search_title)
                waitForPdfLabel(search)
                SystemClock.sleep(800)
                assertNotNull(findPdfLabel(search))
                assertNull(findPdfLabel(action))
            }
        } finally {
            runBlocking { ids.forEach { repository.deleteBook(it) } }
            input.delete()
            scan.delete()
        }
    }

    @Test fun savedBriefOpensWithoutGenerationAndNavigatesToItsSourcePage() {
        val input = fixture(hasText = false, pages = 3)
        val id = try { runBlocking { repository.importDownloadedFile(input, "brief.pdf").id } } finally { input.delete() }
        val store = PdfBriefStore(context, repository)
        try {
            val template = PdfBriefTemplate("fixture-summary", "Готовый разбор", "Выбери суть")
            runBlocking {
                val point = PdfBriefPoint("Проверочный результат", listOf(3))
                val content = PdfBriefContent(listOf(PdfBriefSection("Вывод", listOf(point))))
                store.saveBrief(id, SavedPdfBrief(template, "", 1, content, hasOmissions = true))
                store.saveTemplate(template.copy(title = "Второй разбор", instruction = "Собери шаги"))
                store.saveBrief(id, SavedPdfBrief(template.copy(title = "Второй разбор", instruction = "Собери шаги"), "", 2,
                    PdfBriefContent(listOf(PdfBriefSection("Шаги", listOf(point.copy(text = "Другой ответ")))))))
                assertTrue(PdfBriefStore.files(context, id).first().exists())
            }
            ActivityScenario.launch<PdfReaderActivity>(Intent(context, PdfReaderActivity::class.java)
                .putExtra(ReaderActivity.BOOK_ID, id)).use { scenario ->
                waitForPdfLabel(context.getString(R.string.pdf_briefs_title), click = true)
                waitForPdfLabel("Второй разбор", click = true)
                waitForPdfLabel("Другой ответ")
                assertNull(findPdfLabel(context.getString(R.string.pdf_search_title)))
                waitForPdfLabel(context.getString(R.string.back), click = true)
                waitForPdfLabel(template.title, click = true)
                waitForPdfLabel("Проверочный результат")
                scenario.recreate()
                waitForPdfLabel("Проверочный результат")
                waitForPdfLabel(context.getString(R.string.pdf_brief_partial_title))
                waitForPdfLabel(context.getString(R.string.pdf_outline_page, 3), click = true)
                val deadline = SystemClock.uptimeMillis() + 4_000
                while (repository.pdfPosition(id) != 2 && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(50)
                assertEquals(2, repository.pdfPosition(id))
            }
        } finally { runBlocking { repository.deleteBook(id) } }
        assertTrue(PdfBriefStore.files(context, id).none { it.exists() })
    }

    @Test fun rolesAndPromptsHaveVisibleCreateAndEditControls() {
        assumeTrue(PdfSearchRepository(context, repository).available)
        val input = fixture()
        val id = try { runBlocking { repository.importDownloadedFile(input, "presets.pdf").id } } finally { input.delete() }
        fun label(resource: Int) = context.getString(resource)
        fun click(resource: Int) = waitForPdfLabel(label(resource), click = true)
        try {
            ActivityScenario.launch<PdfReaderActivity>(Intent(context, PdfReaderActivity::class.java)
                .putExtra(ReaderActivity.BOOK_ID, id)).use {
                click(R.string.pdf_briefs_title)
                click(R.string.pdf_brief_new_template)
                waitForPdfLabel(label(R.string.pdf_brief_title_input))
                waitForPdfLabel(label(R.string.pdf_brief_prompt_input))
                click(R.string.chat_cancel)
                click(R.string.pdf_brief_edit)
                waitForPdfLabel(label(R.string.pdf_brief_edit_template))
                click(R.string.chat_cancel)
                click(R.string.pdf_brief_role)
                click(R.string.pdf_brief_role_new)
                waitForPdfLabel(label(R.string.pdf_brief_role_name))
                waitForPdfLabel(label(R.string.pdf_brief_role_instruction))
                click(R.string.chat_cancel)
                waitForPdfLabel(label(R.string.pdf_brief_role_none))
            }
        } finally { runBlocking { repository.deleteBook(id) } }
    }

    private fun waitForPdfLabel(label: String, click: Boolean = false) {
        val deadline = SystemClock.uptimeMillis() + 4_500
        while (SystemClock.uptimeMillis() < deadline) {
            val node = findPdfLabel(label)
            if (node != null) {
                if (!click) return
                var target: AccessibilityNodeInfo? = node
                while (target != null && !target.isClickable) target = target.parent
                if (target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return
            }
            SystemClock.sleep(75)
        }
        fail("PDF control not found: $label")
    }

    private fun findPdfLabel(label: String): AccessibilityNodeInfo? {
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        val nodes = ArrayDeque(listOfNotNull(ui.rootInActiveWindow))
        while (nodes.isNotEmpty()) {
            val node = nodes.removeFirst()
            if (node.isVisibleToUser && listOf(node.text, node.contentDescription).any {
                    it?.toString()?.lineSequence()?.any { line -> line == label } == true
                }
            ) return node
            repeat(node.childCount) { node.getChild(it)?.let(nodes::addLast) }
        }
        return null
    }

    private fun fixture(hasText: Boolean = true, pages: Int = 3, textPages: Set<Int>? = null): File =
        File.createTempFile("fixture-", ".pdf", context.cacheDir).also { file ->
        val pdf = PdfDocument()
        try {
            for (number in 1..pages) {
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(300, 420, number).create())
                val paint = Paint().apply { color = Color.BLACK; textSize = 24f }
                if (hasText && (textPages == null || number in textPages)) {
                    page.canvas.drawText("Page $number", 24f, 60f, paint)
                    page.canvas.drawText(file.name, 24f, 85f, paint.apply { textSize = 9f })
                } else {
                    page.canvas.drawRect(24f, 24f, 111f, 72f, paint)
                }
                pdf.finishPage(page)
            }
            file.outputStream().use(pdf::writeTo)
        } finally {
            pdf.close()
        }
    }
}
