package com.example.readly.domain.pdf

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class PdfDocumentTextTest {
    @Test fun includesTextAfterBlankPagesAndAcrossBatchesInDocumentOrder() = runBlocking {
        val input = listOf("", "First fact", "  ", "Middle fact", "Last fact")
        val calls = mutableListOf<Int>()
        val document = collectPdfDocumentText(input.size, batchSize = 2) { start, count, _ ->
            calls += start
            input.subList(start, start + count)
        }
        assertEquals(listOf(0, 2, 4), calls)
        assertEquals(PdfDocumentText.Ready(5, listOf(
            PdfTextPage(2, "First fact"), PdfTextPage(4, "Middle fact"), PdfTextPage(5, "Last fact"),
        )), document)
    }

    @Test fun pagesWithoutExtractableTextDoNotEnableAssistant() = runBlocking {
        val document = collectPdfDocumentText(2, batchSize = 1) { _, _, _ -> listOf(" \n\u200B") }
        assertEquals(PdfDocumentText.NoText, document)
    }

    @Test fun doesNotPublishPartialTextOnOverflow() = runBlocking {
        val document = collectPdfDocumentText(2, batchSize = 1, maxChars = 4) { start, _, remaining ->
            if (start == 0) listOf("four") else {
                assertEquals(0, remaining)
                null
            }
        }
        assertEquals(PdfDocumentText.TooLarge, document)
    }
}
