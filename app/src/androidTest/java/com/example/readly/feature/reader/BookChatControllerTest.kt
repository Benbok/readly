package com.example.readly.feature.reader

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.readly.BookChatTestFixtures
import com.example.readly.R
import com.example.readly.data.ai.QuoteReplyError
import com.example.readly.data.booktext.AnchorCapture
import com.example.readly.data.booktext.BookTextIndex
import com.example.readly.data.booktext.BookTextIndexStore
import com.example.readly.data.booktext.ReadingCoverageStore
import com.example.readly.data.bookchat.ChatHistoryStore
import com.example.readly.data.library.Book
import com.example.readly.data.library.BookRepository
import com.example.readly.data.library.bookChatFile
import com.example.readly.data.library.bookChatHistoryFile
import com.example.readly.data.library.bookTextIndexFile
import com.example.readly.data.library.readingCoverageFile
import com.example.readly.domain.bookchat.AskBook
import com.example.readly.domain.bookchat.PassageFragment
import com.example.readly.domain.bookchat.QuoteError
import com.example.readly.domain.bookchat.QuoteSelection
import com.example.readly.domain.bookchat.QuoteSelector
import com.example.readly.domain.bookchat.RawCitation
import com.example.readly.domain.bookchat.ReadingCoverage
import com.example.readly.domain.bookchat.ReadingScope
import com.example.readly.domain.bookchat.TextPosition
import com.example.readly.domain.bookchat.TextRange
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.Publication

@RunWith(AndroidJUnit4::class)
class BookChatControllerTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val books = ArrayList<String>()
    private val publications = ArrayList<Publication>()
    private val scopes = ArrayList<CoroutineScope>()

    @After
    fun cleanup() = runBlocking {
        scopes.forEach { it.cancel() }
        publications.forEach { runCatching { it.close() } }
        val repo = BookRepository(context)
        books.forEach { runCatching { repo.deleteBook(it) } }
    }

    private suspend fun prepare(chapters: List<List<String>>, title: String = "Test"): Pair<Book, BookTextIndex> {
        val book = BookChatTestFixtures.importBook(context, title, chapters)
        books.add(book.id)
        val publication = BookRepository(context).open(book.id)
        publications.add(publication)
        val index = withContext(Dispatchers.IO) { BookTextIndexStore(context, book.id).loadOrBuild(publication) }
        requireNotNull(index) { "Index was not built" }
        return book to index
    }

    private fun newController(
        book: Book,
        index: BookTextIndex,
        viewport: suspend (BookTextIndex, Boolean) -> AnchorCapture?,
        selector: QuoteSelector,
        words: Boolean = false,
        key: String? = "test-key",
    ): BookChatController {
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        scopes.add(scope)
        return BookChatController(
            context = context,
            bookId = book.id,
            scope = scope,
            viewport = viewport,
            paginated = { false },
            wordsMode = { words },
            resourceIndexOf = { locator ->
                val href = locator.href.toString().substringBefore('#')
                index.blocks.firstOrNull { it.href.substringBefore('#') == href }?.resource ?: -1
            },
            currentLabel = { "1%" },
            keyProvider = { key },
            selectorFor = { selector },
        )
    }

    private fun fullRange(index: BookTextIndex, resource: Int, block: Int): TextRange = TextRange(
        TextPosition(resource, block, 0),
        TextPosition(resource, block, index.block(resource, block)!!.length),
    )

    private suspend fun BookChatController.startBook(publication: Publication) {
        ensureIndex(publication)
    }

    private class ScriptedSelector(
        var responder: suspend (String, List<PassageFragment>) -> QuoteSelection,
    ) : QuoteSelector {
        val calls = ArrayList<List<PassageFragment>>()
        val questions = ArrayList<String>()

        override suspend fun answer(question: String, fragments: List<PassageFragment>): QuoteSelection {
            questions.add(question)
            calls.add(fragments)
            return responder(question, fragments)
        }
    }

    private fun answerFromFirst(fragment: List<PassageFragment>, text: String = "Краткий ответ по прочитанному."): QuoteSelection {
        val first = fragment.first()
        val end = minOf(first.text.length, 12).coerceAtLeast(1)
        return QuoteSelection.Answered(text, listOf(RawCitation(first.id, first.text.substring(0, end))))
    }

    @Test
    fun previewIsLocalAndSendMakesSingleRequestWithExactPayload() = runBlocking {
        val (book, index) = prepare(
            listOf(
                listOf("Анна вошла в комнату и закрыла дверь.", "Она сказала: «Я не вернусь»."),
                listOf("Десятая глава. Наследник вернулся в город."),
            ),
        )
        val anchor = AnchorCapture(0, TextPosition(0, 1, 0), listOf(fullRange(index, 0, 0)))
        val selector = ScriptedSelector { _, fragments -> answerFromFirst(fragments) }
        val controller = newController(book, index, { _, _ -> anchor }, selector)
        controller.startBook(publications.last())
        controller.open()
        BookChatTestFixtures.waitUntil { controller.ui.boundary != null && !controller.ui.indexPreparing }

        controller.question("Где Анна?")
        controller.togglePreview()
        BookChatTestFixtures.waitUntil { controller.ui.preview != null }
        val shown = controller.ui.preview!!
        assertTrue("Предпросмотр не должен обращаться к провайдеру", selector.calls.isEmpty())
        assertEquals("Где Анна?", shown.question)
        assertTrue(shown.fragments.single().contains("Анна вошла"))

        controller.send()
        BookChatTestFixtures.waitUntil { controller.ui.exchange != null && controller.ui.phase == BookChatPhase.Idle }
        assertEquals(1, selector.calls.size)
        assertEquals(listOf("Где Анна?"), selector.questions)
        assertEquals(shown.fragments, selector.calls.single().map { it.text })
        assertEquals(selector.calls.single().indices.map { "f$it" }, selector.calls.single().map { it.id })
        val exchange = controller.ui.exchange!!
        assertEquals("Где Анна?", exchange.question)
        assertEquals("Краткий ответ по прочитанному.", exchange.answer)
        assertTrue(controller.ui.previewExpanded)

        // Показанная подборка устарела после редактирования: первый «Отправить» обновляет её и не шлёт запрос.
        controller.question("Где комната?")
        assertNull(controller.ui.preview)
        controller.send()
        BookChatTestFixtures.waitUntil { controller.ui.preview != null && controller.ui.phase == BookChatPhase.Idle }
        assertEquals(R.string.chat_preview_stale, controller.ui.message)
        assertEquals(1, selector.calls.size)
        controller.send()
        BookChatTestFixtures.waitUntil {
            controller.ui.exchange?.question == "Где комната?" && controller.ui.phase == BookChatPhase.Idle
        }
        assertEquals(2, selector.calls.size)
        assertEquals(listOf("Где Анна?", "Где комната?"), selector.questions)
        assertEquals("Краткий ответ по прочитанному.", controller.ui.exchange?.answer)
    }

    @Test
    fun noSourcesNotEnoughAndFabricatedQuoteRespectCallBudget() = runBlocking {
        val (book, index) = prepare(
            listOf(
                listOf("Анна вошла в комнату и закрыла дверь.", "Она сказала: «Я не вернусь»."),
                listOf("Десятая глава. Наследник вернулся в город."),
            ),
        )
        val anchor = AnchorCapture(0, TextPosition(0, 1, 0), listOf(fullRange(index, 0, 0)))
        val selector = ScriptedSelector { _, fragments -> answerFromFirst(fragments) }
        val controller = newController(book, index, { _, _ -> anchor }, selector)
        controller.startBook(publications.last())
        controller.open()
        BookChatTestFixtures.waitUntil { controller.ui.boundary != null }

        controller.question("Неизвестное слово")
        controller.send()
        BookChatTestFixtures.waitUntil { controller.ui.phase == BookChatPhase.Idle && controller.ui.message == R.string.chat_no_context }
        assertTrue("Без источников сетевого вызова нет", selector.calls.isEmpty())

        controller.question("Анна")
        selector.responder = { _, _ -> QuoteSelection.NotEnough }
        controller.send()
        BookChatTestFixtures.waitUntil { controller.ui.phase == BookChatPhase.Idle && controller.ui.message == R.string.chat_no_context }
        assertEquals(1, selector.calls.size)

        controller.question("Анна")
        selector.responder = { _, _ -> QuoteSelection.Answered("Ответ по прочитанному.", listOf(RawCitation("f0", "Выдуманная цитата"))) }
        controller.send()
        BookChatTestFixtures.waitUntil { controller.ui.phase == BookChatPhase.Idle && controller.ui.message == R.string.chat_request_error }
        assertEquals(2, selector.calls.size)
        assertNull(controller.ui.exchange)

        controller.question("Анна")
        selector.responder = { _, _ -> QuoteSelection.Failed(QuoteError.RateLimited) }
        controller.send()
        BookChatTestFixtures.waitUntil { controller.ui.phase == BookChatPhase.Idle && controller.ui.message == R.string.chat_request_error }
        assertNull(controller.ui.exchange)

        // Без ключа запрос не отправляется.
        val noKey = newController(book, index, { _, _ -> anchor }, selector, key = null)
        noKey.startBook(publications.last())
        noKey.open()
        BookChatTestFixtures.waitUntil { noKey.ui.boundary != null }
        noKey.question("Анна")
        noKey.send()
        BookChatTestFixtures.waitUntil { noKey.ui.needsKey }
        assertEquals(3, selector.calls.size)
    }

    @Test
    fun lateResponseAfterNavigationOrCloseIsNotPublished() = runBlocking {
        val (book, index) = prepare(
            listOf(
                listOf("Анна вошла в комнату и закрыла дверь.", "Она сказала: «Я не вернусь»."),
                listOf("Десятая глава. Наследник вернулся в город.", "Вторая строка."),
            ),
        )
        var anchor = AnchorCapture(0, TextPosition(0, 1, 0), listOf(fullRange(index, 0, 0)))
        val gate = CompletableDeferred<Unit>()
        val selector = ScriptedSelector { _, fragments ->
            gate.await()
            answerFromFirst(fragments)
        }
        val controller = newController(book, index, { _, _ -> anchor }, selector)
        controller.startBook(publications.last())
        controller.open()
        BookChatTestFixtures.waitUntil { controller.ui.boundary != null }

        controller.question("Анна")
        controller.send()
        BookChatTestFixtures.waitUntil { selector.calls.size == 1 }
        // Читалка ушла вперёд, пока ответ был в пути.
        anchor = AnchorCapture(1, TextPosition(1, 1, 0), listOf(fullRange(index, 1, 0)))
        gate.complete(Unit)
        BookChatTestFixtures.waitUntil { controller.ui.phase == BookChatPhase.Idle }
        assertNull("Опоздавший ответ не сохраняется", controller.ui.exchange)
        assertEquals(R.string.chat_boundary_missing, controller.ui.message)

        // Закрытие шторки отменяет запрос и тоже не публикует ответ.
        val secondGate = CompletableDeferred<Unit>()
        selector.responder = { _, fragments ->
            secondGate.await()
            answerFromFirst(fragments)
        }
        controller.open()
        BookChatTestFixtures.waitUntil { controller.ui.boundary != null }
        controller.question("Анна")
        controller.send()
        BookChatTestFixtures.waitUntil { selector.calls.size == 2 }
        controller.onClose()
        secondGate.complete(Unit)
        BookChatTestFixtures.waitUntil { controller.ui.phase == BookChatPhase.Idle }
        assertNull(controller.ui.exchange)
        val historyFile = bookChatHistoryFile(context, book.id)
        assertFalse(historyFile.exists() && historyFile.readText().contains("Анна"))

        // Смена ключа во время запроса инвалидирует операцию.
        anchor = AnchorCapture(0, TextPosition(0, 1, 0), listOf(fullRange(index, 0, 0)))
        var key = "key-a"
        val keyScope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        scopes.add(keyScope)
        val thirdGate = CompletableDeferred<Unit>()
        selector.responder = { _, fragments ->
            thirdGate.await()
            answerFromFirst(fragments)
        }
        val keyed = BookChatController(
            context = context,
            bookId = book.id,
            scope = keyScope,
            viewport = { _, _ -> anchor },
            paginated = { false },
            wordsMode = { false },
            resourceIndexOf = { locator ->
                val href = locator.href.toString().substringBefore('#')
                index.blocks.firstOrNull { it.href.substringBefore('#') == href }?.resource ?: -1
            },
            currentLabel = { "1%" },
            keyProvider = { key },
            selectorFor = { selector },
        )
        keyed.startBook(publications.last())
        keyed.open()
        BookChatTestFixtures.waitUntil { keyed.ui.boundary != null }
        keyed.question("Анна")
        keyed.send()
        BookChatTestFixtures.waitUntil { selector.calls.size == 3 }
        key = "key-b"
        keyed.resumeFromProfile()
        thirdGate.complete(Unit)
        BookChatTestFixtures.waitUntil { keyed.ui.phase == BookChatPhase.Idle }
        assertNull(keyed.ui.exchange)
    }

    @Test
    fun jumpForwardNeverFillsGapsAndReturnBackHidesLateHistoryAfterRestart() = runBlocking {
        val (book, index) = prepare(
            listOf(
                listOf("Третья глава про город и реку."),
                listOf("Четвёртая глава про тайный наследник."),
                listOf("Десятая глава про город.", "Вторая строка про прощание."),
            ),
        )
        val early = AnchorCapture(0, TextPosition(0, 1, 0), listOf(fullRange(index, 0, 0)))
        val late = AnchorCapture(2, TextPosition(2, 1, 0), listOf(fullRange(index, 2, 0)))
        var anchor = early
        val selector = ScriptedSelector { _, fragments -> answerFromFirst(fragments) }
        val controller = newController(book, index, { _, _ -> anchor }, selector)
        controller.startBook(publications.last())

        // Прочитана глава 1, затем прыжок в главу 10 (глава 2 не просматривалась).
        controller.capture()
        anchor = late
        controller.capture()
        controller.open()
        BookChatTestFixtures.waitUntil { controller.ui.boundary != null }
        controller.question("Кто наследник?")
        controller.send()
        BookChatTestFixtures.waitUntil { controller.ui.phase == BookChatPhase.Idle }
        assertTrue("Глава 2 не прочитана и не участвует", selector.calls.isEmpty())
        assertEquals(R.string.chat_no_context, controller.ui.message)

        // Вопрос о прочитанной главе 10 находит источник и сохраняет обмен.
        controller.question("Что было в главе?")
        controller.send()
        BookChatTestFixtures.waitUntil { controller.ui.exchange != null && controller.ui.phase == BookChatPhase.Idle }
        assertEquals(1, selector.calls.size)
        val asked = controller.ui.exchange!!
        assertEquals("Что было в главе?", asked.question)
        assertEquals("Краткий ответ по прочитанному.", asked.answer)

        // Возврат в главу 1 скрывает поздний обмен.
        controller.onClose()
        anchor = early
        controller.capture()
        controller.open()
        BookChatTestFixtures.waitUntil { controller.ui.boundary != null }
        assertNull("Поздний вопрос скрыт при возврате назад", controller.ui.exchange)

        controller.onClose()
        // После перезапуска (новый контроллер) правила те же: покрытие и история на диске.
        val restarted = newController(book, index, { _, _ -> anchor }, selector)
        restarted.startBook(publications.last())
        restarted.open()
        BookChatTestFixtures.waitUntil { restarted.ui.boundary != null }
        assertNull(restarted.ui.exchange)
        restarted.question("Город")
        restarted.togglePreview()
        BookChatTestFixtures.waitUntil { restarted.ui.preview != null }
        assertTrue(restarted.ui.preview!!.fragments.single().contains("Третья глава"))
        restarted.onClose()

        // При возврате вперёд в главу 10 обмен снова виден.
        anchor = late
        val forward = newController(book, index, { _, _ -> anchor }, selector)
        forward.startBook(publications.last())
        forward.open()
        BookChatTestFixtures.waitUntil { forward.ui.boundary != null }
        assertEquals("Что было в главе?", forward.ui.exchange?.question)
    }

    @Test
    fun nativeSelectionWorksWithoutViewportAndWordAnchorMovesBoundary() = runBlocking {
        val (book, index) = prepare(
            listOf(
                listOf("Начало книги, которое не открывали."),
                listOf(
                    "Анна вошла в комнату и закрыла дверь.",
                    "Она сказала: «Я не вернусь».",
                    "слово. И снова слово.",
                ),
            ),
        )
        val selector = ScriptedSelector { _, fragments ->
            QuoteSelection.Answered("Ответ по прочитанному.", listOf(RawCitation(fragments.first().id, fragments.first().text)))
        }
        val selection = BookChatTestFixtures.jumpLocator(index, 1, 0, "закрыла дверь")
        val controller = newController(book, index, { _, _ -> null }, selector)
        controller.startBook(publications.last())
        controller.open(selection = selection)
        BookChatTestFixtures.waitUntil { controller.ui.boundary != null && !controller.ui.indexPreparing }
        assertEquals("закрыла дверь", controller.ui.quote)

        controller.togglePreview()
        BookChatTestFixtures.waitUntil { controller.ui.preview != null }
        val preview = controller.ui.preview!!
        assertEquals("закрыла дверь", preview.fragments.first())
        controller.send()
        BookChatTestFixtures.waitUntil { controller.ui.exchange != null && controller.ui.phase == BookChatPhase.Idle }
        assertEquals("закрыла дверь", selector.calls.single().first().text)
        assertEquals(preview.fragments, selector.calls.single().map { it.text })
        assertEquals(listOf("закрыла дверь", "Начало книги, которое не открывали.", "Анна вошла в комнату и "), preview.fragments)

        // Неподтверждённое выделение не попадает в область.
        val ambiguous = BookChatTestFixtures.jumpLocator(index, 1, 2, "слово")
        controller.onClose()
        controller.open(selection = ambiguous)
        BookChatTestFixtures.waitUntil { controller.ui.message == R.string.chat_selection_unverified && !controller.ui.indexPreparing }
        assertNull(controller.ui.boundary)
        assertNull(controller.ui.exchange)

        // Пословный режим: граница после текущего показанного слова (на свежей книге без старого покрытия).
        val (wordBook, wordIndex) = prepare(listOf(listOf("Анна вошла в комнату и закрыла дверь.")))
        val wordOffset = wordIndex.block(0, 0)!!.indexOf("вошла")
        val wordController = newController(wordBook, wordIndex, { _, _ -> null }, selector, words = true)
        wordController.startBook(publications.last())
        wordController.captureWord(BookChatTestFixtures.wordLocator(wordIndex, 0, 0, wordOffset, "вошла"), "вошла")
        wordController.open()
        BookChatTestFixtures.waitUntil { wordController.ui.boundary != null }
        wordController.question("вошла")
        wordController.togglePreview()
        BookChatTestFixtures.waitUntil { wordController.ui.preview != null }
        assertEquals("вошла", wordController.ui.preview!!.fragments.single())
    }

    @Test
    fun legacyPrototypeDataMigratesOnlyUnambiguousMatches() = runBlocking {
        val (book, index) = prepare(
            listOf(
                listOf("Первая глава про город.", "Вторая строка про причал."),
            ),
        )
        val legacy = JSONObject().apply {
            put("visible", JSONArray().put(JSONObject().apply {
                put("resource", 0); put("block", 0); put("text", index.block(0, 0)); put("locator", index.indexedBlock(0, 0)!!.locator!!.toJSON())
            }).put(JSONObject().apply {
                // Текст не совпадает с индексом — запись не переносится.
                put("resource", 0); put("block", 1); put("text", "Выдуманный текст старого кэша."); put("locator", index.indexedBlock(0, 1)!!.locator!!.toJSON())
            }))
            put("history", JSONArray().put(JSONObject().apply {
                put("resource", 0); put("block", 1); put("question", "О чём первая глава?")
                put("sources", JSONArray().put(JSONObject().apply {
                    put("resource", 0); put("block", 0); put("text", index.block(0, 0)); put("locator", index.indexedBlock(0, 0)!!.locator!!.toJSON())
                }))
            }))
        }
        bookChatFile(context, book.id).writeText(legacy.toString())

        val anchor = AnchorCapture(0, TextPosition(0, 1, 0), listOf(fullRange(index, 0, 0)))
        val selector = ScriptedSelector { _, fragments -> answerFromFirst(fragments) }
        val controller = newController(book, index, { _, _ -> anchor }, selector)
        controller.startBook(publications.last())
        assertTrue("Старый файл сохраняется после успешной миграции", bookChatFile(context, book.id).exists())
        assertTrue("Новая история опубликована", bookChatHistoryFile(context, book.id).exists())
        controller.open()
        BookChatTestFixtures.waitUntil { controller.ui.boundary != null }
        val migrated = ChatHistoryStore(context, book.id).read()
        assertNotNull(migrated)
        assertEquals(1, migrated!!.exchanges.size)
        assertEquals("О чём первая глава?", migrated.exchanges.single().question)
        assertNull(controller.ui.exchange)
        // Покрытие перенесено из подтверждённых старых просмотров.
        val coverage = withContext(Dispatchers.IO) { ReadingCoverageStore(context, book.id).load() }
        assertNotNull(coverage)
        assertEquals(index.revision, coverage!!.first)
        assertTrue(coverage.second.contains(fullRange(index, 0, 0)))
        assertFalse(coverage.second.contains(fullRange(index, 0, 1)))
        controller.onClose()

        // Миграция повторяема: повторный запуск не дублирует обмен.
        val second = newController(book, index, { _, _ -> anchor }, selector)
        second.startBook(publications.last())
        second.open()
        BookChatTestFixtures.waitUntil { second.ui.boundary != null }
        assertEquals(1, ChatHistoryStore(context, book.id).read()!!.exchanges.size)
        assertNull(second.ui.exchange)
    }

    @Test
    fun miniEpubPronounQuestionFindsCauseAndRecognitionAcrossRealParagraphs() = runBlocking {
        val (_, index) = prepare(
            listOf(
                listOf(
                    "Горожане уступали Тамиру дорогу из-за серой одежды наузника.",
                    "Небо хмурилось.",
                    "На башне пробили полдень.",
                    "Самого Тамира никто не узнал.",
                ),
            ),
            title = "Мини-книга",
        )
        val ranges = index.blocks.map { fullRange(index, it.resource, it.block) }
        val scope = ReadingScope(
            bookId = "mini-epub",
            revision = index.revision,
            coverage = ReadingCoverage.of(ranges),
            boundary = ranges.last().end,
        )
        val ask = AskBook(index, object : QuoteSelector {
            override suspend fun answer(question: String, fragments: List<PassageFragment>): QuoteSelection =
                error("Preparation must not call the provider")
        })
        val request = requireNotNull(
            ask.prepare(scope, "Почему горожане уступали Тамиру дорогу? Узнали ли они его?", false),
        )
        val fragments = request.prepared.fragments.map { it.text }
        assertTrue(fragments.any { it.contains("уступали Тамиру") })
        assertTrue(fragments.any { it.contains("никто не узнал") })
    }

    @Test
    fun deletingBookDuringRequestLeavesNoOrphanFiles() = runBlocking {
        val (book, index) = prepare(
            listOf(listOf("Анна вошла в комнату и закрыла дверь.")),
        )
        val anchor = AnchorCapture(0, TextPosition(0, 1, 0), listOf(fullRange(index, 0, 0)))
        val gate = CompletableDeferred<Unit>()
        val selector = ScriptedSelector { _, fragments ->
            gate.await()
            answerFromFirst(fragments)
        }
        val controller = newController(book, index, { _, _ -> anchor }, selector)
        controller.startBook(publications.last())
        controller.open()
        BookChatTestFixtures.waitUntil { controller.ui.boundary != null }
        controller.question("Анна")
        controller.send()
        BookChatTestFixtures.waitUntil { selector.calls.size == 1 }

        withContext(Dispatchers.IO) { BookRepository(context).deleteBook(book.id) }
        gate.complete(Unit)
        BookChatTestFixtures.waitUntil { controller.ui.phase == BookChatPhase.Idle }
        for (file in listOf(
            bookChatFile(context, book.id),
            bookChatHistoryFile(context, book.id),
            bookTextIndexFile(context, book.id),
            readingCoverageFile(context, book.id),
        )) {
            assertFalse("Файл не должен быть пересоздан после удаления: ${file.name}", file.exists())
        }
    }
}
