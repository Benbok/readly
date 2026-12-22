package com.example.readly.data.manga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MangaModelsTest {
    @Test fun naturalOrderSortsNumericPartsProperly() {
        val sorted = listOf("Глава 10", "Глава 2", "Глава 1", "003.png", "2.png", "10.png")
            .sortedWith(NaturalOrderComparator)
        assertEquals(listOf("2.png", "003.png", "10.png", "Глава 1", "Глава 2", "Глава 10"), sorted)
    }

    @Test fun groupChapterEntriesHandlesSubfoldersLooseImagesAndHiddenFiles() {
        data class Item(val dirs: List<String>, val name: String)
        val entries = listOf(
            Item(listOf("Глава 10"), "10.jpg"),
            Item(listOf("Глава 10"), "2.jpg"),
            Item(listOf("Глава 2"), "001.png"),
            Item(listOf("Глава 2"), ".hidden.png"),
            Item(listOf("__MACOSX", "Глава 2"), "ghost.png"),
            Item(listOf("Глава 2"), "notes.txt"),
            Item(emptyList(), "cover.webp"),
        )
        val groups = groupChapterEntries(
            rootTitle = "Тайтл",
            entries = entries,
            folderSegments = Item::dirs,
            fileName = Item::name,
        )
        assertEquals(listOf("Тайтл", "Глава 2", "Глава 10"), groups.map { it.title })
        assertEquals(listOf("cover.webp"), groups[0].items.map { it.name })
        assertEquals(listOf("001.png"), groups[1].items.map { it.name })
        assertEquals(listOf("2.jpg", "10.jpg"), groups[2].items.map { it.name })
    }

    @Test fun planPageTilesKeepsNormalPagesWholeAndSplitsTallWebtoons() {
        val normal = MangaPage(index = 0, width = 1000, height = 1500, fileName = "0.page")
        val normalTiles = planPageTiles(normal)
        assertEquals(1, normalTiles.size)
        assertTrue(normalTiles.first().isFullPage)

        val tall = MangaPage(index = 1, width = 800, height = 5000, fileName = "1.page")
        val tallTiles = planPageTiles(tall)
        assertEquals(3, tallTiles.size)
        assertEquals(0, tallTiles[0].top)
        assertEquals(1800, tallTiles[0].bottom)
        assertEquals(1800, tallTiles[1].top)
        assertEquals(3600, tallTiles[1].bottom)
        assertEquals(3600, tallTiles[2].top)
        assertEquals(5000, tallTiles[2].bottom)
    }

    @Test fun scrollTargetAndPositionRoundTripAcrossTallTiles() {
        val chapter = MangaChapter(
            id = "0",
            title = "Глава 1",
            order = 0,
            pages = listOf(
                MangaPage(0, 800, 1200, "0.page"),
                MangaPage(1, 800, 5000, "1.page"),
            ),
        )
        val tiles = planChapterTiles(chapter)
        val saved = MangaPosition(chapterId = "0", pageIndex = 1, offsetFraction = 0.54f)
        val (tileIdx, localFrac) = computeScrollTarget(tiles, saved)
        // 0.54 * 5000 = 2700 -> tile #2 (page 1, 1800..3600) at local 900/1800 = 0.5
        assertEquals(2, tileIdx)
        assertEquals(0.5f, localFrac, 0.01f)

        val restored = computePosition("0", tiles, tileIdx, firstVisibleOffsetPx = 500, firstVisibleHeightPx = 1000)
        assertNotNull(restored)
        assertEquals(1, restored!!.pageIndex)
        assertEquals(0.54f, restored.offsetFraction, 0.01f)
    }

    @Test fun rereadingEarlierChapterPreservesLastChapterId() {
        val chapters = listOf(
            MangaChapter("c1", "Глава 1", 0, emptyList()),
            MangaChapter("c2", "Глава 2", 1, emptyList()),
            MangaChapter("c3", "Глава 3", 2, emptyList()),
        )
        assertEquals("c2", resolveNextLastChapterId(chapters, null, "c2"))
        assertEquals("c3", resolveNextLastChapterId(chapters, "c2", "c3"))
        assertEquals("c3", resolveNextLastChapterId(chapters, "c3", "c1"))
        assertEquals("c1", resolveNextLastChapterId(chapters, "c3", "c1", explicit = true))
        assertEquals("c2", resolveNextLastChapterId(chapters, "removed", "c2"))
    }
}
