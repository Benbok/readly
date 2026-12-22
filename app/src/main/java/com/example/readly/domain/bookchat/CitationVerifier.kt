package com.example.readly.domain.bookchat

data class RawCitation(val fragmentId: String, val quote: String)

/** Проверенная цитата: локальный текст и привязка к каноническому диапазону книги. */
data class VerifiedCitation(val fragmentId: String, val range: TextRange, val text: String)

sealed interface VerifyResult {
    data class Verified(val citations: List<VerifiedCitation>) : VerifyResult
    data object Invalid : VerifyResult
}

/**
 * Переводит выбор модели в проверенный локальный диапазон.
 * Принимает только непрерывные уникальные цитаты из переданных фрагментов,
 * принадлежащие текущей допустимой области.
 */
object CitationVerifier {
    internal const val MAX_CITATIONS = 3

    fun verify(
        prepared: PreparedQuestion,
        citations: List<RawCitation>,
        allowedNow: List<TextRange>,
    ): VerifyResult {
        if (citations.size !in 1..MAX_CITATIONS) return VerifyResult.Invalid
        val used = HashSet<TextRange>()
        val result = ArrayList<VerifiedCitation>(citations.size)
        for (citation in citations) {
            val fragment = prepared.fragment(citation.fragmentId) ?: return VerifyResult.Invalid
            val candidate = normalizedForMatch(citation.quote)
            if (candidate.isEmpty()) return VerifyResult.Invalid
            val normalizedFragment = normalizeText(fragment.text)
            val first = normalizedFragment.text.indexOf(candidate)
            if (first < 0) return VerifyResult.Invalid
            val second = normalizedFragment.text.indexOf(candidate, first + 1)
            if (second >= 0) return VerifyResult.Invalid
            val local = normalizedFragment.canonicalRange(first, first + candidate.length)
                ?: return VerifyResult.Invalid
            val startOffset = fragment.range.start.offset + local.first
            val endOffset = fragment.range.start.offset + local.last + 1
            if (endOffset > fragment.range.end.offset) return VerifyResult.Invalid
            val range = TextRange(
                TextPosition(fragment.range.resource, fragment.range.block, startOffset),
                TextPosition(fragment.range.resource, fragment.range.block, endOffset),
            )
            if (allowedNow.none { it.contains(range) } || !used.add(range)) return VerifyResult.Invalid
            val localText = fragment.text.substring(local.first, local.last + 1)
            result.add(VerifiedCitation(fragment.id, range, localText))
        }
        return VerifyResult.Verified(result)
    }
}
