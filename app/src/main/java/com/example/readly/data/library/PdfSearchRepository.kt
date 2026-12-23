package com.example.readly.data.library

import android.content.Context
import com.example.readly.domain.pdf.PdfSearchHit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.IOException

internal const val PDF_SEARCH_RESULT_LIMIT = 500

internal data class PdfSearchProgress(
    val checked: Int = 0,
    val hits: List<PdfSearchHit> = emptyList(),
    val hasText: Boolean = false,
    val partial: Boolean = false,
)

/** No index or file writes. Every batch yields so the reader can cancel obsolete work. */
internal class PdfSearchRepository(context: Context, private val books: BookRepository) {
    private val app = context.applicationContext
    val available: Boolean get() = supportsPdfTextSearch()

    fun search(id: String, query: String): Flow<PdfSearchProgress> = flow {
        val pages = books.pdfPageCount(id)
        val file = books.originalFile(id)
        if (!available || pages <= 0 || file == null) throw IOException("Cannot search PDF")
        var progress = PdfSearchProgress()
        while (progress.checked < pages) {
            val count = minOf(PDF_SEARCH_BATCH, pages - progress.checked)
            val batch = searchPdfBatch(app, file, progress.checked, count, query)
            val seen = progress.hits + batch.hits
            progress = PdfSearchProgress(
                checked = progress.checked + count,
                hits = seen.take(PDF_SEARCH_RESULT_LIMIT),
                hasText = progress.hasText || batch.hasText,
                partial = progress.partial || batch.partial || seen.size > PDF_SEARCH_RESULT_LIMIT,
            )
            val stop = progress.hits.size == PDF_SEARCH_RESULT_LIMIT && progress.checked < pages
            emit(if (stop) progress.copy(partial = true) else progress)
            if (stop) break
        }
    }.flowOn(Dispatchers.IO)
}
