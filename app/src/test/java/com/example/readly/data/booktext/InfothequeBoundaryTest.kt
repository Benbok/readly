package com.example.readly.data.booktext

import com.example.readly.domain.bookchat.TextPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InfothequeBoundaryTest {
    private val block = IndexedBlock(1, 0, "#a", "ch.xhtml", "Маяк   маяк.", null)
    private val index = BookTextIndex("book", "rev", listOf(block))
    private val order = listOf("intro.xhtml", "ch.xhtml")

    @Test fun ambiguousBlocksAndStaleOffsetsFailClosed() {
        val repeated = BookTextIndex("book", "rev", listOf(block, block.copy(block = 1)))
        assertNull(resolveInfothequeWord(repeated, order, "ch.xhtml", "#a", 7, "маяк.", "Маяк   ", ""))
        assertNull(resolveInfothequeWord(index, order, "ch.xhtml", "#a", 2, "маяк.", "", ""))
        assertNull(resolveInfothequeWord(index, order, "ch.xhtml", "#a", 7, "маяк.", "нет", ""))
    }

    @Test fun wordEndsAtVerifiedOffsetNotFirstOccurrence() {
        assertEquals(TextPosition(1, 0, 12), resolveInfothequeWord(
            index, order, "ch.xhtml#x", "#a", 7, "маяк.", "Маяк   ", "",
        ))
    }
}
