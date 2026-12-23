package com.example.readly.data.library

import com.example.readly.data.manga.MangaSeries

internal data class LibraryEntry(
    val book: Book,
    val lastRead: Long = 0,
    val progress: Double? = null,
    val favorite: Boolean = false,
    val completed: Boolean = false,
) {
    val status: LibraryStatus get() = when {
        completed -> LibraryStatus.COMPLETED
        lastRead > 0 || progress != null -> LibraryStatus.READING
        else -> LibraryStatus.UNREAD
    }
}

internal enum class LibraryStatus { READING, UNREAD, COMPLETED }

internal enum class LibraryShelf {
    READING, FAVORITES, UNREAD, COMPLETED, ALL;

    fun select(entries: List<LibraryEntry>): List<LibraryEntry> = when (this) {
        READING -> entries.filter { it.status == LibraryStatus.READING }.sortedByDescending { it.lastRead }
        FAVORITES -> entries.filter { it.favorite }
        UNREAD -> entries.filter { it.status == LibraryStatus.UNREAD }
        COMPLETED -> entries.filter { it.status == LibraryStatus.COMPLETED }
        ALL -> entries
    }
}

/**
 * Unified UI-facing catalog item across books (`EPUB`/`FB2`) and visual editions (`CBR`/`CBZ` + folder manga).
 */
internal sealed interface CatalogItem {
    val itemKey: String
    val title: String
    val author: String
    val lastRead: Long
    val status: LibraryStatus
    val progress: Float?
    val favorite: Boolean
    val scope: ShelfScope

    data class BookItem(val entry: LibraryEntry) : CatalogItem {
        override val itemKey: String get() = ShelfItemKey.book(entry.book.id)
        override val title: String get() = entry.book.title
        override val author: String get() = entry.book.author
        override val lastRead: Long get() = entry.lastRead
        override val status: LibraryStatus get() = entry.status
        override val progress: Float? get() = entry.progress?.toFloat()?.coerceIn(0f, 1f)
        override val favorite: Boolean get() = entry.favorite
        override val scope: ShelfScope
            get() = if (entry.book.format.isComic) ShelfScope.COMICS_MANGA else ShelfScope.BOOKS
    }

    data class MangaItem(val series: MangaSeries) : CatalogItem {
        override val itemKey: String get() = ShelfItemKey.manga(series.id)
        override val title: String get() = series.title
        override val author: String get() = ""
        override val lastRead: Long get() = series.lastRead
        val completedCount: Int get() = series.completedChapterIds.size
        val allCompleted: Boolean get() = series.chapterCount > 0 && completedCount >= series.chapterCount
        private val started: Boolean
            get() = completedCount > 0 || series.lastChapterId != null || series.chapterPositions.isNotEmpty()
        override val status: LibraryStatus get() = when {
            allCompleted -> LibraryStatus.COMPLETED
            started -> LibraryStatus.READING
            else -> LibraryStatus.UNREAD
        }
        override val progress: Float?
            get() = if (series.chapterCount > 0 && started && !allCompleted) {
                (completedCount.toFloat() / series.chapterCount.toFloat()).coerceIn(0f, 1f)
            } else null
        override val favorite: Boolean get() = false
        override val scope: ShelfScope get() = ShelfScope.COMICS_MANGA
    }
}

internal fun LibraryShelf.selectItems(items: List<CatalogItem>): List<CatalogItem> = when (this) {
    LibraryShelf.READING -> items.filter { it.status == LibraryStatus.READING }.sortedByDescending { it.lastRead }
    LibraryShelf.FAVORITES -> items.filter { it.favorite }
    LibraryShelf.UNREAD -> items.filter { it.status == LibraryStatus.UNREAD }
    LibraryShelf.COMPLETED -> items.filter { it.status == LibraryStatus.COMPLETED }
    LibraryShelf.ALL -> items
}

private val querySpaces = Regex("\\s+")
private fun String.searchKey() = lowercase().replace('ё', 'е')

internal fun matchesBookQuery(title: String, author: String, query: String): Boolean {
    val terms = query.trim().searchKey().split(querySpaces).filter(String::isNotEmpty)
    if (terms.isEmpty()) return true
    val text = "$title $author".searchKey()
    return terms.all { it in text }
}

internal fun List<LibraryEntry>.searchLibrary(query: String): List<LibraryEntry> =
    filter { (book) -> matchesBookQuery(book.title, book.author, query) }

internal fun List<CatalogItem>.searchCatalog(query: String): List<CatalogItem> =
    filter { matchesBookQuery(it.title, it.author, query) }
