package com.example.readly.feature.reader

import com.example.readly.data.infotheque.InfothequeStore
import com.example.readly.domain.bookchat.*
import com.example.readly.domain.infotheque.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InfothequeViewModelTest {
    @get:Rule val tmp = TemporaryFolder()
    private val position = ReadingScope("book", "rev", ReadingCoverage.Empty, TextPosition(0, 0, 9))
    private fun store() = InfothequeStore(tmp.root.resolve("journal"), "book") { true }

    @Test fun visibleSearchKeepsQueryWhenReturningFromDetails() = runBlocking {
        val journal = store()
        val refs = listOf(TextRange.block(0, 0, 1, 4)!!)
        for (name in listOf("Мара", "Кира")) journal.saveManual(journal.begin(position), "Дозор $name", refs,
            ManualTarget.New("person", name)) { true }
        val vm = InfothequeViewModel()
        vm.load(journal) { position }
        vm.search("дозор м")
        val card = vm.ui.results.single()
        vm.select(card.id)
        vm.select(null)
        assertEquals("дозор м", vm.ui.query)
        assertEquals(2, vm.ui.cards.size)
        assertEquals(card, vm.ui.results.single())
    }

    @Test fun selectionIsNotAPageAnchorAndReadFailureDoesNotLookEmpty() = runBlocking {
        val journal = store()
        val selection = TextRange.block(0, 0, 5, 9)!!
        journal.saveManual(journal.begin(position), "Набережная", listOf(selection),
            ManualTarget.New("place", "Бухта")) { true }
        val vm = InfothequeViewModel()
        vm.load(journal) { position.copy(boundary = selection.start, selection = selection) }
        assertTrue(vm.ui.cards.isEmpty())
        vm.load(journal) { position }
        assertEquals("Бухта", vm.ui.cards.single().name)
        tmp.root.resolve("journal").writeText("broken")
        vm.load(journal) { position }
        assertEquals(InfoStatus.Error, vm.ui.status)
        assertTrue(vm.ui.results.isEmpty())
    }

    @Test fun movingDropsDetailAndRejectsLateScope() = runBlocking {
        val journal = store()
        journal.saveManual(journal.begin(position), "Ответ", listOf(TextRange.block(0, 0, 1, 4)!!),
            ManualTarget.New("person", "Мара")) { true }
        val vm = InfothequeViewModel()
        vm.load(journal) { position }
        vm.select(vm.ui.cards.single().id)
        assertNotNull(vm.ui.detail)
        val wait = CompletableDeferred<ReadingScope?>()
        val late = launch(start = CoroutineStart.UNDISPATCHED) { vm.load(journal) { wait.await() } }
        assertNull(vm.ui.detail)
        vm.invalidate()
        wait.complete(position)
        late.join()
        assertTrue(vm.ui.cards.isEmpty())
        vm.load(journal) { position.copy(boundary = TextPosition(0, 0, 8)) }
        assertTrue(vm.ui.cards.isEmpty())
        vm.load(journal) { null }
        assertEquals(InfoStatus.Unavailable, vm.ui.status)
    }
}
