package com.example.readly.feature.reader

import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.content.Content
import org.readium.r2.shared.publication.services.content.content

internal data class ReadingWord(val text: String, val locator: Locator)

internal fun wordDelayMillis(text: String, wordsPerMinute: Int): Long {
    val punctuation = text.trimEnd { it in "»”’\"')]}›" }.lastOrNull()
    val pause = when (punctuation) {
        ',', ';', ':' -> 120L
        '.', '!', '?', '…' -> 240L
        else -> 0L
    }
    return 60_000L / wordsPerMinute + pause
}

internal class WordReading(publication: Publication, private val start: Locator?) {
    private val iterator = publication.content(start)?.iterator()
    private var words = emptyList<ReadingWord>().iterator()
    private var firstParagraph = true

    suspend fun next(): ReadingWord? {
        while (!words.hasNext()) {
            val element = iterator?.nextOrNull() ?: return null
            val text = (element as? Content.TextElement)?.text.orEmpty()
            if (text.isBlank()) continue
            val sameResource = start != null && start.href == element.locator.href
            if (firstParagraph && sameResource && start?.locations?.get("cssSelector") == null) {
                val desired = start?.locations?.progression
                val available = element.locator.locations.progression
                if (desired != null && available != null && available + 0.01 < desired) continue
            }
            val sameAnchor = sameResource && start?.locations?.get("cssSelector") ==
                element.locator.locations["cssSelector"]
            val offset = if (firstParagraph && sameAnchor) {
                (start?.locations?.get(WORD_OFFSET) as? Number)?.toInt() ?: 0
            } else 0
            firstParagraph = false
            words = wordPattern.findAll(text)
                .filter { it.range.first >= offset && it.value.any(Char::isLetterOrDigit) }
                .map { match ->
                    val from = match.range.first
                    val end = match.range.last + 1
                    ReadingWord(
                        text = match.value,
                        locator = element.locator.copy(
                            locations = element.locator.locations.copy(
                                otherLocations = element.locator.locations.otherLocations + (WORD_OFFSET to from),
                            ),
                            text = Locator.Text(
                                before = text.substring((from - 48).coerceAtLeast(0), from),
                                highlight = match.value,
                                after = text.substring(end, (end + 48).coerceAtMost(text.length)),
                            ),
                        ),
                    )
                }.iterator()
        }
        return words.next()
    }

    private companion object {
        const val WORD_OFFSET = "readlyWordOffset"
        val wordPattern = Regex("""\S+(?:[ \t]+[,.;!?…»”’\)\]]+)?""")
    }
}
