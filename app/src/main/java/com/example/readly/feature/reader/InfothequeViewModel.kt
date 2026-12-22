package com.example.readly.feature.reader

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.example.readly.data.infotheque.InfothequeStore
import com.example.readly.domain.bookchat.ReadingScope
import com.example.readly.domain.infotheque.InfothequeCard
import com.example.readly.domain.infotheque.cards
import kotlinx.coroutines.CancellationException

internal enum class InfoStatus { Loading, Unavailable, Error, Ready }

internal data class InfoUi(
    val status: InfoStatus = InfoStatus.Loading,
    val cards: List<InfothequeCard> = emptyList(),
    val detail: InfothequeCard? = null,

    val query: String = "",
    val results: List<InfothequeCard> = cards,
    val scope: ReadingScope? = null,
)

internal class InfothequeViewModel : ViewModel() {
    var ui by mutableStateOf(InfoUi())
        private set
    private var generation = 0L

    fun invalidate() {
        generation++
        ui = InfoUi(InfoStatus.Unavailable)
    }

    fun select(id: String?) {
        ui = ui.copy(detail = ui.cards.find { it.id == id })
    }

    fun search(query: String) {
        val matches = if (query.isBlank()) ui.cards else cards(ui.cards.flatMap { it.entries }, ui.scope, query)
        ui = ui.copy(query = query, results = matches, detail = null)
    }

    suspend fun load(store: InfothequeStore, position: suspend () -> ReadingScope?) {
        val token = ++generation
        ui = InfoUi()
        val result = try {
            val scope = position()?.copy(selection = null)
            if (scope == null) InfoUi(InfoStatus.Unavailable)
            else InfoUi(InfoStatus.Ready, store.cards(scope), scope = scope)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            InfoUi(InfoStatus.Error)
        }
        if (token != generation) return
        ui = result
    }
}
