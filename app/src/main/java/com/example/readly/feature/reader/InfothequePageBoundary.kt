package com.example.readly.feature.reader

import com.example.readly.domain.bookchat.TextPosition
import com.example.readly.domain.bookchat.TextRange

/** Временная граница только для просмотра Инфотеки, не прогресс книги. */
internal class InfothequePageBoundary<Page : Any> {
    private var page: Page? = null
    private var selection: TextRange? = null

    fun confirm(page: Page, selection: TextRange) {
        movedTo(page)
        if (this.selection?.let { it.end >= selection.end } == true) return
        this.page = page
        this.selection = selection
    }

    fun movedTo(page: Page?) {
        if (this.page != page) clear()
    }

    fun clear() {
        page = null
        selection = null
    }

    fun boundary(page: Page, start: TextPosition, visible: List<TextRange>): TextPosition {
        val range = selection ?: return start
        if (this.page != page || range.resource != start.resource || visible.none { it.contains(range) }) return start
        return maxOf(start, range.end)
    }
}
