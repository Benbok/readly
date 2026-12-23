package com.example.readly.data.library

import android.content.Context
import com.example.readly.domain.pdf.PdfDocumentText
import com.example.readly.domain.pdf.collectPdfDocumentText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

internal class PdfTextRepository(context: Context, private val books: BookRepository) {
    private val app = context.applicationContext

    suspend fun read(id: String): PdfDocumentText = withContext(Dispatchers.IO) {
        val pages = books.pdfPageCount(id)
        val file = books.originalFile(id)
        if (!supportsPdfTextSearch() || pages <= 0 || file == null) throw IOException("Cannot extract PDF text")
        collectPdfDocumentText(pages, PDF_SEARCH_BATCH) { start, count, remaining ->
            extractPdfTextBatch(app, file, start, count, remaining)
        }
    }
}
