package com.example.readly.feature.library

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.readly.LibraryViewModel
import com.example.readly.R
import com.example.readly.data.library.Book
import com.example.readly.data.library.isComic
import com.example.readly.data.library.LibraryEntry
import com.example.readly.data.library.LibrarySection
import com.example.readly.data.library.section
import com.example.readly.data.library.LibraryShelf
import com.example.readly.data.library.LibraryStatus
import com.example.readly.data.library.searchLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryScreen(model: LibraryViewModel, onProfile: () -> Unit, open: (Book) -> Unit, choose: () -> Unit) {
    val catalog = model.entries
    val section = model.section
    val entries = remember(catalog, section) { catalog.filter { it.book.format.section == section } }
    val showSections = catalog.any { it.book.format.isComic }
    val allLabel = if (section == LibrarySection.COMICS) R.string.library_all_comics else R.string.library_all
    val importLabel = if (showSections) R.string.comic_import else R.string.import_book
    val busy = model.busy
    var query by rememberSaveable { mutableStateOf("") }
    var selectedShelf by rememberSaveable { mutableStateOf<LibraryShelf?>(null) }
    var confirmationId by rememberSaveable { mutableStateOf<String?>(null) }
    val focus = LocalFocusManager.current
    val searching = query.isNotBlank()
    val clearSearch = { query = ""; focus.clearFocus() }
    val goBack = { if (selectedShelf != null) selectedShelf = null else clearSearch() }
    BackHandler(enabled = selectedShelf != null || searching, onBack = goBack)
    val resources = androidx.compose.ui.platform.LocalContext.current.resources
    val snackbars = remember { SnackbarHostState() }
    val state = rememberSaveableStateHolder()
    val scope = rememberCoroutineScope()
    LaunchedEffect(model.importRevision) {
        if (model.importRevision > 0) { selectedShelf = null; clearSearch() }
    }
    LaunchedEffect(model, resources) {
        model.events.collect { notice ->
            val message = notice.argument?.let { resources.getString(notice.message, it) } ?: resources.getString(notice.message)
            val retry = resources.getString(R.string.retry).takeIf { notice.retry }
            if (snackbars.showSnackbar(message, retry, duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) choose()
        }
    }
    catalog.firstOrNull { it.book.id == confirmationId }?.let { entry ->
        val comic = entry.book.format.isComic
        AlertDialog(
            onDismissRequest = { confirmationId = null },
            title = { Text(stringResource(if (comic) R.string.comic_delete_title else R.string.book_delete_title)) },
            text = { Text(stringResource(if (comic) R.string.comic_delete_details else R.string.book_delete_details, entry.book.title)) },
            dismissButton = { TextButton(onClick = { confirmationId = null }) { Text(stringResource(R.string.book_delete_cancel)) } },
            confirmButton = {
                TextButton(onClick = { confirmationId = null; model.delete(entry.book.id) }, enabled = !busy) {
                    Text(stringResource(R.string.book_delete), color = MaterialTheme.colorScheme.error)
                }
            },
        )
    }
    val tile: @Composable (LibraryEntry, BookLayout, Modifier) -> Unit = { entry, layout, modifier ->
        BookTile(entry, layout, model, modifier, open = {
            focus.clearFocus()
            open(entry.book)
        }, onMenu = { focus.clearFocus() }, delete = { confirmationId = entry.book.id })
    }
    val shelf = selectedShelf
    Scaffold(
        modifier = Modifier.imePadding(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (shelf == LibraryShelf.ALL) allLabel else shelf?.label ?: R.string.library)) },
                navigationIcon = {
                    if (shelf != null) IconButton(onClick = goBack) {
                        Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back))
                    }
                },
                actions = {
                    if (shelf == null) TextButton(onClick = onProfile) { Text(stringResource(R.string.profile)) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        snackbarHost = { SnackbarHost(snackbars) },
        floatingActionButton = {
            if (entries.isNotEmpty() && !busy && !searching && shelf == null) {
                ExtendedFloatingActionButton(onClick = choose) { Text(stringResource(importLabel)) }
            }
        },
    ) { insets ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(insets)) {
            val gutter = if (maxWidth >= 600.dp) 24.dp else 16.dp
            val coverWidth = if (maxWidth >= 600.dp) 144.dp else 112.dp
            val shelfWidth = maxWidth
            Column(Modifier.fillMaxSize()) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (model.importing) Text(stringResource(R.string.library_importing_file), Modifier.padding(horizontal = gutter, vertical = 8.dp))
                val pageContent: @Composable (LibrarySection, List<LibraryEntry>) -> Unit = { pageSection, pageEntries ->
                    Column(Modifier.fillMaxSize()) {
                        if (pageEntries.isNotEmpty()) {
                            OutlinedTextField(
                                value = if (pageSection == section) query else "",
                                onValueChange = { if (pageSection == section) query = it },
                                label = { Text(stringResource(R.string.library_search)) },
                                modifier = Modifier.fillMaxWidth().padding(horizontal = gutter).padding(top = if (showSections) 8.dp else 0.dp, bottom = 12.dp),
                                shape = MaterialTheme.shapes.small,
                                singleLine = true,
                                leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
                                trailingIcon = {
                                    if (pageSection == section && query.isNotEmpty()) IconButton(onClick = clearSearch) {
                                        Icon(painterResource(R.drawable.ic_close), stringResource(R.string.library_search_clear))
                                    }
                                },
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                            )
                        }
                        when {
                            pageEntries.isEmpty() && !busy -> {
                                val (title, hint) = when {
                                    catalog.isEmpty() -> R.string.library_empty to R.string.library_hint
                                    pageSection == LibrarySection.COMICS -> R.string.library_comics_empty to R.string.library_comics_hint
                                    else -> R.string.library_books_empty to R.string.library_books_hint
                                }
                                LibraryMessage(title, hint) {
                                    FilledTonalButton(onClick = choose) { Text(stringResource(importLabel)) }
                                }
                            }
                            pageSection == section && searching -> {
                                val results = remember(query, pageEntries) { pageEntries.searchLibrary(query) }
                                if (results.isEmpty()) {
                                    LibraryMessage(R.string.library_search_empty, R.string.library_search_empty_hint) {
                                        TextButton(onClick = clearSearch) { Text(stringResource(R.string.library_search_clear)) }
                                    }
                                } else {
                                    LazyColumn(
                                        contentPadding = PaddingValues(start = gutter, end = gutter, bottom = 24.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) { items(results, key = { it.book.id }) { tile(it, BookLayout.RESULT, Modifier.fillMaxWidth()) } }
                                }
                            }
                            pageEntries.isNotEmpty() -> state.SaveableStateProvider("${pageSection.name}-shelves") {
                                val shelves = remember(pageEntries) {
                                    LibraryShelf.entries.filterNot { it == LibraryShelf.ALL }
                                        .map { it to it.select(pageEntries) }.filter { it.second.isNotEmpty() }
                                }
                                val pageAllLabel = if (pageSection == LibrarySection.COMICS) R.string.library_all_comics else R.string.library_all
                                LazyColumn(
                                    modifier = Modifier.padding(bottom = if (busy) 0.dp else 80.dp),
                                    contentPadding = PaddingValues(bottom = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(24.dp),
                                ) {
                                    shelves.forEach { (shelfItem, books) ->
                                        item(shelfItem.name) {
                                            val hero = books.firstOrNull().takeIf { shelfItem == LibraryShelf.READING }
                                            val row = if (hero != null) books.drop(1) else books
                                            val rowWidth = coverWidth * row.size + 8.dp * (row.size - 1).coerceAtLeast(0)
                                            Column {
                                                ShelfHeading(shelfItem, gutter, showAll = rowWidth > shelfWidth - gutter * 2) {
                                                    selectedShelf = shelfItem
                                                }
                                                if (hero != null) {
                                                    tile(hero, BookLayout.HERO, Modifier.padding(horizontal = gutter).fillMaxWidth())
                                                    if (row.isNotEmpty()) Spacer(Modifier.height(12.dp))
                                                }
                                                if (row.isNotEmpty()) {
                                                    LazyRow(
                                                        contentPadding = PaddingValues(horizontal = gutter),
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                    ) { items(row, key = { it.book.id }) { tile(it, BookLayout.COVER, Modifier.width(coverWidth)) } }
                                                }
                                            }
                                        }
                                    }
                                    item("catalog") {
                                        TextButton(onClick = { selectedShelf = LibraryShelf.ALL }, modifier = Modifier.padding(horizontal = gutter)) {
                                            Text(stringResource(pageAllLabel))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                when {
                    shelf != null -> state.SaveableStateProvider("${section.name}-${shelf.name}") {
                        val books = remember(shelf, entries) { shelf.select(entries) }
                        if (books.isEmpty()) {
                            LibraryMessage(R.string.library_shelf_empty)
                        } else {
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(112.dp),
                                contentPadding = PaddingValues(start = gutter, end = gutter, bottom = 24.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                            ) { items(books, key = { it.book.id }) { tile(it, BookLayout.COVER, Modifier.fillMaxWidth()) } }
                        }
                    }
                    showSections -> {
                        val pagerState = rememberPagerState(initialPage = section.ordinal) { LibrarySection.entries.size }
                        LaunchedEffect(section) {
                            if (pagerState.currentPage != section.ordinal) {
                                pagerState.animateScrollToPage(section.ordinal)
                            }
                        }
                        LaunchedEffect(pagerState) {
                            snapshotFlow { pagerState.settledPage }.collect { page ->
                                val target = LibrarySection.entries[page]
                                if (model.section != target) {
                                    model.section = target
                                    clearSearch()
                                }
                            }
                        }
                        PrimaryTabRow(
                            selectedTabIndex = pagerState.currentPage,
                            containerColor = MaterialTheme.colorScheme.background,
                        ) {
                            LibrarySection.entries.forEach { tab ->
                                Tab(
                                    selected = pagerState.currentPage == tab.ordinal,
                                    onClick = {
                                        if (pagerState.currentPage != tab.ordinal) {
                                            clearSearch()
                                            scope.launch { pagerState.animateScrollToPage(tab.ordinal) }
                                        }
                                    },
                                    text = { Text(stringResource(if (tab == LibrarySection.COMICS) R.string.library_comics else R.string.library_books)) },
                                )
                            }
                        }
                        HorizontalPager(
                            state = pagerState,
                            modifier = Modifier.fillMaxSize(),
                            beyondViewportPageCount = 1,
                        ) { page ->
                            val pageSection = LibrarySection.entries[page]
                            val pageEntries = remember(catalog, pageSection) { catalog.filter { it.book.format.section == pageSection } }
                            pageContent(pageSection, pageEntries)
                        }
                    }
                    else -> pageContent(section, entries)
                }
            }
        }
    }
}

private val LibraryShelf.label: Int get() = when (this) {
    LibraryShelf.READING -> R.string.library_reading
    LibraryShelf.FAVORITES -> R.string.library_favorites
    LibraryShelf.UNREAD -> R.string.library_unread
    LibraryShelf.COMPLETED -> R.string.library_completed
    LibraryShelf.ALL -> R.string.library_all
}

@Composable
private fun ShelfHeading(shelf: LibraryShelf, gutter: Dp, showAll: Boolean, onClick: () -> Unit) {
    val title = stringResource(shelf.label)
    val action = stringResource(R.string.library_shelf_all_label, title)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = gutter).padding(bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        if (showAll) TextButton(onClick, Modifier.semantics { contentDescription = action }) {
            Text(stringResource(R.string.library_shelf_all))
        }
    }
}

@Composable
private fun LibraryMessage(title: Int, details: Int? = null, action: @Composable (() -> Unit)? = null) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        if (details != null) Text(stringResource(details), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        action?.invoke()
    }
}

private enum class BookLayout { HERO, COVER, RESULT }

@Composable
private fun BookTile(
    entry: LibraryEntry, layout: BookLayout, model: LibraryViewModel, modifier: Modifier,
    open: () -> Unit, onMenu: () -> Unit, delete: () -> Unit,
) {
    val book = entry.book
    val busy = model.busy
    var menuOpen by remember(book.id) { mutableStateOf(false) }
    val actionsLabel = stringResource(R.string.book_actions, book.title)
    val showMenu = { onMenu(); menuOpen = true }
    val click = Modifier.combinedClickable(enabled = !busy, onClick = open, onLongClickLabel = actionsLabel, onLongClick = showMenu)
    val menu: @Composable () -> Unit = {
        Box {
            IconButton(
                onClick = showMenu, enabled = !busy,
                colors = IconButtonDefaults.iconButtonColors(
                    containerColor = if (layout == BookLayout.COVER) MaterialTheme.colorScheme.surface else androidx.compose.ui.graphics.Color.Transparent,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
            ) { Icon(painterResource(R.drawable.ic_book_more), actionsLabel) }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(if (entry.favorite) R.string.library_favorite_remove else R.string.library_favorite_add)) },
                    onClick = { menuOpen = false; model.setFavorite(entry) }, enabled = !busy,
                )
                DropdownMenuItem(
                    text = { Text(stringResource(if (entry.completed) R.string.library_uncomplete else R.string.library_complete)) },
                    onClick = { menuOpen = false; model.setCompleted(entry) }, enabled = !busy,
                )
                DropdownMenuItem(text = { Text(stringResource(R.string.book_delete)) }, enabled = !busy,
                    onClick = { menuOpen = false; delete() })
            }
        }
    }
    val cover: @Composable (Modifier) -> Unit = { BookCover(entry, model, it) }
    when (layout) {
        BookLayout.HERO -> Row(
            modifier.clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceContainerLow)
                .then(click).padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            cover(Modifier.width(88.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BookText(entry, showStatus = true)
                Button(onClick = open, enabled = !busy) { Text(stringResource(R.string.library_resume)) }
            }
            Box(Modifier.align(Alignment.Top)) { menu() }
        }
        BookLayout.RESULT -> Row(
            modifier.then(click).padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            cover(Modifier.width(48.dp))
            Column(Modifier.weight(1f)) { BookText(entry, showStatus = true) }
            menu()
        }
        BookLayout.COVER -> Column(modifier.then(click)) {
            Box {
                cover(Modifier.fillMaxWidth())
                Box(Modifier.align(Alignment.TopEnd).padding(4.dp)) { menu() }
            }
            Spacer(Modifier.height(8.dp))
            BookText(entry, showStatus = false)
        }
    }
}

@Composable
private fun BookCover(entry: LibraryEntry, model: LibraryViewModel, modifier: Modifier) {
    val book = entry.book
    val bitmap by produceState<Bitmap?>(null, book.id) {
        value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(model.repository.cover(book.id).path) }
    }
    val shape = MaterialTheme.shapes.extraSmall
    Box(modifier.aspectRatio(2f / 3f).clip(shape).background(MaterialTheme.colorScheme.surfaceVariant)
        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape), contentAlignment = Alignment.Center) {
        val image = bitmap
        if (image != null) Image(image.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(painterResource(R.drawable.ic_launcher_monochrome), null, Modifier.fillMaxWidth(0.78f), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun BookText(entry: LibraryEntry, showStatus: Boolean) {
    val book = entry.book
    Text(book.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
    if (book.author.isNotBlank()) Text(book.author, style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (showStatus || entry.status == LibraryStatus.READING) {
        val progress = entry.progress
        val status = when (entry.status) {
            LibraryStatus.UNREAD -> stringResource(R.string.library_status_unread)
            LibraryStatus.COMPLETED -> stringResource(R.string.library_status_completed)
            LibraryStatus.READING -> if (progress == null) stringResource(R.string.library_status_reading)
                else stringResource(R.string.library_progress, (progress.coerceIn(0.0, 1.0) * 100).toInt().coerceAtMost(99))
        }
        Text(status, style = MaterialTheme.typography.bodySmall, color = if (entry.status == LibraryStatus.READING)
            MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
