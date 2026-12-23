package com.example.readly.domain.pdf

import java.io.IOException

internal const val PDF_DOCUMENT_TEXT_MAX_CHARS = 1_500_000

internal data class PdfTextPage(val number: Int, val text: String)

internal sealed interface PdfDocumentText {
    data class Ready(val pageCount: Int, val pages: List<PdfTextPage>) : PdfDocumentText
    data object NoText : PdfDocumentText
    data object TooLarge : PdfDocumentText
}

internal fun CharSequence.hasPdfText(): Boolean = any {
    !it.isWhitespace() && !it.isISOControl() && it.category != CharCategory.FORMAT
}

/** Null from the batch reader means full context exceeded the remaining budget, never a partial result. */
internal suspend fun collectPdfDocumentText(
    pageCount: Int,
    batchSize: Int,
    maxChars: Int = PDF_DOCUMENT_TEXT_MAX_CHARS,
    readBatch: suspend (start: Int, count: Int, remainingChars: Int) -> List<String>?,
): PdfDocumentText {
    val pages = ArrayList<PdfTextPage>()
    var remaining = maxChars
    for (start in 0 until pageCount step batchSize) {
        val count = minOf(batchSize, pageCount - start)
        val batch = readBatch(start, count, remaining) ?: return PdfDocumentText.TooLarge
        if (batch.size != count) throw IOException("Incomplete PDF text batch")
        batch.forEachIndexed { index, text ->
            if (text.hasPdfText()) {
                if (text.length > remaining) return PdfDocumentText.TooLarge
                remaining -= text.length
                pages.add(PdfTextPage(start + index + 1, text))
            }
        }
    }
    return if (pages.isEmpty()) PdfDocumentText.NoText else PdfDocumentText.Ready(pageCount, pages.toList())
}
