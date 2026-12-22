package com.example.readly.data.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicChaptersTest {
    @Test fun extractsChaptersFromRealMultiChapterArchiveLayout() {
        val raw = listOf(
            "0010 - Том 1 Глава 10/page_0001.jpg",
            "0002 - Том 1 Глава 2/page_0002.jpg",
            "0001 - Том 1 Глава 1/page_0002.jpg",
            "0002 - Том 1 Глава 2/page_0001.jpg",
            "0001 - Том 1 Глава 1/page_0001.jpg",
        )
        val sorted = ComicArchive.sortNames(raw)
        val chapters = ComicArchive.extractChapters(sorted)

        assertEquals(3, chapters.size)
        assertEquals(ComicChapter("Том 1 Глава 1", startPage = 0, pageCount = 2), chapters[0])
        assertEquals(ComicChapter("Том 1 Глава 2", startPage = 2, pageCount = 2), chapters[1])
        assertEquals(ComicChapter("Том 1 Глава 10", startPage = 4, pageCount = 1), chapters[2])
    }

    @Test fun stripsSharedWrapperDirectoryAndKeepsNestedVolumeChapterTitles() {
        val raw = listOf(
            "MyManga/01 - Vol 1/001 - Ch 1/01.png",
            "MyManga/02 - Vol 2/002 - Ch 2/01.png",
            "MyManga/02 - Vol 2/002 - Ch 2/02.png",
        )
        val chapters = ComicArchive.extractChapters(ComicArchive.sortNames(raw))
        assertEquals(2, chapters.size)
        assertEquals("Vol 1 / Ch 1", chapters[0].title)
        assertEquals("Vol 2 / Ch 2", chapters[1].title)
        assertEquals(1, chapters[1].startPage)
        assertEquals(2, chapters[1].pageCount)
    }

    @Test fun returnsEmptyWhenAllPagesShareOneFolderOrRoot() {
        assertTrue(ComicArchive.extractChapters(listOf("01.jpg", "02.jpg")).isEmpty())
        assertTrue(ComicArchive.extractChapters(listOf("Issue 1/01.jpg", "Issue 1/02.jpg")).isEmpty())
    }
}
