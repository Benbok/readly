package com.example.readly.domain.bookchat

import com.example.readly.domain.infotheque.CardCandidate

enum class QuoteError {
    Rejected,
    NoBalance,
    RateLimited,
    Network,
    EmptyReply,
    TruncatedReply,
    InvalidReply,
    InvalidSelection,
    InvalidAnswer,
    ContextTooLarge,
    Unavailable,
}

data class PassageFragment(val id: String, val text: String)

enum class AnswerMode { General, Profile, Selection }

sealed interface QuoteSelection {
    /** Ответ модели по переданным отрывкам и её цитаты-опоры (непроверенные). */
    data class Answered(
        val answer: String, val citations: List<RawCitation>, val card: CardCandidate? = null,
    ) : QuoteSelection
    data object NotEnough : QuoteSelection
    data class Failed(val error: QuoteError) : QuoteSelection
}

/** Узкий порт провайдера: вопрос и пронумерованные фрагменты на входе, ответ и непроверенные опоры на выходе. */
interface QuoteSelector {
    suspend fun answer(question: String, fragments: List<PassageFragment>): QuoteSelection

    suspend fun answer(question: String, fragments: List<PassageFragment>, mode: AnswerMode): QuoteSelection =
        answer(question, fragments)

    suspend fun answer(
        question: String, fragments: List<PassageFragment>, mode: AnswerMode, autoSave: Boolean,
    ): QuoteSelection = answer(question, fragments, mode)
}
