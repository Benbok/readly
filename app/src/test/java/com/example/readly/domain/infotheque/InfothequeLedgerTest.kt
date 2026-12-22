package com.example.readly.domain.infotheque

import com.example.readly.domain.bookchat.*
import org.junit.Assert.*
import org.junit.Test

class InfothequeLedgerTest {
    private fun p(offset: Int) = TextPosition(1, 0, offset)
    private val scope = ReadingScope("book", "rev", ReadingCoverage.Empty, p(5), TextRange(p(5), p(9)))
    private val sources = listOf(TextRange(p(1), p(2)), TextRange(p(3), p(4)))
    private fun entry(role: String = "старший мастер", kind: String = "person", alias: Boolean = false) =
        InfothequeEntry.automatic(scope, CardCandidate.parse(mapOf("kind" to kind, "name" to "Мара",
            "identity" to role, "section" to if (alias) "aliases" else "profile", "key" to "роль",
            "text" to "Работала", "status" to "fact", "refs" to listOf(2, 1)) +
            (if (alias) mapOf("alias" to "Эхо") else emptyMap()), 2)!!, sources)

    @Test fun positionalFilteringBeforeSearchAndChoice() {
        val first = entry()
        assertEquals(p(9), first.through)
        assertEquals(sources.reversed(), first.sources)
        val future = entry(alias = true).copy(through = p(10))
        val rows = listOf(first, future, first.copy(bookId = "x"), first.copy(revision = "y"),
            first.copy(sources = listOf(TextRange(p(4), p(11)))))
        val now = scope.copy(selection = null, boundary = p(9))
        assertTrue(cards(rows, null).isEmpty())
        assertTrue(cards(rows, now.copy(boundary = p(8))).isEmpty())
        assertEquals(listOf(first), cards(rows, now, "работ").single().entries)
        assertTrue(cards(rows, now, "ЭХО").isEmpty())
        assertEquals(2, cards(rows, now.copy(boundary = p(10)), "эхо").single().entries.size)
        assertNull(InfothequeEntry.manual(scope, "ответ", sources, ManualTarget.Existing(future.id), rows))
        val saved = InfothequeEntry.manual(scope, "ответ", sources, ManualTarget.Existing(first.id), rows)!!
        assertEquals(sources, saved.sources)
        assertEquals(2, cards(rows + saved, now).single().entries.size)
    }

    @Test fun laterSourceDelaysVisibilityAndAliasDoesNotLeak() {
        val late = TextRange(p(10), p(11))
        val manual = InfothequeEntry.manual(scope, "ответ", listOf(late), ManualTarget.New("person", "Мара"), emptyList())!!
        assertEquals(p(11), manual.through)
        assertFalse(manual.visible(scope))
        val alias = entry(alias = true)
        assertEquals(Change.Append, classifyEntry(listOf(alias), alias.copy(alias = "Тень")))
        assertEquals(Change.Append, classifyEntry(listOf(entry()), entry().copy(status = "suspicion")))
        assertTrue(cards(listOf(alias), scope, kind = "place").isEmpty())
    }

    @Test fun unicodeFoldingMatchesExpandedLigaturesWithoutConflatingDotlessI() {
        val old = entry().copy(name = "Oﬃce")
        assertEquals(Change.Duplicate, classifyEntry(listOf(old), entry().copy(name = "OFFICE")))
        assertEquals(Change.Create, classifyEntry(listOf(old), entry().copy(name = "Offıce")))
    }

    @Test fun ambiguousShortRolesNeverBridgeNamesakes() {
        val two = listOf(entry(), entry("старший мастер порта"))
        assertEquals(1, cards(two, scope).size)
        assertEquals(3, cards(two + entry("старший мастер депо"), scope).size)
        assertEquals(2, cards(listOf(entry(), entry("врач")), scope).size)
        val bay = entry("тихая бухта на краю рифа", "place")
        assertEquals(1, cards(listOf(bay, entry("тихая бухта для яхт на краю рифа", "place")), scope).size)
        assertEquals(2, cards(listOf(bay, entry("тихая бухта на юге", "place")), scope).size)
    }

    @Test fun laterRoleExtendsTheSameCardWithoutRevealingItBeforeItsPosition() {
        val first = entry("старший ученик академии")
        val later = entry("старший ученик академии, позже хранитель").copy(through = p(10))
        val before = scope.copy(selection = null, boundary = p(9))
        val after = before.copy(boundary = p(10))
        val rows = listOf(first, later)
        assertEquals(listOf(first), cards(rows, before).single().entries)
        assertTrue(cards(rows, before, "хранитель").isEmpty())
        assertEquals(rows, cards(rows, after, "хранитель").single().entries)

        val namesake = entry("старший ученик академии, позже лекарь")
        assertEquals(3, cards(rows + namesake, after).size)
        assertEquals(2, cards(listOf(first, entry("старший ученик академии, другой человек")), after).size)
    }

    @Test fun strictDuplicatesIgnoreOrderAndProseButNotKeyOrAnchor() {
        val old = entry()
        fun classify(row: InfothequeEntry) = classifyEntry(listOf(old), row)
        assertEquals(Change.Duplicate, classify(entry().copy(text = "Иначе", sources = sources, key = " РОЛЬ ")))
        assertEquals(Change.Append, classify(entry().copy(key = "иное")))
        assertEquals(Change.Append, classify(entry().copy(sources = sources.take(1))))
        assertEquals(Change.Create, classifyEntry(listOf(old.copy(through = p(10))), entry()))
    }
}
