package com.example.readly.domain.pdf

import org.junit.Assert.*
import org.junit.Test

class PdfTextSearchTest {
    @Test fun matchesCyrillicAcrossLinesWithoutLosingOriginalSpelling() {
        val matcher = PdfTextMatcher("елка\u00A0белая")
        val page = matcher.scan(sequenceOf("Начало. Ёлка", "\n  белая стоит здесь."))
        assertEquals("Начало. Ёлка белая стоит здесь.", page.snippet)
        assertEquals(listOf("Ёлка белая"), page.terms)
        assertEquals(1, page.matchCount)
        assertTrue(page.hasText)
        assertFalse(page.partial)
        val ranges = matcher.snippetMatchRanges(page.snippet!!)
        assertEquals(listOf(8 until 18), ranges)
        assertEquals("Ёлка белая", page.snippet.substring(ranges.single().first, ranges.single().last + 1))
    }

    @Test fun distinguishesMissingTextFromNoMatch() {
        val matcher = PdfTextMatcher("chapter")
        assertFalse(matcher.scan(sequenceOf(" \u00a0 ")).hasText)
        assertTrue(matcher.scan(sequenceOf("other page")).hasText)
        assertNull(matcher.scan(sequenceOf("other page")).snippet)
    }

    @Test fun reportsWhenPageBudgetIsExceeded() {
        val page = PdfTextMatcher("target").scan(sequenceOf("x".repeat(200_000), "target"))
        assertTrue(page.partial)
        assertNull(page.snippet)
    }

    @Test fun normalizesCompatibilityLigaturesAndSoftHyphens() {
        assertNotNull(PdfTextMatcher("offline").scan(sequenceOf("o\uFB04ine")).snippet)
        assertNotNull(PdfTextMatcher("слово").scan(sequenceOf("сло\u00adво")).snippet)
        assertNotNull(PdfTextMatcher("текст").scan(sequenceOf("те\u200Bк\uFEFFст")).snippet)
    }

    @Test fun matchesHyphenatedLineBreaksAndCountsVariants() {
        val wrapped = PdfTextMatcher("программирование").scan(sequenceOf("Основы: програм-\nмирование в Kotlin"))
        assertEquals(1, wrapped.matchCount)
        assertTrue(wrapped.snippet!!.contains("программирование"))

        val multi = PdfTextMatcher("елка").scan(sequenceOf("Ёлка в лесу, елка у дома, ЕЛКА на площади."))
        assertEquals(3, multi.matchCount)
        assertEquals(listOf("Ёлка", "елка", "ЕЛКА"), multi.terms)
    }
}
