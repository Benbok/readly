package com.example.readly.domain.infotheque

import com.example.readly.domain.bookchat.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class InfothequeSelectionTest {
    @Test fun oneRequestSamePrefixVerifiedRefsAndLateResult() = runBlocking {
        val prefix = "Мира открыла порт. Мира нашла ключ. "
        val selected = "Мира"
        val index = object : PassageIndex {
            override val revision = "r"
            override fun block(resource: Int, block: Int) = prefix + selected + " уехала."
            override fun blocks() = sequenceOf(IndexedTextBlock(0, 0, block(0, 0)))
        }
        val range = TextRange.block(0, 0, prefix.length, prefix.length + selected.length)!!
        val scope = ReadingScope("fixture", "r", ReadingCoverage.Empty, range.start, range)
        val card = requireNotNull(CardCandidate.parse(mapOf("kind" to "person", "name" to selected,
            "identity" to "дежурная порта", "section" to "events", "key" to "ключ",
            "text" to "Нашла ключ.", "status" to "fact", "refs" to listOf(2)), 2))
        val flags = mutableListOf<Boolean>()
        var second = "Мира нашла ключ"
        val provider = object : QuoteSelector {
            override suspend fun answer(question: String, fragments: List<PassageFragment>) = error("Unexpected call")
            override suspend fun answer(question: String, fragments: List<PassageFragment>, mode: AnswerMode,
                                        autoSave: Boolean): QuoteSelection {
                flags += autoSave
                assertEquals(AnswerMode.Selection, mode)
                assertEquals(listOf(selected, prefix), fragments.map { it.text })
                return QuoteSelection.Answered("Ответ", listOf(RawCitation("f1", "Мира открыла порт"),
                    RawCitation("f1", second)), card)
            }
        }
        val ask = AskBook(index, provider)
        val request = ask.prepareSelectionQuestion(scope, "Что произошло?")!!
        assertTrue(flags.isEmpty())
        assertNull((ask.send(request) { scope } as AskBook.Outcome.Answered).card)
        val found = ask.send(request, true) { scope } as AskBook.Outcome.Answered
        assertSame(card, found.card)
        assertEquals(prefix.indexOf(second), found.cardRanges.single().start.offset)
        assertEquals(listOf(found.ranges[1]), found.cardRanges)
        assertEquals(AskBook.Outcome.Stale, ask.send(request, true) { if (flags.size == 2) scope else null })
        second = "уехала"
        assertEquals(AskBook.Outcome.Failed(QuoteError.InvalidSelection), ask.send(request, true) { scope })
        assertEquals(listOf(false, true, true, true), flags)
    }
}
