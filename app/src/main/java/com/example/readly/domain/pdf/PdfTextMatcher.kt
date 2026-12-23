package com.example.readly.domain.pdf

import java.text.Normalizer
import java.util.Locale

internal const val PDF_QUERY_LIMIT = 120
internal const val PDF_MAX_SEARCH_TERMS = 8
private const val PAGE_TEXT_LIMIT = 64 * 1024

internal data class NormalizedPdfRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

internal data class PdfPageMatch(
    val snippet: String?,
    val hasText: Boolean,
    val partial: Boolean,
    val matchCount: Int = if (snippet != null) 1 else 0,
    val terms: List<String> = emptyList(),
)

internal data class PdfSearchHit(
    val page: Int,
    val snippet: String,
    val matchCount: Int = 1,
    val terms: List<String> = emptyList(),
)

/** One result per page. Fold after normalization so snippet offsets match the displayed text. */
internal class PdfTextMatcher(query: String) {
    private val normalizedQuery = compactPdfText(query.take(PDF_QUERY_LIMIT))
    private val needle = fold(normalizedQuery)
    val isEmpty: Boolean get() = needle.isEmpty()

    fun scan(blocks: Sequence<String>): PdfPageMatch {
        val raw = StringBuilder()
        var partial = false
        for (block in blocks) {
            if (raw.isNotEmpty()) raw.append('\n')
            val remaining = PAGE_TEXT_LIMIT - raw.length
            if (block.length > remaining) {
                if (remaining > 0) raw.append(block, 0, remaining)
                partial = true
                break
            }
            raw.append(block)
        }
        val text = compactPdfText(raw)
        if (text.isEmpty()) return PdfPageMatch(null, hasText = false, partial = partial, matchCount = 0)
        if (isEmpty) return PdfPageMatch(null, hasText = true, partial = partial, matchCount = 0)

        var searchText = text
        var folded = fold(searchText)
        var firstStart = folded.indexOf(needle)
        if (firstStart < 0 && hasLineBreakHyphen(raw)) {
            val dehyphenated = compactPdfText(raw, joinLineBreakHyphens = true)
            val dehyphenatedFolded = fold(dehyphenated)
            val retryStart = dehyphenatedFolded.indexOf(needle)
            if (retryStart >= 0) {
                searchText = dehyphenated
                folded = dehyphenatedFolded
                firstStart = retryStart
            }
        }
        if (firstStart < 0) return PdfPageMatch(null, hasText = true, partial = partial, matchCount = 0)

        var count = 0
        var pos = firstStart
        val terms = LinkedHashSet<String>()
        while (pos >= 0) {
            count++
            if (terms.size < PDF_MAX_SEARCH_TERMS) {
                val rawMatch = searchText.substring(pos, pos + needle.length)
                if (rawMatch.isNotEmpty()) terms.add(rawMatch)
            }
            pos = folded.indexOf(needle, pos + needle.length)
        }
        val left = (firstStart - 48).coerceAtLeast(0)
        val right = (firstStart + needle.length + 64).coerceAtMost(searchText.length)
        val snippet = (if (left > 0) "…" else "") +
            searchText.substring(left, right) +
            (if (right < searchText.length || partial) "…" else "")
        return PdfPageMatch(
            snippet = snippet,
            hasText = true,
            partial = partial,
            matchCount = count,
            terms = terms.toList(),
        )
    }

    /** Returns character ranges inside [snippet] that match this query (for UI highlighting). */
    fun snippetMatchRanges(snippet: String): List<IntRange> {
        if (isEmpty || snippet.isEmpty()) return emptyList()
        val folded = fold(snippet)
        val ranges = ArrayList<IntRange>()
        var pos = folded.indexOf(needle)
        while (pos >= 0) {
            ranges.add(pos until (pos + needle.length))
            pos = folded.indexOf(needle, pos + needle.length)
        }
        return ranges
    }

    private fun hasLineBreakHyphen(raw: CharSequence): Boolean {
        for (i in 0 until raw.length - 1) {
            if (isHyphen(raw[i])) {
                var j = i + 1
                var sawNewline = false
                while (j < raw.length && (raw[j].isWhitespace() || isInvisible(raw[j]))) {
                    if (raw[j] == '\n' || raw[j] == '\r') sawNewline = true
                    j++
                }
                if (sawNewline && j < raw.length && raw[j].isLetter()) return true
            }
        }
        return false
    }

    private fun fold(text: String): String = buildString(text.length) {
        val lower = text.lowercase(Locale.ROOT)
        for (char in lower) append(if (char == 'ё') 'е' else char)
    }
}

private fun isHyphen(c: Char): Boolean = c == '-' || c == '\u2010' || c == '\u2011'

private fun isInvisible(c: Char): Boolean =
    c == '\u00ad' || c == '\u200b' || c == '\u200c' || c == '\u200d' || c == '\ufeff' || c == '\u0000'

internal fun compactPdfText(text: CharSequence, joinLineBreakHyphens: Boolean = false): String = buildString {
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFKC)
        var whitespace = false
        var i = 0
        while (i < normalized.length) {
            val char = normalized[i]
            when {
                isInvisible(char) -> Unit
                joinLineBreakHyphens && isHyphen(char) -> {
                    var j = i + 1
                    var sawNewline = false
                    while (j < normalized.length && (normalized[j].isWhitespace() || isInvisible(normalized[j]))) {
                        if (normalized[j] == '\n' || normalized[j] == '\r') sawNewline = true
                        j++
                    }
                    if (sawNewline && j < normalized.length && normalized[j].isLetter() && isNotEmpty() && last().isLetter()) {
                        whitespace = false
                        i = j
                        continue
                    }
                    if (whitespace) append(' ')
                    append(char)
                    whitespace = false
                }
                char.isWhitespace() || Character.isSpaceChar(char) -> whitespace = isNotEmpty()
                else -> {
                    if (whitespace) append(' ')
                    append(char)
                    whitespace = false
                }
            }
            i++
        }
}
