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
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.readly.R
import com.example.readly.data.library.AppThemeStore
import com.example.readly.data.library.BookFormat
import com.example.readly.data.library.BookRepository
import com.example.readly.data.library.PdfSearchRepository
import com.example.readly.data.pdf.PdfBriefStore
import com.example.readly.domain.pdf.NormalizedPdfRect
import com.example.readly.domain.pdf.PDF_QUERY_LIMIT
import com.example.readly.domain.pdf.PdfDocumentText
import com.example.readly.domain.pdf.PdfOutlineItem
import com.example.readly.domain.pdf.PdfTextMatcher
import com.example.readly.feature.profile.ProfileActivity
import com.example.readly.ui.theme.AppThemeSettings
import com.example.readly.ui.theme.PdfSearchHighlight
import com.example.readly.ui.theme.ReadlyTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

class PdfReaderActivity : ComponentActivity() {
    private val model by viewModels<PdfReaderModel>()
    private var hasDocument = false
    private var sheetOpen = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(ReaderActivity.BOOK_ID)
        val document = id?.let(model::document)
        if (document == null) {
            finish()
            return
        }
        hasDocument = true
        enableEdgeToEdge()
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        applyWindowBrightness(window, model.settings.brightness)
        setContent {
            ReadlyTheme {
                PdfReader(
                    document = document,
                    model = model,
                    onBrightnessChange = { applyWindowBrightness(window, it) },
                    onSheetOpenChanged = { sheetOpen = it },
                    onBack = ::finish,
                )
            }
        }
    }

    private fun shouldHandleVolumeKeys(): Boolean =
        hasDocument && !sheetOpen && model.settings.volumeKeyNavigation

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

private enum class PdfSheet {
    OUTLINE,
    PAGES,
    SETTINGS,
}

internal data class PdfDocumentState(val id: String, val title: String, val pages: Int, val start: Int)

internal data class PdfSettings(
    val brightness: Int = BRIGHTNESS_SYSTEM,
    val brightnessDim: Int = 0,
    val warmFilter: Int = 0,
    val keepScreenOn: Boolean = false,
    val rtl: Boolean = false,
    val fitMode: PageFitMode = PageFitMode.FIT_PAGE,
    val edgeTapNavigation: Boolean = true,
    val volumeKeyNavigation: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("brightness", brightness)
        .put("brightnessDim", brightnessDim)
        .put("warmFilter", warmFilter)
        .put("keepScreenOn", keepScreenOn)
        .put("rtl", rtl)
        .put("fitMode", fitMode.name)
        .put("edgeTapNavigation", edgeTapNavigation)
        .put("volumeKeyNavigation", volumeKeyNavigation)

    companion object {
        fun from(json: JSONObject): PdfSettings {
            val rawBrightness = json.optInt("brightness", BRIGHTNESS_SYSTEM)
            val brightness = if (rawBrightness < 0) BRIGHTNESS_SYSTEM else {
                rawBrightness.coerceIn(MIN_READER_BRIGHTNESS, MAX_READER_BRIGHTNESS)
            }
            return PdfSettings(
                brightness = brightness,
                brightnessDim = json.optInt("brightnessDim", 0).coerceIn(0, MAX_SCREEN_DIM_PERCENT),
                warmFilter = json.optInt("warmFilter", 0).coerceIn(0, MAX_WARM_FILTER_PERCENT),
                keepScreenOn = json.optBoolean("keepScreenOn", false),
                rtl = json.optBoolean("rtl", false),
                fitMode = PageFitMode.entries.find { it.name == json.optString("fitMode") } ?: PageFitMode.FIT_PAGE,
                edgeTapNavigation = json.optBoolean("edgeTapNavigation", true),
                volumeKeyNavigation = json.optBoolean("volumeKeyNavigation", false),
            )
        }
    }
}

internal class PdfReaderModel(app: Application) : AndroidViewModel(app) {
    private val repository = BookRepository(app)
    private val search = PdfSearchRepository(app, repository)
    val question = PdfQuestionController(app, repository, viewModelScope)
    val briefs = PdfBriefController(app, PdfBriefStore(app, repository), viewModelScope)
    private val thumbnails = LruCache<Pair<String, Int>, Bitmap>(64)
    private val highlightCache = LruCache<Triple<String, Int, String>, List<NormalizedPdfRect>>(64)
    private val thumbnailLimiter = Semaphore(2)
    private var searchJob: Job? = null
    private var outlineLoadedId: String? = null

    val searchAvailable: Boolean get() = search.available
    var searchState by mutableStateOf(PdfSearchUiState())
        private set
    var activeSearchQuery by mutableStateOf<String?>(null)
        private set
    var settings by mutableStateOf(PdfSettings.from(repository.pdfSettings()))
        private set
    var outline by mutableStateOf<List<PdfOutlineItem>>(emptyList())
        private set
    var outlineLoading by mutableStateOf(false)
        private set

    private val _pageTurns = MutableSharedFlow<PageTurnDirection>(extraBufferCapacity = 1)
    val pageTurns = _pageTurns.asSharedFlow()

    fun updateSettings(next: PdfSettings) {
        settings = next
        repository.savePdfSettings(next.toJson())
    }

    fun requestPageTurn(direction: PageTurnDirection) {
        _pageTurns.tryEmit(direction)
    }

    fun loadOutline(id: String) {
        if (outlineLoadedId == id) return
        outlineLoadedId = id
        outlineLoading = true
        viewModelScope.launch {
            outline = try {
                repository.pdfOutline(id)
            } catch (_: IOException) {
                emptyList()
            } finally {
                outlineLoading = false
            }
        }
    }

    fun searchText(id: String, input: String, debounce: Boolean = true) {
        searchJob?.cancel()
        val query = input.take(PDF_QUERY_LIMIT)
        val shouldSearch = searchAvailable && !PdfTextMatcher(query).isEmpty
        if (!shouldSearch) {
            activeSearchQuery = null
            highlightCache.evictAll()
        }
        searchState = PdfSearchUiState(query = query, searching = shouldSearch)
        if (!shouldSearch) return
        searchJob = viewModelScope.launch {
            if (debounce) delay(300)
            try {
                search.search(id, query).collect { progress -> searchState = searchState.copy(progress = progress) }
                searchState = searchState.copy(searching = false, finished = true)
            } catch (_: IOException) {
                searchState = searchState.copy(searching = false, error = true)
            }
        }
    }

    fun activateSearchHighlights() {
        val query = searchState.query.trim()
        activeSearchQuery = if (!PdfTextMatcher(query).isEmpty) query else null
    }

    suspend fun highlightsForPage(
        id: String,
        index: Int,
        queryOverride: String? = null,
    ): List<NormalizedPdfRect> {
        val query = (queryOverride ?: activeSearchQuery) ?: return emptyList()
        if (!searchAvailable || PdfTextMatcher(query).isEmpty) return emptyList()
        val hitTerms = searchState.progress.hits.firstOrNull { it.page == index }?.terms.orEmpty()
        val terms = (hitTerms + query).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val cacheKey = Triple(id, index, terms.joinToString("\n"))
        highlightCache[cacheKey]?.let { return it }
        return try {
            repository.pdfPageHighlights(id, index, terms).also {
                highlightCache.put(cacheKey, it)
            }
        } catch (_: IOException) {
            emptyList()
        }
    }

    fun clearSearch() {
        searchJob?.cancel()
        activeSearchQuery = null
        highlightCache.evictAll()
        searchState = PdfSearchUiState()
    }

    fun document(id: String): PdfDocumentState? {
        val book = repository.book(id)?.takeIf { it.format == BookFormat.PDF } ?: return null
        val count = repository.pdfPageCount(id).takeIf { it > 0 } ?: return null
        return PdfDocumentState(id, book.title, count, (repository.pdfPosition(id) ?: 0).coerceIn(0, count - 1))
    }

    suspend fun page(id: String, index: Int, target: Int = 2304) = repository.pdfPage(id, index, target)

    suspend fun thumbnail(id: String, index: Int): Bitmap? {
        val key = id to index
        thumbnails[key]?.let { return it }
        return thumbnailLimiter.withPermit {
            thumbnails[key]?.let { return@withPermit it }
            try {
                repository.pdfPage(id, index, VISUAL_THUMBNAIL_TARGET_PX).also {
                    thumbnails.put(key, it)
                }
            } catch (_: IOException) {
                null
            }
        }
    }

    fun viewed(id: String, index: Int) = repository.savePdfPosition(id, index)

    override fun onCleared() {
        thumbnails.evictAll()
        highlightCache.evictAll()
    }
}

private val pdfReaderActions = listOf(
    VisualReaderAction(PdfSheet.OUTLINE, R.drawable.ic_reader_contents, R.string.contents),
    VisualReaderAction(PdfSheet.PAGES, R.drawable.ic_full_space_switch, R.string.comic_pages),
    VisualReaderAction(PdfSheet.SETTINGS, R.drawable.ic_reader_settings, R.string.reading_settings),
)

@Composable
private fun PdfReader(
    document: PdfDocumentState,
    model: PdfReaderModel,
    onBrightnessChange: (Int) -> Unit,
    onSheetOpenChanged: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val themeSettings by AppThemeStore.observe(context).collectAsState()
    val pdfSettings = model.settings
    val pager = rememberPagerState(initialPage = document.start) { document.pages }
    val scope = rememberCoroutineScope()
    val current = pager.settledPage
    var showControls by rememberSaveable { mutableStateOf(true) }
    var sheet by rememberSaveable { mutableStateOf<PdfSheet?>(null) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var questionOpen by rememberSaveable(document.id) { mutableStateOf(false) }
    var briefsOpen by rememberSaveable(document.id) { mutableStateOf(false) }
    var activeSlider by remember { mutableStateOf<ActiveDisplaySlider?>(null) }
    var horizontalLockedPage by remember { mutableStateOf<Int?>(null) }
    var requestedPage by remember { mutableStateOf<Float?>(null) }

    val questionDocument = model.question.document
    val questionAvailable = questionDocument is PdfDocumentText.Ready || questionDocument == PdfDocumentText.TooLarge
    val briefsAvailable = questionAvailable || model.briefs.saved.isNotEmpty()
    val aiOpen = (questionAvailable && questionOpen) || (briefsAvailable && briefsOpen)
    val anyOverlayOpen = sheet != null || searchOpen || aiOpen
    val activeOutlineIndex = remember(model.outline, pager.currentPage) {
        model.outline.indexOfLast { it.page <= pager.currentPage }
    }
    val currentSectionTitle = model.outline.getOrNull(activeOutlineIndex)?.title

    ReaderSystemBarsEffect(
        showSystemBars = showControls || anyOverlayOpen,
        keepScreenOn = pdfSettings.keepScreenOn,
    )
    LaunchedEffect(document.id) {
        model.loadOutline(document.id)
        model.briefs.load(document.id)
        if (model.searchAvailable) model.question.load(document.id)
    }
    LaunchedEffect(sheet, anyOverlayOpen) {
        if (sheet != PdfSheet.SETTINGS) activeSlider = null
        onSheetOpenChanged(anyOverlayOpen)
    }
    LaunchedEffect(showControls, anyOverlayOpen, requestedPage != null) {
        if (showControls && !anyOverlayOpen && requestedPage == null) {
            delay(5.seconds)
            showControls = false
        }
    }
    LaunchedEffect(pager.currentPage) {
        if (horizontalLockedPage != pager.currentPage) horizontalLockedPage = null
    }

    val goTo: (Int, Boolean) -> Unit = remember(pager, document.pages, scope) {
        { index, animate ->
            val target = index.coerceIn(0, document.pages - 1)
            horizontalLockedPage = null
            if (target != pager.currentPage) {
                scope.launch {
                    if (animate && (target == pager.currentPage - 1 || target == pager.currentPage + 1)) {
                        pager.animateScrollToPage(target)
                    } else {
                        pager.scrollToPage(target)
                    }
                }
            }
        }
    }
    val turnBy: (PageTurnDirection) -> Unit = remember(pager, document.pages, goTo) {
        { direction ->
            val target = when (direction) {
                PageTurnDirection.FORWARD -> pager.currentPage + 1
                PageTurnDirection.BACKWARD -> pager.currentPage - 1
            }
            if (target in 0 until document.pages) goTo(target, true)
        }
    }
    LaunchedEffect(model, turnBy) {
        model.pageTurns.collect { direction ->
            turnBy(direction)
        }
    }

    val searchHits = model.searchState.progress.hits
    val activeQuery = model.activeSearchQuery
    val activeHitPosition = remember(searchHits, pager.currentPage) {
        searchHits.indexOfFirst { it.page == pager.currentPage }
    }

    if (!aiOpen) Box(Modifier.fillMaxSize().background(scheme.background)) {
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxSize(),
            reverseLayout = pdfSettings.rtl,
            userScrollEnabled = horizontalLockedPage == null,
        ) { index ->
            val active = index == current && !pager.isScrollInProgress
            PdfPage(
                document = document,
                index = index,
                model = model,
                active = active,
                isCurrentPage = pager.currentPage == index,
                isPagerScrolling = pager.isScrollInProgress,
                activeSearchQuery = activeQuery,
                hitTermsCount = searchHits.firstOrNull { it.page == index }?.terms?.size ?: 0,
                rtl = pdfSettings.rtl,
                fitMode = pdfSettings.fitMode,
                edgeTapNavigation = pdfSettings.edgeTapNavigation,
                onToggleControls = { if (active) showControls = !showControls },
                onTurnPage = { direction -> if (active) turnBy(direction) },
                onHorizontalPanLockChanged = { locked ->
                    if (locked && pager.currentPage == index && !pager.isScrollInProgress) {
                        horizontalLockedPage = index
                    } else if (!locked && horizontalLockedPage == index) {
                        horizontalLockedPage = null
                    }
                },
            )
        }
        VisualDisplayOverlay(
            brightnessDim = pdfSettings.brightnessDim,
            warmFilter = pdfSettings.warmFilter,
        )
        AnimatedVisibility(
            visible = !activeQuery.isNullOrBlank() && !searchOpen && !showControls && sheet == null,
            modifier = Modifier.align(Alignment.TopCenter),
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(150)),
        ) {
            PdfSearchNavigationBar(
                query = activeQuery.orEmpty(),
                hitPosition = activeHitPosition,
                hitCount = searchHits.size,
                hasPrev = searchHits.isNotEmpty() && (activeHitPosition > 0 || searchHits.any { it.page < pager.currentPage }),
                hasNext = searchHits.isNotEmpty() && (
                    (activeHitPosition in 0 until searchHits.lastIndex) ||
                        searchHits.any { it.page > pager.currentPage }
                    ),
                onOpenSheet = { searchOpen = true },
                onPrev = {
                    val prev = searchHits.lastOrNull { it.page < pager.currentPage }
                    if (prev != null) goTo(prev.page, false)
                },
                onNext = {
                    val next = searchHits.firstOrNull { it.page > pager.currentPage }
                    if (next != null) goTo(next.page, false)
                },
                onClear = { model.clearSearch() },
                modifier = Modifier
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        VisualReaderTopBar(
            visible = showControls && sheet != PdfSheet.SETTINGS,
            title = document.title,
            subtitle = currentSectionTitle,
            onBack = onBack,
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            if (!activeQuery.isNullOrBlank()) {
                IconButton(onClick = { model.clearSearch() }) {
                    Icon(
                        painterResource(R.drawable.ic_close),
                        contentDescription = stringResource(R.string.pdf_search_clear),
                        tint = scheme.onBackground,
                    )
                }
            }
            if (briefsAvailable) {
                IconButton(onClick = { briefsOpen = true }) {
                    Icon(
                        painterResource(R.drawable.ic_profile_ai),
                        contentDescription = stringResource(R.string.pdf_briefs_title),
                        tint = scheme.onBackground,
                    )
                }
            }
            IconButton(onClick = {
                questionOpen = false
                searchOpen = true
            }) {
                Icon(
                    painterResource(R.drawable.ic_search),
                    contentDescription = stringResource(R.string.pdf_search_title),
                    tint = scheme.onBackground,
                )
            }
        }
        VisualReaderBottomBar(
            visible = showControls && sheet != PdfSheet.SETTINGS,
            currentPage = pager.currentPage,
            pageCount = document.pages,
            pendingPage = requestedPage,
            onPendingPageChange = { requestedPage = it },
            onCommitPage = { target ->
                goTo(target, false)
                requestedPage = null
            },
            actions = pdfReaderActions,
            onAction = { sheet = it },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }

    val activeSheet = sheet
    if (activeSheet != null) {
        val isSettings = activeSheet == PdfSheet.SETTINGS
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
                PdfSheet.OUTLINE -> PdfOutlineSheet(
                    items = model.outline,
                    loading = model.outlineLoading,
                    activeIndex = activeOutlineIndex,
                    onSelect = { page ->
                        goTo(page, false)
                        sheet = null
                        showControls = false
                    },
                )
                PdfSheet.PAGES -> PageGridSheet(
                    documentKey = document.id,
                    pageCount = document.pages,
                    currentPage = pager.currentPage,
                    sectionTitleFor = { page ->
                        model.outline.lastOrNull { it.page <= page }?.title
                    },
                    loadThumbnail = { index -> model.thumbnail(document.id, index) },
                    loadPreview = { index ->
                        try {
                            model.page(document.id, index, target = VISUAL_PREVIEW_TARGET_PX)
                        } catch (_: IOException) {
                            null
                        }
                    },
                    onSelect = { page ->
                        goTo(page, false)
                        sheet = null
                        showControls = false
                    },
                )
                PdfSheet.SETTINGS -> PdfSettingsSheet(
                    themeSettings = themeSettings,
                    pdfSettings = pdfSettings,
                    activeSlider = activeSlider,
                    onActiveSliderChange = { slider, dragging ->
                        if (dragging) activeSlider = slider
                        else if (activeSlider == slider) activeSlider = null
                    },
                    onThemeChange = { next -> AppThemeStore.update(context, next) },
                    onPdfSettingsChange = { next ->
                        if (next.brightness != pdfSettings.brightness) onBrightnessChange(next.brightness)
                        model.updateSettings(next)
                    },
                )
            }
        }
    }

    if (briefsOpen && briefsAvailable) {
        PdfBriefScreen(
            controller = model.briefs,
            documentTitle = document.title,
            document = questionDocument,
            onQuestion = { briefsOpen = false; questionOpen = true },
            onPage = { page ->
                if (page in 0 until document.pages) {
                    briefsOpen = false
                    model.briefs.close()
                    goTo(page, false)
                }
            },
            onSettings = { context.startActivity(ProfileActivity.aiSettingsIntent(context)) },
            onDismiss = { briefsOpen = false; model.briefs.close() },
        )
    }
    if (questionOpen && questionAvailable) {
        PdfQuestionScreen(
            controller = model.question,
            documentTitle = document.title,
            role = model.briefs.role,
            roleName = model.briefs.selectedRole?.title ?: stringResource(
                if (model.briefs.role.isBlank()) R.string.pdf_brief_role_none else R.string.pdf_brief_role_local,
            ),
            roleReady = model.briefs.canGenerate && !model.briefs.busy && !model.briefs.sending,
            roleError = model.briefs.loadError,
            onSettings = { context.startActivity(ProfileActivity.aiSettingsIntent(context)) },
            onDismiss = {
                questionOpen = false
                briefsOpen = true
                model.question.close()
            },
        )
    }
    if (searchOpen) {
        PdfSearchSheet(
            documentKey = document.id,
            state = model.searchState,
            available = model.searchAvailable,
            pageCount = document.pages,
            sectionTitleFor = { page ->
                model.outline.lastOrNull { it.page <= page }?.title
            },
            loadPreview = { index ->
                try {
                    model.page(document.id, index, target = VISUAL_PREVIEW_TARGET_PX)
                } catch (_: IOException) {
                    null
                }
            },
            loadPreviewHighlights = { index ->
                model.highlightsForPage(document.id, index, queryOverride = model.searchState.query.trim())
            },
            onQuery = { model.searchText(document.id, it) },
            onSubmit = { model.searchText(document.id, model.searchState.query, debounce = false) },
            onRetry = { model.searchText(document.id, model.searchState.query, debounce = false) },
            onClose = {
                searchOpen = false
                if (model.activeSearchQuery == null && model.searchState.query.isBlank()) {
                    model.clearSearch()
                }
            },
            onOpenPage = { index ->
                model.activateSearchHighlights()
                searchOpen = false
                goTo(index, false)
                showControls = false
            },
        )
    }
}

@Composable
private fun PdfSearchNavigationBar(
    query: String,
    hitPosition: Int,
    hitCount: Int,
    hasPrev: Boolean,
    hasNext: Boolean,
    onOpenSheet: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(scheme.surfaceContainerHigh.copy(alpha = 0.94f))
            .padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f)
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = onOpenSheet)
                .padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                painterResource(R.drawable.ic_search),
                contentDescription = null,
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Text(
                query,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (hitCount > 0 && hitPosition >= 0) {
                Text(
                    stringResource(R.string.pdf_search_bar_count, hitPosition + 1, hitCount),
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
        IconButton(onClick = onPrev, enabled = hasPrev) {
            Icon(
                painterResource(R.drawable.ic_arrow_back),
                contentDescription = stringResource(R.string.pdf_search_prev_match),
            )
        }
        IconButton(onClick = onNext, enabled = hasNext) {
            Icon(
                painterResource(R.drawable.ic_arrow_forward),
                contentDescription = stringResource(R.string.pdf_search_next_match),
            )
        }
        IconButton(onClick = onClear) {
            Icon(
                painterResource(R.drawable.ic_close),
                contentDescription = stringResource(R.string.pdf_search_clear),
            )
        }
    }
}

@Composable
private fun PdfOutlineSheet(
    items: List<PdfOutlineItem>,
    loading: Boolean,
    activeIndex: Int,
    onSelect: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = activeIndex.coerceAtLeast(0))
    Column(Modifier.fillMaxWidth().fillMaxHeight(0.72f)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                stringResource(R.string.contents),
                style = MaterialTheme.typography.titleLarge,
                color = scheme.onBackground,
            )
            if (items.isNotEmpty()) {
                Text(
                    stringResource(R.string.pdf_outline_count, items.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
        HorizontalDivider(color = scheme.outlineVariant)
        when {
            loading -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator()
                    Text(
                        stringResource(R.string.pdf_outline_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
            items.isEmpty() -> Box(
                Modifier.fillMaxWidth().weight(1f).padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(R.string.pdf_outline_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
            }
            else -> LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                itemsIndexed(items, key = { index, item -> "$index:${item.page}:${item.title}" }) { index, item ->
                    val isCurrent = index == activeIndex
                    val indent = (item.level.coerceIn(0, 4) * 16).dp
                    Row(
                        Modifier.fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .background(if (isCurrent) scheme.primary.copy(alpha = 0.08f) else scheme.background)
                            .clickable(role = Role.Button) { onSelect(item.page) }
                            .padding(start = 20.dp + indent, end = 20.dp, top = 12.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            item.title,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (isCurrent) FontWeight.Medium else FontWeight.Normal,
                            color = if (isCurrent) scheme.primary else scheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            stringResource(R.string.pdf_outline_page, item.page + 1),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isCurrent) scheme.primary else scheme.onSurfaceVariant,
                        )
                    }
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 20.dp),
                        color = scheme.outlineVariant.copy(alpha = 0.5f),
                    )
                }
            }
        }
    }
}

@Composable
private fun PdfSettingsSheet(
    themeSettings: AppThemeSettings,
    pdfSettings: PdfSettings,
    activeSlider: ActiveDisplaySlider?,
    onActiveSliderChange: (ActiveDisplaySlider, Boolean) -> Unit,
    onThemeChange: (AppThemeSettings) -> Unit,
    onPdfSettingsChange: (PdfSettings) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val styles = MaterialTheme.typography
    val otherAlpha by animateFloatAsState(
        targetValue = if (activeSlider == null) 1f else 0f,
        animationSpec = tween(140),
        label = "pdf settings content alpha",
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
            stringResource(R.string.pdf_settings_title),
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
            brightnessDim = pdfSettings.brightnessDim,
            warmFilter = pdfSettings.warmFilter,
            keepScreenOn = pdfSettings.keepScreenOn,
            activeSlider = activeSlider,
            otherAlpha = otherAlpha,
            dimModifier = dimInactiveModifier,
            onActiveSliderChange = onActiveSliderChange,
            onBrightnessDimChange = { onPdfSettingsChange(pdfSettings.copy(brightnessDim = it)) },
            onWarmFilterChange = { onPdfSettingsChange(pdfSettings.copy(warmFilter = it)) },
            onKeepScreenOnChange = { onPdfSettingsChange(pdfSettings.copy(keepScreenOn = it)) },
            windowBrightness = pdfSettings.brightness,
            onWindowBrightnessChange = { onPdfSettingsChange(pdfSettings.copy(brightness = it)) },
        )
        VisualPageModeSection(
            rtl = pdfSettings.rtl,
            fitMode = pdfSettings.fitMode,
            edgeTapNavigation = pdfSettings.edgeTapNavigation,
            volumeKeyNavigation = pdfSettings.volumeKeyNavigation,
            dimModifier = dimInactiveModifier,
            onRtlChange = { onPdfSettingsChange(pdfSettings.copy(rtl = it)) },
            onFitModeChange = { onPdfSettingsChange(pdfSettings.copy(fitMode = it)) },
            onEdgeTapChange = { onPdfSettingsChange(pdfSettings.copy(edgeTapNavigation = it)) },
            onVolumeKeyChange = { onPdfSettingsChange(pdfSettings.copy(volumeKeyNavigation = it)) },
        )
    }
}

@Composable
private fun PdfPage(
    document: PdfDocumentState,
    index: Int,
    model: PdfReaderModel,
    active: Boolean,
    isCurrentPage: Boolean,
    isPagerScrolling: Boolean,
    activeSearchQuery: String?,
    hitTermsCount: Int,
    rtl: Boolean,
    fitMode: PageFitMode,
    edgeTapNavigation: Boolean,
    onToggleControls: () -> Unit,
    onTurnPage: (PageTurnDirection) -> Unit,
    onHorizontalPanLockChanged: (Boolean) -> Unit,
) {
    var retry by remember { mutableIntStateOf(0) }
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var failed by remember { mutableStateOf(false) }
    var highlights by remember { mutableStateOf<List<NormalizedPdfRect>>(emptyList()) }
    LaunchedEffect(document.id, index, retry) {
        failed = false
        try {
            bitmap = model.page(document.id, index)
        } catch (_: IOException) {
            failed = true
        }
    }
    LaunchedEffect(document.id, index, activeSearchQuery, hitTermsCount) {
        highlights = if (activeSearchQuery.isNullOrBlank()) emptyList()
        else model.highlightsForPage(document.id, index)
    }
    val rendered = bitmap
    LaunchedEffect(active, rendered) { if (active && rendered != null) model.viewed(document.id, index) }
    val label = stringResource(R.string.comic_page_number, index + 1, document.pages)
    val toggleLabel = stringResource(R.string.pdf_toggle_controls)
    when {
        rendered != null -> ZoomablePage(
            preview = rendered,
            label = label,
            toggleLabel = toggleLabel,
            isCurrentPage = isCurrentPage,
            isPagerScrolling = isPagerScrolling,
            rtl = rtl,
            fitMode = fitMode,
            edgeTapNavigation = edgeTapNavigation,
            onToggleControls = onToggleControls,
            onTurnPage = onTurnPage,
            onHorizontalPanLockChanged = onHorizontalPanLockChanged,
            drawOverlay = { bitmapWidth, bitmapHeight ->
                drawPdfHighlights(highlights, bitmapWidth, bitmapHeight)
            },
        )
        failed -> Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.comic_page_error))
                TextButton(onClick = { retry++ }) { Text(stringResource(R.string.retry)) }
            }
        }
        else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
    }
}

internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawPdfHighlights(
    highlights: List<NormalizedPdfRect>,
    bitmapWidth: Int,
    bitmapHeight: Int,
) {
    if (highlights.isEmpty()) return
    val fit = minOf(size.width / bitmapWidth, size.height / bitmapHeight)
    val drawW = bitmapWidth * fit
    val drawH = bitmapHeight * fit
    val originX = (size.width - drawW) / 2f
    val originY = (size.height - drawH) / 2f
    val pad = 2.dp.toPx()
    val corner = CornerRadius(3.dp.toPx(), 3.dp.toPx())
    val stroke = Stroke(width = 1.dp.toPx())
    val highlightFill = PdfSearchHighlight.copy(alpha = 0.30f)
    val highlightStroke = PdfSearchHighlight.copy(alpha = 0.60f)
    for (rect in highlights) {
        val topLeft = Offset(originX + rect.left * drawW - pad, originY + rect.top * drawH - pad)
        val rectSize = Size(
            (rect.right - rect.left) * drawW + pad * 2f,
            (rect.bottom - rect.top) * drawH + pad * 2f,
        )
        drawRoundRect(
            color = highlightFill,
            topLeft = topLeft,
            size = rectSize,
            cornerRadius = corner,
        )
        drawRoundRect(
            color = highlightStroke,
            topLeft = topLeft,
            size = rectSize,
            cornerRadius = corner,
            style = stroke,
        )
    }
}
