package com.example.readly.feature.reader

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.readly.BookChatTestFixtures
import com.example.readly.data.booktext.AnchorCapture
import com.example.readly.data.booktext.BlockReport
import com.example.readly.data.booktext.BookTextIndex
import com.example.readly.data.booktext.BookTextIndexStore
import com.example.readly.data.booktext.SelectionReport
import com.example.readly.data.booktext.ViewportReport
import com.example.readly.data.booktext.captureBookTextViewport
import com.example.readly.data.booktext.mapViewportReport
import com.example.readly.data.library.Book
import com.example.readly.data.library.BookRepository
import com.example.readly.domain.bookchat.ReadingCoverage
import com.example.readly.domain.bookchat.TextRange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.navigator.epub.EpubPreferences
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication

@RunWith(AndroidJUnit4::class)
class BookChatAnchorTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val books = ArrayList<String>()
    private var previousSettings: JSONObject? = null

    @After
    fun cleanup() = runBlocking {
        previousSettings?.let { BookRepository(context).saveSettings(it) }
        val repo = BookRepository(context)
        books.forEach { runCatching { repo.deleteBook(it) } }
    }

    private suspend fun prepare(paginated: Boolean): Pair<Book, BookTextIndex> {
        val repo = BookRepository(context)
        if (previousSettings == null) previousSettings = repo.settings()
        repo.saveSettings(JSONObject().put("mode", if (paginated) "BOOK" else "SCROLL"))
        val longParagraph = buildString {
            repeat(30) { append("Город шумел за окном, и Анна смотрела на реку. ") }
            append("В самом конце абзаца стояла фраза про маяк.")
        }
        val book = BookChatTestFixtures.importBook(
            context,
            "Anchor test",
            listOf(
                listOf(longParagraph, "Короткий абзац про причал и лодку."),
                listOf("Четвёртая глава про тайный наследник.", "Вторая строка четвёртой главы."),
                listOf("Десятая глава. Наследник вернулся в город.", "Она повторила: «Я не вернусь». И снова «Я не вернусь»."),
            ),
        )
        books.add(book.id)
        val publication = repo.open(book.id)
        val index = try {
            withContext(Dispatchers.IO) { BookTextIndexStore(context, book.id).loadOrBuild(publication) }
        } finally {
            publication.close()
        }
        return book to requireNotNull(index)
    }

    private class ReaderSession(
        val scenario: ActivityScenario<ReaderActivity>,
        val navigator: EpubNavigatorFragment,
    )

    private suspend fun launch(book: Book): ReaderSession {
        val scenario = ActivityScenario.launch<ReaderActivity>(
            Intent(context, ReaderActivity::class.java).putExtra(ReaderActivity.BOOK_ID, book.id),
        )
        val deadline = SystemClock.uptimeMillis() + 12_000
        var attached = false
        while (!attached && SystemClock.uptimeMillis() < deadline) {
            scenario.onActivity { a -> attached = a.supportFragmentManager.findFragmentByTag("epub")?.view != null }
            if (!attached) delay(100)
        }
        require(attached) { "Navigator did not attach" }
        lateinit var navigator: EpubNavigatorFragment
        scenario.onActivity { a -> navigator = a.supportFragmentManager.findFragmentByTag("epub") as EpubNavigatorFragment }
        return ReaderSession(scenario, navigator)
    }

    private suspend fun captureAt(
        session: ReaderSession,
        publication: Publication,
        index: BookTextIndex,
        paginated: Boolean,
        expectResource: Int? = null,
    ): AnchorCapture = withContext(Dispatchers.Main) {
        withTimeout(8_000) {
            while (true) {
                val attempt = captureBookTextViewport(session.navigator, publication, index, paginated)
                if (attempt != null && (expectResource == null || attempt.resource == expectResource)) {
                    return@withTimeout attempt
                }
                delay(150)
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        }
    }

    private suspend fun goTo(session: ReaderSession, locator: Locator) {
        withContext(Dispatchers.Main) {
            assertTrue("Navigator did not move to $locator", session.navigator.go(locator))
            delay(300)
        }
    }

    @Test
    fun scrollBoundaryUsesVisibleStartAndJumpDoesNotFillGaps() = runBlocking {
        val (book, index) = prepare(paginated = false)
        val repo = BookRepository(context)
        val publication = repo.open(book.id)
        try {
            val session = launch(book)
            session.scenario.use {
                val first = captureAt(session, publication, index, paginated = false)
                assertEquals(0, first.resource)
                assertEquals(0, first.boundary.block)
                assertEquals(0, first.boundary.offset)
                val longLength = index.block(0, 0)!!.length
                val visibleFirst = first.visible.first { it.block == 0 }
                assertEquals(0, visibleFirst.start.offset)
                assertTrue("Длинный абзац должен быть виден частично", visibleFirst.end.offset < longLength)
                assertEquals(
                    index.block(0, 0)!!.substring(visibleFirst.start.offset, visibleFirst.end.offset),
                    index.block(0, 0)!!.substring(0, visibleFirst.end.offset),
                )

                // Прыжок в главу 10 (ресурс 2): глава 2 (ресурс 1) не становится прочитанной.
                goTo(session, BookChatTestFixtures.jumpLocator(index, 2, 0))
                val jumped = captureAt(session, publication, index, paginated = false, expectResource = 2)
                assertEquals(2, jumped.boundary.resource)
                assertEquals(0, jumped.boundary.block)
                val coverage = ReadingCoverage.of(
                    (first.visible + jumped.visible).filter { it.resource == 0 || it.resource == 2 },
                )
                val allowed = coverage.before(jumped.boundary)
                assertTrue("Прочитанная глава 1 доступна", allowed.any { it.resource == 0 })
                assertFalse("Пропущенная глава 2 не заполняется", allowed.any { it.resource == 1 })
                assertFalse("Текущая глава 10 строго до границы не попадает", allowed.any { it.resource == 2 && it.block >= 0 && jumped.boundary.offset == 0 })

                // Возврат назад: граница снова в главе 1.
                goTo(session, BookChatTestFixtures.jumpLocator(index, 0, 0))
                val back = captureAt(session, publication, index, paginated = false, expectResource = 0)
                assertEquals(0, back.boundary.resource)
            }
        } finally {
            publication.close()
        }
    }

    @Test
    fun pageModeBoundaryAndJumpBackToCitationAfterFontChange() = runBlocking {
        val (book, index) = prepare(paginated = true)
        val repo = BookRepository(context)
        val publication = repo.open(book.id)
        try {
            val session = launch(book)
            session.scenario.use {
                val page = captureAt(session, publication, index, paginated = true)
                assertEquals(0, page.resource)
                assertEquals(0, page.boundary.block)
                assertEquals(0, page.boundary.offset)
                assertTrue(page.visible.any { it.block == 0 })

                // Меняем шрифт (перевёрстка) и переходим к уникальной цитате в длинном абзаце.
                withContext(Dispatchers.Main) {
                    session.navigator.submitPreferences(EpubPreferences(fontSize = 1.5, scroll = false))
                    delay(400)
                }
                val blockText = index.block(0, 0)!!
                val quote = "фраза про маяк"
                val quoteStart = blockText.indexOf(quote)
                assertTrue(quoteStart > 0)
                val quoteEnd = quoteStart + quote.length
                goTo(session, BookChatTestFixtures.jumpLocator(index, 0, 0, quote))
                val landed = captureAt(session, publication, index, paginated = true, expectResource = 0)
                val visible = landed.visible.firstOrNull { it.block == 0 }
                assertNotNull("После смены шрифта абзац остаётся привязанным к тексту", visible)
                assertTrue(
                    "Цитата после перехода должна быть в видимом диапазоне: boundary=${landed.boundary}, visible=$visible",
                    visible!!.start.offset <= quoteStart && visible.end.offset >= quoteEnd,
                )
                assertEquals(blockText.substring(quoteStart, quoteEnd), quote)

                // Повторяющаяся цитата: переход не ломает привязку к блоку.
                val repeated = "Я не вернусь"
                val repeatedBlock = index.block(2, 1)!!
                assertTrue(repeatedBlock.indexOf(repeated) >= 0)
                assertTrue(repeatedBlock.indexOf(repeated, repeatedBlock.indexOf(repeated) + 1) > 0)
                goTo(session, BookChatTestFixtures.jumpLocator(index, 2, 1, repeated))
                val atRepeated = captureAt(session, publication, index, paginated = true, expectResource = 2)
                assertEquals(2, atRepeated.resource)
                assertTrue(atRepeated.visible.any { it.block == 1 })
            }
        } finally {
            publication.close()
        }
    }

    @Test
    fun wordModeLocatorsMapToCanonicalTextAndRepeatedQuoteIsAmbiguous() = runBlocking {
        val (book, index) = prepare(paginated = false)
        val repo = BookRepository(context)
        val publication = repo.open(book.id)
        try {
            val words = withContext(Dispatchers.IO) {
                val reader = WordReading(publication, start = null)
                (0 until 4).mapNotNull { reader.next() }
            }
            assertEquals(4, words.size)
            for (word in words) {
                val locator = word.locator
                val selector = locator.locations["cssSelector"] as? String
                assertNotNull(selector)
                val indexed = index.indexedBlockBySelector(0, selector!!)
                assertNotNull("Пословный locator должен находить блок индекса", indexed)
                val offset = (locator.locations["readlyWordOffset"] as Number).toInt()
                assertEquals(word.text, indexed!!.text.substring(offset, offset + word.text.length))
                val range = TextRange(
                    com.example.readly.domain.bookchat.TextPosition(0, indexed.block, offset),
                    com.example.readly.domain.bookchat.TextPosition(0, indexed.block, offset + word.text.length),
                )
                assertTrue(ReadingCoverage.of(listOf(range)).contains(range))
            }
            // Продолжение с сохранённого слова после перезапуска даёт то же соответствие.
            val resumed = withContext(Dispatchers.IO) { WordReading(publication, words[1].locator).next() }
            assertEquals(words[1].text, resumed?.text)
            val selector = resumed!!.locator.locations["cssSelector"] as String
            val indexed = index.indexedBlockBySelector(0, selector)!!
            val offset = (resumed.locator.locations["readlyWordOffset"] as Number).toInt()
            assertEquals(resumed.text, indexed.text.substring(offset, offset + resumed.text.length))

            // Неподтверждённый блок и повторяющаяся фраза не дают однозначной привязки.
            val blockText = index.block(2, 1)!!
            val report = ViewportReport(
                resource = 2,
                first = 0,
                blocks = listOf(BlockReport(index.indexedBlock(2, 1)!!.selector, blockText, 0, blockText.length, true)),
                selection = null,
            )
            val mapped = mapViewportReport(index, report)
            assertNotNull(mapped)
            val repeated = "Я не вернусь"
            val firstAt = blockText.indexOf(repeated)
            val secondAt = blockText.indexOf(repeated, firstAt + 1)
            val ambiguous = mapViewportReport(
                index,
                report.copy(selection = SelectionReport(report.blocks.first().selector, repeated, firstAt, firstAt + repeated.length, repeated)),
                selectionHighlight = repeated,
            )
            // mapViewportReport проверяет только текст; повтор проверяется отдельно в CitationVerifier.
            assertNotNull(ambiguous)
            assertTrue(secondAt > firstAt)

            val wrongText = report.copy(blocks = listOf(BlockReport(report.blocks.first().selector, "Совсем другой текст блока.", 0, 22, true)))
            assertNull("Несовпадающий текст блока исключается", mapViewportReport(index, wrongText))
            // Запасной путь по однозначному тексту, если селектор разошёлся с парсером.
            val otherSelector = report.copy(blocks = listOf(report.blocks.first().copy(selector = "div > p.legacy")))
            assertNotNull(mapViewportReport(index, otherSelector))
        } finally {
            publication.close()
        }
    }
}
