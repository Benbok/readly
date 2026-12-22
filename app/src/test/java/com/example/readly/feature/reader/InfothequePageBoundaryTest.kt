package com.example.readly.feature.reader

import com.example.readly.domain.bookchat.ReadingCoverage
import com.example.readly.domain.bookchat.ReadingScope
import com.example.readly.domain.bookchat.TextPosition
import com.example.readly.domain.bookchat.TextRange
import com.example.readly.domain.infotheque.InfothequeEntry
import com.example.readly.domain.infotheque.ManualTarget
import org.junit.Assert.*
import org.junit.Test

class InfothequePageBoundaryTest {
    private val start = TextPosition(0, 1, 0)
    private val selection = requireNotNull(TextRange.block(0, 2, 8, 12))
    private val later = requireNotNull(TextRange.block(0, 2, 14, 20))
    private val visible = listOf(requireNotNull(TextRange.block(0, 2, 0, 30)))

    private fun scope(boundary: TextPosition, selection: TextRange? = null) =
        ReadingScope("book", "revision", ReadingCoverage.Empty, boundary, selection)

    private fun entry(range: TextRange) = requireNotNull(InfothequeEntry.manual(
        scope(range.start, range), "Смотрительница маяка", listOf(range), ManualTarget.New("person", "Мира"), emptyList(),
    ))

    @Test fun showsSavedSelectionImmediatelyButNotLaterFactsOnTheSamePage() {
        val page = InfothequePageBoundary<String>()
        val saved = entry(selection)
        assertFalse(saved.visible(scope(page.boundary("50", start, visible))))
        page.confirm("50", selection)
        val now = scope(page.boundary("50", start, visible))
        assertTrue(saved.visible(now))
        assertFalse(entry(later).visible(now))
    }

    @Test fun movementClearsConfirmationEvenWhenReturningToTheSamePage() {
        val page = InfothequePageBoundary<String>()
        page.confirm("50", selection)
        page.movedTo("49")
        assertEquals(start, page.boundary("49", start, visible))
        page.movedTo("50")
        assertEquals(start, page.boundary("50", start, visible))
        assertTrue(entry(selection).visible(scope(page.boundary("51", later.end, emptyList()))))
    }

    @Test fun confirmationCannotOverrideAChangedOrUnverifiedViewport() {
        val page = InfothequePageBoundary<String>()
        page.confirm("50", selection)
        assertEquals(start, page.boundary("49", start, visible))
        assertEquals(start, page.boundary("50", start, emptyList()))
        page.clear()
        assertEquals(start, page.boundary("50", start, visible))
    }
}
