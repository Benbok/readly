package com.example.readly.domain.bookchat

import com.example.readly.domain.infotheque.CardCandidate

/**
 * Сценарий «вопрос → подготовленная подборка → один внешний запрос → проверенный ответ».
 * Каждый вопрос самостоятелен: предыдущий ответ не используется как контекст.
 * Правила области, подбора и проверки цитат не зависят от Android, Readium и сети.
 */
class AskBook(private val index: PassageIndex, private val provider: QuoteSelector) {
    data class Request(
        val question: String,
        val prepared: PreparedQuestion,
        val scope: ReadingScope,
        val allowed: List<TextRange>,
    )

    sealed interface Outcome {
        /** Текст ответа модели и проверенные локальные опоры для внутренней проверки области. */
        data class Answered(
            val answer: String, val citations: List<VerifiedCitation>, val card: CardCandidate? = null,
        ) : Outcome {
            /** Full list in citation order; card.refs indexes this list starting at one. */
            val ranges = citations.map { it.range }
            val cardRanges = card?.refs.orEmpty().map { ranges[it - 1] }
        }
        data object NotEnough : Outcome
        data class Failed(val error: QuoteError) : Outcome
        data object Stale : Outcome
        data object NoSources : Outcome
    }

    /** Локальная подготовка: сетевых вызовов не делает. */
    fun prepare(scope: ReadingScope, question: String, includeSelection: Boolean): Request? {
        if (index.revision != scope.revision) return null
        val selection = scope.selection?.takeIf { includeSelection }
        val allowed = ScopePolicy.allowed(scope.copy(selection = selection))
        if (allowed.isEmpty()) return null
        val bounded = question.trim().take(PreparedQuestion.MAX_QUESTION_CHARS)
        val matches = PassageSearch(index).find(allowed, bounded)
        val prepared = ContextAssembler(index).assemble(allowed, bounded, selection, matches) ?: return null
        return Request(prepared.question, prepared, scope, allowed)
    }

    /** Первый фрагмент — предмет вопроса; остальные — текст книги строго до границы, по порядку. */
    fun prepareSelectionQuestion(scope: ReadingScope, question: String): Request? {
        if (index.revision != scope.revision) return null
        val selection = scope.selection?.takeUnless { it.isEmpty } ?: return null
        val bounded = question.trim().take(PreparedQuestion.MAX_QUESTION_CHARS)
        if (bounded.isEmpty()) return null
        val read = index.blocks().mapNotNull { block ->
            TextRange.block(block.resource, block.block, 0, block.text.length)?.before(scope.boundary)
        }.sortedBy { it.start }.toList()
        if (selection.length.toLong() + read.sumOf { it.length.toLong() } > MAX_SELECTION_CONTEXT_CHARS) throw SelectionContextTooLarge()
        val fragments = ArrayList<PreparedFragment>()
        fun append(range: TextRange): Boolean {
            val block = index.block(range.resource, range.block) ?: return false
            if (range.start.offset < 0 || range.end.offset > block.length) return false
            val text = block.substring(range.start.offset, range.end.offset)
            if (text.isNotBlank()) fragments.add(PreparedFragment("f${fragments.size}", range, text))
            return true
        }
        if (!append(selection) || fragments.isEmpty()) return null
        for (range in read) if (!append(range)) return null
        val prepared = PreparedQuestion(bounded, fragments.toList(), AnswerMode.Selection)
        return Request(bounded, prepared, scope, ReadingCoverage.merge(read + selection))
    }

    class SelectionContextTooLarge : IllegalArgumentException()

    /**
     * Отправляет уже показанную (или только что скрыто подготовленную) подборку.
     * [stillCurrent] возвращает актуальную область либо null, если операция устарела.
     */
    suspend fun send(request: Request, stillCurrent: () -> ReadingScope?): Outcome =
        send(request, autoSave = false, stillCurrent = stillCurrent)

    suspend fun send(request: Request, autoSave: Boolean, stillCurrent: () -> ReadingScope?): Outcome {
        val before = stillCurrent() ?: return Outcome.Stale
        if (!sameSnapshot(request.scope, before)) return Outcome.Stale
        val withCard = autoSave && request.prepared.mode == AnswerMode.Selection
        val selection = provider.answer(
            request.question,
            request.prepared.fragments.map { PassageFragment(it.id, it.text) },
            request.prepared.mode,
            withCard,
        )
        val after = stillCurrent() ?: return Outcome.Stale
        if (!sameSnapshot(request.scope, after)) return Outcome.Stale
        return when (selection) {
            is QuoteSelection.Answered -> {
                val answer = selection.answer.trim()
                if (answer.isEmpty() || answer.length > MAX_ANSWER_CHARS) {
                    return Outcome.Failed(QuoteError.InvalidAnswer)
                }
                val allowedNow = request.allowed
                when (val verified = CitationVerifier.verify(request.prepared, selection.citations, allowedNow)) {
                    is VerifyResult.Verified -> {
                        val card = selection.card?.takeIf { candidate ->
                            withCard && candidate.refs.all { it in 1..verified.citations.size }
                        }
                        Outcome.Answered(answer, verified.citations, card)
                    }
                    VerifyResult.Invalid -> Outcome.Failed(QuoteError.InvalidSelection)
                }
            }
            QuoteSelection.NotEnough -> Outcome.NotEnough
            is QuoteSelection.Failed -> Outcome.Failed(selection.error)
        }
    }

    companion object {
        const val MAX_ANSWER_CHARS = 6_000
        internal const val MAX_SELECTION_CONTEXT_CHARS = 1_500_000
        fun sameSnapshot(first: ReadingScope, second: ReadingScope): Boolean =
            first.bookId == second.bookId && first.revision == second.revision &&
                first.boundary == second.boundary && first.selection == second.selection &&
                first.coverage == second.coverage
    }
}
