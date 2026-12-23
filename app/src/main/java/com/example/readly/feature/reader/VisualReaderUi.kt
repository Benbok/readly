package com.example.readly.feature.reader

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.provider.Settings
import android.view.KeyEvent
import android.view.Window
import android.view.WindowManager
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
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
import com.example.readly.R
import com.example.readly.ui.theme.AppPalette
import com.example.readly.ui.theme.AppThemeMode
import com.example.readly.ui.theme.AppThemeSettings
import com.example.readly.ui.theme.ComicDimOverlay
import com.example.readly.ui.theme.ComicWarmFilter
import com.example.readly.ui.theme.colorScheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val VISUAL_THUMBNAIL_TARGET_PX = 220
internal const val VISUAL_PREVIEW_TARGET_PX = 1024
internal const val MAX_SCREEN_DIM_PERCENT = 70
internal const val MAX_WARM_FILTER_PERCENT = 50
internal const val BRIGHTNESS_SYSTEM = -1
internal const val MIN_READER_BRIGHTNESS = 5
internal const val MAX_READER_BRIGHTNESS = 100

internal enum class ActiveDisplaySlider { BRIGHTNESS, DIM, WARM }

internal enum class PageFitMode(val label: Int, val shortLabel: Int = label) {
    FIT_PAGE(R.string.comic_fit_page, R.string.comic_fit_page_short),
    FIT_WIDTH(R.string.comic_fit_width),
    FILL_SCREEN(R.string.comic_fit_fill),
}

private const val PAGE_MIN_FLING_VELOCITY_PX = 50f

internal data class VisualReaderAction<T>(
    val action: T,
    @param:DrawableRes val icon: Int,
    @param:StringRes val label: Int,
)

internal data class PageGridGroup(
    val title: String,
    val startPage: Int,
    val endPage: Int,
) {
    val pageCount: Int get() = endPage - startPage + 1
}

internal fun isVolumeKey(keyCode: Int): Boolean =
    keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP

internal fun applyWindowBrightness(window: Window, brightness: Int) {
    val value = if (brightness in MIN_READER_BRIGHTNESS..MAX_READER_BRIGHTNESS) {
        brightness / 100f
    } else {
        WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    }
    val attrs = window.attributes
    if (attrs.screenBrightness != value) {
        attrs.screenBrightness = value
        window.attributes = attrs
    }
}

internal fun readSystemBrightnessPercent(context: Context): Int = runCatching {
    val raw = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
    ((raw / 255f) * 100f).roundToInt().coerceIn(MIN_READER_BRIGHTNESS, MAX_READER_BRIGHTNESS)
}.getOrDefault(50)

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
internal fun ReaderSystemBarsEffect(showSystemBars: Boolean, keepScreenOn: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, keepScreenOn) {
        val previous = view.keepScreenOn
        view.keepScreenOn = keepScreenOn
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
}

@Composable
internal fun VisualDisplayOverlay(brightnessDim: Int, warmFilter: Int) {
    if (warmFilter > 0) {
        Box(
            Modifier.fillMaxSize().background(
                ComicWarmFilter.copy(alpha = (warmFilter / 100f) * 0.45f),
            ),
        )
    }
    if (brightnessDim > 0) {
        Box(
            Modifier.fillMaxSize().background(
                ComicDimOverlay.copy(alpha = brightnessDim / 100f),
            ),
        )
    }
}

@Composable
internal fun visualSliderColors(ink: Color) = SliderDefaults.colors(
    thumbColor = ink,
    activeTrackColor = ink,
    inactiveTrackColor = ink.copy(alpha = 0.16f),
    activeTickColor = Color.Transparent,
    inactiveTickColor = Color.Transparent,
)

@Composable
internal fun VisualReaderTopBar(
    visible: Boolean,
    title: String,
    subtitle: String?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(tween(150)),
        exit = fadeOut(tween(150)),
    ) {
        Row(
            Modifier.fillMaxWidth()
                .background(Brush.verticalGradient(listOf(scheme.background, scheme.background, Color.Transparent)))
                .pointerInput(Unit) {}
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    painterResource(R.drawable.ic_arrow_back),
                    stringResource(R.string.back),
                    tint = scheme.onBackground,
                )
            }
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    title,
                    color = scheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        subtitle,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            trailing()
        }
    }
}

@Composable
internal fun <T> VisualReaderBottomBar(
    visible: Boolean,
    currentPage: Int,
    pageCount: Int,
    pendingPage: Float?,
    onPendingPageChange: (Float) -> Unit,
    onCommitPage: (Int) -> Unit,
    actions: List<VisualReaderAction<T>>,
    onAction: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(tween(150)),
        exit = fadeOut(tween(150)),
    ) {
        val maxIndex = (pageCount - 1).coerceAtLeast(1)
        val sliderValue = pendingPage ?: currentPage.toFloat()
        val displayedPage = sliderValue.roundToInt().coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        val percent = ((displayedPage + 1) * 100f / pageCount.coerceAtLeast(1)).roundToInt()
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
                enabled = visible && pageCount > 1,
                valueRange = 0f..maxIndex.toFloat(),
                onValueChange = onPendingPageChange,
                onValueChangeFinished = {
                    onCommitPage((pendingPage ?: currentPage.toFloat()).roundToInt())
                },
                colors = visualSliderColors(scheme.onBackground),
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
                    stringResource(R.string.comic_page_number, displayedPage + 1, pageCount),
                    color = scheme.onBackground,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                actions.forEach { item ->
                    Column(
                        Modifier.weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(MaterialTheme.shapes.small)
                            .clickable(role = Role.Button) { onAction(item.action) }
                            .padding(vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                    ) {
                        Icon(painterResource(item.icon), null, Modifier.size(24.dp), tint = scheme.onBackground)
                        Text(
                            stringResource(item.label),
                            color = scheme.onBackground,
                            style = MaterialTheme.typography.labelMedium,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VisualSettingsModalSheet(
    isSettings: Boolean,
    sliderDragging: Boolean,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val sheetContainerColor by animateColorAsState(
        targetValue = when {
            sliderDragging -> Color.Transparent
            isSettings -> scheme.surfaceContainerLow
            else -> scheme.background
        },
        animationSpec = tween(140),
        label = "visual sheet container",
    )
    val handleAlpha by animateFloatAsState(
        targetValue = if (sliderDragging) 0f else 1f,
        animationSpec = tween(140),
        label = "visual sheet handle",
    )
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        scrimColor = if (isSettings) Color.Transparent else BottomSheetDefaults.ScrimColor,
        containerColor = sheetContainerColor,
        contentColor = scheme.onBackground,
        dragHandle = {
            Box(Modifier.graphicsLayer { alpha = handleAlpha }) {
                BottomSheetDefaults.DragHandle()
            }
        },
        content = content,
    )
}

@Composable
internal fun PageGridSheet(
    documentKey: String,
    pageCount: Int,
    currentPage: Int,
    groups: List<PageGridGroup> = emptyList(),
    bookmarks: List<Int> = emptyList(),
    sectionTitleFor: (Int) -> String? = { null },
    loadThumbnail: suspend (Int) -> Bitmap?,
    loadPreview: suspend (Int) -> Bitmap?,
    onSelect: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val initialScrollIndex = remember(groups, currentPage) {
        if (groups.isEmpty()) currentPage.coerceAtLeast(0)
        else {
            val groupIdx = groups.indexOfFirst { currentPage in it.startPage..it.endPage }.coerceAtLeast(0)
            (currentPage + groupIdx + 1).coerceAtLeast(0)
        }
    }
    val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = initialScrollIndex)
    val bookmarkSet = remember(bookmarks) { bookmarks.toSet() }
    var previewPage by remember { mutableStateOf<Int?>(null) }
    var previewThumb by remember { mutableStateOf<Bitmap?>(null) }
    val previewActive = previewPage != null

    val startPreview: (Int, Bitmap?) -> Unit = { page, thumb ->
        previewThumb = thumb
        previewPage = page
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
                    stringResource(R.string.comic_page_number, currentPage + 1, pageCount),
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
                if (groups.isEmpty()) {
                    items(count = pageCount, key = { it }) { index ->
                        PageThumbnailCell(
                            documentKey = documentKey,
                            index = index,
                            pageCount = pageCount,
                            isCurrent = index == currentPage,
                            isBookmarked = index in bookmarkSet,
                            loadThumbnail = loadThumbnail,
                            onSelect = { if (!previewActive) onSelect(it) },
                            onPreviewStart = startPreview,
                            onPreviewEnd = { previewPage = null },
                        )
                    }
                } else {
                    groups.forEachIndexed { chIndex, group ->
                        item(
                            key = "grp-$chIndex-${group.startPage}",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            Text(
                                group.title,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (currentPage in group.startPage..group.endPage) scheme.primary else scheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = if (chIndex == 0) 0.dp else 8.dp, bottom = 2.dp),
                            )
                        }
                        items(count = group.pageCount, key = { offset -> group.startPage + offset }) { offset ->
                            val index = group.startPage + offset
                            PageThumbnailCell(
                                documentKey = documentKey,
                                index = index,
                                pageCount = pageCount,
                                isCurrent = index == currentPage,
                                isBookmarked = index in bookmarkSet,
                                loadThumbnail = loadThumbnail,
                                onSelect = { if (!previewActive) onSelect(it) },
                                onPreviewStart = startPreview,
                                onPreviewEnd = { previewPage = null },
                            )
                        }
                    }
                }
            }
        }

        PagePreviewOverlay(
            loadKey = documentKey,
            previewPage = previewPage,
            pageCount = pageCount,
            initialBitmap = previewThumb,
            sectionTitleFor = sectionTitleFor,
            loadPreview = loadPreview,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
internal fun Modifier.longPressPagePreview(
    key: Any,
    onStart: () -> Unit,
    onEnd: () -> Unit,
): Modifier {
    val haptics = LocalHapticFeedback.current
    val latestStart by rememberUpdatedState(onStart)
    val latestEnd by rememberUpdatedState(onEnd)
    return pointerInput(key) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val longPress = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            longPress.consume()
            latestStart()
            try {
                while (true) {
                    val event = awaitPointerEvent()
                    event.changes.forEach { it.consume() }
                    if (event.changes.none { it.pressed }) break
                }
            } finally {
                latestEnd()
            }
        }
    }
}

@Composable
internal fun PagePreviewOverlay(
    loadKey: Any,
    previewPage: Int?,
    pageCount: Int,
    loadPreview: suspend (Int) -> Bitmap?,
    modifier: Modifier = Modifier,
    initialBitmap: Bitmap? = null,
    sectionTitleFor: (Int) -> String? = { null },
    overlayDraw: (DrawScope.(page: Int, bitmapWidth: Int, bitmapHeight: Int) -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    var lastPreviewPage by remember { mutableStateOf<Int?>(null) }
    var previewFull by remember { mutableStateOf<Bitmap?>(null) }
    if (previewPage != null && lastPreviewPage != previewPage) {
        previewFull = null
        lastPreviewPage = previewPage
    }
    val previewActive = previewPage != null
    val previewAlpha by animateFloatAsState(
        targetValue = if (previewActive) 1f else 0f,
        animationSpec = tween(140, easing = FastOutSlowInEasing),
        label = "page preview alpha",
    )
    val previewScale by animateFloatAsState(
        targetValue = if (previewActive) 1f else 0.86f,
        animationSpec = tween(140, easing = FastOutSlowInEasing),
        label = "page preview scale",
    )
    LaunchedEffect(loadKey, previewPage) {
        val target = previewPage ?: return@LaunchedEffect
        previewFull = loadPreview(target)
    }
    LaunchedEffect(previewActive, previewAlpha <= 0.01f) {
        if (!previewActive && previewAlpha <= 0.01f) {
            previewFull = null
            lastPreviewPage = null
        }
    }
    DisposableEffect(Unit) {
        onDispose { previewFull = null }
    }

    val displayedPage = previewPage ?: lastPreviewPage
    if (previewAlpha <= 0.01f || displayedPage == null) return

    val previewBitmap = previewFull ?: initialBitmap
    val previewSection = sectionTitleFor(displayedPage)
    Box(
        modifier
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
                Modifier.fillMaxWidth().weight(1f),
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
                        contentDescription = stringResource(R.string.comic_page_number, displayedPage + 1, pageCount),
                        modifier = imageSizeModifier
                            .clip(MaterialTheme.shapes.small)
                            .border(1.dp, scheme.outlineVariant, MaterialTheme.shapes.small)
                            .then(
                                if (overlayDraw == null) Modifier else Modifier.drawWithContent {
                                    drawContent()
                                    overlayDraw(displayedPage, previewBitmap.width, previewBitmap.height)
                                },
                            ),
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    CircularProgressIndicator()
                }
            }
            Column(
                Modifier.background(scheme.surfaceContainerHigh.copy(alpha = 0.95f), CircleShape)
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    stringResource(R.string.comic_page_number, displayedPage + 1, pageCount),
                    style = MaterialTheme.typography.labelLarge,
                    color = scheme.onSurface,
                )
                if (!previewSection.isNullOrBlank()) {
                    Text(
                        previewSection,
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

@Composable
private fun PageThumbnailCell(
    documentKey: String,
    index: Int,
    pageCount: Int,
    isCurrent: Boolean,
    isBookmarked: Boolean,
    loadThumbnail: suspend (Int) -> Bitmap?,
    onSelect: (Int) -> Unit,
    onPreviewStart: (Int, Bitmap?) -> Unit,
    onPreviewEnd: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val description = stringResource(R.string.comic_page_number, index + 1, pageCount)
    val thumb by produceState<Bitmap?>(initialValue = null, key1 = documentKey, key2 = index) {
        value = loadThumbnail(index)
    }
    Column(
        Modifier.clip(MaterialTheme.shapes.small)
            .longPressPagePreview(
                key = index,
                onStart = { onPreviewStart(index, thumb) },
                onEnd = onPreviewEnd,
            )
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
internal fun VisualThemeSection(
    themeSettings: AppThemeSettings,
    dimModifier: Modifier,
    onThemeChange: (AppThemeSettings) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val styles = MaterialTheme.typography
    val systemDark = isSystemInDarkTheme()
    Text(
        stringResource(R.string.comic_section_theme),
        dimModifier.padding(top = 4.dp),
        style = styles.labelLarge,
        color = scheme.primary,
    )
    val rows = listOf(
        listOf(AppThemeMode.SYSTEM, AppThemeMode.LIGHT),
        listOf(AppThemeMode.DARK, AppThemeMode.BLACK),
    )
    Column(dimModifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rows.forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { mode ->
                    VisualThemeModeTile(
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
        dimModifier.fillMaxWidth().padding(top = 4.dp),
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
}

@Composable
internal fun VisualDisplaySettingsSection(
    brightnessDim: Int,
    warmFilter: Int,
    keepScreenOn: Boolean,
    activeSlider: ActiveDisplaySlider?,
    otherAlpha: Float,
    dimModifier: Modifier,
    onActiveSliderChange: (ActiveDisplaySlider, Boolean) -> Unit,
    onBrightnessDimChange: (Int) -> Unit,
    onWarmFilterChange: (Int) -> Unit,
    onKeepScreenOnChange: (Boolean) -> Unit,
    windowBrightness: Int? = null,
    onWindowBrightnessChange: ((Int) -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val styles = MaterialTheme.typography
    Text(
        stringResource(R.string.comic_section_display),
        dimModifier.padding(top = 8.dp),
        style = styles.labelLarge,
        color = scheme.primary,
    )
    if (windowBrightness != null && onWindowBrightnessChange != null) {
        val context = LocalContext.current
        val isSystem = windowBrightness == BRIGHTNESS_SYSTEM
        val systemBrightness = remember(isSystem) { readSystemBrightnessPercent(context) }
        val displayedValue = if (isSystem) systemBrightness else windowBrightness
        VisualSettingSlider(
            label = stringResource(R.string.settings_brightness_label),
            valueLabel = if (isSystem) {
                stringResource(R.string.settings_brightness_system)
            } else {
                stringResource(R.string.settings_brightness_value, windowBrightness)
            },
            value = displayedValue,
            range = MIN_READER_BRIGHTNESS..MAX_READER_BRIGHTNESS,
            steps = 0,
            isActive = activeSlider == ActiveDisplaySlider.BRIGHTNESS,
            contentAlpha = if (activeSlider == null || activeSlider == ActiveDisplaySlider.BRIGHTNESS) 1f else otherAlpha,
            actionLabel = if (!isSystem) stringResource(R.string.settings_brightness_auto) else null,
            onAction = if (!isSystem) { { onWindowBrightnessChange(BRIGHTNESS_SYSTEM) } } else null,
            onDraggingChanged = { onActiveSliderChange(ActiveDisplaySlider.BRIGHTNESS, it) },
            onChange = { onWindowBrightnessChange(it.coerceIn(MIN_READER_BRIGHTNESS, MAX_READER_BRIGHTNESS)) },
        )
    }
    VisualSettingSlider(
        label = stringResource(R.string.comic_dim_label),
        valueLabel = stringResource(R.string.progress, brightnessDim),
        value = brightnessDim,
        range = 0..MAX_SCREEN_DIM_PERCENT,
        steps = 13,
        isActive = activeSlider == ActiveDisplaySlider.DIM,
        contentAlpha = if (activeSlider == null || activeSlider == ActiveDisplaySlider.DIM) 1f else otherAlpha,
        onDraggingChanged = { onActiveSliderChange(ActiveDisplaySlider.DIM, it) },
        onChange = { onBrightnessDimChange(((it / 5) * 5).coerceIn(0, MAX_SCREEN_DIM_PERCENT)) },
    )
    VisualSettingSlider(
        label = stringResource(R.string.comic_warm_filter_label),
        valueLabel = stringResource(R.string.progress, warmFilter),
        value = warmFilter,
        range = 0..MAX_WARM_FILTER_PERCENT,
        steps = 9,
        isActive = activeSlider == ActiveDisplaySlider.WARM,
        contentAlpha = if (activeSlider == null || activeSlider == ActiveDisplaySlider.WARM) 1f else otherAlpha,
        onDraggingChanged = { onActiveSliderChange(ActiveDisplaySlider.WARM, it) },
        onChange = { onWarmFilterChange(((it / 5) * 5).coerceIn(0, MAX_WARM_FILTER_PERCENT)) },
    )
    Box(dimModifier) {
        VisualSettingSwitchRow(
            label = stringResource(R.string.comic_keep_screen_on),
            description = stringResource(R.string.comic_keep_screen_on_hint),
            checked = keepScreenOn,
            onCheckedChange = onKeepScreenOnChange,
        )
    }
}

@Composable
internal fun <T> VisualSegmentedRow(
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
internal fun VisualSettingSlider(
    label: String,
    valueLabel: String,
    value: Int,
    range: IntRange,
    steps: Int,
    isActive: Boolean,
    contentAlpha: Float,
    onDraggingChanged: (Boolean) -> Unit,
    onChange: (Int) -> Unit,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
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
        label = "visual slider backdrop",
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (actionLabel != null && onAction != null) {
                    TextButton(
                        onClick = onAction,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        modifier = Modifier.heightIn(min = 32.dp),
                    ) {
                        Text(actionLabel, style = MaterialTheme.typography.labelMedium, color = scheme.primary)
                    }
                }
                Text(
                    valueLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = steps,
            interactionSource = interactionSource,
            colors = visualSliderColors(scheme.onBackground),
        )
    }
}

@Composable
private fun VisualThemeModeTile(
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
        label = "visual theme mode bg",
    )
    val content by animateColorAsState(
        targetValue = if (isSelected) scheme.onPrimaryContainer else scheme.onSurface,
        animationSpec = tween(150),
        label = "visual theme mode fg",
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
internal fun VisualSettingSwitchRow(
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

@Composable
internal fun VisualPageModeSection(
    rtl: Boolean,
    fitMode: PageFitMode,
    edgeTapNavigation: Boolean,
    volumeKeyNavigation: Boolean,
    dimModifier: Modifier,
    onRtlChange: (Boolean) -> Unit,
    onFitModeChange: (PageFitMode) -> Unit,
    onEdgeTapChange: (Boolean) -> Unit,
    onVolumeKeyChange: (Boolean) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val styles = MaterialTheme.typography
    Text(
        stringResource(R.string.page_turning_label),
        dimModifier.padding(top = 8.dp),
        style = styles.labelLarge,
        color = scheme.primary,
    )
    Text(
        stringResource(R.string.comic_reading_direction),
        dimModifier,
        style = styles.bodyLarge,
        color = scheme.onBackground,
    )
    Box(dimModifier) {
        VisualSegmentedRow(
            options = listOf(false to R.string.comic_direction_ltr, true to R.string.comic_direction_rtl),
            selected = rtl,
            onSelect = onRtlChange,
        )
    }
    Text(
        stringResource(R.string.comic_fit_mode),
        dimModifier.padding(top = 4.dp),
        style = styles.bodyLarge,
        color = scheme.onBackground,
    )
    Box(dimModifier) {
        VisualSegmentedRow(
            options = PageFitMode.entries.map { it to it.shortLabel },
            selected = fitMode,
            onSelect = onFitModeChange,
        )
    }
    Box(dimModifier) {
        VisualSettingSwitchRow(
            label = stringResource(R.string.page_turn_edge_tap),
            description = stringResource(R.string.page_turn_edge_tap_hint),
            checked = edgeTapNavigation,
            onCheckedChange = onEdgeTapChange,
        )
    }
    Box(dimModifier) {
        VisualSettingSwitchRow(
            label = stringResource(R.string.page_turn_volume_keys),
            description = stringResource(R.string.page_turn_volume_keys_hint),
            checked = volumeKeyNavigation,
            onCheckedChange = onVolumeKeyChange,
        )
    }
}

@Composable
internal fun ZoomablePage(
    preview: Bitmap,
    label: String,
    toggleLabel: String,
    isCurrentPage: Boolean,
    isPagerScrolling: Boolean,
    rtl: Boolean,
    fitMode: PageFitMode,
    edgeTapNavigation: Boolean,
    onToggleControls: () -> Unit,
    onTurnPage: (PageTurnDirection) -> Unit,
    onHorizontalPanLockChanged: (Boolean) -> Unit,
    drawOverlay: DrawScope.(bitmapWidth: Int, bitmapHeight: Int) -> Unit = { _, _ -> },
    loadDetail: suspend (Int) -> Bitmap? = { null },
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
            PageFitMode.FIT_PAGE -> 1f
            PageFitMode.FIT_WIDTH -> geometry?.fitWidthScale() ?: 1f
            PageFitMode.FILL_SCREEN -> geometry?.fillScreenScale() ?: 1f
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
                val shouldFlingX = limit.x > 1f && abs(velocity.x) > PAGE_MIN_FLING_VELOCITY_PX
                val shouldFlingY = limit.y > 1f && abs(velocity.y) > PAGE_MIN_FLING_VELOCITY_PX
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

    Box(
        Modifier.fillMaxSize()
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
            .then(transformModifier),
    ) {
        val bitmap = detail ?: preview
        Image(
            bitmap = remember(bitmap) { bitmap.asImageBitmap() },
            contentDescription = null,
            modifier = Modifier.fillMaxSize()
                .graphicsLayer {
                    val zoom = scaleAnim.value
                    val translation = geometry?.clamp(Offset(panX.value, panY.value), zoom) ?: Offset.Zero
                    scaleX = zoom
                    scaleY = zoom
                    translationX = translation.x
                    translationY = translation.y
                }
                .drawWithContent {
                    drawContent()
                    if (bitmap.width > 0 && bitmap.height > 0) {
                        drawOverlay(bitmap.width, bitmap.height)
                    }
                },
            contentScale = ContentScale.Fit,
        )
    }
}
