package com.example.readly.domain.bookchat

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Раздельные метрики: качество локального поиска (попала ли опора в top-4)
 * и качество выбора цитаты (принимает ли проверка верную цитату и отклоняет неверную)
 * на фиксированной подборке, независимо от поиска.
 */
class BookChatQualSearchQualityTest {
    @Test
    fun disabledSelectionDoesNotEnterPreviewAndModeReachesProvider() = runBlocking {
        val base = scope(TextPosition(2, 0, 0)).copy(selection = full(2, 0))
        var calls = 0
        var sent = emptyList<PassageFragment>()
        val ask = AskBook(index, object : QuoteSelector {
            override suspend fun answer(question: String, fragments: List<PassageFragment>): QuoteSelection =
                error("The prepared mode must be passed")

            override suspend fun answer(question: String, fragments: List<PassageFragment>, mode: AnswerMode): QuoteSelection {
                assertEquals(AnswerMode.Profile, mode)
                calls++
                sent = fragments
                return QuoteSelection.NotEnough
            }
        })
        val preview = ask.prepare(base, "Кто такая Наташа?", false)!!
        assertEquals(0, calls)
        assertTrue(preview.prepared.fragments.none { it.range.resource == 2 })
        assertEquals(full(2, 0), ask.prepare(base, "Кто такая Наташа?", true)!!.prepared.fragments.first().range)
        assertEquals(AskBook.Outcome.NotEnough, ask.send(preview) { base })
        assertEquals(1, calls)
        assertEquals(preview.prepared.fragments.map { PassageFragment(it.id, it.text) }, sent)
    }

    @Test
    fun profileIncludesAdjacentDescriptionOnlyAcrossContinuousCoverage() {
        val texts = listOf("В каюту вошла Марина.", "Она работала врачом экспедиции.")
        val fixture = object : PassageIndex {
            override val revision = "adjacent"
            override fun block(resource: Int, block: Int) = texts.getOrNull(block).takeIf { resource == 0 }
            override fun blocks() = texts.asSequence().mapIndexed { i, text -> IndexedTextBlock(0, i, text) }
        }
        val first = TextRange.block(0, 0, 0, texts[0].length)!!
        val next = TextRange.block(0, 1, 0, texts[1].length)!!
        val ask = AskBook(fixture, object : QuoteSelector {
            override suspend fun answer(question: String, fragments: List<PassageFragment>): QuoteSelection =
                error("Preparation must not call the provider")
        })
        fun ranges(coverage: List<TextRange>, limit: TextPosition) = ask.prepare(
            ReadingScope("adjacent", fixture.revision, ReadingCoverage.of(coverage), limit), "Кто такая Марина?", false,
        )!!.prepared.fragments.map { it.range }
        assertEquals(listOf(first, next), ranges(listOf(first, next), next.end))
        assertEquals(listOf(first), ranges(listOf(first, next), next.start))
        val prefix = TextRange.block(0, 1, 0, "Она работала врачом".length)!!
        assertEquals(listOf(first, prefix), ranges(listOf(first, next), prefix.end))
        val gap = TextRange.block(0, 0, 0, first.length - 1)!!
        assertEquals(listOf(gap), ranges(listOf(gap, next), next.end))
    }

    @Test
    fun preparationPrioritizesProfileFactsWithoutLosingPrecisionOrRecency() {
        val role = "Марина — врач экспедиции."
        val goal = "Марина ищет брата."
        val actions = listOf("подошла к окну", "поправила штору", "открыла дверь", "поставила чашку",
            "села в кресло", "закрыла окно", "подняла сумку", "выключила лампу").map { "Марина $it." }
        for (insertion in listOf(0, 4)) {
            val texts = actions.toMutableList().apply { addAll(insertion, listOf(role, goal)) }
            val fixture = object : PassageIndex {
                override val revision = "profile"
                override fun block(resource: Int, block: Int) = texts.getOrNull(block).takeIf { resource == 0 }
                override fun blocks() = texts.asSequence().mapIndexed { i, text -> IndexedTextBlock(0, i, text) }
            }
            val ranges = texts.mapIndexed { i, text -> TextRange(TextPosition(0, i, 0), TextPosition(0, i, text.length)) }
            val scope = ReadingScope("profile", fixture.revision, ReadingCoverage.of(ranges), ranges.last().end)
            val ask = AskBook(fixture, object : QuoteSelector {
                override suspend fun answer(question: String, fragments: List<PassageFragment>): QuoteSelection =
                    error("Preparation must not call the provider")
            })
            fun prepare(question: String) = ask.prepare(scope, question, false)?.prepared?.fragments.orEmpty().map { it.text }
            assertEquals(goal, prepare("Кого ищет Марина?").firstOrNull())
            assertEquals(actions.last(), prepare("Что Марина сделала последним?").firstOrNull())
            for (question in listOf("Кто такая Марина?", "Расскажи о Марине")) {
                val selected = prepare(question)
                assertTrue("$question ($insertion): $selected", selected.containsAll(listOf(role, goal)))
            }
        }
    }

    @Test
    fun recognitionEvidenceSurvivesDistractorsButNotReadingGaps() {
        checkRecognitionScene("В приезжем никто не признал прежнего соседа.")
    }

    @Test
    fun pronounRecognitionClauseLinksToHeroFromSameQuestion() {
        checkRecognitionScene(
            "В приезжем никто не признал прежнего соседа.",
            "Узнали ли они его?",
            selfContainedWho = false,
        )
    }

    @Test
    fun pronounRecognitionClauseLinksToHeroDespiteExtraWord() {
        checkRecognitionScene(
            "В приезжем никто не признал прежнего соседа.",
            "Узнали ли они его тогда?",
            selfContainedWho = false,
        )
    }

    @Test
    fun recognitionEvidenceBeyondThreeBlocksIsFound() {
        checkRecognitionScene("В приезжем никто не признал прежнего соседа.", gap = 4)
    }

    @Test
    fun pronounRecognitionBeyondThreeBlocksIsFound() {
        checkRecognitionScene(
            "В приезжем никто не признал прежнего соседа.",
            "Узнали ли они его?",
            gap = 4,
            selfContainedWho = false,
        )
    }

    @Test
    fun closerRecognitionOfAnotherHeroDoesNotStealEvidence() {
        val cause = "Горожане уступали Левону дорогу из-за знака посланника."
        val other = "Киру узнали сразу."
        val recognition = "В приезжем никто не признал прежнего соседа."
        val picked = preparePicked(
            listOf(cause, other, "Зазвонил колокол.", "Ставни гремели.", recognition),
        )
        val question = "Почему горожане уступали Левону дорогу? Узнали ли они его?"
        assertTrue(cause in picked(question))
        assertTrue(recognition in picked(question))
        assertTrue(other !in picked(question))
    }

    @Test
    fun retellingOrdersSelectedFragmentsByBookOrder() {
        val entry = "Тамир въехал в город на рассвете."
        val bow = "Тамир кивнул горожанам и прошёл дальше."
        val later = "Вечером Тамир во дворце говорил с князем."
        val picked = preparePicked(
            listOf(
                entry,
                "Стражник у ворот поднял голову.",
                "Горожане расступались и кланялись.",
                bow,
                "На площади торговали рыбой.",
                later,
            ),
        )
        val question = "Перескажи подробно, как Тамир въехал в город."
        assertEquals(listOf(entry, bow, later), picked(question))
    }

    @Test
    fun femininePronounRecognitionClauseLinksToHeroine() {
        checkRecognitionScene(
            "В приезжей никто не признал прежней соседки.",
            "Узнали ли они её?",
            hero = "Марья",
            heroDative = "Марье",
            selfContainedWho = false,
        )
    }

    @Test
    fun immediateRecognitionOfTheSameHeroHasItsOwnEvidence() {
        checkRecognitionScene("Его сразу узнали и окликнули по имени.")
    }

    @Test
    fun pronounIsNotGuessedWhenTwoHeroesArePossible() {
        val cause = "Горожане уступали Левону и Тамиру дорогу из-за знака посланника."
        val recognition = "В приезжем никто не признал прежнего соседа."
        val picked = preparePicked(
            listOf(cause, "Зазвонил колокол.", "Ставни гремели.", recognition, "Киру узнали сразу."),
        )
        val question = "Почему горожане уступали Левону и Тамиру дорогу? Узнали ли они его?"
        assertTrue(cause in picked(question))
        assertTrue(recognition !in picked(question))
    }

    @Test
    fun recognitionOfNewsIsNotPersonRecognition() {
        val cause = "Горожане уступали Левону дорогу из-за знака посланника."
        val recognition = "В приезжем никто не признал прежнего соседа."
        val picked = preparePicked(
            listOf(cause, "Зазвонил колокол.", "Ставни гремели.", recognition, "Киру узнали сразу."),
        )
        val question = "Почему горожане уступали Левону дорогу? Узнали ли они новость?"
        assertTrue(cause in picked(question))
        assertTrue(recognition !in picked(question))
    }

    private fun preparePicked(texts: List<String>): (String) -> List<String> {
        val fixture = object : PassageIndex {
            override val revision = "recognition"
            override fun block(resource: Int, block: Int) = texts.getOrNull(block).takeIf { resource == 0 }
            override fun blocks() = texts.asSequence().mapIndexed { i, text -> IndexedTextBlock(0, i, text) }
        }
        val ranges = texts.mapIndexed { i, text -> TextRange.block(0, i, 0, text.length)!! }
        val scope = ReadingScope("fixture", fixture.revision, ReadingCoverage.of(ranges), ranges.last().end)
        val ask = AskBook(fixture, object : QuoteSelector {
            override suspend fun answer(question: String, fragments: List<PassageFragment>): QuoteSelection =
                error("Preparation must not call the provider")
        })
        return { question ->
            ask.prepare(scope, question, false)?.prepared?.fragments.orEmpty().map { it.text }
        }
    }

    private fun checkRecognitionScene(
        recognition: String,
        who: String = "Узнали ли они Левона?",
        hero: String = "Левон",
        heroDative: String = "Левону",
        selfContainedWho: Boolean = true,
        gap: Int = 2,
    ) {
        val cause = "Горожане уступали $heroDative дорогу из-за знака посланника."
        val other = "Киру узнали сразу."
        val distractors = listOf("Зазвонил колокол.", "Ставни гремели.", "Дождь моросил.", "Петух замолчал.")
        require(gap in 1..distractors.size)
        val recognitionIndex = gap + 1
        val texts = listOf(cause) + distractors.take(gap) + recognition +
            (1..9).map { "$hero пересчитал монеты: $it." } +
            listOf("Стемнело.", "Ветер стих.", "Фонари погасли.", other)
        val fixture = object : PassageIndex {
            override val revision = "recognition"
            override fun block(resource: Int, block: Int) = texts.getOrNull(block).takeIf { resource == 0 }
            override fun blocks() = texts.asSequence().mapIndexed { i, text -> IndexedTextBlock(0, i, text) }
        }
        val ranges = texts.mapIndexed { i, text -> TextRange.block(0, i, 0, text.length)!! }
        val scope = ReadingScope("fixture", fixture.revision, ReadingCoverage.of(ranges), ranges.last().end)
        val ask = AskBook(fixture, object : QuoteSelector {
            override suspend fun answer(question: String, fragments: List<PassageFragment>): QuoteSelection =
                error("Preparation must not call the provider")
        })
        val why = "Почему горожане уступали $heroDative дорогу?"
        fun picked(question: String, active: ReadingScope = scope) =
            ask.prepare(active, question, false)?.prepared?.fragments.orEmpty().map { it.text }
        assertTrue(cause in picked(why))
        if (selfContainedWho) assertTrue(recognition in picked(who))
        for (question in listOf("$why $who", "$who $why")) {
            val request = ask.prepare(scope, question, false)!!
            assertTrue(ranges[recognitionIndex] in request.allowed)
            assertTrue(PassageSearch(fixture).find(request.allowed, question).any { it.range == ranges[recognitionIndex] })
            assertTrue(picked(question).containsAll(listOf(cause, recognition)))
            assertTrue(other !in picked(question))
            assertTrue(picked(question).none { it.startsWith("$hero пересчитал") })
            assertTrue(recognition !in picked(question, scope.copy(boundary = ranges[recognitionIndex].start)))
            val prefixEnd = ranges[recognitionIndex].start.copy(offset = 4)
            val partial = ask.prepare(scope.copy(boundary = prefixEnd), question, false)!!
            assertTrue(partial.allowed.any { it.block == recognitionIndex && it.end == prefixEnd })
            assertTrue(partial.prepared.fragments.none { it.range.block == recognitionIndex })
            val gap = scope.copy(coverage = ReadingCoverage.of(ranges - ranges[recognitionIndex - 1]))
            assertTrue(recognition !in picked(question, gap))
            val selected = scope.copy(
                boundary = ranges[0].end,
                selection = ranges[recognitionIndex],
            )
            assertTrue(recognition !in picked(question, selected))
            val withSelection = ask.prepare(selected, question, true)!!
            assertEquals(listOf(ranges[0], ranges[recognitionIndex]), withSelection.allowed)
            assertEquals(ranges[recognitionIndex], withSelection.prepared.fragments.first().range)
            assertTrue(withSelection.prepared.fragments.all { it.range.block in setOf(0, recognitionIndex) })
        }
    }

    private val corpus = mapOf(
        0 to listOf(
            "Князь Андрей въехал в имение на рассвете и попросил подать лошадей.",
            "Наташа писала письма брату каждую неделю, но ответа всё не было.",
            "Старый дуб стоял у дороги, и путники отдыхали в его тени.",
        ),
        1 to listOf(
            "Пьер говорил о поездке в Петербург и обещал вернуться к осени.",
            "В имении ждали гостей: накрывали стол и зажигали свечи в зале.",
            "Княжна Марья пела в саду, и её голос разносился над рекой.",
        ),
        2 to listOf(
            "Спустя годы Наташа вернулась в имение и узнала старый дуб у дороги.",
            "Письма брату так и остались без ответа, но она не переставала писать.",
        ),
    )
    private val index = object : PassageIndex {
        override val revision = "corpus-1"
        override fun block(resource: Int, block: Int): String? = corpus[resource]?.getOrNull(block)
        override fun blocks(): Sequence<IndexedTextBlock> = sequence {
            corpus.forEach { (resource, texts) ->
                texts.forEachIndexed { block, text -> yield(IndexedTextBlock(resource, block, text)) }
            }
        }
    }

    private fun full(resource: Int, block: Int) = TextRange(
        TextPosition(resource, block, 0),
        TextPosition(resource, block, index.block(resource, block)!!.length),
    )

    private fun scope(limit: TextPosition): ReadingScope {
        val all = corpus.flatMap { (resource, texts) -> texts.indices.map { full(resource, it) } }
        return ReadingScope("corpus", index.revision, ReadingCoverage.of(all), limit)
    }

    @Test
    fun searchHitAtFourIsMeasuredWithoutModel() {
        val cases = listOf(
            Triple("Где въехал князь Андрей?", 0 to 0, TextPosition(2, 0, 0)),
            Triple("Куда поехал Пьер?", 1 to 0, TextPosition(2, 0, 0)),
            Triple("Кто пел в саду?", 1 to 2, TextPosition(2, 0, 0)),
            // Словоформа: «письма» ищется по основе «письм» в другом падеже.
            Triple("О чём были письма?", 0 to 1, TextPosition(2, 0, 0)),
            // ё/е: «её» в вопросе и в тексте.
            Triple("Чей голос разносился над рекой?", 1 to 2, TextPosition(2, 0, 0)),
            // Отсылка в раннюю главу после чтения поздней.
            Triple("Что случилось в имении на рассвете?", 0 to 0, TextPosition(2, 0, 0)),
        )
        var hits = 0
        val details = ArrayList<String>()
        for ((question, expected, limit) in cases) {
            val active = scope(limit)
            val allowed = ScopePolicy.allowed(active)
            val matches = PassageSearch(index).find(allowed, question)
            val prepared = ContextAssembler(index).assemble(allowed, question, null, matches)
            val blocks = prepared?.fragments?.take(4)?.map { it.range.resource to it.range.block }.orEmpty()
            val hit = expected in blocks
            if (hit) hits++
            details.add("$question -> $blocks (expected $expected)")
        }
        assertEquals("Поиск должен попадать в top-4 на эталонном корпусе: $details", cases.size, hits)
        // Вопрос о будущем не находит опору в непрочитанной главе.
        val early = scope(TextPosition(1, 0, 0))
        val futurePrepared = ContextAssembler(index).assemble(
            ScopePolicy.allowed(early), "Что было спустя годы?", null,
            PassageSearch(index).find(ScopePolicy.allowed(early), "Что было спустя годы?"),
        )
        assertTrue("Будущая глава не участвует в поиске", futurePrepared?.fragments?.all { it.range.resource != 2 } ?: true)
    }

    @Test
    fun citationSelectionQualityIsMeasuredOnFixedFragments() {
        val prepared = PreparedQuestion(
            "Кто пел в саду?",
            listOf(
                PreparedFragment("f0", full(1, 2), index.block(1, 2)!!),
                PreparedFragment("f1", full(0, 0), index.block(0, 0)!!),
            ),
        )
        val allowed = listOf(full(1, 2), full(0, 0))
        val selections = listOf(
            // Верная дословная цитата — принимается с точной привязкой.
            Triple("f0", "Княжна Марья пела в саду", true),
            // Правильная цитата с нормализованными пробелами — принимается.
            Triple("f0", "  Княжна   Марья пела в саду  ", true),
            // Пересказ вместо цитаты (слова не подряд) — отклоняется.
            Triple("f0", "Княжна пела в саду", false),
            // Чужой идентификатор — отклоняется.
            Triple("f9", "Княжна Марья пела в саду", false),
            // Цитата относится к другому фрагменту — отклоняется.
            Triple("f0", "Князь Андрей въехал в имение", false),
        )
        var correct = 0
        for ((id, quote, expectValid) in selections) {
            val verified = CitationVerifier.verify(prepared, listOf(RawCitation(id, quote)), allowed)
            val valid = verified is VerifyResult.Verified
            assertEquals("selection $id '$quote'", expectValid, valid)
            if (expectValid) {
                val citation = (verified as VerifyResult.Verified).citations.single()
                assertEquals("Княжна Марья пела в саду", citation.text)
                assertEquals(1, citation.range.resource)
                assertEquals(2, citation.range.block)
                correct++
            }
        }
        assertEquals("Все уместные цитаты приняты", 2, correct)
    }

    @Test
    fun citationRejectsAmbiguousRepeatedPhraseAndStaleScope() = runBlocking {
        val block = "Она сказала «Я не вернусь». Потом повторила: «Я не вернусь»."
        val range = TextRange(TextPosition(0, 0, 0), TextPosition(0, 0, block.length))
        val prepared = PreparedQuestion("Что сказала героиня?", listOf(PreparedFragment("f0", range, block)))
        val ambiguous = CitationVerifier.verify(prepared, listOf(RawCitation("f0", "Я не вернусь")), listOf(range))
        assertTrue("Повторяющаяся фраза не привязывается однозначно", ambiguous is VerifyResult.Invalid)
        // Граница сдвинулась назад — цитата вне актуальной области не публикуется.
        val staleAllowed = listOf(TextRange(TextPosition(0, 0, 0), TextPosition(0, 0, 5)))
        val stale = CitationVerifier.verify(prepared, listOf(RawCitation("f0", "Она сказала")), staleAllowed)
        assertTrue("Цитата за пределами текущей области не публикуется", stale is VerifyResult.Invalid)
    }
}
