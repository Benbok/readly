package com.example.readly

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.readly.data.library.BookRepository
import kotlinx.coroutines.runBlocking
import com.example.readly.feature.reader.ReaderActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.publication.services.positions
import java.io.File

@RunWith(AndroidJUnit4::class)
class LibraryScreenTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    @Test fun searchAndBookActionsAreReflectedOnShelvesAfterRelaunch(): Unit = runBlocking {
        val title = "Ёлка в читальне"
        val book = BookChatTestFixtures.importBook(context, title, listOf(listOf("Тестовая глава.")))
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                dismissIntroIfNeeded()
                search("елка в читальне")
                label(title)
                capture("library-search")
                click("Действия с книгой «$title»")
                click("В избранное")
                click("Действия с книгой «$title»")
                click("Отметить прочитанной")
                label("Прочитана")
                click("Очистить поиск")
                label("Избранное")
                search("нет такого названия")
                label("Ничего не найдено")
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                search("елка в читальне")
                click("Действия с книгой «$title»")
                label("Убрать из избранного")
                click("Снять отметку о прочтении")
                label("Не начата")
            }
        } finally {
            BookRepository(context).deleteBook(book.id)
        }
    }

    @Test fun readingShelfPromotesRecentBookAndOverflowOpensGrid(): Unit = runBlocking {
        val repository = BookRepository(context)
        val ids = mutableListOf<String>()
        suspend fun add(title: String) = BookChatTestFixtures.importBook(context, title, listOf(listOf("Первая глава.")))
            .also { ids += it.id }
        try {
            val recent = add("Тихий берег")
            val finished = add("Книга после дождя")
            val position = repository.open(recent.id).let { try { it.positions().first() } finally { it.close() } }
            repository.savePosition(recent.id, position)
            repository.setFavorite(recent.id, true)
            repository.setCompleted(finished.id, true)
            repeat(6) { add("Письма с севера · ${it + 1}") }
            ActivityScenario.launch(MainActivity::class.java).use {
                dismissIntroIfNeeded()
                label("Сейчас читаю")
                label(recent.title)
                label("Продолжить")
                capture("library-shelves")
                scrollDownUntil("Смотреть все: Хочу прочитать")
                click("Смотреть все: Хочу прочитать")
                label("Хочу прочитать")
                label("Письма с севера · 1")
                click("Назад")
                scrollDownUntil("Все книги")
                click("Все книги")
                label("Все книги")
                label(finished.title)
            }
        } finally {
            ids.forEach { repository.deleteBook(it) }
        }
    }

    @Test fun scrollingToEndCompletesBook() = displayLastResource("SCROLL")
    @Test fun turningToLastPageCompletesBook() = displayLastResource("BOOK")

    private fun displayLastResource(mode: String): Unit = runBlocking {
        val book = BookChatTestFixtures.importBook(context, "Проверка конца $mode", listOf(
            listOf("Первая глава не завершает книгу."),
            List(55) { "Абзац $it. Страница книги, которую ещё нужно прочитать до конца.".repeat(3) },
        ))
        val repository = BookRepository(context)
        val previous = repository.settings()
        try {
            repository.saveSettings(repository.settings().put("mode", mode))
            val last = repository.open(book.id).let { publication ->
                try { publication.positions().last() } finally { publication.close() }
            }.let { it.copy(locations = it.locations.copy(progression = 1.0)) }
            val intent = Intent(context, ReaderActivity::class.java).putExtra(ReaderActivity.BOOK_ID, book.id)
            ActivityScenario.launch<ReaderActivity>(intent).use { scenario ->
                withTimeout(10_000) { while (repository.position(book.id) == null) delay(100) }
                assertFalse(repository.catalog().first { it.book == book }.completed)
                scenario.onActivity { activity ->
                    val navigator = activity.supportFragmentManager.findFragmentByTag("epub") as EpubNavigatorFragment
                    assertTrue(navigator.go(last, animated = false))
                }
                withTimeout(10_000) { while (!repository.catalog().first { it.book == book }.completed) delay(100) }
            }
        } finally {
            repository.saveSettings(previous)
            repository.deleteBook(book.id)
        }
    }

    @Test fun finishingWordPlaybackCompletesBook(): Unit = runBlocking {
        val repository = BookRepository(context)
        val previous = repository.settings()
        val book = BookChatTestFixtures.importBook(context, "Проверка конца словами", listOf(listOf("Два слова.")))
        try {
            repository.saveSettings(repository.settings().put("mode", "WORDS").put("wordsPerMinute", 700))
            val intent = Intent(context, ReaderActivity::class.java).putExtra(ReaderActivity.BOOK_ID, book.id)
            ActivityScenario.launch<ReaderActivity>(intent).use {
                val play = context.getString(R.string.word_play)
                node(play) { it.isEnabled && it.contentDescription?.toString() == play }
                assertFalse(repository.catalog().first { it.book == book }.completed)
                click(play)
                withTimeout(10_000) { while (!repository.catalog().first { it.book == book }.completed) delay(100) }
            }
        } finally {
            repository.saveSettings(previous)
            repository.deleteBook(book.id)
        }
    }

    private fun dismissIntroIfNeeded() {
        if (!context.getSharedPreferences("readlybot-ui", Context.MODE_PRIVATE).getBoolean("intro-seen", false)) {
            click(context.getString(R.string.companion_skip))
        }
    }

    private fun search(value: String) {
        val field = node("поле поиска") { it.isEditable }
        assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }))
    }

    private fun label(text: String) = node(text) { it.text?.toString() == text || it.contentDescription?.toString() == text }

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureLibrary") != "true") return
        val image = instrumentation.uiAutomation.takeScreenshot()
        File(context.getExternalFilesDir(null), "$name.png").outputStream().use {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        image.recycle()
    }

    private fun scrollDownUntil(text: String) {
        repeat(6) {
            if (find { it.text?.toString() == text || it.contentDescription?.toString() == text } != null) return
            val bounds = android.graphics.Rect()
            instrumentation.uiAutomation.rootInActiveWindow.getBoundsInScreen(bounds)
            val x = bounds.left + bounds.width() / 3
            instrumentation.uiAutomation.executeShellCommand(
                "input swipe $x ${bounds.top + bounds.height() * 3 / 4} $x ${bounds.top + bounds.height() / 3} 360",
            ).use { descriptor ->
                android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
            }
            SystemClock.sleep(500)
        }
        label(text)
    }

    private fun click(text: String) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            var current = find { it.text?.toString() == text || it.contentDescription?.toString() == text }
            while (current != null && !current.isClickable) current = current.parent
            // Search replaces the shelf nodes; a snapshot from before recomposition can be stale.
            if (current?.isEnabled == true && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
            SystemClock.sleep(100)
        }
        throw AssertionError("Not clickable: $text")
    }

    private fun node(description: String, matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            find(matches)?.let { return it }
            SystemClock.sleep(100)
        }
        throw AssertionError("Node not found: $description")
    }

    private fun find(matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        instrumentation.uiAutomation.rootInActiveWindow?.let(queue::addLast)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser && matches(node)) return node
            repeat(node.childCount) { node.getChild(it)?.let(queue::addLast) }
        }
        return null
    }
}
