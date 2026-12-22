package com.example.readly.domain.infotheque

import com.example.readly.domain.bookchat.ReadingScope
import com.example.readly.domain.bookchat.TextPosition
import com.example.readly.domain.bookchat.TextRange
import java.util.UUID

sealed interface ManualTarget {
    data class Existing(val entryId: String) : ManualTarget
    data class New(val kind: String, val name: String) : ManualTarget
}

enum class Origin { Auto, Manual }

data class InfothequeEntry internal constructor(
    val id: String, val bookId: String, val revision: String, val through: TextPosition,
    val sources: List<TextRange>, val origin: Origin,
    val kind: String, val name: String, val identity: String,
    val section: String, val key: String, val text: String, val status: String,
    val alias: String?, val related: String?,
    // New hand-made cards deliberately have no inferred identity, even for equal names.
    val manualGroup: String? = null,
) {
    fun visible(scope: ReadingScope?): Boolean = scope != null && bookId == scope.bookId &&
        revision == scope.revision && through <= scope.effectiveBoundary && sources.isNotEmpty() &&
        sources.all { it.end <= scope.effectiveBoundary }

    companion object {
        private fun through(scope: ReadingScope, sources: List<TextRange>): TextPosition {
            require(sources.size in 1..3 && sources.none { it.isEmpty } && sources.distinct().size == sources.size)
            return maxOf(scope.effectiveBoundary, sources.maxOf { it.end })
        }

        /** Pass verified citations in response order, not sorted or grouped by fragment. */
        fun automatic(scope: ReadingScope, card: CardCandidate, verified: List<TextRange>): InfothequeEntry {
            require(verified.size in 1..3)
            val sources = card.refs.map { verified[it - 1] }
            return InfothequeEntry(UUID.randomUUID().toString(), scope.bookId, scope.revision, through(scope, sources),
                sources, Origin.Auto, card.kind, card.name, card.identity, card.section, card.key, card.text,
                card.status, card.alias, card.related)
        }

        fun manual(scope: ReadingScope, answer: String, verified: List<TextRange>, target: ManualTarget,
                   entries: List<InfothequeEntry>): InfothequeEntry? {
            val text = answer.trim().takeIf { it.length in 1..12000 } ?: return null
            val id = UUID.randomUUID().toString()
            val base = InfothequeEntry(id, scope.bookId, scope.revision, through(scope, verified), verified.toList(),
                Origin.Manual, "", "", "", "answer", "", text, "", null, null)
            return when (target) {
                is ManualTarget.New -> {
                    if (target.kind !in setOf("person", "place")) return null
                    val name = CardCandidate.field(target.name.trim()) ?: return null
                    base.copy(kind = target.kind, name = name, manualGroup = id)
                }
                is ManualTarget.Existing -> {
                    val row = entries.firstOrNull { it.id == target.entryId && it.visible(scope) } ?: return null
                    base.copy(kind = row.kind, name = row.name, identity = row.identity, manualGroup = row.manualGroup)
                }
            }
        }
    }
}
