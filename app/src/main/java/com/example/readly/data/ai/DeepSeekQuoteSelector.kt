package com.example.readly.data.ai

import com.example.readly.domain.bookchat.AnswerMode
import com.example.readly.domain.bookchat.PassageFragment
import com.example.readly.domain.bookchat.QuoteError
import com.example.readly.domain.bookchat.QuoteSelection
import com.example.readly.domain.bookchat.QuoteSelector
import com.example.readly.domain.bookchat.RawCitation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Адаптер DeepSeek к узкому порту [QuoteSelector].
 * Заголовки, HTTP, DTO и ключ остаются здесь; у адаптера нет доступа к индексу, истории и позиции.
 */
internal class DeepSeekQuoteSelector(
    private val key: String,
    private val client: DeepSeekClient = DeepSeekClient(),
) : QuoteSelector {
    override suspend fun answer(question: String, fragments: List<PassageFragment>): QuoteSelection =
        answer(question, fragments, AnswerMode.General)

    override suspend fun answer(question: String, fragments: List<PassageFragment>, mode: AnswerMode): QuoteSelection =
        answer(question, fragments, mode, autoSave = false)

    override suspend fun answer(
        question: String, fragments: List<PassageFragment>, mode: AnswerMode, autoSave: Boolean,
    ): QuoteSelection =
        withContext(Dispatchers.IO) {
            val result = client.ask(key, question, fragments.map { it.text }, mode, autoSave)
            when (result) {
                is BookQuoteResult.Found -> {
                    val citations = result.citations.map { citation ->
                        val fragment = fragments.getOrNull(citation.index)
                            ?: return@withContext QuoteSelection.Failed(QuoteError.InvalidSelection)
                        RawCitation(fragment.id, citation.quote)
                    }
                    QuoteSelection.Answered(result.answer, citations, result.card)
                }
                BookQuoteResult.NotEnough -> QuoteSelection.NotEnough
                is BookQuoteResult.Failed -> QuoteSelection.Failed(result.toQuoteError())
            }
        }

    private fun BookQuoteResult.Failed.toQuoteError(): QuoteError = when (error) {
        QuoteReplyError.EmptyContent -> QuoteError.EmptyReply
        QuoteReplyError.Truncated -> QuoteError.TruncatedReply
        QuoteReplyError.InvalidAnswer -> QuoteError.InvalidAnswer
        QuoteReplyError.ContextTooLarge -> QuoteError.ContextTooLarge
        QuoteReplyError.InvalidJson, QuoteReplyError.InvalidSelection, QuoteReplyError.UnsupportedStatus -> QuoteError.InvalidReply
        QuoteReplyError.RequestRejected, QuoteReplyError.ProviderUnavailable,
        QuoteReplyError.GenerationInterrupted, QuoteReplyError.ContentFiltered -> QuoteError.Unavailable
        QuoteReplyError.Timeout -> QuoteError.Network
        null -> when (status) {
            DeepSeekCheck.Rejected -> QuoteError.Rejected
            DeepSeekCheck.NoBalance -> QuoteError.NoBalance
            DeepSeekCheck.RateLimited -> QuoteError.RateLimited
            DeepSeekCheck.Network -> QuoteError.Network
            else -> QuoteError.Unavailable
        }
    }
}
