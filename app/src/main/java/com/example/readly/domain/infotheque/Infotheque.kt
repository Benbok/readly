package com.example.readly.domain.infotheque

import com.example.readly.domain.bookchat.ReadingScope
import java.text.Normalizer

private val spaces = Regex("[\\p{Z}\\s\\u001c-\\u001f\\u0085]+")
private fun norm(s: String): String {
    val text = Normalizer.normalize(s, Normalizer.Form.NFC).replace(spaces, " ").trim()
    // Expand ligatures and sharp S without folding the distinct dotless i into ASCII i.
    return text.split('ı').joinToString("ı") { it.uppercase().lowercase() }
        .replace("ß", "ss").replace('ς', 'σ')
}

private data class Entity(val kind: String, val name: String, val role: String, val group: String?)
private fun InfothequeEntry.entity() = Entity(kind, norm(name), norm(identity), manualGroup)
private fun InfothequeEntry.signature() = listOf(section, status, norm(key), norm(alias.orEmpty()),
    norm(related.orEmpty()), if (origin == Origin.Manual) text else "")

enum class Change { Create, Append, Duplicate, Stale }

fun classifyEntry(entries: List<InfothequeEntry>, row: InfothequeEntry): Change {
    val entity = row.entity()
    var result = Change.Create
    for (old in entries) {
        if (old.bookId != row.bookId || old.revision != row.revision || old.through > row.through ||
            old.sources.any { it.end > row.through }) continue
        val same = old.entity() == entity
        // A repeated tap on New has not yet received the generated group ID.
        val repeatNew = row.manualGroup == row.id && old.manualGroup != null &&
            old.kind == row.kind && norm(old.name) == entity.name
        if ((same || repeatNew) && old.signature() == row.signature() && old.sources.toSet() == row.sources.toSet())
            return Change.Duplicate
        if (same) result = Change.Append
    }
    return result
}

data class InfothequeCard(val entries: List<InfothequeEntry>) {
    val id get() = entries.first().id
    val name get() = entries.first().name
    val kind get() = entries.first().kind
    val identity get() = entries.first().identity
}

// A temporal continuation can extend a role; other comma-separated qualifiers stay distinct.
private val temporalRoleComma = Regex(",(?= (?:позже|затем|впоследствии) )")

private fun compatible(kind: String, a: String, b: String): Boolean {
    fun words(s: String) = (if (kind == "person") s.replace(temporalRoleComma, "") else s)
        .split(' ').filterNot { it == "на" }
    val (short, long) = listOf(words(a), words(b)).sortedBy { it.size }
    if (short.size < 2 || short.take(2) != long.take(2)) return false
    if (kind == "person") return long.take(short.size) == short
    return short == long || (short.size >= 4 && long[2] == "для" && long.takeLast(short.size - 2) == short.drop(2))
}

private fun displayKeys(keys: Set<Entity>): Map<Entity, Entity> = buildMap {
    for ((_, bucket) in keys.filter { it.group == null }.groupBy { it.kind to it.name }) {
        val peers = bucket.associateWith { a -> bucket.filterTo(mutableSetOf()) { b ->
            a == b || compatible(a.kind, a.role, b.role)
        } }
        for ((a, matches) in peers) {
            if (matches.all { peers[it] == matches }) put(a, matches.minBy { it.role })
        }
    }
}

/** A navigator snapshot must not contain a previous question's selection. */
fun cards(entries: List<InfothequeEntry>, scope: ReadingScope?, query: String = "", kind: String? = null): List<InfothequeCard> {
    val visible = entries.filter { it.visible(scope) && (kind == null || it.kind == kind) }
    val labels = displayKeys(visible.map { it.entity() }.toSet())
    val q = norm(query)
    return visible.groupBy { row -> row.entity().let { labels[it] ?: it } }.values.filter { group ->
        q.isEmpty() || group.any { row -> listOfNotNull(row.name, row.identity, row.text, row.alias, row.related)
            .any { q in norm(it) } }
    }.map(::InfothequeCard)
}
