package com.example.readly.domain.bookchat

/** Каноническая позиция: ресурс (порядковый номер в spine), блок и UTF-16 смещение в тексте блока. */
data class TextPosition(val resource: Int, val block: Int, val offset: Int) : Comparable<TextPosition> {
    override fun compareTo(other: TextPosition): Int =
        compareValuesBy(this, other, TextPosition::resource, TextPosition::block, TextPosition::offset)
}

/** Полуоткрытый диапазон [start, end) внутри одного блока. */
data class TextRange(val start: TextPosition, val end: TextPosition) {
    init {
        require(start.resource == end.resource && start.block == end.block) { "Диапазон выходит за пределы блока" }
        require(start.offset <= end.offset) { "Начало диапазона позже конца" }
    }

    val resource: Int get() = start.resource
    val block: Int get() = start.block
    val isEmpty: Boolean get() = start.offset == end.offset
    val length: Int get() = end.offset - start.offset

    fun contains(other: TextRange): Boolean = start <= other.start && other.end <= end

    fun overlaps(other: TextRange): Boolean =
        resource == other.resource && block == other.block &&
            start.offset < other.end.offset && other.start.offset < end.offset

    fun union(other: TextRange): TextRange = TextRange(minOf(start, other.start), maxOf(end, other.end))

    /** Часть диапазона, лежащая строго перед [limit]. */
    fun before(limit: TextPosition): TextRange? {
        if (limit <= start) return null
        if (limit >= end) return this
        if (limit.resource != resource || limit.block != block) {
            // limit лежит в более позднем блоке, но раньше end быть не может из-за сравнения выше
            return this
        }
        val clipped = TextPosition(resource, block, limit.offset)
        return if (clipped <= start) null else TextRange(start, clipped)
    }

    fun intersect(other: TextRange): TextRange? {
        if (resource != other.resource || block != other.block) return null
        val from = maxOf(start, other.start)
        val to = minOf(end, other.end)
        return if (from < to) TextRange(from, to) else null
    }

    companion object {
        fun block(resource: Int, block: Int, start: Int, end: Int): TextRange? =
            if (start < end) TextRange(TextPosition(resource, block, start), TextPosition(resource, block, end)) else null
    }
}

/** Объединённые, отсортированные, непересекающиеся диапазоны подтверждённого просмотра. */
data class ReadingCoverage(val ranges: List<TextRange> = emptyList()) {
    val isEmpty: Boolean get() = ranges.isEmpty()

    fun add(range: TextRange): ReadingCoverage = of(ranges + range)

    fun addAll(more: Iterable<TextRange>): ReadingCoverage = of(ranges + more)

    /** Диапазоны строго до [limit], обрезанные по границе. */
    fun before(limit: TextPosition): List<TextRange> =
        merge(ranges.mapNotNull { it.before(limit) })

    fun contains(range: TextRange): Boolean = ranges.any { it.contains(range) }

    companion object {
        val Empty = ReadingCoverage()

        fun of(input: Iterable<TextRange>): ReadingCoverage = ReadingCoverage(merge(input))

        fun merge(input: Iterable<TextRange>): List<TextRange> {
            val sorted = input.filter { !it.isEmpty }
                .sortedWith(compareBy({ it.start.resource }, { it.start.block }, { it.start.offset }))
            val result = ArrayList<TextRange>(sorted.size)
            for (range in sorted) {
                val last = result.lastOrNull()
                if (last != null && last.resource == range.resource && last.block == range.block &&
                    range.start.offset <= last.end.offset
                ) {
                    result[result.size - 1] = last.union(range)
                } else {
                    result.add(range)
                }
            }
            return result
        }
    }
}

/**
 * Неизменяемый снимок области чтения на момент вопроса.
 * [selection] — подтверждённое видимое выделение, включённое только для этого вопроса.
 */
data class ReadingScope(
    val bookId: String,
    val revision: String,
    val coverage: ReadingCoverage,
    val boundary: TextPosition,
    val selection: TextRange? = null,
) {
    /** Граница запроса для видимости истории: максимум позиции чтения и конца выделения. */
    val effectiveBoundary: TextPosition
        get() = selection?.end?.takeIf { it > boundary } ?: boundary

    companion object {
        fun allowed(scope: ReadingScope): List<TextRange> {
            val base = scope.coverage.before(scope.boundary)
            val extra = listOfNotNull(scope.selection?.takeIf { !it.isEmpty })
            return ReadingCoverage.merge(base + extra)
        }
    }
}

object ScopePolicy {
    fun allowed(scope: ReadingScope): List<TextRange> = ReadingScope.allowed(scope)

    /** Обмен истории виден, только если его граница и все источники остаются допустимыми. */
    fun exchangeVisible(scope: ReadingScope, through: TextPosition, sources: List<TextRange>): Boolean {
        if (through > scope.effectiveBoundary) return false
        val allowed = allowed(scope)
        return sources.isNotEmpty() && sources.all { range -> allowed.any { it.contains(range) } }
    }
}

/** Нормализация текста для поиска и сопоставления с обратной привязкой к исходным смещениям. */
internal class NormalizedText(val text: String, val origins: IntArray) {
    fun canonicalRange(startNorm: Int, endNorm: Int): IntRange? {
        if (text.isEmpty() || startNorm < 0 || endNorm > text.length || startNorm >= endNorm) return null
        return origins[startNorm]..origins[endNorm - 1]
    }

    override fun equals(other: Any?): Boolean = other is NormalizedText && text == other.text && origins.contentEquals(other.origins)
    override fun hashCode(): Int = 31 * text.hashCode() + origins.contentHashCode()
}

internal fun normalizeText(source: CharSequence): NormalizedText {
    val chars = StringBuilder(source.length)
    val origins = ArrayList<Int>(source.length)
    var pendingSpace = -1
    for (i in source.indices) {
        val c = source[i]
        if (c == '\u200B' || c == '\uFEFF' || c == '\u00AD') continue
        if (Character.isWhitespace(c) || Character.isSpaceChar(c)) {
            if (pendingSpace < 0 && chars.isNotEmpty()) pendingSpace = i
            continue
        }
        if (pendingSpace >= 0) {
            chars.append(' ')
            origins.add(pendingSpace)
            pendingSpace = -1
        }
        chars.append(c)
        origins.add(i)
    }
    return NormalizedText(chars.toString(), origins.toIntArray())
}

internal fun normalizedForMatch(text: String): String = normalizeText(text).text
