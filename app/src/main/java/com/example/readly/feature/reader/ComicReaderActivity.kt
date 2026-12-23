package com.example.readly.feature.reader

import android.app.Application
import android.graphics.Bitmap
import android.os.Bundle
import android.util.LruCache
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import com.example.readly.R
import com.example.readly.data.library.AppThemeStore
import com.example.readly.data.library.Book
import com.example.readly.data.library.BookRepository
import com.example.readly.data.library.ComicChapter
import com.example.readly.data.library.isComic
import com.example.readly.ui.theme.AppPalette
import com.example.readly.ui.theme.AppThemeMode
import com.example.readly.ui.theme.AppThemeSettings
import com.example.readly.ui.theme.ComicDimOverlay
import com.example.readly.ui.theme.ComicWarmFilter
import com.example.readly.ui.theme.ReadlyTheme
import com.example.readly.ui.theme.colorScheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds

class ComicReaderActivity : ComponentActivity() {
    private lateinit var model: ComicReaderModel
    private var hasComic = false
    private var sheetOpen = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        model = ViewModelProvider(this)[ComicReaderModel::class.java]
        val comic = intent.getStringExtra(ReaderActivity.BOOK_ID)?.let(model::load)
        hasComic = comic != null
        setContent {
            ReadlyTheme {
                if (comic != null) {
                    ComicReader(
                        comic = comic,
                        model = model,
                        onSheetOpenChanged = { sheetOpen = it },
                        back = ::finish,
                    )
                } else {
                    Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.comic_open_error))
                    }
                }
            }
        }
    }

    private fun shouldHandleVolumeKeys(): Boolean =
        hasComic && !sheetOpen && model.settings.volumeKeyNavigation

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (shouldHandleVolumeKeys() && isVolumeKey(keyCode)) {
            if (event.repeatCount == 0) {
                model.requestPageTurn(
                    if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) PageTurnDirection.FORWARD
                    else PageTurnDirection.BACKWARD,
                )
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        (shouldHandleVolumeKeys() && isVolumeKey(keyCode)) || super.onKeyUp(keyCode, event)
}

private enum class ComicSheet {
    CHAPTERS,
    PAGES,
    BOOKMARKS,
    SETTINGS,
}

internal data class Comic(
    val book: Book,
    val pages: Int,
    val initialPage: Int,
    val chapters: List<ComicChapter> = emptyList(),
) {
    fun chapterFor(page: Int): ComicChapter? =
        chapters.firstOrNull { page in it.startPage..it.endPage }
}

internal data class ComicSettings(
    val edgeTapNavigation: Boolean = true,
    val volumeKeyNavigation: Boolean = false,
    val rtl: Boolean = false,
    val fitMode: PageFitMode = PageFitMode.FIT_PAGE,
    val brightnessDim: Int = 0,
    val warmFilter: Int = 0,
    val keepScreenOn: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("edgeTapNavigation", edgeTapNavigation)
        .put("volumeKeyNavigation", volumeKeyNavigation)
        .put("rtl", rtl)
        .put("fitMode", fitMode.name)
        .put("brightnessDim", brightnessDim)
        .put("warmFilter", warmFilter)
        .put("keepScreenOn", keepScreenOn)

    companion object {
        fun from(json: JSONObject): ComicSettings = ComicSettings(
            edgeTapNavigation = json.optBoolean("edgeTapNavigation", true),
            volumeKeyNavigation = json.optBoolean("volumeKeyNavigation", false),
            rtl = json.optBoolean("rtl", false),
            fitMode = PageFitMode.entries.find { it.name == json.optString("fitMode") } ?: PageFitMode.FIT_PAGE,
            brightnessDim = json.optInt("brightnessDim", 0).coerceIn(0, MAX_SCREEN_DIM_PERCENT),
            warmFilter = json.optInt("warmFilter", 0).coerceIn(0, MAX_WARM_FILTER_PERCENT),
            keepScreenOn = json.optBoolean("keepScreenOn", false),
        )
    }
}

internal class ComicReaderModel(app: Application) : AndroidViewModel(app) {
    private val repository = BookRepository(app)
    private val thumbnails = LruCache<Pair<String, Int>, Bitmap>(64)

    var settings by mutableStateOf(ComicSettings.from(repository.comicSettings()))
        private set
    var rtl by mutableStateOf(settings.rtl)
        private set
    private var hasBookRtl = false
    var bookmarks by mutableStateOf<List<Int>>(emptyList())
        private set

    private val _pageTurns = MutableSharedFlow<PageTurnDirection>(extraBufferCapacity = 1)
    val pageTurns = _pageTurns.asSharedFlow()

    fun updateSettings(next: ComicSettings) {
        settings = next
        repository.saveComicSettings(next.toJson())
    }

    fun updateRtl(comic: Comic, nextRtl: Boolean) {
        rtl = nextRtl
        if (hasBookRtl) {
            repository.saveComicRtlOverride(comic.book.id, nextRtl)
        } else {
            updateSettings(settings.copy(rtl = nextRtl))
        }
    }

    fun requestPageTurn(direction: PageTurnDirection) {
        _pageTurns.tryEmit(direction)
    }

    fun load(id: String): Comic? {
        val book = repository.book(id)?.takeIf { it.format.isComic } ?: return null
        val pages = repository.comicPageCount(id).takeIf { it > 0 } ?: return null
        val infoRtl = repository.comicInfoRtl(id)
        hasBookRtl = infoRtl != null
        rtl = repository.comicRtlOverride(id) ?: infoRtl ?: settings.rtl
        val chapters = repository.comicChapters(id).filter {
            it.startPage in 0 until pages && it.pageCount > 0 && it.endPage < pages
        }
        bookmarks = repository.comicBookmarks(id).filter { it in 0 until pages }
        return Comic(book, pages, repository.comicPosition(id).coerceIn(0, pages - 1), chapters)
    }

    fun addBookmark(comic: Comic, page: Int) {
        bookmarks = repository.addComicBookmark(comic.book.id, page, comic.pages)
    }

    fun removeBookmark(comic: Comic, page: Int) {
        bookmarks = repository.removeComicBookmark(comic.book.id, page)
    }

    suspend fun bitmap(comic: Comic, index: Int, target: Int, sharperThan: Int = 0) =
        repository.comicPage(comic.book.id, index, target, sharperThan)

    suspend fun thumbnail(comic: Comic, index: Int): Bitmap? {
        val key = comic.book.id to index
        thumbnails[key]?.let { return it }
        return repository.comicPage(comic.book.id, index, VISUAL_THUMBNAIL_TARGET_PX)?.also {
            thumbnails.put(key, it)
        }
    }

    fun save(comic: Comic, page: Int, previous: Int) =
        repository.saveComicPosition(comic.book.id, page, comic.pages, reachedFromEarlier = previous < page)

    override fun onCleared() {
        thumbnails.evictAll()
    }
}

@Composable
private fun ComicReader(
    comic: Comic,
    model: ComicReaderModel,
    onSheetOpenChanged: (Boolean) -> Unit,
    back: () -> Unit,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val themeSettings by AppThemeStore.observe(context).collectAsState()
    val comicSettings = model.settings
    val bookmarks = model.bookmarks
    val pager = rememberPagerState(initialPage = comic.initialPage) { comic.pages }
    val scope = rememberCoroutineScope()
    var controls by rememberSaveable { mutableStateOf(true) }
    var sheet by rememberSaveable { mutableStateOf<ComicSheet?>(null) }
    var activeSlider by remember { mutableStateOf<ActiveDisplaySlider?>(null) }
    var pendingPage by remember { mutableStateOf<Float?>(null) }
    var horizontalLockedPage by remember { mutableStateOf<Int?>(null) }

    ReaderSystemBarsEffect(
        showSystemBars = controls || sheet != null,
        keepScreenOn = comicSettings.keepScreenOn,
    )
    LaunchedEffect(sheet) {
        if (sheet != ComicSheet.SETTINGS) activeSlider = null
        onSheetOpenChanged(sheet != null)
    }
    LaunchedEffect(controls, sheet, pendingPage != null) {
        if (controls && sheet == null && pendingPage == null) {
            delay(5.seconds)
            controls = false
        }
    }
    LaunchedEffect(comic, pager) {
        var previous = comic.initialPage
        snapshotFlow { pager.settledPage }.collect { page ->
            model.save(comic, page, previous)
            previous = page
        }
    }
    LaunchedEffect(pager.currentPage) {
        if (horizontalLockedPage != pager.currentPage) horizontalLockedPage = null
    }
    val goToPage: (Int, Boolean) -> Unit = remember(pager, comic.pages, scope) {
        { targetPage, animate ->
            val clamped = targetPage.coerceIn(0, comic.pages - 1)
            horizontalLockedPage = null
            if (clamped != pager.currentPage) {
                scope.launch {
                    if (animate) pager.animateScrollToPage(clamped)
                    else pager.scrollToPage(clamped)
                }
            }
        }
    }
    val turnBy: (PageTurnDirection) -> Unit = remember(pager, comic.pages, goToPage) {
        { direction ->
            val targetPage = when (direction) {
                PageTurnDirection.FORWARD -> pager.currentPage + 1
                PageTurnDirection.BACKWARD -> pager.currentPage - 1
            }
            if (targetPage in 0 until comic.pages) goToPage(targetPage, true)
        }
    }
    LaunchedEffect(model, turnBy) {
        model.pageTurns.collect { direction ->
            turnBy(direction)
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(scheme.background)) {
        val target = with(LocalDensity.current) { maxOf(maxWidth, maxHeight).roundToPx().coerceIn(512, 1600) }
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxSize(),
            reverseLayout = model.rtl,
            userScrollEnabled = horizontalLockedPage == null,
        ) { index ->
            val label = stringResource(R.string.comic_page_number, index + 1, comic.pages)
            val toggle = stringResource(R.string.comic_toggle_controls)
            key(index, target) {
                val page by produceState<PageState>(PageState.Loading) {
                    value = model.bitmap(comic, index, target)?.let(PageState::Ready) ?: PageState.Failed
                }
                when (val loaded = page) {
                    is PageState.Ready -> ZoomablePage(
                        preview = loaded.bitmap,
                        label = label,
                        toggleLabel = toggle,
                        isCurrentPage = pager.currentPage == index,
                        isPagerScrolling = pager.isScrollInProgress,
                        rtl = model.rtl,
                        fitMode = comicSettings.fitMode,
                        edgeTapNavigation = comicSettings.edgeTapNavigation,
                        onToggleControls = { controls = !controls },
                        onTurnPage = turnBy,
                        onHorizontalPanLockChanged = { locked ->
                            if (locked && pager.currentPage == index && !pager.isScrollInProgress) {
                                horizontalLockedPage = index
                            } else if (!locked && horizontalLockedPage == index) {
                                horizontalLockedPage = null
                            }
                        },
                        loadDetail = { sharperThan -> model.bitmap(comic, index, target = 2048, sharperThan = sharperThan) },
                    )
                    else -> Box(
                        Modifier.fillMaxSize()
                            .safeDrawingPadding()
                            .clickable(onClickLabel = toggle) { controls = !controls },
                        contentAlignment = Alignment.Center,
                    ) {
                        val message = if (loaded == PageState.Loading) R.string.comic_loading else R.string.comic_page_error
                        Text(stringResource(message), color = scheme.onBackground)
                    }
                }
            }
        }
        VisualDisplayOverlay(
            brightnessDim = comicSettings.brightnessDim,
            warmFilter = comicSettings.warmFilter,
        )
        VisualReaderTopBar(
            visible = controls && sheet != ComicSheet.SETTINGS,
            title = comic.book.title,
            subtitle = comic.chapterFor(pager.currentPage)?.title,
            onBack = back,
            modifier = Modifier.align(Alignment.TopCenter),
        )
        VisualReaderBottomBar(
            visible = controls && sheet != ComicSheet.SETTINGS,
            currentPage = pager.currentPage,
            pageCount = comic.pages,
            pendingPage = pendingPage,
            onPendingPageChange = { pendingPage = it },
            onCommitPage = { target ->
                goToPage(target, false)
                pendingPage = null
            },
            actions = if (comic.chapters.isNotEmpty()) comicActionsWithChapters else comicActionsWithoutChapters,
            onAction = { sheet = it },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
        val activeSheet = sheet
        if (activeSheet != null) {
            val isSettings = activeSheet == ComicSheet.SETTINGS
            val sliderDragging = isSettings && activeSlider != null
            VisualSettingsModalSheet(
                isSettings = isSettings,
                sliderDragging = sliderDragging,
                onDismiss = {
                    activeSlider = null
                    sheet = null
                },
            ) {
                when (activeSheet) {
                    ComicSheet.CHAPTERS -> ComicChaptersSheet(
                        chapters = comic.chapters,
                        currentPage = pager.currentPage,
                        bookmarks = bookmarks,
                        onSelect = { page ->
                            goToPage(page, false)
                            sheet = null
                            controls = false
                        },
                    )
                    ComicSheet.PAGES -> PageGridSheet(
                        documentKey = comic.book.id,
                        pageCount = comic.pages,
                        currentPage = pager.currentPage,
                        groups = remember(comic.chapters) {
                            comic.chapters.map { PageGridGroup(it.title, it.startPage, it.endPage) }
                        },
                        bookmarks = bookmarks,
                        sectionTitleFor = { page -> comic.chapterFor(page)?.title },
                        loadThumbnail = { index -> model.thumbnail(comic, index) },
                        loadPreview = { index -> model.bitmap(comic, index, target = VISUAL_PREVIEW_TARGET_PX) },
                        onSelect = { page ->
                            goToPage(page, false)
                            sheet = null
                            controls = false
                        },
                    )
                    ComicSheet.BOOKMARKS -> ComicBookmarksSheet(
                        bookmarks = bookmarks,
                        currentPage = pager.currentPage,
                        totalPages = comic.pages,
                        onAdd = { model.addBookmark(comic, pager.currentPage) },
                        onRemove = { page -> model.removeBookmark(comic, page) },
                        onSelect = { page ->
                            goToPage(page, false)
                            sheet = null
                            controls = false
                        },
                    )
                    ComicSheet.SETTINGS -> ComicSettingsSheet(
                        themeSettings = themeSettings,
                        comicSettings = comicSettings,
                        rtl = model.rtl,
                        activeSlider = activeSlider,
                        onActiveSliderChange = { slider, dragging ->
                            if (dragging) activeSlider = slider
                            else if (activeSlider == slider) activeSlider = null
                        },
                        onThemeChange = { next -> AppThemeStore.update(context, next) },
                        onComicSettingsChange = model::updateSettings,
                        onRtlChange = { model.updateRtl(comic, it) },
                    )
                }
            }
        }
    }
}

private val comicActionsWithChapters = listOf(
    VisualReaderAction(ComicSheet.CHAPTERS, R.drawable.ic_reader_contents, R.string.manga_chapters),
    VisualReaderAction(ComicSheet.PAGES, R.drawable.ic_full_space_switch, R.string.comic_pages),
    VisualReaderAction(ComicSheet.BOOKMARKS, R.drawable.ic_reader_bookmark, R.string.bookmarks),
    VisualReaderAction(ComicSheet.SETTINGS, R.drawable.ic_reader_settings, R.string.reading_settings),
)

private val comicActionsWithoutChapters = listOf(
    VisualReaderAction(ComicSheet.PAGES, R.drawable.ic_reader_contents, R.string.comic_pages),
    VisualReaderAction(ComicSheet.BOOKMARKS, R.drawable.ic_reader_bookmark, R.string.bookmarks),
    VisualReaderAction(ComicSheet.SETTINGS, R.drawable.ic_reader_settings, R.string.reading_settings),
)

@Composable
private fun ComicChaptersSheet(
    chapters: List<ComicChapter>,
    currentPage: Int,
    bookmarks: List<Int>,
    onSelect: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val currentChapterIndex = remember(chapters, currentPage) {
        chapters.indexOfFirst { currentPage in it.startPage..it.endPage }.coerceAtLeast(0)
    }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = currentChapterIndex)
    Column(Modifier.fillMaxWidth().fillMaxHeight(0.72f)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                stringResource(R.string.manga_chapters),
                style = MaterialTheme.typography.titleLarge,
                color = scheme.onBackground,
            )
            Text(
                stringResource(R.string.manga_chapter_count, chapters.size),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
        HorizontalDivider(color = scheme.outlineVariant)
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            itemsIndexed(chapters, key = { index, chapter -> "$index:${chapter.startPage}" }) { index, chapter ->
                val isCurrent = index == currentChapterIndex
                val isCompleted = currentPage > chapter.endPage
                val hasBookmark = bookmarks.any { it in chapter.startPage..chapter.endPage }
                val rangeText = if (chapter.pageCount == 1) {
                    stringResource(R.string.comic_chapter_single_page, chapter.startPage + 1)
                } else {
                    stringResource(
                        R.string.comic_chapter_range,
                        chapter.startPage + 1,
                        chapter.endPage + 1,
                        chapter.pageCount,
                    )
                }
                val statusText = when {
                    isCurrent -> {
                        val localPage = (currentPage - chapter.startPage + 1).coerceIn(1, chapter.pageCount)
                        val percent = ((localPage * 100f) / chapter.pageCount).roundToInt().coerceIn(0, 100)
                        stringResource(R.string.progress, percent)
                    }
                    isCompleted -> stringResource(R.string.manga_status_read)
                    else -> null
                }
                Row(
                    Modifier.fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clickable(role = Role.Button) { onSelect(chapter.startPage) }
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            chapter.title,
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (isCurrent) scheme.primary else scheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            rangeText,
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    if (hasBookmark) {
                        Icon(
                            painterResource(R.drawable.ic_reader_bookmark),
                            contentDescription = stringResource(R.string.bookmark),
                            tint = scheme.tertiary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    if (statusText != null) {
                        Text(
                            statusText,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (isCurrent) scheme.primary else scheme.onSurfaceVariant,
                        )
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 20.dp),
                    color = scheme.outlineVariant.copy(alpha = 0.5f),
                )
            }
        }
    }
}

@Composable
private fun ComicBookmarksSheet(
    bookmarks: List<Int>,
    currentPage: Int,
    totalPages: Int,
    onAdd: () -> Unit,
    onRemove: (Int) -> Unit,
    onSelect: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val isCurrentBookmarked = currentPage in bookmarks
    Column(
        Modifier.fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
    ) {
        Text(
            stringResource(R.string.bookmarks),
            style = MaterialTheme.typography.titleLarge,
            color = scheme.onBackground,
        )
        TextButton(
            onClick = { if (isCurrentBookmarked) onRemove(currentPage) else onAdd() },
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(
                stringResource(if (isCurrentBookmarked) R.string.remove_bookmark else R.string.add_bookmark),
                color = scheme.onBackground,
                style = MaterialTheme.typography.labelMedium,
            )
        }
        if (bookmarks.isEmpty()) {
            Text(
                stringResource(R.string.no_marks),
                Modifier.padding(vertical = 16.dp),
                color = scheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        } else {
            bookmarks.forEach { page ->
                val percent = ((page + 1) * 100f / totalPages).roundToInt()
                Row(
                    Modifier.fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(MaterialTheme.shapes.small)
                        .clickable(role = Role.Button) { onSelect(page) }
                        .padding(start = 12.dp, top = 4.dp, bottom = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(painterResource(R.drawable.ic_reader_bookmark), null, tint = scheme.tertiary)
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.comic_page_number, page + 1, totalPages),
                            color = scheme.onBackground,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            stringResource(R.string.progress, percent),
                            color = scheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    IconButton(onClick = { onRemove(page) }) {
                        Icon(
                            painterResource(R.drawable.ic_close),
                            stringResource(R.string.remove_bookmark),
                            tint = scheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

private sealed interface PageState {
    data object Loading : PageState
    data object Failed : PageState
    data class Ready(val bitmap: Bitmap) : PageState
}

@Composable
private fun ComicSettingsSheet(
    themeSettings: AppThemeSettings,
    comicSettings: ComicSettings,
    rtl: Boolean,
    activeSlider: ActiveDisplaySlider?,
    onActiveSliderChange: (ActiveDisplaySlider, Boolean) -> Unit,
    onThemeChange: (AppThemeSettings) -> Unit,
    onComicSettingsChange: (ComicSettings) -> Unit,
    onRtlChange: (Boolean) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val styles = MaterialTheme.typography
    val otherAlpha by animateFloatAsState(
        targetValue = if (activeSlider == null) 1f else 0f,
        animationSpec = tween(140),
        label = "comic settings content alpha",
    )
    val dimInactiveModifier = Modifier.padding(horizontal = 12.dp).graphicsLayer { alpha = otherAlpha }
    Column(
        Modifier.fillMaxWidth()
            .fillMaxHeight(0.48f)
            .verticalScroll(rememberScrollState(), enabled = activeSlider == null)
            .padding(horizontal = 8.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            stringResource(R.string.comic_settings_title),
            dimInactiveModifier,
            style = styles.titleLarge,
            color = scheme.onBackground,
        )
        VisualThemeSection(
            themeSettings = themeSettings,
            dimModifier = dimInactiveModifier,
            onThemeChange = onThemeChange,
        )
        VisualDisplaySettingsSection(
            brightnessDim = comicSettings.brightnessDim,
            warmFilter = comicSettings.warmFilter,
            keepScreenOn = comicSettings.keepScreenOn,
            activeSlider = activeSlider,
            otherAlpha = otherAlpha,
            dimModifier = dimInactiveModifier,
            onActiveSliderChange = onActiveSliderChange,
            onBrightnessDimChange = { onComicSettingsChange(comicSettings.copy(brightnessDim = it)) },
            onWarmFilterChange = { onComicSettingsChange(comicSettings.copy(warmFilter = it)) },
            onKeepScreenOnChange = { onComicSettingsChange(comicSettings.copy(keepScreenOn = it)) },
        )

        VisualPageModeSection(
            rtl = rtl,
            fitMode = comicSettings.fitMode,
            edgeTapNavigation = comicSettings.edgeTapNavigation,
            volumeKeyNavigation = comicSettings.volumeKeyNavigation,
            dimModifier = dimInactiveModifier,
            onRtlChange = onRtlChange,
            onFitModeChange = { onComicSettingsChange(comicSettings.copy(fitMode = it)) },
            onEdgeTapChange = { onComicSettingsChange(comicSettings.copy(edgeTapNavigation = it)) },
            onVolumeKeyChange = { onComicSettingsChange(comicSettings.copy(volumeKeyNavigation = it)) },
        )
    }
}
