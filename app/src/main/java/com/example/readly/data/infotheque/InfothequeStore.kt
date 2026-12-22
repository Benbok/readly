package com.example.readly.data.infotheque

import android.content.Context
import com.example.readly.data.library.bookDataLock
import com.example.readly.data.library.infothequeFile
import com.example.readly.domain.bookchat.ReadingScope
import com.example.readly.domain.bookchat.TextRange
import com.example.readly.domain.infotheque.*
import com.example.readly.domain.infotheque.cards as visibleCards
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption.*
import java.util.UUID

class SaveTicket internal constructor(val scope: ReadingScope, internal val epoch: String)
data class SaveResult(val change: Change, val entryId: String? = null)

class InfothequeStore internal constructor(
    private val file: File, private val bookId: String, private val exists: () -> Boolean,
) {
    constructor(context: Context, bookId: String) : this(
        infothequeFile(context.applicationContext, bookId), bookId, catalogCheck(context.applicationContext, bookId)
    )

    private suspend fun <T> locked(block: (active: () -> Boolean) -> T): T = withContext(Dispatchers.IO) {
        synchronized(bookDataLock) {
            ensureActive()
            block { ensureActive(); exists() }
        }
    }

    private fun read(): Journal {
        if (!exists()) throw IOException("Book removed")
        val bytes = try { Files.readAllBytes(file.toPath()) } catch (_: NoSuchFileException) { return Journal() }
        return decodeJournal(bytes, bookId)
    }

    private fun commit(journal: Journal, current: () -> Boolean): Boolean {
        val stage = File("${file.path}.new")
        try {
            stage.outputStream().use { out ->
                out.write(journal.encode(bookId))
                out.fd.sync()
            }
            if (!current()) return false
            Files.move(stage.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            return true
        } finally {
            Files.deleteIfExists(stage.toPath())
        }
    }


    private suspend fun edit(update: (Journal) -> Journal) = locked { active ->
        val before = read()
        val after = update(before)
        if (after != before && !commit(after, active)) throw IOException("Book removed")
    }

    suspend fun clear() = edit { Journal(epoch = UUID.randomUUID().toString()) }
    suspend fun remove(entryId: String) = edit { journal ->
        journal.copy(entries = journal.entries.filterNot { it.id == entryId })
    }

    suspend fun cards(scope: ReadingScope?, query: String = "", kind: String? = null) = locked {
        if (scope?.bookId != bookId) emptyList() else visibleCards(read().entries, scope, query, kind)
    }

    suspend fun begin(scope: ReadingScope): SaveTicket = locked {
        require(scope.bookId == bookId && scope.revision.isNotBlank())
        val journal = read()
        SaveTicket(scope, journal.epoch)
    }

    /** current runs on IO under the deletion lock. Check a thread-safe generation including
     * position, selection and index revision; never dispatch to the UI or re-enter the store. */
    suspend fun saveAuto(ticket: SaveTicket, card: CardCandidate, verified: List<TextRange>, current: () -> Boolean) =
        save(ticket, current) { InfothequeEntry.automatic(ticket.scope, card, verified) }

    suspend fun saveManual(ticket: SaveTicket, answer: String, verified: List<TextRange>, target: ManualTarget,
                           current: () -> Boolean) = save(ticket, current) {
        InfothequeEntry.manual(ticket.scope, answer, verified, target, it)
    }

    private suspend fun save(ticket: SaveTicket, current: () -> Boolean,
                             build: (List<InfothequeEntry>) -> InfothequeEntry?) = locked { active ->
        val stale = SaveResult(Change.Stale)
        if (ticket.scope.bookId != bookId || !active() || !current()) return@locked stale
        val journal = read()
        if (ticket.epoch != journal.epoch) return@locked stale
        val entry = build(journal.entries) ?: return@locked stale
        val change = classifyEntry(journal.entries, entry)
        if (change == Change.Duplicate) return@locked if (current()) SaveResult(change) else stale
        if (commit(journal.copy(entries = journal.entries + entry)) { active() && current() })
            SaveResult(change, entry.id) else stale
    }
}

private fun catalogCheck(app: Context, id: String): () -> Boolean {
    require(UUID.fromString(id).toString() == id)
    return { app.getSharedPreferences("readly", Context.MODE_PRIVATE).contains("book:$id") }
}
