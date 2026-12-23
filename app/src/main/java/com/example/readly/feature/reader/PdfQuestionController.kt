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
import com.example.readly.data.ai.PdfFormatIssue
import com.example.readly.data.ai.QuoteReplyError
import com.example.readly.data.ai.pdfHttpRequest
import com.example.readly.data.library.BookRepository
import com.example.readly.data.library.PdfTextRepository
import com.example.readly.domain.pdf.PdfDocumentText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
        state = PdfQuestionState(sending = state.sending)
    }

    fun cancel() {
        request?.cancel()
    }

    fun send(role: String) {
        val snapshot = document as? PdfDocumentText.Ready ?: return
        val question = state.question.trim()
        if (question.isEmpty() || state.sending || request?.isCompleted == false) return
        state = PdfQuestionState(question = question, sending = true)
        request = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val key = try { withContext(Dispatchers.IO) { keys.read() } }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { state = PdfQuestionState(question, message = R.string.ai_storage_error); return@launch }
                if (key == null) {
                    state = PdfQuestionState(question, message = R.string.chat_key_missing)
                    return@launch
                }
                state = when (val reply = pdfHttpRequest { client.askPdf(key, question, snapshot, role, it) }) {
                    is BookQuoteResult.Found -> PdfQuestionState(question, answer = reply.answer)
                    BookQuoteResult.NotEnough -> PdfQuestionState(question, message = R.string.chat_no_context)
                    is BookQuoteResult.Failed -> PdfQuestionState(question, message = reply.pdfErrorMessage())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                state = PdfQuestionState(question, message = R.string.pdf_ai_no_reply)
            } finally {
                state = state.copy(sending = false)
            }
        }
    }

}

internal fun BookQuoteResult.Failed.pdfErrorMessage(brief: Boolean = false): Int = pdfFormatIssue?.messageRes() ?: when {
    error == QuoteReplyError.ContextTooLarge -> R.string.pdf_ask_too_large
    brief && error == QuoteReplyError.InvalidSelection -> R.string.pdf_brief_invalid_sources
    error == QuoteReplyError.InvalidSelection -> R.string.pdf_ask_invalid_sources
    error == QuoteReplyError.Truncated -> R.string.pdf_ai_truncated
    error == QuoteReplyError.EmptyContent -> R.string.pdf_ai_empty
    error == QuoteReplyError.RequestRejected -> R.string.pdf_ai_request_rejected
    error == QuoteReplyError.ProviderUnavailable -> R.string.pdf_ai_provider_unavailable
    error == QuoteReplyError.GenerationInterrupted -> R.string.pdf_ai_interrupted
    error == QuoteReplyError.ContentFiltered -> R.string.pdf_ai_filtered
    error == QuoteReplyError.Timeout -> R.string.pdf_ai_timeout
    error != null -> R.string.pdf_ai_invalid_reply
    status == DeepSeekCheck.Rejected -> R.string.ai_rejected
    status == DeepSeekCheck.NoBalance -> R.string.ai_balance
    status == DeepSeekCheck.RateLimited -> R.string.ai_rate_limit
    status == DeepSeekCheck.Network -> R.string.ai_network
    else -> R.string.pdf_ai_no_reply
}

private fun PdfFormatIssue.messageRes(): Int = when (this) {
    PdfFormatIssue.Envelope -> R.string.pdf_ai_format_envelope
    PdfFormatIssue.FinishReason -> R.string.pdf_ai_format_finish
    PdfFormatIssue.JsonContent -> R.string.pdf_ai_format_content
    PdfFormatIssue.Status -> R.string.pdf_ai_format_status
    PdfFormatIssue.Sections -> R.string.pdf_ai_format_sections
    PdfFormatIssue.Section -> R.string.pdf_ai_format_section
    PdfFormatIssue.PointList -> R.string.pdf_ai_format_point_list
    PdfFormatIssue.Point -> R.string.pdf_ai_format_point
    PdfFormatIssue.Limitations -> R.string.pdf_ai_format_limitations
    PdfFormatIssue.ResponseBytes -> R.string.pdf_ai_format_response_size
    PdfFormatIssue.Answer -> R.string.pdf_ai_format_answer
    PdfFormatIssue.LocalSettings -> R.string.pdf_ai_format_settings
}
