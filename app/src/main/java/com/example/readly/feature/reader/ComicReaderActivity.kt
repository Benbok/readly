package com.example.readly.feature.reader

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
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

    private fun isVolumeKey(keyCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP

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

private enum class ComicSheet(val title: Int) {
    CHAPTERS(R.string.manga_chapters),
    PAGES(R.string.comic_pages),
    BOOKMARKS(R.string.bookmarks),
    SETTINGS(R.string.comic_settings_title),
}

private enum class ActiveComicSlider { DIM, WARM }

internal enum class ComicFitMode(val label: Int, val shortLabel: Int = label) {
    FIT_PAGE(R.string.comic_fit_page, R.string.comic_fit_page_short),
    FIT_WIDTH(R.string.comic_fit_width),
    FILL_SCREEN(R.string.comic_fit_fill),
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
    val fitMode: ComicFitMode = ComicFitMode.FIT_PAGE,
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
            fitMode = ComicFitMode.entries.find { it.name == json.optString("fitMode") } ?: ComicFitMode.FIT_PAGE,
            brightnessDim = json.optInt("brightnessDim", 0).coerceIn(0, MAX_COMIC_DIM_PERCENT),
            warmFilter = json.optInt("warmFilter", 0).coerceIn(0, MAX_COMIC_WARM_FILTER_PERCENT),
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
        return repository.comicPage(comic.book.id, index, COMIC_THUMBNAIL_TARGET_PX)?.also {
            thumbnails.put(key, it)
        }
    }

    fun save(comic: Comic, page: Int, previous: Int) =
        repository.saveComicPosition(comic.book.id, page, comic.pages, reachedFromEarlier = previous < page)

    override fun onCleared() {
        thumbnails.evictAll()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ComicReader(
    comic: Comic,
    model: ComicReaderModel,
    onSheetOpenChanged: (Boolean) -> Unit,
    back: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scheme = MaterialTheme.colorScheme
    val themeSettings by AppThemeStore.observe(context).collectAsState()
    val comicSettings = model.settings
    val bookmarks = model.bookmarks
    val pager = rememberPagerState(initialPage = comic.initialPage) { comic.pages }
    val scope = rememberCoroutineScope()
    var controls by rememberSaveable { mutableStateOf(true) }
    var sheet by rememberSaveable { mutableStateOf<ComicSheet?>(null) }
    var activeSlider by remember { mutableStateOf<ActiveComicSlider?>(null) }
    var pendingPage by remember { mutableStateOf<Float?>(null) }
    var horizontalLockedPage by remember { mutableStateOf<Int?>(null) }

    val showSystemBars = controls || sheet != null
    DisposableEffect(view, comicSettings.keepScreenOn) {
        val previous = view.keepScreenOn
        view.keepScreenOn = comicSettings.keepScreenOn
        onDispose { view.keepScreenOn = previous }
    }
    DisposableEffect(view) {
        val window = view.context.findActivity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }
    LaunchedEffect(view, showSystemBars) {
        val window = view.context.findActivity()?.window ?: return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(window, view)
        if (showSystemBars) controller.show(WindowInsetsCompat.Type.systemBars())
        else controller.hide(WindowInsetsCompat.Type.systemBars())
    }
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
                    is PageState.Ready -> ZoomableComicPage(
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
                    ) { sharperThan -> model.bitmap(comic, index, target = 2048, sharperThan = sharperThan) }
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
        if (comicSettings.warmFilter > 0) {
            Box(
                Modifier.fillMaxSize().background(
                    ComicWarmFilter.copy(alpha = (comicSettings.warmFilter / 100f) * 0.45f),
                ),
            )
        }
        if (comicSettings.brightnessDim > 0) {
            Box(
                Modifier.fillMaxSize().background(
                    ComicDimOverlay.copy(alpha = comicSettings.brightnessDim / 100f),
                ),
            )
        }
        AnimatedVisibility(
            visible = controls && sheet != ComicSheet.SETTINGS,
            modifier = Modifier.align(Alignment.TopCenter),
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(150)),
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(scheme.background, scheme.background, Color.Transparent)))
                    .pointerInput(Unit) {}
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(start = 8.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = back) {
                    Icon(
                        painterResource(R.drawable.ic_arrow_back),
                        stringResource(R.string.back),
                        tint = scheme.onBackground,
                    )
                }
                val currentChapter = comic.chapterFor(pager.currentPage)
                Column(Modifier.weight(1f)) {
                    Text(
                        comic.book.title,
                        color = scheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    currentChapter?.let { chapter ->
                        Text(
                            chapter.title,
                            color = scheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
        AnimatedVisibility(
            visible = controls && sheet != ComicSheet.SETTINGS,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(150)),
        ) {
            val currentPage = pager.currentPage
            val maxIndex = (comic.pages - 1).coerceAtLeast(1)
            val sliderValue = pendingPage ?: currentPage.toFloat()
            val displayedPage = sliderValue.roundToInt().coerceIn(0, comic.pages - 1)
            val percent = ((displayedPage + 1) * 100f / comic.pages).roundToInt()
            val progressDescription = stringResource(R.string.reading_progress)
            Column(
                Modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, scheme.background, scheme.background)))
                    .pointerInput(Unit) {}
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
            ) {
                Slider(
                    value = sliderValue.coerceIn(0f, maxIndex.toFloat()),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = progressDescription },
                    enabled = controls && comic.pages > 1,
                    valueRange = 0f..maxIndex.toFloat(),
                    onValueChange = { pendingPage = it },
                    onValueChangeFinished = {
                        pendingPage?.let { target ->
                            goToPage(target.roundToInt(), false)
                            pendingPage = null
                        }
                    },
                    colors = comicSliderColors(scheme.onBackground),
                )
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        stringResource(R.string.progress, percent),
                        color = scheme.onBackground,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        stringResource(R.string.comic_page_number, displayedPage + 1, comic.pages),
                        color = scheme.onBackground,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                ComicReaderActions(
                    ink = scheme.onBackground,
                    hasChapters = comic.chapters.isNotEmpty(),
                ) { action ->
                    sheet = action
                }
            }
        }
        val activeSheet = sheet
        if (activeSheet != null) {
            val isSettings = activeSheet == ComicSheet.SETTINGS
            val sliderDragging = isSettings && activeSlider != null
            val sheetContainerColor by animateColorAsState(
                targetValue = when {
                    sliderDragging -> Color.Transparent
                    isSettings -> scheme.surfaceContainerLow
                    else -> scheme.background
                },
                animationSpec = tween(140),
                label = "comic sheet container",
            )
            val handleAlpha by animateFloatAsState(
                targetValue = if (sliderDragging) 0f else 1f,
                animationSpec = tween(140),
                label = "comic sheet handle",
            )
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = {
                    activeSlider = null
                    sheet = null
                },
                sheetState = sheetState,
                scrimColor = if (isSettings) Color.Transparent else BottomSheetDefaults.ScrimColor,
                containerColor = sheetContainerColor,
                contentColor = scheme.onBackground,
                dragHandle = {
                    Box(Modifier.graphicsLayer { alpha = handleAlpha }) {
                        BottomSheetDefaults.DragHandle()
                    }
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
                    ComicSheet.PAGES -> ComicPagesSheet(
                        comic = comic,
                        model = model,
                        currentPage = pager.currentPage,
                        bookmarks = bookmarks,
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
    ComicSheet.CHAPTERS to R.drawable.ic_reader_contents,
    ComicSheet.PAGES to R.drawable.ic_full_space_switch,
    ComicSheet.BOOKMARKS to R.drawable.ic_reader_bookmark,
    ComicSheet.SETTINGS to R.drawable.ic_reader_settings,
)

private val comicActionsWithoutChapters = listOf(
    ComicSheet.PAGES to R.drawable.ic_reader_contents,
    ComicSheet.BOOKMARKS to R.drawable.ic_reader_bookmark,
    ComicSheet.SETTINGS to R.drawable.ic_reader_settings,
)

@Composable
private fun ComicReaderActions(ink: Color, hasChapters: Boolean, onClick: (ComicSheet) -> Unit) {
    val style = MaterialTheme.typography.labelMedium
    val actions = if (hasChapters) comicActionsWithChapters else comicActionsWithoutChapters
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        actions.forEach { (action, icon) ->
            val label = stringResource(
                if (action == ComicSheet.SETTINGS) R.string.reading_settings else action.title,
            )
            Column(
                Modifier.weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(MaterialTheme.shapes.small)
                    .clickable(role = Role.Button) { onClick(action) }
                    .padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
            ) {
                Icon(painterResource(icon), null, Modifier.size(24.dp), tint = ink)
                Text(label, color = ink, style = style, textAlign = TextAlign.Center, maxLines = 1)
            }
        }
    }
}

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
private fun ComicPagesSheet(
    comic: Comic,
    model: ComicReaderModel,
    currentPage: Int,
    bookmarks: List<Int>,
    onSelect: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val chapters = comic.chapters
    val initialScrollIndex = remember(chapters, currentPage) {
        if (chapters.isEmpty()) currentPage.coerceAtLeast(0)
        else {
            val chapterIdx = chapters.indexOfFirst { currentPage in it.startPage..it.endPage }.coerceAtLeast(0)
            (currentPage + chapterIdx + 1).coerceAtLeast(0)
        }
    }
    val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = initialScrollIndex)
    val bookmarkSet = remember(bookmarks) { bookmarks.toSet() }
    var previewPage by remember { mutableStateOf<Int?>(null) }
    var lastPreviewPage by remember { mutableStateOf<Int?>(null) }
    var previewThumb by remember { mutableStateOf<Bitmap?>(null) }
    val previewActive = previewPage != null
    val previewAlpha by animateFloatAsState(
        targetValue = if (previewActive) 1f else 0f,
        animationSpec = tween(140, easing = FastOutSlowInEasing),
        label = "comic page preview alpha",
    )
    val previewScale by animateFloatAsState(
        targetValue = if (previewActive) 1f else 0.86f,
        animationSpec = tween(140, easing = FastOutSlowInEasing),
        label = "comic page preview scale",
    )
    val displayedPage = previewPage ?: lastPreviewPage
    var previewFull by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(comic.book.id, previewPage) {
        val target = previewPage ?: return@LaunchedEffect
        previewFull = model.bitmap(comic, target, target = 1024)
    }
    LaunchedEffect(previewActive, previewAlpha <= 0.01f) {
        if (!previewActive && previewAlpha <= 0.01f) previewFull = null
    }
    DisposableEffect(Unit) {
        onDispose {
            previewPage = null
            previewFull = null
        }
    }

    Box(Modifier.fillMaxWidth().fillMaxHeight(0.78f)) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    stringResource(R.string.comic_pages),
                    style = MaterialTheme.typography.titleLarge,
                    color = scheme.onBackground,
                )
                Text(
                    stringResource(R.string.comic_page_number, currentPage + 1, comic.pages),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 88.dp),
                state = gridState,
                userScrollEnabled = !previewActive,
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (chapters.isEmpty()) {
                    items(count = comic.pages, key = { it }) { index ->
                        ComicPageThumbnailCell(
                            comic = comic,
                            model = model,
                            index = index,
                            isCurrent = index == currentPage,
                            isBookmarked = index in bookmarkSet,
                            onSelect = { if (!previewActive) onSelect(it) },
                            onPreviewStart = { page, thumb ->
                                if (lastPreviewPage != page) previewFull = null
                                previewThumb = thumb
                                lastPreviewPage = page
                                previewPage = page
                            },
                            onPreviewEnd = { previewPage = null },
                        )
                    }
                } else {
                    chapters.forEachIndexed { chIndex, chapter ->
                        item(
                            key = "ch-$chIndex-${chapter.startPage}",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            Text(
                                chapter.title,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (currentPage in chapter.startPage..chapter.endPage) scheme.primary else scheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = if (chIndex == 0) 0.dp else 8.dp, bottom = 2.dp),
                            )
                        }
                        items(count = chapter.pageCount, key = { offset -> chapter.startPage + offset }) { offset ->
                            val index = chapter.startPage + offset
                            ComicPageThumbnailCell(
                                comic = comic,
                                model = model,
                                index = index,
                                isCurrent = index == currentPage,
                                isBookmarked = index in bookmarkSet,
                                onSelect = { if (!previewActive) onSelect(it) },
                                onPreviewStart = { page, thumb ->
                                    if (lastPreviewPage != page) previewFull = null
                                    previewThumb = thumb
                                    lastPreviewPage = page
                                    previewPage = page
                                },
                                onPreviewEnd = { previewPage = null },
                            )
                        }
                    }
                }
            }
        }

        if (previewAlpha > 0.01f && displayedPage != null) {
            val previewBitmap = previewFull ?: previewThumb
            val previewChapter = comic.chapterFor(displayedPage)
            Box(
                Modifier.fillMaxSize()
                    .graphicsLayer { alpha = previewAlpha }
                    .background(scheme.background.copy(alpha = 0.92f))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    Modifier.fillMaxSize()
                        .graphicsLayer {
                            scaleX = previewScale
                            scaleY = previewScale
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
                ) {
                    BoxWithConstraints(
                        Modifier.fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (previewBitmap != null) {
                            val ratio = previewBitmap.width.coerceAtLeast(1).toFloat() /
                                previewBitmap.height.coerceAtLeast(1).toFloat()
                            val containerRatio = if (maxHeight > 0.dp) maxWidth / maxHeight else ratio
                            val imageSizeModifier = if (ratio > containerRatio) {
                                Modifier.fillMaxWidth().aspectRatio(ratio)
                            } else {
                                Modifier.fillMaxHeight().aspectRatio(ratio)
                            }
                            Image(
                                bitmap = remember(previewBitmap) { previewBitmap.asImageBitmap() },
                                contentDescription = stringResource(R.string.comic_page_number, displayedPage + 1, comic.pages),
                                modifier = imageSizeModifier
                                    .clip(MaterialTheme.shapes.small)
                                    .border(1.dp, scheme.outlineVariant, MaterialTheme.shapes.small),
                                contentScale = ContentScale.Fit,
                            )
                        }
                    }
                    Column(
                        Modifier.background(scheme.surfaceContainerHigh.copy(alpha = 0.95f), CircleShape)
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            stringResource(R.string.comic_page_number, displayedPage + 1, comic.pages),
                            style = MaterialTheme.typography.labelLarge,
                            color = scheme.onSurface,
                        )
                        if (previewChapter != null) {
                            Text(
                                previewChapter.title,
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ComicPageThumbnailCell(
    comic: Comic,
    model: ComicReaderModel,
    index: Int,
    isCurrent: Boolean,
    isBookmarked: Boolean,
    onSelect: (Int) -> Unit,
    onPreviewStart: (Int, Bitmap?) -> Unit,
    onPreviewEnd: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val description = stringResource(R.string.comic_page_number, index + 1, comic.pages)
    val thumb by produceState<Bitmap?>(initialValue = null, key1 = comic.book.id, key2 = index) {
        value = model.thumbnail(comic, index)
    }
    val latestThumb by rememberUpdatedState(thumb)
    val latestPreviewStart by rememberUpdatedState(onPreviewStart)
    val latestPreviewEnd by rememberUpdatedState(onPreviewEnd)
    Column(
        Modifier.clip(MaterialTheme.shapes.small)
            .pointerInput(index) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val longPress = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    longPress.consume()
                    latestPreviewStart(index, latestThumb)
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                            if (event.changes.none { it.pressed }) break
                        }
                    } finally {
                        latestPreviewEnd()
                    }
                }
            }
            .clickable(role = Role.Button) { onSelect(index) }
            .semantics {
                contentDescription = description
                selected = isCurrent
            }
            .padding(2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            Modifier.fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(MaterialTheme.shapes.extraSmall)
                .background(scheme.surfaceVariant)
                .border(
                    width = if (isCurrent) 2.dp else 1.dp,
                    color = if (isCurrent) scheme.primary else scheme.outlineVariant,
                    shape = MaterialTheme.shapes.extraSmall,
                ),
            contentAlignment = Alignment.Center,
        ) {
            val image = thumb
            if (image != null) {
                Image(
                    bitmap = remember(image) { image.asImageBitmap() },
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                )
            }
            if (isBookmarked) {
                Icon(
                    painterResource(R.drawable.ic_reader_bookmark),
                    contentDescription = stringResource(R.string.bookmark),
                    tint = scheme.tertiary,
                    modifier = Modifier.align(Alignment.TopEnd)
                        .padding(4.dp)
                        .background(scheme.background.copy(alpha = 0.85f), CircleShape)
                        .padding(2.dp)
                        .size(16.dp),
                )
            }
        }
        Text(
            (index + 1).toString(),
            style = MaterialTheme.typography.labelMedium,
            color = if (isCurrent) scheme.primary else scheme.onSurfaceVariant,
        )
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

@Composable
private fun ZoomableComicPage(
    preview: Bitmap,
    label: String,
    toggleLabel: String,
    isCurrentPage: Boolean,
    isPagerScrolling: Boolean,
    rtl: Boolean,
    fitMode: ComicFitMode,
    edgeTapNavigation: Boolean,
    onToggleControls: () -> Unit,
    onTurnPage: (PageTurnDirection) -> Unit,
    onHorizontalPanLockChanged: (Boolean) -> Unit,
    loadDetail: suspend (Int) -> Bitmap?,
) {
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val geometry = remember(viewport, preview) {
        if (viewport.width == 0 || viewport.height == 0) null else ComicZoomGeometry(
            Size(viewport.width.toFloat(), viewport.height.toFloat()),
            Size(preview.width.toFloat(), preview.height.toFloat()),
        )
    }
    val baseScale = remember(geometry, fitMode) {
        when (fitMode) {
            ComicFitMode.FIT_PAGE -> 1f
            ComicFitMode.FIT_WIDTH -> geometry?.fitWidthScale() ?: 1f
            ComicFitMode.FILL_SCREEN -> geometry?.fillScreenScale() ?: 1f
        }
    }
    val restOffset = remember(geometry, baseScale) {
        if (baseScale > 1.01f && geometry != null) Offset(0f, geometry.maxOffset(baseScale).y) else Offset.Zero
    }
    val scope = rememberCoroutineScope()
    val flingDecay = rememberSplineBasedDecay<Float>()
    val scaleAnim = remember(geometry) { Animatable(baseScale) }
    val panX = remember(geometry) { Animatable(restOffset.x) }
    val panY = remember(geometry) { Animatable(restOffset.y) }
    var activeAnimJob by remember(geometry) { mutableStateOf<Job?>(null) }
    var detail by remember(preview) { mutableStateOf<Bitmap?>(null) }
    var detailChecked by remember(preview) { mutableStateOf(false) }

    val currentScale = scaleAnim.value
    val isHorizontallyZoomed = geometry != null && currentScale > 1.01f && geometry.maxOffset(currentScale).x > 1f
    val isMagnified = currentScale > 1.01f
    val isUserZoomed = currentScale > baseScale + 0.05f
    val latestLockChanged by rememberUpdatedState(onHorizontalPanLockChanged)
    val latestRtl by rememberUpdatedState(rtl)
    val latestEdgeTap by rememberUpdatedState(edgeTapNavigation)

    LaunchedEffect(isCurrentPage, isHorizontallyZoomed, isPagerScrolling) {
        if (isCurrentPage && !isPagerScrolling) latestLockChanged(isHorizontallyZoomed)
    }
    LaunchedEffect(geometry, baseScale, restOffset, isCurrentPage) {
        if (geometry == null) return@LaunchedEffect
        activeAnimJob?.cancel()
        val limit = geometry.maxOffset(baseScale)
        scaleAnim.updateBounds(1f, COMIC_MAX_ZOOM_SCALE)
        panX.updateBounds(-limit.x, limit.x)
        panY.updateBounds(-limit.y, limit.y)
        scaleAnim.snapTo(baseScale)
        panX.snapTo(restOffset.x)
        panY.snapTo(restOffset.y)
    }
    LaunchedEffect(isMagnified, preview) {
        if (isMagnified && !detailChecked) {
            detail = loadDetail(maxOf(preview.width, preview.height))
            detailChecked = true
        }
    }

    val animateZoomTo: (Float, Offset, Int) -> Unit = remember(geometry, scope) {
        { targetScale, targetOffset, durationMs ->
            if (geometry != null) {
                activeAnimJob?.cancel()
                val clampedScale = targetScale.coerceIn(1f, COMIC_MAX_ZOOM_SCALE)
                val clampedOffset = geometry.clamp(targetOffset, clampedScale)
                val boundScale = maxOf(scaleAnim.value, clampedScale)
                val boundLimit = geometry.maxOffset(boundScale)
                panX.updateBounds(-boundLimit.x, boundLimit.x)
                panY.updateBounds(-boundLimit.y, boundLimit.y)
                activeAnimJob = scope.launch {
                    val spec = tween<Float>(durationMillis = durationMs, easing = FastOutSlowInEasing)
                    val sJob = launch { scaleAnim.animateTo(clampedScale, spec) }
                    val xJob = launch { panX.animateTo(clampedOffset.x, spec) }
                    val yJob = launch { panY.animateTo(clampedOffset.y, spec) }
                    sJob.join()
                    xJob.join()
                    yJob.join()
                    val finalLimit = geometry.maxOffset(clampedScale)
                    panX.updateBounds(-finalLimit.x, finalLimit.x)
                    panY.updateBounds(-finalLimit.y, finalLimit.y)
                }
            }
        }
    }

    val toggleZoom by rememberUpdatedState<(Offset) -> Boolean> { point ->
        when {
            geometry == null -> false
            scaleAnim.value > baseScale + 0.05f -> {
                animateZoomTo(baseScale, restOffset, 220)
                true
            }
            geometry.contains(point) -> {
                val targetScale = maxOf(COMIC_ZOOM_SCALE, baseScale * 2f).coerceAtMost(COMIC_MAX_ZOOM_SCALE)
                animateZoomTo(targetScale, geometry.focus(point, targetScale), 290)
                true
            }
            else -> false
        }
    }
    val handleTap by rememberUpdatedState<(Offset) -> Unit> { point ->
        if (latestEdgeTap && !isUserZoomed) {
            val direction = edgeTapTurnDirection(
                x = point.x.toDouble(),
                width = viewport.width.toDouble(),
                rtl = latestRtl,
            )
            if (direction != null) {
                onTurnPage(direction)
                return@rememberUpdatedState
            }
        }
        onToggleControls()
    }
    val toggleControls by rememberUpdatedState(onToggleControls)
    val zoomAction = stringResource(if (isMagnified) R.string.comic_zoom_out else R.string.comic_zoom_in)
    val zoomDescription = stringResource(if (isMagnified) R.string.comic_zoomed else R.string.comic_fit_page)

    val transformModifier = if (geometry != null) Modifier.pointerInput(geometry, flingDecay, baseScale) {
        val velocityTracker = VelocityTracker()
        val touchSlop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            activeAnimJob?.cancel()
            activeAnimJob = null
            velocityTracker.resetTracking()
            velocityTracker.addPointerInputChange(down)

            var activeScale = scaleAnim.value
            var activeOffset = Offset(panX.value, panY.value)
            var pastSlop = false
            var wasPinch = false
            var dragRejected = false
            var accumulatedPan = Offset.Zero

            while (true) {
                val event = awaitPointerEvent()
                val pressed = event.changes.filter { it.pressed }
                if (pressed.isEmpty()) break

                if (pressed.size >= 2) {
                    wasPinch = true
                    pastSlop = true
                    val zoomChange = event.calculateZoom()
                    val panChange = event.calculatePan()
                    val centroid = event.calculateCentroid(useCurrent = true)
                    if (abs(1f - zoomChange) > 0.001f || panChange != Offset.Zero) {
                        val nextScale = (activeScale * zoomChange).coerceIn(1f, COMIC_MAX_ZOOM_SCALE)
                        val nextOffset = geometry.pinchOffset(
                            currentOffset = activeOffset,
                            currentScale = activeScale,
                            targetScale = nextScale,
                            centroid = centroid,
                            panChange = panChange,
                        )
                        activeScale = nextScale
                        activeOffset = nextOffset
                        val limit = geometry.maxOffset(nextScale)
                        val snapX = nextOffset.x
                        val snapY = nextOffset.y
                        panX.updateBounds(-limit.x, limit.x)
                        panY.updateBounds(-limit.y, limit.y)
                        scope.launch { scaleAnim.snapTo(nextScale) }
                        scope.launch { panX.snapTo(snapX) }
                        scope.launch { panY.snapTo(snapY) }
                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                    }
                } else if (!wasPinch && !dragRejected) {
                    val change = pressed.first()
                    val maxOff = geometry.maxOffset(activeScale)
                    val canPanX = maxOff.x > 1f
                    val canPanY = maxOff.y > 1f
                    if (!canPanX && !canPanY) {
                        dragRejected = true
                        continue
                    }
                    val panChange = event.calculatePan()
                    accumulatedPan += panChange
                    if (!pastSlop) {
                        if (accumulatedPan.getDistance() > touchSlop) {
                            // In fit-width mode (no horizontal overflow), let horizontal swipes turn pages.
                            if (!canPanX && abs(accumulatedPan.x) > abs(accumulatedPan.y)) {
                                dragRejected = true
                                continue
                            }
                            pastSlop = true
                            val limit = geometry.maxOffset(activeScale)
                            panX.updateBounds(-limit.x, limit.x)
                            panY.updateBounds(-limit.y, limit.y)
                            activeOffset = geometry.clamp(activeOffset + accumulatedPan, activeScale)
                            val snapX = activeOffset.x
                            val snapY = activeOffset.y
                            scope.launch { panX.snapTo(snapX) }
                            scope.launch { panY.snapTo(snapY) }
                            velocityTracker.addPointerInputChange(change)
                            change.consume()
                        }
                    } else {
                        velocityTracker.addPointerInputChange(change)
                        activeOffset = geometry.clamp(activeOffset + panChange, activeScale)
                        val snapX = activeOffset.x
                        val snapY = activeOffset.y
                        scope.launch { panX.snapTo(snapX) }
                        scope.launch { panY.snapTo(snapY) }
                        change.consume()
                    }
                }
            }

            if (wasPinch && baseScale <= 1.01f && activeScale < 1.08f) {
                animateZoomTo(1f, Offset.Zero, 180)
            } else if (pastSlop && !wasPinch) {
                val finalTarget = activeOffset
                val finalScale = activeScale
                val limit = geometry.maxOffset(finalScale)
                val velocity = velocityTracker.calculateVelocity()
                val shouldFlingX = limit.x > 1f && abs(velocity.x) > COMIC_MIN_FLING_VELOCITY_PX
                val shouldFlingY = limit.y > 1f && abs(velocity.y) > COMIC_MIN_FLING_VELOCITY_PX
                if (shouldFlingX || shouldFlingY) {
                    activeAnimJob = scope.launch {
                        panX.updateBounds(-limit.x, limit.x)
                        panY.updateBounds(-limit.y, limit.y)
                        if (shouldFlingX) {
                            launch {
                                panX.snapTo(finalTarget.x)
                                panX.animateDecay(velocity.x, flingDecay)
                            }
                        }
                        if (shouldFlingY) {
                            launch {
                                panY.snapTo(finalTarget.y)
                                panY.animateDecay(velocity.y, flingDecay)
                            }
                        }
                    }
                }
            }
        }
    } else Modifier

    Box(Modifier.fillMaxSize()
        .clipToBounds()
        .onSizeChanged { viewport = it }
        .semantics {
            contentDescription = label
            stateDescription = zoomDescription
            onClick(label = toggleLabel) { toggleControls(); true }
            customActions = listOf(
                CustomAccessibilityAction(zoomAction) {
                    geometry?.let { toggleZoom(it.center) } ?: false
                },
            )
        }
        .pointerInput(Unit) {
            detectTapGestures(onTap = { handleTap(it) }, onDoubleTap = { toggleZoom(it) })
        }
        .then(transformModifier)) {
        val bitmap = detail ?: preview
        Image(
            bitmap = remember(bitmap) { bitmap.asImageBitmap() },
            contentDescription = null,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                val zoom = scaleAnim.value
                val translation = geometry?.clamp(Offset(panX.value, panY.value), zoom) ?: Offset.Zero
                scaleX = zoom
                scaleY = zoom
                translationX = translation.x
                translationY = translation.y
            },
            contentScale = ContentScale.Fit,
        )
    }
}

private const val COMIC_MIN_FLING_VELOCITY_PX = 50f
private const val COMIC_THUMBNAIL_TARGET_PX = 220
private const val MAX_COMIC_DIM_PERCENT = 70
private const val MAX_COMIC_WARM_FILTER_PERCENT = 50

private sealed interface PageState {
    data object Loading : PageState
    data object Failed : PageState
    data class Ready(val bitmap: Bitmap) : PageState
}

@Composable
private fun comicSliderColors(ink: Color) = SliderDefaults.colors(
    thumbColor = ink,
    activeTrackColor = ink,
    inactiveTrackColor = ink.copy(alpha = 0.16f),
    activeTickColor = Color.Transparent,
    inactiveTickColor = Color.Transparent,
)

@Composable
private fun ComicSettingsSheet(
    themeSettings: AppThemeSettings,
    comicSettings: ComicSettings,
    rtl: Boolean,
    activeSlider: ActiveComicSlider?,
    onActiveSliderChange: (ActiveComicSlider, Boolean) -> Unit,
    onThemeChange: (AppThemeSettings) -> Unit,
    onComicSettingsChange: (ComicSettings) -> Unit,
    onRtlChange: (Boolean) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val styles = MaterialTheme.typography
    val systemDark = isSystemInDarkTheme()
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

        Text(
            stringResource(R.string.comic_section_theme),
            dimInactiveModifier.padding(top = 4.dp),
            style = styles.labelLarge,
            color = scheme.primary,
        )
        val rows = listOf(
            listOf(AppThemeMode.SYSTEM, AppThemeMode.LIGHT),
            listOf(AppThemeMode.DARK, AppThemeMode.BLACK),
        )
        Column(dimInactiveModifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            rows.forEach { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { mode ->
                        ComicThemeModeTile(
                            mode = mode,
                            isSelected = themeSettings.mode == mode,
                            modifier = Modifier.weight(1f),
                            onClick = { onThemeChange(themeSettings.copy(mode = mode)) },
                        )
                    }
                }
            }
        }
        Row(
            dimInactiveModifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            AppPalette.entries.forEach { palette ->
                val label = when (palette) {
                    AppPalette.LIBRARY -> R.string.appearance_palette_library
                    AppPalette.PARCHMENT -> R.string.appearance_palette_parchment
                    AppPalette.ARCHIVE -> R.string.appearance_palette_archive
                    AppPalette.INK -> R.string.appearance_palette_ink
                }
                val isSelected = themeSettings.palette == palette
                val previewScheme = remember(palette, themeSettings.mode, systemDark) {
                    AppThemeSettings(themeSettings.mode, palette).colorScheme(systemDark)
                }
                Column(
                    Modifier.weight(1f)
                        .clip(MaterialTheme.shapes.medium)
                        .clickable(role = Role.RadioButton) { onThemeChange(themeSettings.copy(palette = palette)) }
                        .semantics { selected = isSelected }
                        .padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.size(48.dp)
                            .then(if (isSelected) Modifier.border(2.dp, scheme.primary, CircleShape) else Modifier)
                            .padding(4.dp)
                            .clip(CircleShape)
                            .background(previewScheme.background)
                            .border(1.dp, previewScheme.outlineVariant, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.size(16.dp)
                                .clip(CircleShape)
                                .background(previewScheme.primary),
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(label),
                        style = styles.labelMedium,
                        color = if (isSelected) scheme.onSurface else scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Text(
            stringResource(R.string.comic_section_display),
            dimInactiveModifier.padding(top = 8.dp),
            style = styles.labelLarge,
            color = scheme.primary,
        )
        ComicSettingSlider(
            label = stringResource(R.string.comic_dim_label),
            value = comicSettings.brightnessDim,
            range = 0..MAX_COMIC_DIM_PERCENT,
            steps = 13,
            isActive = activeSlider == ActiveComicSlider.DIM,
            contentAlpha = if (activeSlider == null || activeSlider == ActiveComicSlider.DIM) 1f else otherAlpha,
            onDraggingChanged = { onActiveSliderChange(ActiveComicSlider.DIM, it) },
            onChange = { onComicSettingsChange(comicSettings.copy(brightnessDim = ((it / 5) * 5).coerceIn(0, MAX_COMIC_DIM_PERCENT))) },
        )
        ComicSettingSlider(
            label = stringResource(R.string.comic_warm_filter_label),
            value = comicSettings.warmFilter,
            range = 0..MAX_COMIC_WARM_FILTER_PERCENT,
            steps = 9,
            isActive = activeSlider == ActiveComicSlider.WARM,
            contentAlpha = if (activeSlider == null || activeSlider == ActiveComicSlider.WARM) 1f else otherAlpha,
            onDraggingChanged = { onActiveSliderChange(ActiveComicSlider.WARM, it) },
            onChange = { onComicSettingsChange(comicSettings.copy(warmFilter = ((it / 5) * 5).coerceIn(0, MAX_COMIC_WARM_FILTER_PERCENT))) },
        )
        Box(dimInactiveModifier) {
            ComicSettingSwitchRow(
                label = stringResource(R.string.comic_keep_screen_on),
                description = stringResource(R.string.comic_keep_screen_on_hint),
                checked = comicSettings.keepScreenOn,
            ) { onComicSettingsChange(comicSettings.copy(keepScreenOn = it)) }
        }

        Text(
            stringResource(R.string.page_turning_label),
            dimInactiveModifier.padding(top = 8.dp),
            style = styles.labelLarge,
            color = scheme.primary,
        )
        Text(
            stringResource(R.string.comic_reading_direction),
            dimInactiveModifier,
            style = styles.bodyLarge,
            color = scheme.onBackground,
        )
        Box(dimInactiveModifier) {
            ComicSegmentedRow(
                options = listOf(false to R.string.comic_direction_ltr, true to R.string.comic_direction_rtl),
                selected = rtl,
                onSelect = onRtlChange,
            )
        }
        Text(
            stringResource(R.string.comic_fit_mode),
            dimInactiveModifier.padding(top = 4.dp),
            style = styles.bodyLarge,
            color = scheme.onBackground,
        )
        Box(dimInactiveModifier) {
            ComicSegmentedRow(
                options = ComicFitMode.entries.map { it to it.shortLabel },
                selected = comicSettings.fitMode,
                onSelect = { onComicSettingsChange(comicSettings.copy(fitMode = it)) },
            )
        }
        Box(dimInactiveModifier) {
            ComicSettingSwitchRow(
                label = stringResource(R.string.page_turn_edge_tap),
                description = stringResource(R.string.page_turn_edge_tap_hint),
                checked = comicSettings.edgeTapNavigation,
            ) { onComicSettingsChange(comicSettings.copy(edgeTapNavigation = it)) }
        }
        Box(dimInactiveModifier) {
            ComicSettingSwitchRow(
                label = stringResource(R.string.page_turn_volume_keys),
                description = stringResource(R.string.page_turn_volume_keys_hint),
                checked = comicSettings.volumeKeyNavigation,
            ) { onComicSettingsChange(comicSettings.copy(volumeKeyNavigation = it)) }
        }
    }
}

@Composable
private fun <T> ComicSegmentedRow(
    options: List<Pair<T, Int>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, (value, labelRes) ->
            SegmentedButton(
                selected = selected == value,
                onClick = { onSelect(value) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = scheme.primaryContainer,
                    activeContentColor = scheme.onPrimaryContainer,
                    activeBorderColor = scheme.primary.copy(alpha = 0.5f),
                    inactiveContainerColor = Color.Transparent,
                    inactiveContentColor = scheme.onSurfaceVariant,
                    inactiveBorderColor = scheme.outlineVariant,
                ),
                label = {
                    Text(
                        stringResource(labelRes),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
        }
    }
}

@Composable
private fun ComicSettingSlider(
    label: String,
    value: Int,
    range: IntRange,
    steps: Int,
    isActive: Boolean,
    contentAlpha: Float,
    onDraggingChanged: (Boolean) -> Unit,
    onChange: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val interactionSource = remember { MutableInteractionSource() }
    val isDragged by interactionSource.collectIsDraggedAsState()
    val latestDraggingChanged by rememberUpdatedState(onDraggingChanged)
    LaunchedEffect(isDragged) {
        latestDraggingChanged(isDragged)
    }
    DisposableEffect(Unit) {
        onDispose { latestDraggingChanged(false) }
    }
    val backdrop by animateColorAsState(
        targetValue = if (isActive) scheme.surfaceContainerLow.copy(alpha = 0.90f) else Color.Transparent,
        animationSpec = tween(140),
        label = "comic slider backdrop",
    )
    Column(
        Modifier.fillMaxWidth()
            .graphicsLayer { alpha = contentAlpha }
            .clip(MaterialTheme.shapes.large)
            .background(backdrop)
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = MaterialTheme.typography.bodyLarge, color = scheme.onBackground)
            Text(
                stringResource(R.string.progress, value),
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
            )
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = steps,
            interactionSource = interactionSource,
            colors = comicSliderColors(scheme.onBackground),
        )
    }
}

@Composable
private fun ComicThemeModeTile(
    mode: AppThemeMode,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val label = when (mode) {
        AppThemeMode.SYSTEM -> R.string.appearance_mode_system
        AppThemeMode.LIGHT -> R.string.appearance_mode_light
        AppThemeMode.DARK -> R.string.appearance_mode_dark
        AppThemeMode.BLACK -> R.string.appearance_mode_black
    }
    val container by animateColorAsState(
        targetValue = if (isSelected) scheme.primaryContainer else scheme.surfaceContainerHigh,
        animationSpec = tween(150),
        label = "comic theme mode bg",
    )
    val content by animateColorAsState(
        targetValue = if (isSelected) scheme.onPrimaryContainer else scheme.onSurface,
        animationSpec = tween(150),
        label = "comic theme mode fg",
    )
    Box(
        modifier.heightIn(min = 48.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(container)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics { selected = isSelected }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            stringResource(label),
            style = MaterialTheme.typography.labelLarge,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ComicSettingSwitchRow(
    label: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(MaterialTheme.shapes.small)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, color = scheme.onSurface, style = MaterialTheme.typography.bodyLarge)
            Text(description, color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = scheme.onPrimary,
                checkedTrackColor = scheme.primary,
                checkedBorderColor = scheme.primary,
                uncheckedThumbColor = scheme.outline,
                uncheckedTrackColor = scheme.surfaceContainerHighest,
                uncheckedBorderColor = scheme.outline,
            ),
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
