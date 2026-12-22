package com.example.readly.domain.bookchat

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BookChatDomainTest {
    private val blocks = mapOf(
        0 to listOf(
            "Анна вошла в комнату и закрыла дверь. Город шумел за окном.",
            "Она сказала: «Я не вернусь». Город и причал опустели.",
            "Тайный наследник ждал в темноте.",
            "Глава четвёртая: прощание у реки.",
        ),
        1 to listOf(
            "Десятая глава. Наследник вернулся в город и назвал имя Анны.",
            "Город — на этой строке. Она повторила: «Я не вернусь».",
        ),
    )
    private val index = object : PassageIndex {
        override val revision = "rev-1"
        override fun block(resource: Int, block: Int): String? = blocks[resource]?.getOrNull(block)
        override fun blocks(): Sequence<IndexedTextBlock> = sequence {
            blocks.forEach { (resource, texts) ->
                texts.forEachIndexed { block, text -> yield(IndexedTextBlock(resource, block, text)) }
            }
        }
    }

    private fun range(resource: Int, block: Int, start: Int, end: Int): TextRange =
        TextRange(TextPosition(resource, block, start), TextPosition(resource, block, end))

    private fun full(resource: Int, block: Int) = range(resource, block, 0, index.block(resource, block)!!.length)

    @Test fun coverageBeforeLimitNeverFillsJumpedChapters() {
        val coverage = ReadingCoverage.of(listOf(full(0, 0), full(0, 1), full(0, 2), full(0, 3), full(1, 0), full(1, 1)))
        // После прыжка из главы 1 в главу 10 граница — начало видимого текста в главе 10.
        val limit = TextPosition(1, 0, 0)
        val allowed = coverage.before(limit)
        assertTrue(allowed.all { it.resource == 0 })
        assertEquals(4, allowed.size)

        // Возврат назад отсекает будущее, даже если оно уже открывалось.
        val back = TextPosition(0, 2, 0)
        val allowedBack = coverage.before(back)
        assertEquals(2, allowedBack.size)
        assertTrue(allowedBack.all { it.block < 2 })
    }

    @Test fun coverageClippingInsideParagraphAndLimit() {
        val long = index.block(0, 0)!!
        val split = long.indexOf("дверь")
        val partial = range(0, 0, 0, split)
        val coverage = ReadingCoverage.of(listOf(partial))
        val limit = TextPosition(0, 0, split)
        assertEquals(listOf(partial), coverage.before(limit))
        // Соседний блок появляется, только когда реально просмотрен.
        val withNext = coverage.add(full(0, 1))
        assertEquals(2, withNext.before(TextPosition(0, 2, 0)).size)
        assertTrue(withNext.before(TextPosition(0, 1, 0)).size == 1)
    }

    @Test fun selectionIsSeparateIntervalAndNotAGapFiller() {
        val covered = ReadingCoverage.of(listOf(range(0, 0, 0, 10)))
        val selection = range(0, 2, 0, 5)
        val scope = ReadingScope("b", "rev-1", covered, TextPosition(0, 1, 0), selection)
        val allowed = ScopePolicy.allowed(scope)
        assertEquals(2, allowed.size)
        assertTrue(allowed.any { it == range(0, 0, 0, 10) })
        assertTrue(allowed.any { it == selection })
        assertFalse(allowed.any { it.block == 1 })
        assertEquals(selection.end, scope.effectiveBoundary)
    }

    @Test fun lexicalSearchFiltersBeforeRankingAndMatchesRussianForms() {
        val coverage = ReadingCoverage.of(listOf(full(0, 0), full(0, 1), full(0, 2), full(0, 3), full(1, 0), full(1, 1)))
        val scope = ReadingScope("b", "rev-1", coverage, TextPosition(0, 2, 0))
        val allowed = ScopePolicy.allowed(scope)
        val matches = PassageSearch(index).find(allowed, "Где город?")
        assertEquals(setOf(0, 1), matches.map { it.range.block }.toSet())
        // Вопрос о будущем не находит совпадений ни в будущей главе, ни в непрочитанном блоке.
        assertTrue(PassageSearch(index).find(allowed, "Кто наследник?").isEmpty())

        val wholeBook = ReadingCoverage.of(listOf(full(0, 0), full(0, 1), full(0, 2), full(0, 3), full(1, 0), full(1, 1)))
            .before(TextPosition(1, 2, 0))
        val everything = PassageSearch(index).find(wholeBook, "город")
        assertTrue(everything.isNotEmpty())
        assertTrue(everything.any { it.range.resource == 1 })
        // ё и е не различаются, словоформы приводятся к одной основе
        assertEquals(PassageSearch.stem("городе"), PassageSearch.stem("город"))
        assertEquals(PassageSearch.stem("поёт"), PassageSearch.stem("поет"))
        assertEquals(PassageSearch.stem("Аню"), PassageSearch.stem("Аня"))
        assertFalse(PassageSearch.termsMatch("дом", "дол"))
    }

    @Test fun lexicalSearchToleratesTyposAndWrongWordEndings() {
        val coverage = ReadingCoverage.of(listOf(full(0, 0), full(0, 1), full(0, 2), full(0, 3), full(1, 0), full(1, 1)))
        val scope = ReadingScope("b", "rev-1", coverage, TextPosition(1, 2, 0))
        val allowed = ScopePolicy.allowed(scope)
        fun found(question: String): Set<Pair<Int, Int>> =
            PassageSearch(index).find(allowed, question).map { it.range.resource to it.range.block }.toSet()

        // Другая форма имени и длинное окончание: «Анной» находит «Анна» и «Анны».
        assertEquals(setOf(0 to 0, 1 to 0), found("Что случилось с Анной?"))
        assertEquals(setOf(0 to 2, 1 to 0), found("Что с наследником?"))
        // Опечатка в имени: пропуск буквы.
        assertEquals(setOf(0 to 0, 1 to 0), found("Аннв"))
        // Опечатка в обычном слове: перестановка букв.
        assertEquals(setOf(0 to 0, 0 to 1, 1 to 0, 1 to 1), found("грод"))
        // Короткие слова не подменяются произвольными совпадениями по одной букве.
        assertTrue(found("дом").isEmpty())
    }

    @Test fun assemblerBoundsFragmentsAndKeepsSelectionSeparate() {
        val allowed = listOf(full(0, 0), full(0, 1), full(0, 2))
        val selection = range(0, 2, 0, 6)
        val matches = PassageSearch(index).find(allowed, "город")
        val prepared = ContextAssembler(index).assemble(allowed, "Где город?", selection, matches)
        assertNotNull(prepared)
        val fragments = prepared!!.fragments
        assertEquals(PreparedQuestion.MAX_FRAGMENTS, 8)
        assertTrue(fragments.size in 1..PreparedQuestion.MAX_FRAGMENTS)
        assertEquals(selection, fragments.first().range)
        assertTrue(fragments.all { it.text.length <= PreparedQuestion.MAX_FRAGMENT_CHARS })
        assertEquals(fragments.indices.map { "f$it" }, fragments.map { it.id })
        assertTrue(fragments.any { it.range.block == 0 })
        assertTrue(fragments.none { it.range.block == 3 })
        // Нет источников — нет подготовленного вопроса.
        assertNull(ContextAssembler(index).assemble(allowed, "Где город?", null, emptyList()))
    }

    @Test fun verifierAcceptsOnlyUniqueLocalCitationInsideAllowedScope() {
        val blockText = index.block(0, 1)!!
        val allowed = listOf(full(0, 1))
        val prepared = PreparedQuestion("Почему она ушла?", listOf(PreparedFragment("f0", allowed.single(), blockText)))
        val at = blockText.indexOf("Я не вернусь")

        val verified = CitationVerifier.verify(prepared, listOf(RawCitation("f0", "Я не вернусь")), allowed)
        assertTrue(verified is VerifyResult.Verified)
        val citation = (verified as VerifyResult.Verified).citations.single()
        assertEquals("Я не вернусь", citation.text)
        assertEquals(range(0, 1, at, at + "Я не вернусь".length), citation.range)

        assertTrue(CitationVerifier.verify(prepared, listOf(RawCitation("f0", "Выдуманная цитата")), allowed) is VerifyResult.Invalid)
        assertTrue(CitationVerifier.verify(prepared, listOf(RawCitation("f9", "Я не вернусь")), allowed) is VerifyResult.Invalid)
        assertTrue(CitationVerifier.verify(prepared, emptyList(), allowed) is VerifyResult.Invalid)
        // Двойное вхождение одной фразы не привязывается однозначно.
        val repeated = PreparedQuestion("q", listOf(PreparedFragment("f0", full(0, 0), "слово. И снова слово.")))
        assertTrue(CitationVerifier.verify(repeated, listOf(RawCitation("f0", "слово")), listOf(full(0, 0))) is VerifyResult.Invalid)
        // Цитата вне текущей области не публикуется.
        assertTrue(CitationVerifier.verify(prepared, listOf(RawCitation("f0", "Я не вернусь")), listOf(range(0, 0, 0, 1))) is VerifyResult.Invalid)
        // Нормализация пробелов допускается с возвратом к локальному тексту.
        val spaces = PreparedQuestion("q", listOf(PreparedFragment("f0", full(0, 0), "Первая строка\n  с   пробелами. Вторая.")))
        val normalized = CitationVerifier.verify(spaces, listOf(RawCitation("f0", "строка с пробелами")), listOf(full(0, 0)))
        assertTrue(normalized is VerifyResult.Verified)
        assertEquals("строка\n  с   пробелами", (normalized as VerifyResult.Verified).citations.single().text)
    }

    @Test fun verifierAcceptsDistinctCitationsFromOneFragment() {
        val text = index.block(0, 1)!!
        val allowed = listOf(full(0, 1))
        val prepared = PreparedQuestion("Что случилось?", listOf(PreparedFragment("f0", allowed.single(), text)))
        val quotes = listOf("Я не вернусь", "Город и причал опустели")
        val citations = quotes.map { RawCitation("f0", it) }

        val result = CitationVerifier.verify(prepared, citations, allowed)

        assertEquals(VerifyResult.Verified(quotes.map { quote ->
            val start = text.indexOf(quote)
            VerifiedCitation("f0", range(0, 1, start, start + quote.length), quote)
        }), result)
        assertEquals(VerifyResult.Invalid, CitationVerifier.verify(
            prepared, listOf(citations.first(), RawCitation("f0", " Я  не вернусь ")), allowed,
        ))
        assertEquals(VerifyResult.Invalid, CitationVerifier.verify(
            prepared, citations, listOf(range(0, 1, 0, text.indexOf("Город"))),
        ))
        assertEquals(VerifyResult.Invalid, CitationVerifier.verify(
            prepared, citations + RawCitation("f0", "Она сказала") + RawCitation("f0", "причал"), allowed,
        ))
    }

    @Test fun selectionQuestionSendsBookPrefixWithoutRequiringCoverage() = runBlocking {
        val selection = range(0, 2, 0, 6)
        val before = range(0, 1, 0, 12)
        val scope = ReadingScope("book", "rev-1", ReadingCoverage.of(listOf(
            before, full(0, 2), full(1, 0),
        )), before.end, selection)
        var calls = 0
        val ask = AskBook(index, object : QuoteSelector {
            override suspend fun answer(question: String, fragments: List<PassageFragment>): QuoteSelection {
                calls++
                assertEquals(listOf(index.block(0, 2)!!.take(6), index.block(0, 0)!!, index.block(0, 1)!!.take(12)), fragments.map { it.text })
                return QuoteSelection.Answered("Ответ", listOf(RawCitation(fragments[1].id, fragments[1].text)))
            }
        })
        val request = checkNotNull(ask.prepareSelectionQuestion(scope, "Что это значит?"))
        assertEquals(0, calls)
        assertEquals(AnswerMode.Selection, request.prepared.mode)
        assertTrue(ask.send(request) { scope } is AskBook.Outcome.Answered)
        assertEquals(1, calls)
        assertNull(ask.prepareSelectionQuestion(scope.copy(selection = null), "Что это значит?"))
    }

    @Test fun askBookUsesSingleProviderCallAndRejectsStaleResponses() = runBlocking {
        val coverage = ReadingCoverage.of(listOf(full(0, 0), full(0, 1), full(0, 2)))
        val scope = ReadingScope("book", "rev-1", coverage, TextPosition(0, 3, 0))
        val calls = ArrayList<String>()
        var reply: QuoteSelection = QuoteSelection.Answered(
            "Город и причал опустели.",
            listOf(RawCitation("f0", "Город и причал опустели")),
        )
        val provider = object : QuoteSelector {
            override suspend fun answer(question: String, fragments: List<PassageFragment>): QuoteSelection {
                calls.add(question)
                assertEquals(fragments.indices.map { "f$it" }, fragments.map { it.id })
                return reply
            }
        }
        val ask = AskBook(index, provider)

        // Подготовка не обращается к сети.
        val request = ask.prepare(scope, "Где город?", includeSelection = false)
        assertNotNull(request)
        assertTrue(calls.isEmpty())
        // Подборка, показанная в предпросмотре, совпадает с отправляемой.
        assertEquals(request!!.prepared.fragments.map { it.text }, request.prepared.fragments.map { it.text })

        val outcome = ask.send(request) { scope }
        assertTrue(outcome is AskBook.Outcome.Answered)
        assertEquals(listOf("Где город?"), calls)
        val answered = outcome as AskBook.Outcome.Answered
        assertEquals("Город и причал опустели.", answered.answer)
        assertEquals("Город и причал опустели", answered.citations.single().text)

        // Устаревший снимок до передачи не вызывает провайдера.
        calls.clear()
        val jumped = scope.copy(boundary = TextPosition(1, 0, 0))
        assertEquals(AskBook.Outcome.Stale, ask.send(request) { jumped })
        assertTrue(calls.isEmpty())

        // Изменение границы во время запроса: ответ не публикуется.
        var current: ReadingScope? = scope
        val lateProvider = object : QuoteSelector {
            override suspend fun answer(question: String, fragments: List<PassageFragment>): QuoteSelection {
                calls.add(question)
                current = jumped
                return QuoteSelection.Answered(
                    "Город и причал опустели.",
                    listOf(RawCitation("f0", "Город и причал опустели")),
                )
            }
        }
        calls.clear()
        val late = AskBook(index, lateProvider).send(request) { current }
        assertEquals(AskBook.Outcome.Stale, late)
        assertEquals(1, calls.size)

        // not_enough не приводит к повторному запросу.
        calls.clear()
        reply = QuoteSelection.NotEnough
        assertEquals(AskBook.Outcome.NotEnough, ask.send(request) { scope })
        assertEquals(1, calls.size)

        // Несопоставимая цитата отклоняется.
        calls.clear()
        reply = QuoteSelection.Answered("Выдуманный ответ.", listOf(RawCitation("f0", "Выдумка")))
        assertEquals(AskBook.Outcome.Failed(QuoteError.InvalidSelection), ask.send(request) { scope })
        assertEquals(1, calls.size)

        // Пустой ответ модели не публикуется.
        calls.clear()
        reply = QuoteSelection.Answered("   ", listOf(RawCitation("f0", "Город и причал опустели")))
        assertEquals(AskBook.Outcome.Failed(QuoteError.InvalidAnswer), ask.send(request) { scope })
        assertEquals(1, calls.size)
    }

    @Test fun historyHidesExchangesAfterBoundaryOrWithInvalidSources() {
        val coverage = ReadingCoverage.of(listOf(full(0, 0), full(0, 1), full(1, 0)))
        val beforeJump = ReadingScope("b", "rev-1", coverage, TextPosition(0, 1, 0))
        val afterJump = beforeJump.copy(boundary = TextPosition(1, 0, 0))
        val earlyThrough = TextPosition(0, 1, 0)
        val lateThrough = TextPosition(1, 0, 0)
        assertTrue(ScopePolicy.exchangeVisible(beforeJump, earlyThrough, listOf(full(0, 0))))
        assertFalse(ScopePolicy.exchangeVisible(beforeJump, lateThrough, listOf(full(0, 0))))
        assertTrue(ScopePolicy.exchangeVisible(afterJump, lateThrough, listOf(full(0, 0))))
        // Источник, не покрытый текущей областью, скрывает обмен.
        assertFalse(ScopePolicy.exchangeVisible(afterJump, earlyThrough, listOf(full(1, 1))))
    }
}
