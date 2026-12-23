package com.example.readly.data.library

import com.example.readly.data.manga.MangaChapter
import com.example.readly.data.manga.MangaPosition
import com.example.readly.data.manga.MangaSeries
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

    @Test fun unifiedCatalogOrdersComicsAndMangaByRecencyAndSearchesBoth() {
        val comic = CatalogItem.BookItem(
            LibraryEntry(Book("c1", "Пёс-детектив", "Автор", BookFormat.CBZ), lastRead = 50, progress = 0.4),
        )
        val manga = CatalogItem.MangaItem(
            MangaSeries(
                id = "m1",
                title = "Ван Пис",
                sourceKey = "tree:1",
                chapters = listOf(
                    MangaChapter("ch1", "Глава 1", 0, emptyList()),
                    MangaChapter("ch2", "Глава 2", 1, emptyList()),
                ),
                coverFileName = null,
                lastChapterId = "ch2",
                chapterPositions = mapOf("ch2" to MangaPosition("ch2", 0, 0.2f)),
                completedChapterIds = setOf("ch1"),
                lastRead = 100,
            ),
        )
        val items = listOf(comic, manga)
        assertEquals(listOf(manga, comic), LibraryShelf.READING.selectItems(items))
        assertEquals(listOf(comic), items.searchCatalog("пес"))
        assertEquals(listOf(manga), items.searchCatalog("ван"))
        assertEquals(0.5f, manga.progress)
        assertEquals(ShelfScope.COMICS_MANGA, comic.scope)
        assertEquals(ShelfScope.COMICS_MANGA, manga.scope)
    }
}
