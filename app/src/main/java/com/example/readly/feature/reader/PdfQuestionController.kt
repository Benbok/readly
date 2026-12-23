package com.example.readly.feature.reader

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.readly.R
import com.example.readly.data.ai.BookQuoteResult
import com.example.readly.data.ai.DeepSeekCheck
import com.example.readly.data.ai.DeepSeekClient
import com.example.readly.data.ai.DeepSeekKeyStore
import com.example.readly.data.ai.QuoteReplyError
import com.example.readly.data.library.BookRepository
import com.example.readly.data.library.PdfTextRepository
import com.example.readly.domain.pdf.PdfDocumentText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

internal data class PdfQuestionState(
    val question: String = "",
    val answer: String? = null,
    val message: Int? = null,
    val sending: Boolean = false,
)

/** Its scope is one immutable PDF, independent of reader progress and EPUB selection. */
internal class PdfQuestionController(context: Context, books: BookRepository, private val scope: CoroutineScope) {
    private val keys = DeepSeekKeyStore(context)
    private val text = PdfTextRepository(context, books)
    private val client = DeepSeekClient()
    private var documentId: String? = null
    private var extraction: Job? = null
    private var request: Job? = null

    var document by mutableStateOf<PdfDocumentText?>(null)
        private set
    var state by mutableStateOf(PdfQuestionState())
        private set

    fun load(id: String) {
        if (documentId == id) return
        documentId = id
        close()
        extraction?.cancel()
        document = null
        extraction = scope.launch {
            document = try {
                text.read(id)
            } catch (_: IOException) {
                null
            }
        }
    }

    fun edit(question: String) {
        if (!state.sending) state = PdfQuestionState(question = question.take(1_000))
    }

    fun close() {
        request?.cancel()
        state = PdfQuestionState()
    }

    fun cancel() {
        request?.cancel()
        state = PdfQuestionState(question = state.question)
    }

    fun send(role: String) {
        val snapshot = document as? PdfDocumentText.Ready ?: return
        val question = state.question.trim()
        if (question.isEmpty() || state.sending) return
        state = PdfQuestionState(question = question, sending = true)
        request = scope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    val key = keys.read() ?: return@withContext PdfQuestionState(question, message = R.string.chat_key_missing)
                    ensureActive()
                    when (val reply = client.askPdf(key, question, snapshot, role)) {
                        is BookQuoteResult.Found -> PdfQuestionState(question, answer = reply.answer)
                        BookQuoteResult.NotEnough -> PdfQuestionState(question, message = R.string.chat_no_context)
                        is BookQuoteResult.Failed -> PdfQuestionState(question, message = reply.pdfErrorMessage())
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                PdfQuestionState(question, message = R.string.ai_storage_error)
            }
            state = result
        }
    }

}

internal fun BookQuoteResult.Failed.pdfErrorMessage(brief: Boolean = false): Int = when {
    error == QuoteReplyError.ContextTooLarge -> R.string.pdf_ask_too_large
    brief && error == QuoteReplyError.InvalidSelection -> R.string.pdf_brief_invalid_sources
    status == DeepSeekCheck.Rejected -> R.string.ai_rejected
    status == DeepSeekCheck.NoBalance -> R.string.ai_balance
    status == DeepSeekCheck.RateLimited -> R.string.ai_rate_limit
    status == DeepSeekCheck.Network -> R.string.ai_network
    else -> R.string.chat_request_error
}
