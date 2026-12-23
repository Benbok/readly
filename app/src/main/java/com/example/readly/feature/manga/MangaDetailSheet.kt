package com.example.readly.feature.manga

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.readly.R
import com.example.readly.data.manga.MangaChapter
import com.example.readly.data.manga.MangaSeries
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MangaDetailSheet(
    series: MangaSeries,
    coverFile: File,
    onDismiss: () -> Unit,
    onOpenChapter: (MangaChapter) -> Unit,
    onToggleChapterCompleted: (MangaChapter, Boolean) -> Unit,
    onRenameSeries: () -> Unit,
    onDeleteSeries: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val resumeChapter = series.resumeChapter()
    val hasStarted = series.lastChapterId != null || series.chapterPositions.isNotEmpty()
    val coverBitmap by produceState<Bitmap?>(null, coverFile.path) {
        value = withContext(Dispatchers.IO) {
            if (coverFile.isFile) BitmapFactory.decodeFile(coverFile.path) else null
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.Top,
            ) {
                val shape = MaterialTheme.shapes.extraSmall
                Box(
                    Modifier.width(88.dp)
                        .aspectRatio(2f / 3f)
                        .clip(shape)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape),
                    contentAlignment = Alignment.Center,
                ) {
                    val bitmap = coverBitmap
                    if (bitmap != null) {
                        Image(
                            bitmap.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                    } else {
                        Icon(
                            painterResource(R.drawable.ic_launcher_monochrome),
                            contentDescription = null,
                            modifier = Modifier.fillMaxWidth(0.75f),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        series.title,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        stringResource(R.string.manga_chapter_count, series.chapterCount),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (resumeChapter != null) {
                        Spacer(Modifier.height(4.dp))
                        Button(onClick = { onOpenChapter(resumeChapter) }) {
                            Text(
                                stringResource(
                                    if (hasStarted) R.string.manga_continue_reading
                                    else R.string.manga_start_reading,
                                ),
                            )
                        }
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    stringResource(R.string.manga_chapters),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onRenameSeries) { Text(stringResource(R.string.library_rename_action)) }
                TextButton(onClick = onDeleteSeries) {
                    Text(stringResource(R.string.book_delete), color = MaterialTheme.colorScheme.error)
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 380.dp),
                contentPadding = PaddingValues(bottom = 28.dp),
            ) {
                items(series.chapters, key = { it.id }) { chapter ->
                    val completed = chapter.id in series.completedChapterIds
                    val progress = series.chapterProgress(chapter)
                    val isCurrent = chapter.id == resumeChapter?.id && hasStarted
                    var menuOpen by remember(chapter.id) { mutableStateOf(false) }

                    Row(
                        Modifier.fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .clickable { onOpenChapter(chapter) }
                            .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                chapter.title,
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val statusText = when {
                                completed -> stringResource(R.string.manga_status_read)
                                progress != null -> stringResource(R.string.progress, (progress * 100f).roundToInt().coerceIn(0, 99))
                                else -> stringResource(R.string.manga_status_unread)
                            }
                            Text(
                                "${stringResource(R.string.manga_page_count, chapter.pageCount)} · $statusText",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (completed || isCurrent) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(
                                    painterResource(R.drawable.ic_book_more),
                                    contentDescription = stringResource(R.string.manga_actions, chapter.title),
                                )
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(
                                                if (completed) R.string.manga_mark_unread else R.string.manga_mark_read,
                                            ),
                                        )
                                    },
                                    onClick = {
                                        menuOpen = false
                                        onToggleChapterCompleted(chapter, !completed)
                                    },
                                )
                            }
                        }
                    }
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 20.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    )
                }
            }
        }
    }
}
