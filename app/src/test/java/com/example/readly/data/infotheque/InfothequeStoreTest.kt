package com.example.readly.data.infotheque

import com.example.readly.domain.bookchat.*
import com.example.readly.domain.infotheque.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class InfothequeStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val file get() = File(tmp.root, "ledger")
    private var alive = true
    private fun store() = InfothequeStore(file, "book") { alive }
    private val selection = TextRange.block(1, 0, 4, 9)!!
    private val scope = ReadingScope("book", "r", ReadingCoverage.Empty, selection.start, selection)
    private val refs = listOf(TextRange.block(0, 0, 1, 3)!!, selection)
    private fun card(key: String) = CardCandidate.parse(mapOf("kind" to "person", "name" to "Мара",
        "identity" to "мастер", "section" to "events", "key" to key, "text" to "Работала",
        "status" to "fact", "refs" to listOf(1)), 2)!!

    @Test fun autosavesForFreshBookAndAfterUpgradeFromDisabledSetting() = runBlocking {
        val store = store()
        val first = store.saveAuto(store.begin(scope), card("0"), refs) { true }
        assertEquals(Change.Create, first.change)
        val journal = decodeJournal(file.readBytes(), "book")
        file.writeBytes(journal.copy(consent = false).encode("book"))
        val reopened = store()
        assertEquals(Change.Append, reopened.saveAuto(reopened.begin(scope), card("1"), refs) { true }.change)
        val entries = store().cards(scope).single().entries
        assertEquals(2, entries.size)
        assertEquals(first.entryId, entries.first().id)
    }

    @Test fun concurrentInstancesUndoAndClear() = runBlocking {
        val store = store()
        val ticket = store().begin(scope)
        val first = store.saveAuto(ticket, card("0"), refs) { true }
        assertEquals(Change.Create, first.change)
        assertNull(store().saveAuto(ticket, card("0"), refs) { true }.entryId)
        val second = store.saveAuto(ticket, card("1"), refs) { true }
        assertEquals(Change.Append, second.change)
        store.remove(second.entryId!!)
        assertEquals(first.entryId, store().cards(scope).single().id)
        (1..53).map { async(Dispatchers.Default) { store().saveAuto(ticket, card("$it"), refs) { true } } }.awaitAll()
        assertEquals(54, store().cards(scope).single().entries.size)
        assertTrue(store.cards(scope.copy(revision = "new")).isEmpty())
        val beforeClear = store.begin(scope)
        store.clear()
        assertEquals(Change.Stale, store.saveAuto(beforeClear, card("56"), refs) { true }.change)
        assertTrue(store().cards(scope).isEmpty())
    }

    @Test fun manualSaveAndRepeatTap() = runBlocking {
        val store = store()
        val ticket = store.begin(scope)
        val target = ManualTarget.New("place", "Бухта")
        val saved = store.saveManual(ticket, "ответ", refs, target) { true }
        assertEquals(Change.Create, saved.change)
        assertEquals(Change.Duplicate, store().saveManual(ticket, "ответ", refs, target) { true }.change)
        val entry = store.cards(scope).single().entries.single()
        assertEquals(Origin.Manual, entry.origin)
        assertEquals(refs, entry.sources)
        assertEquals(selection.end, entry.through)
        assertEquals(Change.Append, store.saveManual(ticket, "ещё", refs, ManualTarget.Existing(entry.id)) { true }.change)
    }

    @Test fun recheckAfterStagingAndRejectDeletedBook() = runBlocking {
        val store = store()
        store.clear()
        val bytes = file.readBytes()
        val ticket = store.begin(scope)
        val stage = File("${file.path}.new")
        assertEquals(Change.Stale, store.saveAuto(ticket, card("1"), refs) { !stage.exists() }.change)
        assertArrayEquals(bytes, file.readBytes())
        assertFalse(stage.exists())
        alive = false
        assertTrue(file.delete())
        assertEquals(Change.Stale, store.saveAuto(ticket, card("1"), refs) { true }.change)
        assertFalse(file.exists())
    }

    @Test fun corruptionNeverBecomesEmptyJournal() = runBlocking {
        val store = store()
        store.clear()
        val broken = file.readBytes().also { it[it.lastIndex] = (it.last() + 1).toByte() }
        file.writeBytes(broken)
        for (action in listOf<suspend () -> Unit>({ store.cards(scope) }, { store.clear() })) {
            assertTrue(runCatching { action() }.exceptionOrNull() is IOException)
            assertArrayEquals(broken, file.readBytes())
        }
    }
}
