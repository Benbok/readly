package com.example.readly.feature.reader

import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.example.readly.BookChatTestFixtures
import com.example.readly.data.booktext.BookTextIndexStore

import com.example.readly.data.library.BookRepository
import com.example.readly.data.library.infothequeFile
import com.example.readly.domain.bookchat.*
import com.example.readly.domain.infotheque.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Uses only a synthetic publication, a local selector and the current test application's UI. */
class InfothequeReaderTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val automation = inst.uiAutomation

    private fun node(text: String) = findNode {
        it.text?.toString()?.lines()?.contains(text) == true || it.contentDescription?.toString() == text
    }

    private fun findNode(matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        fun visit(item: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (item.isVisibleToUser && matches(item)) return item
            for (i in 0 until item.childCount) item.getChild(i)?.let { child -> visit(child)?.let { return it } }
            return null
        }
        return automation.rootInActiveWindow?.let(::visit)
    }

    private suspend fun click(text: String) {
        if (withTimeoutOrNull(5000) { while (node(text) == null) delay(100); true } != true) {
            capture("missing")
            error("Missing label: $text")
        }
        var target = requireNotNull(node(text))
        while (!target.isClickable) target = requireNotNull(target.parent)
        check(target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { text }
        delay(450)
    }

    private fun tapCenter() {
        val size = context.resources.displayMetrics
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action,
                size.widthPixels / 2f, size.heightPixels / 2f, 0)
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            automation.injectInputEvent(event, true)
            event.recycle()
        }
    }

    private fun capture(name: String) {
        val image = automation.takeScreenshot()
        File(context.cacheDir, "info-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }

    @Test fun readerMenuShowsChapterAndKeepsActionsReachable(): Unit = runBlocking {
        val repo = BookRepository(context)
        val previous = repo.settings()
        val book = BookChatTestFixtures.importBook(context, "Меню читальни", List(2) { chapter ->
            List(32) { "Абзац ${it + 1} главы ${chapter + 1}. Свет лампы падал на страницы книги." }
        }, withContents = true)
        try {
            val palette = InstrumentationRegistry.getArguments().getString("readerPalette") ?: "PAPER"
            repo.saveSettings(JSONObject().put("mode", "SCROLL").put("palette", palette))
            ActivityScenario.launch<ReaderActivity>(Intent(context, ReaderActivity::class.java)
                .putExtra(ReaderActivity.BOOK_ID, book.id)).use {
                delay(2_200)
                tapCenter()
                BookChatTestFixtures.waitUntil { findNode { it.text?.endsWith("· Глава 1") == true } != null }
                listOf("Инфотека", "Оглавление", "Закладки", "Заметки", "Настройки").forEach { label ->
                    assertNotNull(label, node(label))
                }
                capture("reader-menu-$palette")
                click("Оглавление")
                capture("reader-contents-$palette")
                assertNotNull(node("Глава 1"))
                click("Глава 2")
                tapCenter()
                BookChatTestFixtures.waitUntil { findNode { it.text?.endsWith("· Глава 2") == true } != null }
                click("Закладки")
                click("Добавить закладку")
                assertNull(node("Здесь пока ничего нет"))
            }
        } finally {
            repo.saveSettings(previous)
            repo.deleteBook(book.id)
        }
    }

    @Test fun selectionToNotebookAndBack() = runBlocking {
        val repo = BookRepository(context)
        val previous = repo.settings()
        val text = "Мира управляла маяком."
        val checkpoint = File(context.cacheDir, "infotheque-test-restart")
        val phase = InstrumentationRegistry.getArguments().getString("restartPhase")
        val resume = if (phase == "resume") checkpoint.readLines() else null
        val book = if (resume != null) {
            assertNotEquals(resume[1], android.os.Process.myPid().toString())
            requireNotNull(repo.book(resume[0])).also { require(it.title == "Огни гавани") }
        } else BookChatTestFixtures.importBook(context, "Огни гавани", listOf(
            listOf(text, "По вечерам её окна светились."),
            List(32) { "На причале стояла лодка под номером ${it + 1}." }))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        var keepForRestart = false
        try {
            val pub = repo.open(book.id)
            val index = try {
                val built = withContext(Dispatchers.IO) { requireNotNull(BookTextIndexStore(context, book.id).loadOrBuild(pub)) }
                if (resume == null) {
                    val at = built.blocks.first { it.text.contains(text) }
                    val loc = BookChatTestFixtures.jumpLocator(built, at.resource, at.block, text)
                    val calls = mutableListOf<Boolean>()
                    val fake = object : QuoteSelector {
                        override suspend fun answer(question: String, fragments: List<PassageFragment>) = error("mode missing")
                        override suspend fun answer(question: String, fragments: List<PassageFragment>, mode: AnswerMode,
                                                    autoSave: Boolean): QuoteSelection {
                            calls.add(autoSave)
                            return QuoteSelection.Answered("Мира следила за маяком.", listOf(RawCitation("f0", text)),
                                if (calls.size == 1) null else CardCandidate.parse(mapOf("name" to "Мира", "kind" to "person", "identity" to "смотритель маяка",
                                    "section" to "profile", "status" to "fact", "text" to "Управляла маяком.",
                                    "key" to "роль", "refs" to listOf(1)), 1))
                        }
                    }
                    val session = BookChatController(context, book.id, scope, { _, _ -> null }, { false }, { false },
                        { at.resource }, { "1%" }, { "fixture" }, { fake }, { loc })
                    withContext(Dispatchers.Main) { session.ensureIndex(pub); session.open(selection = loc) }
                    val model = session.notebook
                    BookChatTestFixtures.waitUntil { session.ui.boundary != null }
                    withContext(Dispatchers.Main) { session.send() }
                    BookChatTestFixtures.waitUntil { session.ui.exchange != null }
                    assertTrue(model.canSave)
                    withContext(Dispatchers.Main) { model.choose() }
                    BookChatTestFixtures.waitUntil { model.choices != null && !model.busy }
                    assertTrue(model.choices!!.isEmpty())
                    withContext(Dispatchers.Main) { model.save(ManualTarget.New("person", "Мира")) }
                    BookChatTestFixtures.waitUntil { model.saved?.entryId != null && !model.busy }
                    withContext(Dispatchers.Main) { model.undo() }
                    BookChatTestFixtures.waitUntil { model.saved == null && !model.busy }
                    withContext(Dispatchers.Main) { session.send() }
                    BookChatTestFixtures.waitUntil { model.saved != null && session.ui.exchange != null }
                    assertEquals(Change.Create, model.saved!!.change)
                    withContext(Dispatchers.Main) { session.send() }
                    BookChatTestFixtures.waitUntil { model.saved?.change == Change.Duplicate }
                    assertNull(model.saved!!.entryId)
                    assertEquals(listOf(true, true, true), calls)
                    withContext(Dispatchers.Main) { session.onClose() }
                }
                built
            } finally { pub.close() }

            if (phase == "prepare") {
                checkpoint.writeText("${book.id}\n${android.os.Process.myPid()}")
                keepForRestart = true
                return@runBlocking
            }
            val later = index.blocks.first { it.resource == 1 && it.text.contains("причале") }
            val first = index.blocks.first { it.text.contains(text) }
            for (mode in listOf("SCROLL", "BOOK", "WORDS", "REWIND")) {
                val rewind = mode == "REWIND"
                val block = if (rewind) first else later
                repo.savePosition(book.id, BookChatTestFixtures.jumpLocator(index, block.resource, block.block))
                repo.saveSettings(JSONObject().put("mode", if (rewind) "BOOK" else mode)
                    .put("palette", if (mode == "BOOK") "NIGHT" else "PAPER"))
                ActivityScenario.launch<ReaderActivity>(Intent(context, ReaderActivity::class.java)
                    .putExtra(ReaderActivity.BOOK_ID, book.id)).use { activity ->
                    delay(2200)
                    if (mode == "BOOK") {
                        try {
                            check(automation.setRotation(android.app.UiAutomation.ROTATION_FREEZE_90))
                            delay(2000)
                            activity.onActivity { assertEquals(android.content.res.Configuration.ORIENTATION_LANDSCAPE,
                                it.resources.configuration.orientation) }
                        } finally {
                            automation.setRotation(android.app.UiAutomation.ROTATION_UNFREEZE)
                        }
                        delay(2200)
                    }
                    if (node("Инфотека") == null) tapCenter()
                    click("Инфотека")
                    delay(800)
                    assertNull(node("Автосохранение для книги"))
                    assertNotNull(node(context.getString(com.example.readly.R.string.info_limit)))
                    capture(mode)
                    if (rewind) {
                        assertNull(node("Мира"))
                        assertNotNull(node(context.getString(com.example.readly.R.string.info_empty)))
                    } else {
                        click("Мира")
                        assertNotNull(node("Управляла маяком."))
                        capture("$mode-detail")
                    }
                    click("Закрыть")
                }
            }
            assertTrue(infothequeFile(context, book.id).exists())
            assertTrue(repo.deleteBook(book.id))
            assertFalse(infothequeFile(context, book.id).exists())
        } finally {
            scope.cancel()
            repo.saveSettings(previous)
            if (!keepForRestart) {
                repo.deleteBook(book.id)
                if (resume != null) checkpoint.delete()
            }
        }
        Unit
    }
}
