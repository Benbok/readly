package com.example.readly.feature.reader

import android.graphics.Bitmap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.readly.R
import com.example.readly.data.library.PdfSearchProgress
import com.example.readly.domain.pdf.NormalizedPdfRect
import com.example.readly.domain.pdf.PdfTextMatcher
import com.example.readly.ui.theme.PdfSearchHighlight

internal data class PdfSearchUiState(
    val query: String = "",
    val progress: PdfSearchProgress = PdfSearchProgress(),
    val searching: Boolean = false,
    val finished: Boolean = false,
    val error: Boolean = false,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PdfSearchSheet(
    documentKey: String,
    state: PdfSearchUiState,
    available: Boolean,
    pageCount: Int,
    sectionTitleFor: (Int) -> String? = { null },
    loadPreview: suspend (Int) -> Bitmap? = { null },
    loadPreviewHighlights: suspend (Int) -> List<NormalizedPdfRect> = { emptyList() },
    onQuery: (String) -> Unit,
    onSubmit: () -> Unit,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    onOpenPage: (Int) -> Unit,
) {
    val focus = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    val scheme = MaterialTheme.colorScheme
    val matcher = remember(state.query) { PdfTextMatcher(state.query) }
    var previewPage by remember { mutableStateOf<Int?>(null) }
    var previewHighlights by remember { mutableStateOf<Pair<Int, List<NormalizedPdfRect>>?>(null) }
    val previewActive = previewPage != null

    LaunchedEffect(available) {
        if (available) {
            withFrameNanos { }
            runCatching { focusRequester.requestFocus() }
        }
    }

    LaunchedEffect(documentKey, state.query, previewPage) {
        val target = previewPage ?: run {
            previewHighlights = null
            return@LaunchedEffect
        }
        val rects = loadPreviewHighlights(target)
        if (previewPage == target) {
            previewHighlights = target to rects
        }
    }

    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Box(
            Modifier.fillMaxWidth()
                .then(if (available) Modifier.fillMaxHeight(0.72f) else Modifier)
                .imePadding(),
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .then(if (available) Modifier.fillMaxSize() else Modifier)
                    .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            ) {
                Text(stringResource(R.string.pdf_search_title), style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(12.dp))
                if (!available) {
                    Text(stringResource(R.string.pdf_search_unavailable), style = MaterialTheme.typography.bodyMedium)
                    return@Column
                }
                OutlinedTextField(
                    value = state.query,
                    onValueChange = onQuery,
                    modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                    singleLine = true,
                    label = { Text(stringResource(R.string.pdf_search_query)) },
                    trailingIcon = if (state.query.isEmpty()) null else {{
                        IconButton(onClick = { onQuery("") }) {
                            Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.pdf_search_clear))
                        }
                    }},
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        focus.clearFocus()
                        onSubmit()
                    }),
                )
                Spacer(Modifier.height(12.dp))
                val progress = state.progress
                val status = when {
                    state.searching -> stringResource(R.string.pdf_search_progress, progress.checked, pageCount)
                    state.error -> stringResource(R.string.pdf_search_error)
                    !state.finished -> null
                    progress.partial -> stringResource(R.string.pdf_search_partial, progress.hits.size)
                    !progress.hasText -> stringResource(R.string.pdf_search_no_text)
                    progress.hits.isEmpty() -> stringResource(R.string.pdf_search_no_match)
                    else -> stringResource(R.string.pdf_search_found, progress.hits.size)
                }
                if (status != null) {
                    Text(
                        status,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (state.error) scheme.error else scheme.onSurfaceVariant,
                    )
                }
                if (state.searching) {
                    LinearProgressIndicator(
                        progress = { progress.checked.toFloat() / pageCount.coerceAtLeast(1) },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                }
                if (state.error) TextButton(onClick = onRetry) { Text(stringResource(R.string.retry)) }
                if (progress.hits.isNotEmpty()) {
                    LazyColumn(
                        userScrollEnabled = !previewActive,
                        modifier = Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp),
                    ) {
                        items(progress.hits, key = { it.page }) { hit ->
                            val highlightedSnippet = remember(hit.snippet, state.query) {
                                highlightSnippet(
                                    snippet = hit.snippet,
                                    matcher = matcher,
                                    highlightColor = PdfSearchHighlight.copy(alpha = 0.28f),
                                    textColor = scheme.onSurface,
                                )
                            }
                            Column(
                                Modifier.fillMaxWidth()
                                    .longPressPagePreview(
                                        key = hit.page,
                                        onStart = {
                                            focus.clearFocus()
                                            previewHighlights = null
                                            previewPage = hit.page
                                        },
                                        onEnd = { previewPage = null },
                                    )
                                    .clickable {
                                        if (!previewActive) {
                                            focus.clearFocus()
                                            onOpenPage(hit.page)
                                        }
                                    }
                                    .heightIn(min = 48.dp)
                                    .padding(vertical = 12.dp),
                            ) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        stringResource(R.string.comic_page_number, hit.page + 1, pageCount),
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    if (hit.matchCount > 1) {
                                        Text(
                                            stringResource(R.string.pdf_search_matches_on_page, hit.matchCount),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = scheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                Text(
                                    highlightedSnippet,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = scheme.onSurfaceVariant,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            HorizontalDivider(color = scheme.outlineVariant)
                        }
                    }
                }
            }

            if (available) {
                PagePreviewOverlay(
                    loadKey = documentKey to state.query,
                    previewPage = previewPage,
                    pageCount = pageCount,
                    loadPreview = loadPreview,
                    sectionTitleFor = sectionTitleFor,
                    overlayDraw = { page, bitmapWidth, bitmapHeight ->
                        val cached = previewHighlights
                        if (cached != null && cached.first == page && cached.second.isNotEmpty()) {
                            drawPdfHighlights(cached.second, bitmapWidth, bitmapHeight)
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

private fun highlightSnippet(
    snippet: String,
    matcher: PdfTextMatcher,
    highlightColor: Color,
    textColor: Color,
): AnnotatedString = buildAnnotatedString {
    append(snippet)
    val style = SpanStyle(
        background = highlightColor,
        color = textColor,
        fontWeight = FontWeight.Medium,
    )
    for (range in matcher.snippetMatchRanges(snippet)) {
        val end = (range.last + 1).coerceAtMost(snippet.length)
        if (range.first in 0 until end) {
            addStyle(style, range.first, end)
        }
    }
}
