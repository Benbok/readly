package com.example.readly.feature.reader

import org.junit.Assert.assertEquals
import org.junit.Test

class WordReadingTest {
    @Test
    fun durationUsesSpeedAndAddsPausesAfterPunctuation() {
        assertEquals(200L, wordDelayMillis("слово", 300))
        assertEquals(100L, wordDelayMillis("слово", 600))
        assertEquals(320L, wordDelayMillis("слово,", 300))
        assertEquals(440L, wordDelayMillis("слово.»", 300))
        assertEquals(440L, wordDelayMillis("слово?", 300))
        assertEquals(200L, wordDelayMillis("3.14", 300))
    }
}
