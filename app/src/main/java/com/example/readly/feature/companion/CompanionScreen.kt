package com.example.readly.feature.companion

import android.graphics.Bitmap
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.readly.R
import com.example.readly.data.companion.CompanionItem
import com.example.readly.data.companion.CompanionShelf
import com.example.readly.data.companion.companionCatalogAuthor
import com.example.readly.data.companion.companionCatalogTitle
import com.example.readly.data.library.Book
import com.example.readly.feature.library.LibrarySearchField
import com.example.readly.data.library.matchesBookQuery

@Composable
internal fun CompanionIntro(model: CompanionModel, selectTab: () -> Unit) {
    if (model.showIntro) AlertDialog(
        onDismissRequest = { model.finishIntro(false) },
        title = { Text(stringResource(R.string.companion_title)) },
        text = { Text(stringResource(R.string.companion_intro)) },
        confirmButton = {
            TextButton({ selectTab(); model.finishIntro(true) }) { Text(stringResource(R.string.companion_connect)) }
        },
        dismissButton = { TextButton({ model.finishIntro(false) }) { Text(stringResource(R.string.companion_skip)) } },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CompanionScreen(
    model: CompanionModel,
    openLink: (String) -> Unit,
    download: (CompanionItem) -> Unit,
    localBooks: Map<String, Book>,
    export: (Book) -> Unit = {},
    isActive: Boolean = true,
    catalogScroll: LazyListState = rememberLazyListState(),
    openBook: (Book) -> Unit,
) {
    LaunchedEffect(model, model.telegramLaunch, isActive) {
        if (isActive && model.visible) model.consumeTelegramLaunch()?.let(openLink)
    }
    var picking by rememberSaveable { mutableStateOf(false) }
    var shelfMenu by remember { mutableStateOf(false) }

    LaunchedEffect(model.connected, isActive) {
        if (!model.connected || !isActive) {
            picking = false
            shelfMenu = false
        }
    }
    BackHandler(isActive && picking) { picking = false }
    if (picking && model.connected) {
        ExportPicker(localBooks.values.toList(), onBack = { picking = false }) {
            picking = false
            export(it)
        }
        return
    }
    val colors = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    val status = model.message
    val transfer = model.transferLabel
    val progress = model.progress
    val context = LocalContext.current
    LazyColumn(
        state = catalogScroll,
        modifier = Modifier.widthIn(max = 640.dp).fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 24.dp),
    ) {
        item("header") {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(if (model.connected) R.string.companion_catalog_title else R.string.companion_title),
                        style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                    Text(stringResource(when {
                        !model.connected -> R.string.companion_tab_hint
                        model.savedCatalog -> R.string.companion_saved_catalog
                        else -> R.string.companion_catalog_hint
                    }),
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
                if (model.connected) Box {
                    IconButton({ menu = true }, enabled = !model.busy) {
                        Icon(
                            painterResource(R.drawable.ic_book_more),
                            stringResource(R.string.companion_actions),
                            tint = colors.onSurfaceVariant,
                        )
                    }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.companion_disconnect)) },
                            onClick = { menu = false; model.disconnect() })
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            if (model.connected) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledTonalButton(
                        onClick = { picking = true },
                        enabled = !model.busy,
                        modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = colors.primaryContainer,
                            contentColor = colors.onPrimaryContainer,
                        ),
                    ) {
                        Icon(painterResource(R.drawable.ic_plus), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(R.string.companion_export),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    FilledTonalButton(
                        onClick = { model.refresh() },
                        enabled = !model.busy,
                        modifier = Modifier.heightIn(min = 44.dp),
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = colors.surfaceContainerHigh,
                            contentColor = colors.onSurface,
                        ),
                    ) {
                        Icon(painterResource(R.drawable.ic_refresh), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(R.string.companion_refresh),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (model.showOperationProgress) Column(Modifier.padding(vertical = 10.dp)) {
                val label = transfer ?: if (model.connected) R.string.companion_loading else R.string.companion_connecting
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(label), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    if (progress != null) TextButton(
                        onClick = model::cancelTransfer,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) { Text(stringResource(android.R.string.cancel)) }
                }
                Spacer(Modifier.height(6.dp))
                if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (status != null) {
                Surface(color = colors.surfaceContainerHigh, contentColor = colors.onSurface, shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                    Text(stringResource(status), Modifier.padding(horizontal = 14.dp, vertical = 12.dp), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        if (model.connected) {
            model.shelves?.let { serverShelves ->
                stickyHeader("shelf-selector") {
                    Surface(color = colors.background, modifier = Modifier.fillMaxWidth()) {
                        ShelfSelector(
                            shelves = serverShelves,
                            unassignedCount = model.unassignedCount,
                            selectedShelf = model.selectedShelf,
                            enabled = !model.busy,
                            menuOpen = shelfMenu,
                            onMenuOpenChange = { shelfMenu = it },
                            onSelect = { shelfMenu = false; model.selectShelf(it) },
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                }
            }
            if (model.hasCatalogSnapshot && model.items.isEmpty()) item("empty") {
                val selected = model.selectedShelf
                Column(Modifier.padding(top = 22.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (model.shelves != null && selected != null) {
                        Text(
                            stringResource(
                                if (selected == 0L) R.string.companion_shelf_unassigned_empty
                                else R.string.companion_shelf_empty,
                            ),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            stringResource(R.string.companion_shelf_empty_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                        )
                        FilledTonalButton(
                            onClick = { model.selectShelf(null) },
                            enabled = !model.busy,
                            modifier = Modifier.padding(top = 6.dp).heightIn(min = 40.dp),
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = colors.surfaceContainerHigh,
                                contentColor = colors.onSurface,
                            ),
                        ) {
                            Text(
                                stringResource(R.string.companion_shelf_show_all),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    } else {
                        Text(stringResource(R.string.companion_empty), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.companion_empty_hint), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    }
                }
            }
            items(model.items, key = { it.id }) { item ->
                val local = model.localId(item)?.let(localBooks::get)
                val format = item.format.uppercase()
                val metadata = item.size?.takeIf { it > 0 }?.let { "$format · ${Formatter.formatShortFileSize(context, it)}" } ?: format
                val cover = model.cover(item.id)
                if (item.hasCover && isActive) {
                    LaunchedEffect(item.id, item.hasCover, model.coverRevision) { model.ensureCover(item) }
                }
                CatalogRow(
                    title = companionCatalogTitle(item),
                    details = metadata,
                    author = companionCatalogAuthor(item),
                    leading = { if (item.hasCover) CatalogCover(cover) else CatalogFileIcon() },
                ) {
                    when {
                        local != null -> FilledTonalButton(
                            onClick = { openBook(local) },
                            modifier = Modifier.padding(top = 6.dp).heightIn(min = 36.dp),
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = colors.surfaceContainerHigh,
                                contentColor = colors.onSurface,
                            ),
                        ) {
                            Text(
                                stringResource(R.string.companion_open_local),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.width(6.dp))
                            Icon(
                                painterResource(R.drawable.ic_arrow_forward),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = colors.onSurfaceVariant,
                            )
                        }
                        item.ready -> FilledTonalButton(
                            onClick = { download(item) },
                            enabled = !model.busy,
                            modifier = Modifier.padding(top = 6.dp).heightIn(min = 36.dp),
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = colors.primaryContainer,
                                contentColor = colors.onPrimaryContainer,
                            ),
                        ) {
                            Icon(painterResource(R.drawable.ic_plus), contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                stringResource(R.string.companion_add),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        else -> Text(
                            stringResource(R.string.companion_unavailable),
                            Modifier.padding(top = 6.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.55f))
            }
            if (model.canLoadMore) item("more") {
                FilledTonalButton(
                    onClick = { model.refresh(true) },
                    enabled = !model.busy,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp).heightIn(min = 44.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = colors.surfaceContainerHigh,
                        contentColor = colors.onSurface,
                    ),
                ) {
                    Text(
                        stringResource(R.string.companion_more),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        } else {
            item("connection") {
                val pairing = model.pairing
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (pairing == null) {
                        Text(stringResource(R.string.companion_connect_help), style = MaterialTheme.typography.bodyMedium)
                        Button(
                            onClick = model::start,
                            enabled = !model.busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            shape = CircleShape,
                        ) {
                            Text(stringResource(R.string.companion_connect), style = MaterialTheme.typography.labelLarge)
                        }
                    } else {
                        Text(stringResource(R.string.companion_pair_code, pairing.code), style = MaterialTheme.typography.bodyMedium)
                        Button(
                            onClick = { openLink(pairing.link) },
                            enabled = !model.busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            shape = CircleShape,
                        ) {
                            Text(stringResource(R.string.companion_open_telegram), style = MaterialTheme.typography.labelLarge)
                        }
                        if (status != null) FilledTonalButton(
                            onClick = model::exchange,
                            enabled = !model.busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                            shape = CircleShape,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = colors.surfaceContainerHigh,
                                contentColor = colors.onSurface,
                            ),
                        ) {
                            Text(stringResource(R.string.companion_check), style = MaterialTheme.typography.labelLarge)
                        }
                        TextButton(
                            onClick = model::cancelPairing,
                            enabled = !model.busy,
                            modifier = Modifier.align(Alignment.CenterHorizontally).heightIn(min = 44.dp),
                        ) {
                            Text(stringResource(android.R.string.cancel))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShelfSelector(
    shelves: List<CompanionShelf>,
    unassignedCount: Int,
    selectedShelf: Long?,
    enabled: Boolean,
    menuOpen: Boolean,
    onMenuOpenChange: (Boolean) -> Unit,
    onSelect: (Long?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val selected = shelves.firstOrNull { it.id == selectedShelf }
    val activeLabel = when (selectedShelf) {
        null -> stringResource(R.string.companion_shelf_all)
        0L -> stringResource(R.string.companion_shelf_unassigned)
        else -> selected?.name ?: stringResource(R.string.companion_shelf_all)
    }
    val activeCount = when (selectedShelf) {
        null -> null
        0L -> unassignedCount
        else -> selected?.count
    }
    Box(modifier.fillMaxWidth()) {
        Surface(
            color = colors.surfaceContainerLow,
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.surfaceContainerHigh,
                    contentColor = colors.onSurfaceVariant,
                ) {
                    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                        Icon(painterResource(R.drawable.ic_library_folder), null, Modifier.size(20.dp))
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        stringResource(R.string.companion_shelf_label),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                    Text(
                        activeLabel,
                        Modifier.clip(MaterialTheme.shapes.extraSmall)
                            .clickable(enabled = enabled, role = Role.Button) { onMenuOpenChange(true) },
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (activeCount != null) {
                    Text(
                        activeCount.toString(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
                IconButton({ onMenuOpenChange(true) }, enabled = enabled, modifier = Modifier.size(44.dp)) {
                    Icon(
                        painterResource(R.drawable.ic_profile_chevron),
                        stringResource(R.string.companion_shelf_choose),
                        Modifier.size(20.dp).rotate(90f),
                        tint = colors.onSurfaceVariant,
                    )
                }
            }
        }
        DropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { onMenuOpenChange(false) },
            modifier = Modifier.widthIn(min = 240.dp, max = 320.dp),
        ) {
            ShelfMenuItem(
                label = stringResource(R.string.companion_shelf_all),
                count = null,
                selected = selectedShelf == null,
                onClick = { onSelect(null) },
            )
            shelves.forEach { shelf ->
                ShelfMenuItem(
                    label = shelf.name,
                    count = shelf.count,
                    selected = selectedShelf == shelf.id,
                    onClick = { onSelect(shelf.id) },
                )
            }
            HorizontalDivider(
                Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                color = colors.outlineVariant.copy(alpha = 0.55f),
            )
            ShelfMenuItem(
                label = stringResource(R.string.companion_shelf_unassigned),
                count = unassignedCount,
                selected = selectedShelf == 0L,
                onClick = { onSelect(0L) },
            )
        }
    }
}

@Composable
private fun ShelfMenuItem(
    label: String,
    count: Int?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    DropdownMenuItem(
        text = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        onClick = onClick,
        leadingIcon = { RadioButton(selected = selected, onClick = null) },
        trailingIcon = {
            if (count != null) {
                Text(count.toString(), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        },
    )
}

@Composable
private fun CatalogRow(
    title: String,
    details: String,
    modifier: Modifier = Modifier,
    author: String? = null,
    leading: @Composable () -> Unit = { CatalogFileIcon() },
    action: @Composable () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(48.dp), contentAlignment = Alignment.Center) { leading() }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!author.isNullOrBlank()) {
                Text(author, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(details, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            action()
        }
    }
}

@Composable
private fun CatalogFileIcon() {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(12.dp), color = colors.secondaryContainer, contentColor = colors.onSecondaryContainer) {
        Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_library_file), null, Modifier.size(22.dp))
        }
    }
}

@Composable
private fun CatalogCover(bitmap: Bitmap?) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.extraSmall
    Box(
        Modifier.width(48.dp).aspectRatio(2f / 3f)
            .clip(shape)
            .background(colors.surfaceVariant)
            .border(1.dp, colors.outlineVariant, shape),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = remember(bitmap) { bitmap.asImageBitmap() },
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Icon(
                painterResource(R.drawable.ic_library_file),
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ExportPicker(books: List<Book>, onBack: () -> Unit, send: (Book) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val filtered = remember(books, query) {
        books.filter { book -> matchesBookQuery(book.title, book.author, query) }
    }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.widthIn(max = 640.dp).fillMaxSize().padding(horizontal = 20.dp)) {
        Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onBack) { Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back)) }
            Text(stringResource(R.string.companion_export_picker_title), style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() })
        }
        Text(stringResource(R.string.companion_export_picker_hint), style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant, modifier = Modifier.padding(bottom = 14.dp))
        if (books.isNotEmpty()) LibrarySearchField(
            value = query,
            placeholderRes = R.string.companion_export_search,
            onValueChange = { query = it },
            onClear = { query = "" },
            onSearch = { focus.clearFocus() },
            modifier = Modifier.fillMaxWidth(),
        )
        if (filtered.isEmpty()) Text(stringResource(if (books.isEmpty()) R.string.companion_export_empty else R.string.library_search_empty),
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 18.dp))
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 10.dp)) {
            items(filtered, key = { it.id }) { book ->
                val details = listOf(book.author, book.format.extension.uppercase()).filter(String::isNotBlank).joinToString(" · ")
                CatalogRow(book.title, details, Modifier.clickable { send(book) })
                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.55f))
            }
        }
    }
}
