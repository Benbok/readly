package com.example.readly.feature.reader

import android.content.Context
import androidx.compose.runtime.*
import com.example.readly.data.infotheque.*
import com.example.readly.domain.bookchat.*
import com.example.readly.domain.infotheque.*
import kotlinx.coroutines.*

/** Transient state belonging to one Selection exchange. No previous answers or quotes. */
internal class AnswerNotebook(context: Context, bookId: String, private val scope: CoroutineScope) {
    private val store by lazy { InfothequeStore(context, bookId) }
    private data class Draft(val ticket: SaveTicket, val text: String, val ranges: List<TextRange>, val current: () -> Boolean)
    private var draft by mutableStateOf<Draft?>(null)
    private var action: Job? = null
    @Volatile private var generation = 0L
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf(false)
        private set
    var saved by mutableStateOf<SaveResult?>(null)
        private set
    var title by mutableStateOf("")
        private set
    var choices by mutableStateOf<List<InfothequeCard>?>(null)
        private set
    val canSave get() = draft != null && saved == null


    fun discardAnswer() {
        generation++
        action?.cancel()
        busy = false
        draft = null
        choices = null
        saved = null
        title = ""
        error = false
    }

    private fun perform(block: suspend () -> Unit) {
        if (busy) return
        val token = generation
        busy = true
        error = false
        action = scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (generation == token) error = true }
            finally { if (generation == token) busy = false }
        }
    }


    suspend fun begin(position: ReadingScope): SaveTicket? = try { store.begin(position) }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) { error = true; null }

    private fun report(result: SaveResult, name: String) {
        if (result.change == Change.Stale) { error = true; return }
        choices = null
        saved = result
        title = name
    }

    suspend fun accept(ticket: SaveTicket?, answer: AskBook.Outcome.Answered, current: () -> Boolean) {
        if (ticket == null || !current()) return
        val token = generation
        val fresh = { token == generation && current() }
        draft = Draft(ticket, answer.answer, answer.ranges, fresh)
        val card = answer.card ?: return
        try {
            val result = store.saveAuto(ticket, card, answer.ranges, fresh)
            if (fresh()) report(result, card.name)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (fresh()) error = true }
    }

    fun choose() = perform {
        val item = draft ?: return@perform
        if (item.current() && saved == null) {
            val visible = store.cards(item.ticket.scope)
            if (item.current()) choices = visible
        }
    }
    fun dismiss() { choices = null }
    fun save(target: ManualTarget) = perform {
        val item = draft ?: return@perform
        if (saved != null || !item.current()) return@perform
        val name = when (target) {
            is ManualTarget.New -> target.name.trim()
            is ManualTarget.Existing -> choices?.find { it.id == target.entryId }?.name ?: return@perform
        }
        val result = store.saveManual(item.ticket, item.text, item.ranges, target, item.current)
        if (item.current()) report(result, name)
    }
    fun undo() = perform {
        val id = saved?.entryId ?: return@perform
        store.remove(id)
        saved = null
    }
}
