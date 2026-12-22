package com.example.readly.data.library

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

private val querySpaces = Regex("\\s+")
private fun String.searchKey() = lowercase().replace('ё', 'е')

internal fun List<LibraryEntry>.searchLibrary(query: String): List<LibraryEntry> {
    val terms = query.trim().searchKey().split(querySpaces).filter(String::isNotEmpty)
    return filter { (book) ->
        val text = "${book.title} ${book.author}".searchKey()
        terms.all { it in text }
    }
}
