package com.example.readly.data.manga

internal data class MangaPage(
    val index: Int,
    val width: Int,
    val height: Int,
    val fileName: String,
)

internal data class MangaChapter(
    val id: String,
    val title: String,
    val order: Int,
    val pages: List<MangaPage>,
) {
    val pageCount: Int get() = pages.size
}

internal data class MangaPosition(
    val chapterId: String,
    val pageIndex: Int,
    val offsetFraction: Float,
)

internal data class MangaSeries(
    val id: String,
    val title: String,
    val sourceKey: String,
    val chapters: List<MangaChapter>,
    val coverFileName: String?,
    val lastChapterId: String?,
    val chapterPositions: Map<String, MangaPosition>,
    val completedChapterIds: Set<String>,
    val lastRead: Long,
) {
    val chapterCount: Int get() = chapters.size

    fun resumeChapter(): MangaChapter? =
        chapters.firstOrNull { it.id == lastChapterId } ?: chapters.firstOrNull()

    fun chapterProgress(chapter: MangaChapter): Float? {
        if (chapter.id in completedChapterIds) return 1f
        val pos = chapterPositions[chapter.id] ?: return null
        if (chapter.pages.isEmpty()) return null
        val pageFraction = (pos.pageIndex.coerceIn(0, chapter.pages.lastIndex) +
            pos.offsetFraction.coerceIn(0f, 1f)) / chapter.pages.size.toFloat()
        return pageFraction.coerceIn(0f, 0.99f)
    }
}

/**
 * Decides the series-level continuation chapter after opening or scrolling [targetChapterId].
 * Rereading an earlier chapter keeps [currentLastChapterId] intact unless [explicit] is true.
 */
internal fun resolveNextLastChapterId(
    chapters: List<MangaChapter>,
    currentLastChapterId: String?,
    targetChapterId: String,
    explicit: Boolean = false,
): String {
    if (explicit || currentLastChapterId.isNullOrBlank()) return targetChapterId
    val currentIndex = chapters.indexOfFirst { it.id == currentLastChapterId }
    val targetIndex = chapters.indexOfFirst { it.id == targetChapterId }
    if (currentIndex < 0 || targetIndex < 0) return targetChapterId
    return if (targetIndex >= currentIndex) targetChapterId else currentLastChapterId
}

internal data class MangaTile(
    val pageIndex: Int,
    val fileName: String,
    val pageWidth: Int,
    val pageHeight: Int,
    val top: Int,
    val bottom: Int,
) {
    val tileHeight: Int get() = (bottom - top).coerceAtLeast(1)
    val aspectRatio: Float get() = pageWidth.coerceAtLeast(1).toFloat() / tileHeight.toFloat()
    val isFullPage: Boolean get() = top == 0 && bottom == pageHeight
    val key: String get() = "$pageIndex:$top-$bottom"
}

internal data class ChapterGroup<T>(
    val title: String,
    val items: List<T>,
)

internal val MANGA_IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")

internal fun isMangaImageName(name: String): Boolean {
    if (name.isBlank() || name.startsWith('.')) return false
    return name.substringAfterLast('.', "").lowercase() in MANGA_IMAGE_EXTENSIONS
}

internal fun isIgnoredMangaSegment(name: String): Boolean =
    name.isBlank() || name.startsWith('.') || name == "__MACOSX"

internal object NaturalOrderComparator : Comparator<String> {
    private val tokenRegex = Regex("[0-9]+|[^0-9]+")

    override fun compare(a: String, b: String): Int {
        val leftTokens = tokenRegex.findAll(a.lowercase()).map { it.value }.toList()
        val rightTokens = tokenRegex.findAll(b.lowercase()).map { it.value }.toList()
        val limit = minOf(leftTokens.size, rightTokens.size)
        for (i in 0 until limit) {
            val left = leftTokens[i]
            val right = rightTokens[i]
            val cmp = if (left.first() in '0'..'9' && right.first() in '0'..'9') {
                val x = left.trimStart('0')
                val y = right.trimStart('0')
                x.length.compareTo(y.length).takeIf { it != 0 }
                    ?: x.compareTo(y).takeIf { it != 0 }
                    ?: left.length.compareTo(right.length)
            } else {
                left.compareTo(right)
            }
            if (cmp != 0) return cmp
        }
        return leftTokens.size.compareTo(rightTokens.size).takeIf { it != 0 } ?: a.compareTo(b)
    }
}

/**
 * Groups discovered image entries by their parent folder path into naturally ordered chapters.
 * Supports:
 * - root folder with chapter subfolders (`Vol 1/Chapter 2/001.png`, `Chapter 10/2.png`)
 * - root folder with images directly inside (becomes a single chapter named [rootTitle])
 * - mixed root images + chapter subfolders
 */
internal fun <T> groupChapterEntries(
    rootTitle: String,
    entries: List<T>,
    folderSegments: (T) -> List<String>,
    fileName: (T) -> String,
): List<ChapterGroup<T>> {
    val grouped = linkedMapOf<List<String>, MutableList<T>>()
    for (entry in entries) {
        val segments = folderSegments(entry)
        if (segments.any(::isIgnoredMangaSegment) || !isMangaImageName(fileName(entry))) continue
        grouped.getOrPut(segments) { mutableListOf() }.add(entry)
    }
    if (grouped.isEmpty()) return emptyList()

    val sortedKeys = grouped.keys.sortedWith { a, b ->
        val limit = minOf(a.size, b.size)
        for (i in 0 until limit) {
            val cmp = NaturalOrderComparator.compare(a[i], b[i])
            if (cmp != 0) return@sortedWith cmp
        }
        a.size.compareTo(b.size)
    }

    return sortedKeys.map { segments ->
        val title = if (segments.isEmpty()) rootTitle else segments.joinToString(" / ")
        val items = grouped.getValue(segments).sortedWith { a, b ->
            NaturalOrderComparator.compare(fileName(a), fileName(b))
        }
        ChapterGroup(title = title, items = items)
    }
}

private const val MAX_SINGLE_PAGE_HEIGHT = 3200
private const val MAX_SINGLE_PAGE_ASPECT = 2.5f
private const val TILE_SOURCE_HEIGHT = 1800
private const val MIN_TRAILING_TILE_HEIGHT = 400

internal fun planPageTiles(page: MangaPage): List<MangaTile> {
    val w = page.width.coerceAtLeast(1)
    val h = page.height.coerceAtLeast(1)
    val ratio = h.toFloat() / w.toFloat()
    if (h <= MAX_SINGLE_PAGE_HEIGHT && ratio <= MAX_SINGLE_PAGE_ASPECT) {
        return listOf(MangaTile(page.index, page.fileName, w, h, 0, h))
    }
    val tiles = mutableListOf<MangaTile>()
    var top = 0
    while (top < h) {
        val remaining = h - top
        val bottom = if (remaining <= TILE_SOURCE_HEIGHT + MIN_TRAILING_TILE_HEIGHT) {
            h
        } else {
            top + TILE_SOURCE_HEIGHT
        }
        tiles += MangaTile(page.index, page.fileName, w, h, top, bottom)
        top = bottom
    }
    return tiles
}

internal fun planChapterTiles(chapter: MangaChapter): List<MangaTile> =
    chapter.pages.flatMap(::planPageTiles)

/**
 * Converts a saved [MangaPosition] (pageIndex + fraction of total page height) into
 * `(tileListIndex, offsetFractionInsideTile)` for exact restoration across screen widths.
 */
internal fun computeScrollTarget(tiles: List<MangaTile>, position: MangaPosition): Pair<Int, Float> {
    if (tiles.isEmpty()) return 0 to 0f
    val pageTiles = tiles.withIndex().filter { it.value.pageIndex == position.pageIndex }
    if (pageTiles.isEmpty()) {
        val nearest = tiles.indexOfFirst { it.pageIndex > position.pageIndex }.takeIf { it >= 0 } ?: tiles.lastIndex
        return nearest to 0f
    }
    val pageHeight = pageTiles.first().value.pageHeight.coerceAtLeast(1).toFloat()
    val targetY = (position.offsetFraction.coerceIn(0f, 1f) * pageHeight).coerceIn(0f, pageHeight - 1f)
    val match = pageTiles.firstOrNull { targetY >= it.value.top && targetY < it.value.bottom } ?: pageTiles.last()
    val localFraction = ((targetY - match.value.top) / match.value.tileHeight.toFloat()).coerceIn(0f, 0.999f)
    return match.index to localFraction
}

/**
 * Converts the top visible tile item of a `LazyColumn` into a resolution-independent [MangaPosition].
 */
internal fun computePosition(
    chapterId: String,
    tiles: List<MangaTile>,
    firstVisibleIndex: Int,
    firstVisibleOffsetPx: Int,
    firstVisibleHeightPx: Int,
): MangaPosition? {
    val tile = tiles.getOrNull(firstVisibleIndex) ?: return null
    val localFraction = if (firstVisibleHeightPx > 0) {
        (firstVisibleOffsetPx.coerceAtLeast(0).toFloat() / firstVisibleHeightPx.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val yInPage = tile.top + localFraction * tile.tileHeight
    val pageFraction = (yInPage / tile.pageHeight.coerceAtLeast(1).toFloat()).coerceIn(0f, 0.999f)
    return MangaPosition(chapterId = chapterId, pageIndex = tile.pageIndex, offsetFraction = pageFraction)
}
