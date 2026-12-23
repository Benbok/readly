package com.example.readly.data.library

import android.content.Context
import java.util.Base64
import java.util.UUID

internal enum class ShelfScope { BOOKS, COMICS_MANGA }

internal object ShelfItemKey {
    fun book(id: String): String = "book:$id"
    fun manga(id: String): String = "manga:$id"
}

internal data class UserShelf(
    val id: String,
    val name: String,
    val scope: ShelfScope,
    val sortOrder: Int,
)

internal enum class ShelfNameError { EMPTY, TOO_LONG, DUPLICATE }

internal class ShelfValidationException(val reason: ShelfNameError) : IllegalArgumentException()

private val shelfSpaces = Regex("\\s+")
private const val MAX_SHELF_NAME_LENGTH = 60
private const val USER_SHELVES_PREF_KEY = "userShelves:v1"

internal fun normalizeShelfName(raw: String): String = raw.trim().replace(shelfSpaces, " ")
internal fun shelfNameKey(name: String): String = normalizeShelfName(name).lowercase().replace('ё', 'е')

/**
 * Pure, immutable state for strict single-shelf library organization.
 * Storing `assignments` as `itemKey -> shelfId` guarantees an item belongs to at most one shelf.
 */
internal data class UserShelfState(
    val shelves: List<UserShelf> = emptyList(),
    val assignments: Map<String, String> = emptyMap(),
) {
    fun shelvesIn(scope: ShelfScope): List<UserShelf> =
        shelves.filter { it.scope == scope }
            .sortedWith(compareBy<UserShelf> { it.sortOrder }.thenBy { it.name.lowercase() })

    fun shelfById(shelfId: String): UserShelf? = shelves.firstOrNull { it.id == shelfId }

    fun shelfFor(itemKey: String, scope: ShelfScope): UserShelf? {
        val id = assignments[itemKey] ?: return null
        return shelves.firstOrNull { it.id == id && it.scope == scope }
    }

    fun countOnShelf(shelfId: String, availableKeys: Collection<String>, scope: ShelfScope): Int {
        val shelf = shelves.firstOrNull { it.id == shelfId && it.scope == scope } ?: return 0
        return availableKeys.count { assignments[it] == shelf.id }
    }

    fun itemsOnShelf(shelfId: String, availableKeys: Collection<String>, scope: ShelfScope): Set<String> {
        val shelf = shelves.firstOrNull { it.id == shelfId && it.scope == scope } ?: return emptySet()
        return availableKeys.filterTo(linkedSetOf()) { assignments[it] == shelf.id }
    }

    fun unassigned(availableKeys: Collection<String>, scope: ShelfScope): Set<String> =
        availableKeys.filterTo(linkedSetOf()) { shelfFor(it, scope) == null }

    fun validateName(scope: ShelfScope, rawName: String, excludeShelfId: String? = null): String {
        val cleaned = normalizeShelfName(rawName)
        if (cleaned.isEmpty()) throw ShelfValidationException(ShelfNameError.EMPTY)
        if (cleaned.length > MAX_SHELF_NAME_LENGTH) throw ShelfValidationException(ShelfNameError.TOO_LONG)
        val key = shelfNameKey(cleaned)
        val duplicate = shelves.any {
            it.scope == scope && it.id != excludeShelfId && shelfNameKey(it.name) == key
        }
        if (duplicate) throw ShelfValidationException(ShelfNameError.DUPLICATE)
        return cleaned
    }

    fun createShelf(
        scope: ShelfScope,
        rawName: String,
        id: String = UUID.randomUUID().toString(),
    ): Pair<UserShelfState, UserShelf> {
        val cleaned = validateName(scope, rawName)
        val nextOrder = (shelves.filter { it.scope == scope }.maxOfOrNull { it.sortOrder } ?: -1) + 1
        val created = UserShelf(id = id, name = cleaned, scope = scope, sortOrder = nextOrder)
        return copy(shelves = shelves + created) to created
    }

    fun renameShelf(shelfId: String, rawName: String): UserShelfState {
        val existing = shelves.firstOrNull { it.id == shelfId } ?: return this
        val cleaned = validateName(existing.scope, rawName, excludeShelfId = shelfId)
        return copy(shelves = shelves.map { if (it.id == shelfId) it.copy(name = cleaned) else it })
    }

    fun deleteShelf(shelfId: String): UserShelfState = copy(
        shelves = shelves.filterNot { it.id == shelfId },
        assignments = assignments.filterValues { it != shelfId },
    )

    fun assignItem(itemKey: String, scope: ShelfScope, shelfId: String?): UserShelfState {
        if (shelfId == null) return removeItem(itemKey)
        val shelf = shelves.firstOrNull { it.id == shelfId && it.scope == scope } ?: return this
        return copy(assignments = assignments + (itemKey to shelf.id))
    }

    fun assignItems(itemKeys: Collection<String>, scope: ShelfScope, shelfId: String): UserShelfState {
        if (itemKeys.isEmpty()) return this
        val shelf = shelves.firstOrNull { it.id == shelfId && it.scope == scope } ?: return this
        val updated = assignments.toMutableMap()
        itemKeys.forEach { updated[it] = shelf.id }
        return copy(assignments = updated)
    }

    fun removeItem(itemKey: String): UserShelfState =
        if (itemKey in assignments) copy(assignments = assignments - itemKey) else this

    fun encode(): String = buildString {
        append("v1\n")
        val encoder = Base64.getUrlEncoder().withoutPadding()
        shelves.forEach { shelf ->
            val encodedName = encoder.encodeToString(shelf.name.encodeToByteArray())
            append("S|").append(shelf.id).append('|').append(shelf.scope.name)
                .append('|').append(shelf.sortOrder).append('|').append(encodedName).append('\n')
        }
        assignments.forEach { (key, shelfId) ->
            val encodedKey = encoder.encodeToString(key.encodeToByteArray())
            append("A|").append(encodedKey).append('|').append(shelfId).append('\n')
        }
    }

    companion object {
        fun decode(raw: String?): UserShelfState {
            if (raw.isNullOrBlank()) return UserShelfState()
            val lines = raw.lineSequence().iterator()
            if (!lines.hasNext() || lines.next().trim() != "v1") return UserShelfState()
            val decoder = Base64.getUrlDecoder()
            val loadedShelves = mutableListOf<UserShelf>()
            val seenIds = mutableSetOf<String>()
            val rawAssignments = linkedMapOf<String, String>()
            while (lines.hasNext()) {
                val line = lines.next().trim()
                if (line.isEmpty()) continue
                val parts = line.split('|')
                when (parts[0]) {
                    "S" -> {
                        if (parts.size != 5) continue
                        val id = parts[1].takeIf { it.isNotBlank() && seenIds.add(it) } ?: continue
                        val scope = ShelfScope.entries.firstOrNull { it.name == parts[2] } ?: continue
                        val order = parts[3].toIntOrNull() ?: continue
                        val name = runCatching { decoder.decode(parts[4]).decodeToString() }
                            .getOrNull()?.let(::normalizeShelfName)?.takeIf { it.isNotEmpty() } ?: continue
                        loadedShelves.add(UserShelf(id = id, name = name, scope = scope, sortOrder = order))
                    }
                    "A" -> {
                        if (parts.size != 3) continue
                        val itemKey = runCatching { decoder.decode(parts[1]).decodeToString() }
                            .getOrNull()?.takeIf { it.isNotBlank() } ?: continue
                        val shelfId = parts[2].takeIf { it.isNotBlank() } ?: continue
                        rawAssignments[itemKey] = shelfId
                    }
                }
            }
            val validShelfIds = loadedShelves.map { it.id }.toSet()
            val loadedAssignments = rawAssignments.filterValues { it in validShelfIds }
            return UserShelfState(shelves = loadedShelves, assignments = loadedAssignments)
        }
    }
}

/**
 * Local-only shelf storage sharing the `readly` SharedPreferences file (excluded from backups
 * and device transfer via `data_extraction_rules.xml`) and `bookDataLock`.
 */
internal class UserShelfStore(context: Context) {
    private val storage = context.applicationContext.getSharedPreferences("readly", Context.MODE_PRIVATE)

    fun read(): UserShelfState = synchronized(bookDataLock) {
        UserShelfState.decode(storage.getString(USER_SHELVES_PREF_KEY, null))
    }

    fun createShelf(scope: ShelfScope, rawName: String): UserShelf = synchronized(bookDataLock) {
        val current = readLocked()
        val (next, created) = current.createShelf(scope, rawName)
        writeLocked(next)
        created
    }

    fun renameShelf(shelfId: String, rawName: String): UserShelfState = update { it.renameShelf(shelfId, rawName) }

    fun deleteShelf(shelfId: String): UserShelfState = update { it.deleteShelf(shelfId) }

    fun assignItem(itemKey: String, scope: ShelfScope, shelfId: String?): UserShelfState =
        update { it.assignItem(itemKey, scope, shelfId) }

    fun assignItems(itemKeys: Collection<String>, scope: ShelfScope, shelfId: String): UserShelfState =
        update { it.assignItems(itemKeys, scope, shelfId) }

    fun removeItem(itemKey: String): UserShelfState = update { it.removeItem(itemKey) }

    private fun update(transform: (UserShelfState) -> UserShelfState): UserShelfState = synchronized(bookDataLock) {
        val current = readLocked()
        val next = transform(current)
        if (next != current) writeLocked(next)
        next
    }

    private fun readLocked(): UserShelfState =
        UserShelfState.decode(storage.getString(USER_SHELVES_PREF_KEY, null))

    private fun writeLocked(state: UserShelfState) {
        storage.edit().putString(USER_SHELVES_PREF_KEY, state.encode()).apply()
    }
}

internal fun removeBookShelfAssignmentFromEditor(
    storage: android.content.SharedPreferences,
    editor: android.content.SharedPreferences.Editor,
    bookId: String,
) {
    val current = UserShelfState.decode(storage.getString(USER_SHELVES_PREF_KEY, null))
    val next = current.removeItem(ShelfItemKey.book(bookId))
    if (next != current) {
        editor.putString(USER_SHELVES_PREF_KEY, next.encode())
    }
}
