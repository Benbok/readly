package com.example.readly.data.library

import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryCatalogTest {
    private val north = LibraryEntry(Book("north", "Северное сияние", "Пётр Орлов"), lastRead = 10, favorite = true)
    private val sea = LibraryEntry(Book("sea", "Море", "Анна Волкова"), lastRead = 20)
    private val finished = LibraryEntry(Book("end", "Белые ночи", ""), completed = true, favorite = true)
    private val unread = LibraryEntry(Book("new", "Тихий сад", ""))
    private val entries = listOf(north, finished, unread, sea)

    @Test fun searchMatchesTitleAndAuthorIgnoringCaseAndYo() {
        assertEquals(listOf(north), entries.searchLibrary("  ПЕТР север  "))
        assertEquals(listOf(sea), entries.searchLibrary("ВОЛКОВА"))
        assertEquals(emptyList<LibraryEntry>(), entries.searchLibrary("несуществующая книга"))
    }

    @Test fun readingShelfOrdersByRecencyAndFavoriteIsIndependent() {
        assertEquals(listOf(sea, north), LibraryShelf.READING.select(entries))
        assertEquals(listOf(north, finished), LibraryShelf.FAVORITES.select(entries))
        assertEquals(listOf(finished), LibraryShelf.COMPLETED.select(entries))
        assertEquals(listOf(unread), LibraryShelf.UNREAD.select(entries))
    }

    @Test fun aLegacyPositionCountsAsStartedAndProgressDoesNotDetermineCompletion() {
        val legacy = unread.copy(progress = 0.0)
        assertEquals(LibraryStatus.READING, legacy.status)
        assertEquals(LibraryStatus.READING, legacy.copy(progress = 0.999).status)
        assertEquals(LibraryStatus.COMPLETED, legacy.copy(completed = true).status)
    }
}
