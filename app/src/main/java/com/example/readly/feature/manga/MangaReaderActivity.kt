package com.example.readly.feature.manga

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import com.example.readly.R
import com.example.readly.data.manga.MangaChapter
import com.example.readly.data.manga.MangaPageDecoder
import com.example.readly.data.manga.MangaPosition
import com.example.readly.data.manga.MangaRepository
import com.example.readly.data.manga.MangaSeries
import com.example.readly.data.manga.MangaTile
import com.example.readly.data.manga.computePosition
import com.example.readly.data.manga.computeScrollTarget
import com.example.readly.data.manga.planChapterTiles
import com.example.readly.data.manga.resolveNextLastChapterId
import com.example.readly.ui.theme.ReadlyTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

class MangaReaderActivity : ComponentActivity() {
    companion object {
        const val SERIES_ID = "series_id"
        const val CHAPTER_ID = "chapter_id"
    }

    private lateinit var model: MangaReaderViewModel
    private var activeSeriesId: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        model = ViewModelProvider(this)[MangaReaderViewModel::class.java]
        val seriesId = intent.getStringExtra(SERIES_ID)
        val initialChapterId = savedInstanceState?.getString(CHAPTER_ID) ?: intent.getStringExtra(CHAPTER_ID)
        activeSeriesId = seriesId
        val loaded = seriesId?.let { model.load(it, initialChapterId) } ?: false

        setContent {
            ReadlyTheme {
                if (loaded) {
                    MangaStripReader(
                        model = model,
                        back = ::finish,
                    )
                } else {
                    Box(
                        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(stringResource(R.string.manga_open_error))
                            Button(onClick = ::finish) { Text(stringResource(R.string.back)) }
                        }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        model.currentChapter?.id?.let { outState.putString(CHAPTER_ID, it) }
    }

    override fun onStop() {
        super.onStop()
        if (activeSeriesId != null) model.persistCurrentPosition()
    }
}

internal class MangaReaderViewModel(app: Application) : AndroidViewModel(app) {
    private val repository = MangaRepository(app)

    var series by mutableStateOf<MangaSeries?>(null)
        private set
    var currentChapter by mutableStateOf<MangaChapter?>(null)
        private set
    var currentPosition by mutableStateOf<MangaPosition?>(null)
        private set

    fun load(seriesId: String, chapterId: String?): Boolean {
        val loaded = repository.series(seriesId) ?: return false
        val chapter = loaded.chapters.firstOrNull { it.id == chapterId }
            ?: loaded.resumeChapter()
            ?: return false
        series = loaded
        currentChapter = chapter
        currentPosition = loaded.chapterPositions[chapter.id] ?: MangaPosition(chapter.id, 0, 0f)
        return true
    }

    private fun savePositionPreservingResume(currentSeries: MangaSeries, position: MangaPosition) {
        val nextLast = resolveNextLastChapterId(currentSeries.chapters, currentSeries.lastChapterId, position.chapterId)
        val shouldUpdateLast = nextLast == position.chapterId
        repository.savePosition(currentSeries.id, position.chapterId, position, updateLastChapter = shouldUpdateLast)
        if (shouldUpdateLast && currentSeries.lastChapterId != position.chapterId) {
            series = currentSeries.copy(lastChapterId = position.chapterId)
        }
    }

    fun selectChapter(chapter: MangaChapter) {
        val currentSeries = series ?: return
        persistCurrentPosition()
        val refreshed = repository.series(currentSeries.id) ?: currentSeries
        series = refreshed
        currentChapter = chapter
        val nextPosition = refreshed.chapterPositions[chapter.id] ?: MangaPosition(chapter.id, 0, 0f)
        currentPosition = nextPosition
        savePositionPreservingResume(refreshed, nextPosition)
    }

    fun recordPosition(position: MangaPosition) {
        currentPosition = position
        val currentSeries = series ?: return
        savePositionPreservingResume(currentSeries, position)
    }

    fun persistCurrentPosition() {
        val currentSeries = series ?: return
        val pos = currentPosition ?: return
        savePositionPreservingResume(currentSeries, pos)
    }

    fun markCompleted(chapter: MangaChapter) {
        val currentSeries = series ?: return
        if (chapter.id !in currentSeries.completedChapterIds) {
            repository.setChapterCompleted(currentSeries.id, chapter.id, true)
            series = repository.series(currentSeries.id)
        }
    }

    suspend fun decodeTile(seriesId: String, chapterId: String, tile: MangaTile, targetWidthPx: Int): Bitmap? =
        withContext(Dispatchers.IO) {
            val file = repository.pageFile(seriesId, chapterId, tile.fileName)
            MangaPageDecoder.decodeTile(file, tile, targetWidthPx)
        }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MangaStripReader(
    model: MangaReaderViewModel,
    back: () -> Unit,
) {
    val series = model.series ?: return
    val chapter = model.currentChapter ?: return
    val scheme = MaterialTheme.colorScheme
    val view = LocalView.current

    val tiles = remember(chapter.id) { planChapterTiles(chapter) }
    val chapterIndex = remember(series, chapter.id) {
        series.chapters.indexOfFirst { it.id == chapter.id }
    }
    val previousChapter = series.chapters.getOrNull(chapterIndex - 1)
    val nextChapter = series.chapters.getOrNull(chapterIndex + 1)

    var controls by rememberSaveable { mutableStateOf(true) }
    var chaptersSheetOpen by rememberSaveable { mutableStateOf(false) }
    val showSystemBars = controls || chaptersSheetOpen
    val toggleLabel = stringResource(R.string.manga_toggle_controls)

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
    LaunchedEffect(controls, chaptersSheetOpen) {
        if (controls && !chaptersSheetOpen) {
            delay(5_000)
            controls = false
        }
    }

    val listState = rememberLazyListState()
    var restoredKey by remember { mutableStateOf<Pair<String, Int>?>(null) }
    var viewportWidthPx by remember { mutableIntStateOf(0) }
    var visiblePosition by remember(chapter.id) {
        mutableStateOf(model.currentPosition?.takeIf { it.chapterId == chapter.id } ?: MangaPosition(chapter.id, 0, 0f))
    }

    // Track viewport width continuously so rotation/resize restores exact page fraction.
    LaunchedEffect(listState) {
        snapshotFlow { listState.layoutInfo.viewportSize.width }
            .distinctUntilChanged()
            .collect { width ->
                if (width > 0) viewportWidthPx = width
            }
    }

    // Restore saved position when opening a chapter or after viewport width changes.
    LaunchedEffect(chapter.id, viewportWidthPx, tiles) {
        if (viewportWidthPx <= 0 || tiles.isEmpty()) return@LaunchedEffect
        val key = chapter.id to viewportWidthPx
        if (restoredKey == key) return@LaunchedEffect
        val targetPosition = model.currentPosition?.takeIf { it.chapterId == chapter.id }
            ?: MangaPosition(chapter.id, 0, 0f)
        val (tileIndex, localFraction) = computeScrollTarget(tiles, targetPosition)
        val tile = tiles.getOrNull(tileIndex)
        val expectedHeightPx = if (tile != null) (viewportWidthPx / tile.aspectRatio).roundToInt() else 0
        val offsetPx = (localFraction * expectedHeightPx).roundToInt().coerceAtLeast(0)
        listState.scrollToItem(tileIndex, offsetPx)
        visiblePosition = targetPosition
        restoredKey = key
    }

    // Persist exact reading position while scrolling and mark chapter complete when reaching bottom.
    LaunchedEffect(listState, chapter.id, tiles) {
        snapshotFlow {
            Triple(
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset,
                listState.layoutInfo.visibleItemsInfo.firstOrNull()?.size ?: 0,
            )
        }
            .distinctUntilChanged()
            .collect { (firstIndex, firstOffset, firstHeight) ->
                if (restoredKey?.first != chapter.id) return@collect
                val pos = computePosition(chapter.id, tiles, firstIndex, firstOffset, firstHeight)
                if (pos != null) {
                    visiblePosition = pos
                    model.recordPosition(pos)
                }
                val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                if (tiles.isNotEmpty() && lastVisible >= tiles.lastIndex) {
                    model.markCompleted(chapter)
                }
            }
    }

    Box(
        Modifier.fillMaxSize()
            .background(scheme.background)
            .semantics { onClick(label = toggleLabel) { controls = !controls; true } },
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures { controls = !controls }
                },
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            items(tiles, key = { "${chapter.id}:${it.key}" }) { tile ->
                MangaTileItem(
                    seriesId = series.id,
                    chapterId = chapter.id,
                    tile = tile,
                    targetWidthPx = viewportWidthPx.coerceAtLeast(720),
                    decode = model::decodeTile,
                )
            }
            item(key = "${chapter.id}:footer") {
                Column(
                    Modifier.fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                        .padding(horizontal = 24.dp, vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        stringResource(R.string.manga_chapter_done),
                        style = MaterialTheme.typography.titleMedium,
                        color = scheme.onBackground,
                    )
                    if (nextChapter != null) {
                        Button(onClick = { model.selectChapter(nextChapter) }) {
                            Text(stringResource(R.string.manga_next_chapter))
                        }
                    } else {
                        OutlinedButton(onClick = back) {
                            Text(stringResource(R.string.manga_back_to_library))
                        }
                    }
                }
            }
        }

        // Top overlay bar
        AnimatedVisibility(
            visible = controls,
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
                        contentDescription = stringResource(R.string.back),
                        tint = scheme.onBackground,
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        series.title,
                        color = scheme.onBackground,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        chapter.title,
                        color = scheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // Bottom overlay bar
        AnimatedVisibility(
            visible = controls,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(150)),
        ) {
            val totalPages = chapter.pageCount.coerceAtLeast(1)
            val currentPageNum = (visiblePosition.pageIndex + 1).coerceIn(1, totalPages)
            val percent = (((visiblePosition.pageIndex + visiblePosition.offsetFraction) / totalPages) * 100f)
                .roundToInt()
                .coerceIn(0, 100)
            Column(
                Modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, scheme.background, scheme.background)))
                    .pointerInput(Unit) {}
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.progress, percent),
                        color = scheme.onBackground,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        stringResource(R.string.manga_page_number, currentPageNum, totalPages),
                        color = scheme.onBackground,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MangaOverlayAction(
                        icon = R.drawable.ic_arrow_back,
                        label = R.string.manga_prev_chapter,
                        enabled = previousChapter != null,
                    ) {
                        previousChapter?.let(model::selectChapter)
                    }
                    MangaOverlayAction(
                        icon = R.drawable.ic_reader_contents,
                        label = R.string.manga_chapters,
                        enabled = true,
                    ) {
                        chaptersSheetOpen = true
                    }
                    MangaOverlayAction(
                        icon = R.drawable.ic_arrow_forward,
                        label = R.string.manga_next_chapter,
                        enabled = nextChapter != null,
                    ) {
                        nextChapter?.let(model::selectChapter)
                    }
                }
            }
        }

        if (chaptersSheetOpen) {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = { chaptersSheetOpen = false },
                sheetState = sheetState,
                containerColor = scheme.surfaceContainerLow,
                contentColor = scheme.onSurface,
            ) {
                Column(Modifier.fillMaxWidth()) {
                    Text(
                        stringResource(R.string.manga_chapters),
                        Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    LazyColumn(
                        Modifier.fillMaxWidth().heightIn(max = 420.dp),
                        contentPadding = PaddingValues(bottom = 28.dp),
                    ) {
                        items(series.chapters.size, key = { series.chapters[it].id }) { idx ->
                            val item = series.chapters[idx]
                            val selected = item.id == chapter.id
                            val completed = item.id in series.completedChapterIds
                            Row(
                                Modifier.fillMaxWidth()
                                    .heightIn(min = 52.dp)
                                    .clickable {
                                        chaptersSheetOpen = false
                                        if (!selected) model.selectChapter(item)
                                    }
                                    .padding(horizontal = 20.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    item.title,
                                    Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = if (selected) scheme.primary else scheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (completed) {
                                    Text(
                                        stringResource(R.string.manga_status_read),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = scheme.primary,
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
        }
    }
}

private sealed interface TileDecodeState {
    data object Loading : TileDecodeState
    data object Error : TileDecodeState
    data class Ready(val bitmap: Bitmap) : TileDecodeState
}

@Composable
private fun MangaTileItem(
    seriesId: String,
    chapterId: String,
    tile: MangaTile,
    targetWidthPx: Int,
    decode: suspend (String, String, MangaTile, Int) -> Bitmap?,
) {
    var retryToken by remember(seriesId, chapterId, tile.key) { mutableIntStateOf(0) }
    val state by produceState<TileDecodeState>(
        initialValue = TileDecodeState.Loading,
        seriesId,
        chapterId,
        tile.key,
        targetWidthPx,
        retryToken,
    ) {
        value = decode(seriesId, chapterId, tile, targetWidthPx)
            ?.let(TileDecodeState::Ready)
            ?: TileDecodeState.Error
    }
    Box(
        Modifier.fillMaxWidth()
            .aspectRatio(tile.aspectRatio)
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center,
    ) {
        when (val loaded = state) {
            is TileDecodeState.Ready -> Image(
                bitmap = remember(loaded.bitmap) { loaded.bitmap.asImageBitmap() },
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.FillWidth,
            )
            TileDecodeState.Loading -> Spacer(Modifier.fillMaxSize())
            TileDecodeState.Error -> Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(16.dp),
            ) {
                Text(
                    stringResource(R.string.manga_page_error, tile.pageIndex + 1),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { retryToken++ }) {
                    Text(stringResource(R.string.retry))
                }
            }
        }
    }
}

@Composable
private fun MangaOverlayAction(
    icon: Int,
    label: Int,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val color = if (enabled) MaterialTheme.colorScheme.onBackground
    else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.38f)
    Column(
        Modifier.heightIn(min = 48.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(24.dp), tint = color)
        Text(stringResource(label), style = MaterialTheme.typography.labelMedium, color = color)
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
