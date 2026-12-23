package com.example.readly

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.app.Application
import androidx.activity.compose.setContent
import com.example.readly.feature.companion.CompanionScreen
import com.example.readly.ui.theme.ReadlyTheme
import com.example.readly.data.ai.DeepSeekKeyStore
import com.example.readly.data.companion.CompanionAddress
import com.example.readly.data.companion.CompanionConnection
import com.example.readly.data.companion.CompanionItem
import com.example.readly.data.companion.CompanionPage
import com.example.readly.data.companion.CompanionUpload
import com.example.readly.feature.companion.CompanionModel
import com.example.readly.data.library.BookRepository
import com.example.readly.data.library.DuplicateBookException
import com.example.readly.data.library.ReadingMark
import com.example.readly.data.booktext.BookTextIndexStore
import com.example.readly.data.booktext.captureBookTextViewport
import com.example.readly.domain.bookchat.TextPosition
import com.example.readly.feature.reader.ReaderActivity
import com.example.readly.feature.reader.WordReading
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.Locator
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.publication.services.positions
import java.io.File
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class EpubImportTest {
    @Test
    fun foregroundOnlyRefreshesMetadataAndManualImportsResolveLocalBooks(): Unit = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val repo = BookRepository(app)
        val session = DeepSeekKeyStore(app, "test-readlybot-session")
        val links = app.getSharedPreferences("test-readlybot-links", Context.MODE_PRIVATE)
        val first = CompanionItem(11, "First.epub", "epub", null, true)
        val second = first.copy(id = 12, name = "Renamed.epub")
        val bytes = java.io.ByteArrayOutputStream().also { ZipOutputStream(it).use(::writeBook) }.toByteArray()
        val downloads = mutableListOf<Long>()
        var requests = 0
        var offline = false
        var exports = 0
        val files = object : CompanionConnection {
            override suspend fun startPairing() = error("Unexpected pairing request")
            override suspend fun exchange(pairing: com.example.readly.data.companion.Pairing) = error("Unexpected session exchange")
            override suspend fun revoke(token: String) = error("Unexpected session revocation")
            override suspend fun cover(token: String, itemId: Long) = error("Unexpected cover request")
            override suspend fun catalog(token: String, before: Long?): CompanionPage {
                requests++
                if (offline) throw java.net.ConnectException()
                return CompanionPage(listOf(second, first), null)
            }
            override suspend fun download(token: String, item: CompanionItem, file: File, progress: (Long, Long) -> Unit) {
                downloads.add(item.id)
                file.writeBytes(bytes)
            }
            override suspend fun upload(token: String, file: File, title: String, format: String, progress: (Long, Long) -> Unit): CompanionUpload {
                assertEquals("epub", format)
                assertTrue(file.readBytes().contentEquals(bytes))
                progress(file.length(), file.length())
                return CompanionUpload(second.id, created = ++exports == 1)
            }
        }
        fun model() = CompanionModel(app, session, links, CompanionAddress("https://books.example.org", null), files)
        suspend fun CompanionModel.act(action: CompanionModel.() -> Unit) = withContext(Dispatchers.Main) {
            action()
            withTimeout(10000) { while (busy) delay(10) }
        }
        val before = repo.books().map { it.id }.toSet()
        var added: String? = null
        try {
            session.delete()
            links.edit().clear().commit()
            val bot = model()
            bot.act { resumed() }
            assertEquals(0, requests)
            session.save("https://books.example.org|fixture_session_12345")
            val paired = model()
            paired.act { resumed() }
            assertEquals(0, requests)
            paired.act { open() }
            assertEquals(1, requests)
            assertTrue(paired.visible)
            assertEquals(listOf(second, first), paired.items)
            assertTrue(downloads.isEmpty())
            assertEquals(before, repo.books().map { it.id }.toSet())
            paired.act { download(second, repo) {} }
            assertEquals(listOf(second.id), downloads)
            val id = checkNotNull(paired.localId(second))
            if (id !in before) added = id
            assertNull(paired.localId(first))
            paired.act { download(first, repo) {} }
            assertEquals(id, paired.localId(first))
            assertEquals(before + id, repo.books().map { it.id }.toSet())
            val book = checkNotNull(repo.book(id))
            paired.act { export(book, repo) }
            assertEquals(R.string.companion_exported, paired.message)
            paired.act { export(book, repo) }
            assertEquals(R.string.companion_export_duplicate, paired.message)
            assertEquals(2, exports)
            assertEquals(before + id, repo.books().map { it.id }.toSet())
            val restored = model()
            restored.act { open() }
            assertEquals(id, restored.localId(second))
            offline = true
            restored.act { refresh() }
            assertEquals(R.string.companion_server_offline, restored.message)
            assertEquals(paired.items, restored.items)
            assertEquals(listOf(second.id, first.id), downloads)
            repo.open(id).close()
            val opened = kotlinx.coroutines.CompletableDeferred<String>()
            val books = repo.books().associateBy { it.id }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        ReadlyTheme {
                            CompanionScreen(restored, {}, { error("Unexpected download") }, books, export = {
                                restored.export(it, repo)
                            }) {
                                opened.complete(it.id)
                            }
                        }
                    }
                }
                val label = app.getString(R.string.companion_open_local)
                awaitLabel(label)
                delay(500)
                clickLabel(label)
                assertEquals(id, withTimeout(5000) { opened.await() })
                val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
                fun screenshot(name: String) {
                    val bitmap = checkNotNull(automation.takeScreenshot())
                    File(app.cacheDir, name).outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                    bitmap.recycle()
                }
                withContext(Dispatchers.Main) { offline = false }
                restored.act { refresh() }
                awaitLabel(app.getString(R.string.companion_export))
                screenshot("readlybot-catalog.png")
                clickLabel(app.getString(R.string.companion_export))
                awaitLabel(app.getString(R.string.companion_export_picker_title))
                awaitLabel(app.getString(R.string.companion_export_search))
                screenshot("readlybot-export.png")
                clickLabel(book.title)
                awaitLabel(app.getString(R.string.companion_export_duplicate))
                assertEquals(3, exports)
            }
        } finally {
            added?.let { repo.deleteBook(it) }
            session.delete()
            links.edit().clear().commit()
        }
    }

    @Test
    fun downloadedEpubSharesValidationAndDeduplication(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repo = BookRepository(context)
        val file = File.createTempFile("readlybot-instrumented-", ".pending", context.cacheDir)
        var importedId: String? = null
        try {
            ZipOutputStream(file.outputStream()).use(::writeBook)
            val book = try {
                repo.importDownloadedFile(file, "Книга.epub").also { importedId = it.id }
            } catch (duplicate: DuplicateBookException) {
                duplicate.existing
            }
            try {
                repo.importDownloadedFile(file, "Другой файл.epub")
                error("Duplicate companion book added")
            } catch (duplicate: DuplicateBookException) {
                assertEquals(book.id, duplicate.existing.id)
            }
            file.writeText("Incomplete download")
            val before = repo.books().map { it.id }.toSet()
            try {
                repo.importDownloadedFile(file, "Повреждённая книга.epub")
                error("Invalid companion book added")
            } catch (_: java.io.IOException) {
                assertEquals(before, repo.books().map { it.id }.toSet())
            }
            val publication = BookRepository(context).open(book.id)
            try {
                assertTrue(publication.positions().isNotEmpty())
            } finally {
                publication.close()
            }
        } finally {
            importedId?.let { repo.deleteBook(it) }
            file.delete()
        }
    }


    @Test
    fun sameEpubWithDifferentNameIsRejectedAndConfirmedDeletionClearsLocalData(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        fun makeSource() = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, "readly-delete-${UUID.randomUUID()}.epub")
                put(MediaStore.Downloads.MIME_TYPE, "application/epub+zip")
            }))
        val first = makeSource()
        val second = makeSource()
        val repo = BookRepository(context)
        val ids = mutableListOf<String>()
        try {
            ZipOutputStream(requireNotNull(resolver.openOutputStream(first))).use(::writeBook)
            requireNotNull(resolver.openInputStream(first)).use { input ->
                requireNotNull(resolver.openOutputStream(second)).use { output -> input.copyTo(output) }
            }
            val book = repo.importBook(first).also { ids += it.id }
            val duplicate = try {
                BookRepository(context).importBook(second).also { ids += it.id }
                error("A renamed copy was added to the library")
            } catch (duplicate: DuplicateBookException) { duplicate.existing }
            assertEquals(book, duplicate)
            val position = repo.open(book.id).let { publication ->
                try { publication.positions().first() } finally { publication.close() }
            }
            repo.savePosition(book.id, position)
            repo.addMark(book.id, ReadingMark(position, "fixture"))
            repo.cover(book.id).writeBytes(byteArrayOf(1))
            val history = File(context.noBackupFilesDir, "book-chat-v1-${book.id}.json")
            history.writeText("{}")

            ActivityScenario.launch(MainActivity::class.java).use {
                if (!context.getSharedPreferences("readlybot-ui", Context.MODE_PRIVATE).getBoolean("intro-seen", false)) {
                    clickLabel(context.getString(R.string.companion_skip))
                }
                clickLabel("Действия с книгой «${book.title}»")
                clickLabel("Удалить")
                clickLabel("Отмена")
                assertEquals(book, repo.book(book.id))
                clickLabel("Действия с книгой «${book.title}»")
                clickLabel("Удалить")
                awaitLabel("Удалить книгу?")
                clickLabel("Удалить")
                awaitLabel("Книга удалена")
            }
            assertNull(repo.book(book.id))
            assertNull(repo.position(book.id))
            assertTrue(repo.marks(book.id).isEmpty())
            assertFalse(repo.cover(book.id).exists())
            assertFalse(history.exists())
            assertFalse(File(context.noBackupFilesDir, "library/${book.id}.epub").exists())
            assertTrue(requireNotNull(resolver.openInputStream(first)).use { it.read() != -1 })
            ids += repo.importBook(second).id
        } finally {
            ids.forEach { repo.deleteBook(it) }
            resolver.delete(first, null, null)
            resolver.delete(second, null, null)
        }
    }

    @Test
    fun importedBookAndQuoteCanBeReopenedAfterSourceDeletion(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val source = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, "readly-fixture-${UUID.randomUUID()}.epub")
                put(MediaStore.Downloads.MIME_TYPE, "application/epub+zip")
            }))
        var bookId: String? = null
        var sourceDeleted = false
        val storage = BookRepository(context)
        val previousSettings = storage.settings()
        storage.saveSettings(org.json.JSONObject())
        try {
            ZipOutputStream(requireNotNull(resolver.openOutputStream(source))).use(::writeBook)
            val repository = BookRepository(context)
            val book = repository.importBook(source).also { bookId = it.id }
            assertEquals("Readly test book", book.title)
            assertTrue(resolver.delete(source, null, null) > 0)
            sourceDeleted = true

            val publication = repository.open(book.id)
            val position = try {
                val wordReader = WordReading(publication, start = null)
                assertEquals("A", wordReader.next()?.text)
                val secondWord = requireNotNull(wordReader.next())
                assertEquals("quiet", secondWord.text)
                val resumed = WordReading(publication, start = secondWord.locator)
                assertEquals("quiet", resumed.next()?.text)
                assertEquals("page.", resumed.next()?.text)
                publication.positions().first().copy(text = Locator.Text(highlight = "A quiet page."))
            } finally {
                publication.close()
            }
            repository.savePosition(book.id, position)
            repository.addMark(book.id, ReadingMark(position, "Remember this line."))

            val reopened = BookRepository(context)
            assertEquals(book, reopened.book(book.id))
            assertEquals(position, reopened.position(book.id))
            assertEquals("A quiet page.", reopened.marks(book.id).single().quote)
            assertEquals("Remember this line.", reopened.marks(book.id).single().note)

            val intent = Intent(context, ReaderActivity::class.java).putExtra(ReaderActivity.BOOK_ID, book.id)
            ActivityScenario.launch<ReaderActivity>(intent).use { scenario ->
                val deadline = SystemClock.uptimeMillis() + 10_000
                var attached = false
                while (!attached && SystemClock.uptimeMillis() < deadline) {
                    scenario.onActivity { activity ->
                        attached = activity.supportFragmentManager.findFragmentByTag("epub")?.view != null
                    }
                    if (!attached) SystemClock.sleep(100)
                }
                assertTrue("The EPUB navigator did not attach", attached)
                lateinit var navigator: EpubNavigatorFragment
                scenario.onActivity { navigator = it.supportFragmentManager.findFragmentByTag("epub") as EpubNavigatorFragment }
                val chatBook = repository.open(book.id)
                try {
                    val index = withContext(Dispatchers.IO) {
                        BookTextIndexStore(context, book.id).loadOrBuild(chatBook)
                    } ?: error("Index was not built")
                    val capture = withContext(Dispatchers.Main) {
                        withTimeout(5_000) {
                            var result = captureBookTextViewport(navigator, chatBook, index, paginated = false)
                            while (result == null) {
                                delay(150)
                                result = captureBookTextViewport(navigator, chatBook, index, paginated = false)
                            }
                            result!!
                        }
                    }
                    assertEquals(TextPosition(0, 0, 0), capture.boundary)
                    val visible = capture.visible.single()
                    val blockText = index.block(visible.resource, visible.block)!!
                    assertEquals("A quiet page.", blockText.substring(visible.start.offset, visible.end.offset))
                } finally { chatBook.close() }
                val paragraph = awaitLabel("A quiet page.")
                val textBounds = android.graphics.Rect()
                paragraph.getBoundsInScreen(textBounds)
                // Chromium's paragraph accessibility bounds may extend past the rendered words.
                textBounds.right = minOf(textBounds.right, textBounds.left + 80)
                touch(textBounds, hold = true)
                val menu = awaitNode("selection menu") {
                    it.text?.toString() == "Спросить" || it.contentDescription?.toString() in
                        setOf("More options", "Ещё", "Другие параметры")
                }
                if (menu.text?.toString() != "Спросить") {
                    assertTrue(menu.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                }
                clickLabel("Спросить")
                awaitLabel("Без спойлеров")
                awaitLabel("Выделенный фрагмент")
                awaitNode("confirmed selection") { it.text?.toString() in setOf("A", "quiet", "page") }
                awaitNode("confirmed reading boundary") { it.text?.toString()?.startsWith("Позиция в книге:") == true }
                clickLabel("Что отправится в DeepSeek")
                awaitLabel("Что означает этот фрагмент?")
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                awaitNode("reader after dismissing the chat") { it.className?.toString() == "android.webkit.WebView" }
                tapReaderCenter()
                clickLabel("Настройки")
                clickLabel("Чтение")
                clickLabel("Книга")
                clickLabel(context.getString(R.string.mode_words_short))
                awaitLabel("300 слов/мин")
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                clickLabel("Начать")
                awaitLabel("Текст закончился")
            }
        } finally {
            storage.saveSettings(previousSettings)
            if (!sourceDeleted) resolver.delete(source, null, null)
            bookId?.let { id ->
                context.getSharedPreferences("readly", Context.MODE_PRIVATE).edit()
                    .remove("book:$id").remove("position:$id").remove("marks:$id").commit()
                File(context.noBackupFilesDir, "library/$id.epub").delete()
                File(context.noBackupFilesDir, "library/$id.jpg").delete()
                File(context.noBackupFilesDir, "book-chat-v1-$id.json").delete()
            }
        }
    }

    private fun tapReaderCenter() {
        val bounds = android.graphics.Rect()
        awaitNode("reader window") { it.packageName?.toString() == "com.example.readly" }
            .getBoundsInScreen(bounds)
        touch(bounds, hold = false)
    }

    private fun touch(bounds: android.graphics.Rect, hold: Boolean) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            if (hold && action == MotionEvent.ACTION_UP) SystemClock.sleep(850)
            val event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action,
                bounds.exactCenterX(), bounds.exactCenterY(), 0)
            try {
                event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                assertTrue(automation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }
    }

    private fun awaitLabel(label: String): AccessibilityNodeInfo =
        awaitNode(label) { it.text?.toString() == label || it.contentDescription?.toString() == label }

    private fun awaitNode(
        description: String,
        matches: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val info = automation.serviceInfo
        info.flags = info.flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        automation.serviceInfo = info
        val deadline = SystemClock.uptimeMillis() + 5_000
        val visible = linkedSetOf<String>()
        while (SystemClock.uptimeMillis() < deadline) {
            val nodes = ArrayDeque<AccessibilityNodeInfo>()
            automation.rootInActiveWindow?.let(nodes::addLast)
            automation.windows.mapNotNull { it.root }.forEach(nodes::addLast)
            while (nodes.isNotEmpty()) {
                val node = nodes.removeFirst()
                if (node.isVisibleToUser && matches(node)) return node
                if (node.isVisibleToUser) (node.text ?: node.contentDescription)?.let { visible.add(it.toString()) }
                for (index in 0 until node.childCount) node.getChild(index)?.let(nodes::addLast)
            }
            SystemClock.sleep(100)
        }
        throw AssertionError("Node not found: $description; visible: $visible")
    }

    private fun clickLabel(label: String) {
        var node: AccessibilityNodeInfo? = awaitLabel(label)
        while (node != null && !node.isClickable) node = node.parent
        assertTrue("Label is not clickable: $label", node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
    }

    private fun writeBook(zip: ZipOutputStream) {
        val mimeType = "application/epub+zip".toByteArray()
        zip.putNextEntry(ZipEntry("mimetype").apply {
            method = ZipEntry.STORED
            size = mimeType.size.toLong()
            crc = CRC32().apply { update(mimeType) }.value
        })
        zip.write(mimeType)
        zip.closeEntry()
        zip.textEntry("META-INF/container.xml", """
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles><rootfile full-path="book.opf" media-type="application/oebps-package+xml"/></rootfiles>
            </container>
        """)
        zip.textEntry("book.opf", """
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="book-id">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:identifier id="book-id">urn:readly:test</dc:identifier>
                <dc:title>Readly test book</dc:title>
                <dc:language>en</dc:language>
                <meta property="dcterms:modified">2026-01-01T00:00:00Z</meta>
              </metadata>
              <manifest>
                <item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/>
                <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
              </manifest>
              <spine><itemref idref="chapter"/></spine>
            </package>
        """)
        zip.textEntry("chapter.xhtml", """
            <html xmlns="http://www.w3.org/1999/xhtml">
              <head><title>Chapter</title></head><body><p>A quiet page.</p></body>
            </html>
        """)
        zip.textEntry("nav.xhtml", """
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
              <head><title>Contents</title></head>
              <body><nav epub:type="toc"><ol><li><a href="chapter.xhtml">Chapter</a></li></ol></nav></body>
            </html>
        """)
    }

    private fun ZipOutputStream.textEntry(name: String, content: String) {
        putNextEntry(ZipEntry(name))
        write(content.trimIndent().toByteArray())
        closeEntry()
    }
}
