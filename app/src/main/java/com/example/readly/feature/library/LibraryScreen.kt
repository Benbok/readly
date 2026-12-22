package com.example.readly.feature.library

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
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
import com.example.readly.data.library.BookFormat
import com.example.readly.data.library.LibraryEntry
import com.example.readly.data.library.LibrarySection
import com.example.readly.data.library.LibraryShelf
import com.example.readly.data.library.LibraryStatus
import com.example.readly.data.library.isComic
import com.example.readly.data.library.searchLibrary
import com.example.readly.data.library.section
import com.example.readly.data.manga.MangaSeries
import com.example.readly.feature.manga.MangaDetailSheet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryScreen(
    model: LibraryViewModel,
    onProfile: () -> Unit,
    open: (Book) -> Unit,
    openManga: (String, String) -> Unit,
    choose: () -> Unit,
    chooseFolder: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val catalog = model.entries
    val mangaList = model.mangaSeries
    val hasComics = catalog.any { it.book.format.isComic }
    val hasManga = mangaList.isNotEmpty()
    val visibleSections = remember(hasComics, hasManga) {
        buildList {
            add(LibrarySection.BOOKS)
            if (hasComics) add(LibrarySection.COMICS)
            if (hasManga) add(LibrarySection.MANGA)
        }
    }
    val section = if (model.section in visibleSections) model.section else LibrarySection.BOOKS
    val entries = remember(catalog, section) { catalog.filter { it.book.format.section == section } }
    val showSections = visibleSections.size > 1
    val allLabel = if (section == LibrarySection.COMICS) R.string.library_all_comics else R.string.library_all
    val importLabel = if (hasComics) R.string.comic_import else R.string.import_book
    val busy = model.busy
    var query by rememberSaveable { mutableStateOf("") }
    var selectedShelf by rememberSaveable { mutableStateOf<LibraryShelf?>(null) }
    var confirmationId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteMangaId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedMangaId by rememberSaveable { mutableStateOf<String?>(null) }
    var importSheetOpen by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val searching = query.isNotBlank()
    val clearSearch = { query = ""; focus.clearFocus() }
    val goBack = { if (selectedShelf != null) selectedShelf = null else clearSearch() }
    BackHandler(enabled = selectedShelf != null || searching, onBack = goBack)
    val resources = LocalContext.current.resources
    val snackbars = remember { SnackbarHostState() }
    val state = rememberSaveableStateHolder()
    val scope = rememberCoroutineScope()

    LaunchedEffect(model.importRevision) {
        if (model.importRevision > 0) {
            selectedShelf = null
            clearSearch()
        }
    }
    LaunchedEffect(model, resources) {
        model.events.collect { notice ->
            val message = notice.argument?.let { resources.getString(notice.message, it) } ?: resources.getString(notice.message)
            val retry = resources.getString(R.string.retry).takeIf { notice.retry }
            if (snackbars.showSnackbar(message, retry, duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) {
                if (notice.retryFolder) chooseFolder() else choose()
            }
        }
    }
    if (importSheetOpen) {
        ImportChoiceSheet(
            onDismiss = { importSheetOpen = false },
            onChooseFile = { importSheetOpen = false; choose() },
            onChooseFolder = { importSheetOpen = false; chooseFolder() },
        )
    }
    mangaList.firstOrNull { it.id == selectedMangaId }?.let { series ->
        MangaDetailSheet(
            series = series,
            coverFile = model.mangaRepository.coverFile(series.id),
            onDismiss = { selectedMangaId = null },
            onOpenChapter = { chapter ->
                selectedMangaId = null
                openManga(series.id, chapter.id)
            },
            onToggleChapterCompleted = { chapter, completed ->
                model.setMangaChapterCompleted(series.id, chapter.id, completed)
            },
            onDeleteSeries = {
                selectedMangaId = null
                deleteMangaId = series.id
            },
        )
    }
    mangaList.firstOrNull { it.id == deleteMangaId }?.let { series ->
        AlertDialog(
            onDismissRequest = { deleteMangaId = null },
            title = { Text(stringResource(R.string.manga_delete_title)) },
            text = { Text(stringResource(R.string.manga_delete_details, series.title)) },
            dismissButton = { TextButton(onClick = { deleteMangaId = null }) { Text(stringResource(R.string.book_delete_cancel)) } },
            confirmButton = {
                TextButton(onClick = { deleteMangaId = null; model.deleteManga(series.id) }, enabled = !busy) {
                    Text(stringResource(R.string.book_delete), color = scheme.error)
                }
            },
        )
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
                    Text(stringResource(R.string.book_delete), color = scheme.error)
                }
            },
        )
    }
    val tile: @Composable (LibraryEntry, BookLayout, Modifier) -> Unit = { entry, layout, modifier ->
        BookTile(
            entry = entry,
            layout = layout,
            model = model,
            modifier = modifier,
            open = {
                focus.clearFocus()
                open(entry.book)
            },
            onMenu = { focus.clearFocus() },
            delete = { confirmationId = entry.book.id },
        )
    }
    val shelf = selectedShelf
    Scaffold(
        modifier = Modifier.imePadding(),
        containerColor = scheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (shelf == LibraryShelf.ALL) allLabel else shelf?.label ?: R.string.library)) },
                navigationIcon = {
                    if (shelf != null) {
                        IconButton(onClick = goBack) {
                            Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back))
                        }
                    }
                },
                actions = {
                    if (shelf == null) {
                        FilledTonalButton(
                            onClick = onProfile,
                            modifier = Modifier.padding(end = 12.dp).heightIn(min = 36.dp),
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = scheme.surfaceContainerHigh,
                                contentColor = scheme.onSurface,
                            ),
                        ) {
                            Text(
                                stringResource(R.string.profile),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = scheme.background),
            )
        },
        snackbarHost = { SnackbarHost(snackbars) },
        floatingActionButton = {
            val activeNotEmpty = if (section == LibrarySection.MANGA) mangaList.isNotEmpty() else entries.isNotEmpty()
            if (activeNotEmpty && !busy && !searching && shelf == null) {
                ExtendedFloatingActionButton(
                    onClick = { importSheetOpen = true },
                    icon = { Icon(painterResource(R.drawable.ic_plus), contentDescription = null) },
                    text = { Text(stringResource(importLabel)) },
                    containerColor = scheme.primaryContainer,
                    contentColor = scheme.onPrimaryContainer,
                )
            }
        },
    ) { insets ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(insets)) {
            val gutter = if (maxWidth >= 600.dp) 24.dp else 16.dp
            val coverWidth = if (maxWidth >= 600.dp) 144.dp else 112.dp
            val shelfWidth = maxWidth
            Column(Modifier.fillMaxSize()) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (model.importingFolder) {
                    Text(
                        stringResource(R.string.library_importing_folder),
                        Modifier.padding(horizontal = gutter, vertical = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                } else if (model.importing) {
                    Text(
                        stringResource(R.string.library_importing_file),
                        Modifier.padding(horizontal = gutter, vertical = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                val pageContent: @Composable (LibrarySection, List<LibraryEntry>) -> Unit = { pageSection, pageEntries ->
                    Column(Modifier.fillMaxSize()) {
                        if (pageEntries.isNotEmpty()) {
                            LibrarySearchField(
                                value = if (pageSection == section) query else "",
                                placeholderRes = R.string.library_search,
                                onValueChange = { if (pageSection == section) query = it },
                                onClear = clearSearch,
                                onSearch = { focus.clearFocus() },
                                modifier = Modifier.fillMaxWidth()
                                    .padding(horizontal = gutter)
                                    .padding(top = if (showSections) 12.dp else 4.dp, bottom = 12.dp),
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
                                    FilledTonalButton(onClick = { importSheetOpen = true }) {
                                        Text(stringResource(importLabel))
                                    }
                                    if (catalog.isEmpty()) {
                                        TextButton(onClick = chooseFolder) {
                                            Text(stringResource(R.string.import_choice_folder))
                                        }
                                    }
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
                                    ) {
                                        item("search-results") {
                                            Column(
                                                Modifier.fillMaxWidth()
                                                    .clip(MaterialTheme.shapes.large)
                                                    .background(scheme.surfaceContainerLow),
                                            ) {
                                                results.forEachIndexed { index, entry ->
                                                    if (index > 0) {
                                                        HorizontalDivider(
                                                            Modifier.padding(start = 76.dp, end = 16.dp),
                                                            color = scheme.outlineVariant.copy(alpha = 0.55f),
                                                        )
                                                    }
                                                    tile(entry, BookLayout.RESULT, Modifier.fillMaxWidth())
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            pageEntries.isNotEmpty() -> state.SaveableStateProvider("${pageSection.name}-shelves") {
                                val shelves = remember(pageEntries) {
                                    LibraryShelf.entries.filterNot { it == LibraryShelf.ALL }
                                        .map { it to it.select(pageEntries) }
                                        .filter { it.second.isNotEmpty() }
                                }
                                val pageAllLabel = if (pageSection == LibrarySection.COMICS) R.string.library_all_comics else R.string.library_all
                                LazyColumn(
                                    modifier = Modifier.padding(bottom = if (busy) 0.dp else 80.dp),
                                    contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp),
                                    verticalArrangement = Arrangement.spacedBy(24.dp),
                                ) {
                                    shelves.forEach { (shelfItem, books) ->
                                        item(shelfItem.name) {
                                            val hero = books.firstOrNull().takeIf { shelfItem == LibraryShelf.READING }
                                            val row = if (hero != null) books.drop(1) else books
                                            val rowWidth = coverWidth * row.size + 12.dp * (row.size - 1).coerceAtLeast(0)
                                            Column {
                                                ShelfHeading(
                                                    shelf = shelfItem,
                                                    count = books.size,
                                                    gutter = gutter,
                                                    showAll = rowWidth > shelfWidth - gutter * 2,
                                                ) { selectedShelf = shelfItem }
                                                if (hero != null) {
                                                    tile(hero, BookLayout.HERO, Modifier.padding(horizontal = gutter).fillMaxWidth())
                                                    if (row.isNotEmpty()) Spacer(Modifier.height(16.dp))
                                                }
                                                if (row.isNotEmpty()) {
                                                    LazyRow(
                                                        contentPadding = PaddingValues(horizontal = gutter),
                                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                                    ) {
                                                        items(row, key = { it.book.id }) {
                                                            tile(it, BookLayout.COVER, Modifier.width(coverWidth))
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    item("catalog") {
                                        CatalogFooterRow(
                                            labelRes = pageAllLabel,
                                            count = pageEntries.size,
                                            modifier = Modifier.padding(horizontal = gutter),
                                            onClick = { selectedShelf = LibraryShelf.ALL },
                                        )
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
                                contentPadding = PaddingValues(start = gutter, end = gutter, top = 8.dp, bottom = 24.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                                verticalArrangement = Arrangement.spacedBy(20.dp),
                            ) {
                                items(books, key = { it.book.id }) {
                                    tile(it, BookLayout.COVER, Modifier.fillMaxWidth())
                                }
                            }
                        }
                    }
                    showSections -> {
                        val activeIndex = visibleSections.indexOf(section).coerceAtLeast(0)
                        val pagerState = rememberPagerState(initialPage = activeIndex) { visibleSections.size }
                        LaunchedEffect(section, visibleSections) {
                            val targetIndex = visibleSections.indexOf(section).coerceAtLeast(0)
                            if (pagerState.currentPage != targetIndex) {
                                pagerState.animateScrollToPage(targetIndex)
                            }
                        }
                        LaunchedEffect(pagerState, visibleSections) {
                            snapshotFlow { pagerState.settledPage }.collect { page ->
                                val target = visibleSections.getOrNull(page) ?: return@collect
                                if (model.section != target) {
                                    model.section = target
                                    clearSearch()
                                }
                            }
                        }
                        PrimaryTabRow(
                            selectedTabIndex = pagerState.currentPage.coerceIn(0, visibleSections.lastIndex),
                            containerColor = scheme.background,
                            divider = { HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.55f)) },
                        ) {
                            visibleSections.forEachIndexed { index, tab ->
                                Tab(
                                    selected = pagerState.currentPage == index,
                                    onClick = {
                                        if (pagerState.currentPage != index) {
                                            clearSearch()
                                            scope.launch { pagerState.animateScrollToPage(index) }
                                        }
                                    },
                                    text = {
                                        Text(
                                            stringResource(
                                                when (tab) {
                                                    LibrarySection.BOOKS -> R.string.library_books
                                                    LibrarySection.COMICS -> R.string.library_comics
                                                    LibrarySection.MANGA -> R.string.library_manga
                                                },
                                            ),
                                        )
                                    },
                                )
                            }
                        }
                        HorizontalPager(
                            state = pagerState,
                            modifier = Modifier.fillMaxSize(),
                            beyondViewportPageCount = 1,
                        ) { page ->
                            val pageSection = visibleSections.getOrNull(page) ?: LibrarySection.BOOKS
                            if (pageSection == LibrarySection.MANGA) {
                                MangaSectionContent(
                                    seriesList = mangaList,
                                    model = model,
                                    query = if (pageSection == section) query else "",
                                    onQueryChange = { if (pageSection == section) query = it },
                                    onClearQuery = clearSearch,
                                    gutter = gutter,
                                    busy = busy,
                                    onOpen = {
                                        focus.clearFocus()
                                        selectedMangaId = it.id
                                    },
                                    onDelete = { deleteMangaId = it.id },
                                    onImportFolder = chooseFolder,
                                )
                            } else {
                                val pageEntries = remember(catalog, pageSection) { catalog.filter { it.book.format.section == pageSection } }
                                pageContent(pageSection, pageEntries)
                            }
                        }
                    }
                    else -> pageContent(section, entries)
                }
            }
        }
    }
}

@Composable
private fun LibrarySearchField(
    value: String,
    placeholderRes: Int,
    onValueChange: (String) -> Unit,
    onClear: () -> Unit,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    TextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = {
            Text(
                stringResource(placeholderRes),
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        modifier = modifier,
        shape = MaterialTheme.shapes.extraLarge,
        singleLine = true,
        leadingIcon = {
            Icon(
                painterResource(R.drawable.ic_search),
                contentDescription = null,
                tint = scheme.onSurfaceVariant,
            )
        },
        trailingIcon = {
            if (value.isNotEmpty()) {
                IconButton(onClick = onClear) {
                    Icon(
                        painterResource(R.drawable.ic_close),
                        stringResource(R.string.library_search_clear),
                        tint = scheme.onSurfaceVariant,
                    )
                }
            }
        },
        colors = TextFieldDefaults.colors(
            focusedContainerColor = scheme.surfaceContainerHigh,
            unfocusedContainerColor = scheme.surfaceContainerHigh,
            disabledContainerColor = scheme.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
        ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
    )
}

private val LibraryShelf.label: Int
    get() = when (this) {
        LibraryShelf.READING -> R.string.library_reading
        LibraryShelf.FAVORITES -> R.string.library_favorites
        LibraryShelf.UNREAD -> R.string.library_unread
        LibraryShelf.COMPLETED -> R.string.library_completed
        LibraryShelf.ALL -> R.string.library_all
    }

@Composable
private fun ShelfHeading(
    shelf: LibraryShelf,
    count: Int,
    gutter: Dp,
    showAll: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val title = stringResource(shelf.label)
    val action = stringResource(R.string.library_shelf_all_label, title)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = gutter).padding(bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            title,
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleMedium,
            color = scheme.onBackground,
        )
        Text(
            count.toString(),
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )
        Spacer(Modifier.weight(1f))
        if (showAll) {
            TextButton(
                onClick = onClick,
                modifier = Modifier.semantics { contentDescription = action },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(stringResource(R.string.library_shelf_all))
            }
        }
    }
}

@Composable
private fun CatalogFooterRow(
    labelRes: Int,
    count: Int,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(MaterialTheme.shapes.large)
            .background(scheme.surfaceContainerLow)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            stringResource(labelRes),
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium,
            color = scheme.onSurface,
        )
        Text(
            count.toString(),
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurfaceVariant,
        )
        Icon(
            painterResource(R.drawable.ic_profile_chevron),
            contentDescription = null,
            tint = scheme.onSurfaceVariant,
        )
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
        if (details != null) {
            Text(
                stringResource(details),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        action?.invoke()
    }
}

private enum class BookLayout { HERO, COVER, RESULT }

@Composable
private fun BookTile(
    entry: LibraryEntry,
    layout: BookLayout,
    model: LibraryViewModel,
    modifier: Modifier,
    open: () -> Unit,
    onMenu: () -> Unit,
    delete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val book = entry.book
    val busy = model.busy
    var menuOpen by remember(book.id) { mutableStateOf(false) }
    val actionsLabel = stringResource(R.string.book_actions, book.title)
    val showMenu = { onMenu(); menuOpen = true }
    val click = Modifier.combinedClickable(
        enabled = !busy,
        onClick = open,
        onLongClickLabel = actionsLabel,
        onLongClick = showMenu,
    )
    val dropdownMenu: @Composable () -> Unit = {
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(if (entry.favorite) R.string.library_favorite_remove else R.string.library_favorite_add)) },
                onClick = { menuOpen = false; model.setFavorite(entry) },
                enabled = !busy,
            )
            DropdownMenuItem(
                text = { Text(stringResource(if (entry.completed) R.string.library_uncomplete else R.string.library_complete)) },
                onClick = { menuOpen = false; model.setCompleted(entry) },
                enabled = !busy,
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.book_delete)) },
                enabled = !busy,
                onClick = { menuOpen = false; delete() },
            )
        }
    }
    val plainMenuButton: @Composable () -> Unit = {
        Box {
            IconButton(onClick = showMenu, enabled = !busy) {
                Icon(
                    painterResource(R.drawable.ic_book_more),
                    actionsLabel,
                    tint = scheme.onSurfaceVariant,
                )
            }
            dropdownMenu()
        }
    }
    val coverMenuButton: @Composable () -> Unit = {
        Box(contentAlignment = Alignment.Center) {
            IconButton(onClick = showMenu, enabled = !busy) {
                Box(
                    Modifier.size(28.dp)
                        .clip(CircleShape)
                        .background(scheme.surface.copy(alpha = 0.84f))
                        .border(1.dp, scheme.outlineVariant.copy(alpha = 0.45f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(R.drawable.ic_book_more),
                        actionsLabel,
                        modifier = Modifier.size(18.dp),
                        tint = scheme.onSurface,
                    )
                }
            }
            dropdownMenu()
        }
    }
    val cover: @Composable (Modifier) -> Unit = { BookCover(entry, model, it) }
    val readingProgress = if (entry.status == LibraryStatus.READING) entry.progress?.toFloat()?.coerceIn(0f, 1f) else null

    when (layout) {
        BookLayout.HERO -> Row(
            modifier.clip(MaterialTheme.shapes.large)
                .background(scheme.surfaceContainerLow)
                .then(click)
                .padding(start = 14.dp, top = 14.dp, bottom = 14.dp, end = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            cover(Modifier.width(92.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FormatBadge(book.format)
                    if (entry.favorite) {
                        Icon(
                            painterResource(R.drawable.ic_reader_bookmark),
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = scheme.tertiary,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                }
                BookText(entry, showStatus = true, showFavoriteDot = false, showFormat = false)
                if (readingProgress != null) {
                    ThinProgressBar(progress = readingProgress, height = 4.dp)
                }
                Spacer(Modifier.height(2.dp))
                Button(onClick = open, enabled = !busy) {
                    Text(stringResource(R.string.library_resume))
                }
            }
            Box(Modifier.align(Alignment.Top)) { plainMenuButton() }
        }
        BookLayout.RESULT -> Row(
            modifier.then(click).padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            cover(Modifier.width(48.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                BookText(entry, showStatus = true, showFavoriteDot = true, showFormat = true)
            }
            plainMenuButton()
        }
        BookLayout.COVER -> Column(modifier.then(click)) {
            Box {
                cover(Modifier.fillMaxWidth())
                Box(Modifier.align(Alignment.TopEnd)) { coverMenuButton() }
            }
            if (readingProgress != null) {
                Spacer(Modifier.height(6.dp))
                ThinProgressBar(progress = readingProgress, height = 3.dp)
                Spacer(Modifier.height(6.dp))
            } else {
                Spacer(Modifier.height(8.dp))
            }
            BookText(entry, showStatus = false, showFavoriteDot = true, showFormat = false)
        }
    }
}

@Composable
private fun ThinProgressBar(progress: Float, height: Dp) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.fillMaxWidth()
            .height(height)
            .clip(CircleShape)
            .background(scheme.surfaceContainerHighest),
    ) {
        Box(
            Modifier.fillMaxHeight()
                .fillMaxWidth(progress.coerceIn(0.02f, 1f))
                .clip(CircleShape)
                .background(scheme.primary),
        )
    }
}

@Composable
private fun FormatBadge(format: BookFormat) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.clip(MaterialTheme.shapes.extraSmall)
            .background(scheme.surfaceContainerHigh)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            format.extension.uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = scheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun BookCover(entry: LibraryEntry, model: LibraryViewModel, modifier: Modifier) {
    val book = entry.book
    val bitmap by produceState<Bitmap?>(null, book.id) {
        value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(model.repository.cover(book.id).path) }
    }
    CoverFrame(bitmap = bitmap, modifier = modifier)
}

@Composable
private fun CoverFrame(bitmap: Bitmap?, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.extraSmall
    Box(
        modifier.aspectRatio(2f / 3f)
            .clip(shape)
            .background(scheme.surfaceVariant)
            .border(1.dp, scheme.outlineVariant, shape),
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
                painterResource(R.drawable.ic_launcher_monochrome),
                contentDescription = null,
                modifier = Modifier.fillMaxWidth(0.78f),
                tint = scheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun BookText(
    entry: LibraryEntry,
    showStatus: Boolean,
    showFavoriteDot: Boolean,
    showFormat: Boolean,
) {
    val scheme = MaterialTheme.colorScheme
    val book = entry.book
    Text(
        book.title,
        style = MaterialTheme.typography.titleMedium,
        color = scheme.onSurface,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
    if (book.author.isNotBlank()) {
        Text(
            book.author,
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    val shouldShowStatus = showStatus || entry.status == LibraryStatus.READING
    val shouldShowFavorite = showFavoriteDot && entry.favorite
    if (shouldShowStatus || shouldShowFavorite || showFormat) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (shouldShowStatus) {
                val progress = entry.progress
                val status = when (entry.status) {
                    LibraryStatus.UNREAD -> stringResource(R.string.library_status_unread)
                    LibraryStatus.COMPLETED -> stringResource(R.string.library_status_completed)
                    LibraryStatus.READING -> if (progress == null) stringResource(R.string.library_status_reading)
                    else stringResource(R.string.library_progress, (progress.coerceIn(0.0, 1.0) * 100).toInt().coerceAtMost(99))
                }
                Text(
                    status,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (entry.status == LibraryStatus.READING) scheme.primary else scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (showFormat) {
                Text(
                    book.format.extension.uppercase(),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            if (shouldShowFavorite) {
                Icon(
                    painterResource(R.drawable.ic_reader_bookmark),
                    contentDescription = null,
                    modifier = Modifier.size(13.dp),
                    tint = scheme.tertiary,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ImportChoiceSheet(
    onDismiss: () -> Unit,
    onChooseFile: () -> Unit,
    onChooseFolder: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = scheme.surfaceContainerLow,
        contentColor = scheme.onSurface,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(bottom = 24.dp),
        ) {
            Text(
                stringResource(R.string.import_choice_title),
                Modifier.padding(horizontal = 20.dp).padding(bottom = 12.dp),
                style = MaterialTheme.typography.titleLarge,
            )
            ImportChoiceRow(
                icon = R.drawable.ic_library_file,
                title = R.string.import_choice_file,
                hint = R.string.import_choice_file_hint,
                onClick = onChooseFile,
            )
            HorizontalDivider(
                modifier = Modifier.padding(start = 76.dp, end = 20.dp),
                color = scheme.outlineVariant.copy(alpha = 0.55f),
            )
            ImportChoiceRow(
                icon = R.drawable.ic_library_folder,
                title = R.string.import_choice_folder,
                hint = R.string.import_choice_folder_hint,
                onClick = onChooseFolder,
            )
        }
    }
}

@Composable
private fun ImportChoiceRow(icon: Int, title: Int, hint: Int, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            Modifier.size(40.dp)
                .clip(MaterialTheme.shapes.medium)
                .background(scheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(icon),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = scheme.onSurfaceVariant,
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium, color = scheme.onSurface)
            Text(
                stringResource(hint),
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
            )
        }
        Icon(
            painterResource(R.drawable.ic_profile_chevron),
            contentDescription = null,
            tint = scheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun MangaSectionContent(
    seriesList: List<MangaSeries>,
    model: LibraryViewModel,
    query: String,
    onQueryChange: (String) -> Unit,
    onClearQuery: () -> Unit,
    gutter: Dp,
    busy: Boolean,
    onOpen: (MangaSeries) -> Unit,
    onDelete: (MangaSeries) -> Unit,
    onImportFolder: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    if (seriesList.isEmpty() && !busy) {
        LibraryMessage(R.string.library_manga_empty, R.string.library_manga_hint) {
            FilledTonalButton(onClick = onImportFolder) {
                Text(stringResource(R.string.import_choice_folder))
            }
        }
        return
    }
    val filtered = remember(seriesList, query) {
        val needle = query.trim().lowercase().replace('ё', 'е')
        if (needle.isEmpty()) seriesList
        else seriesList.filter { it.title.lowercase().replace('ё', 'е').contains(needle) }
    }
    Column(Modifier.fillMaxSize()) {
        LibrarySearchField(
            value = query,
            placeholderRes = R.string.library_manga_search,
            onValueChange = onQueryChange,
            onClear = onClearQuery,
            onSearch = { focus.clearFocus() },
            modifier = Modifier.fillMaxWidth()
                .padding(horizontal = gutter)
                .padding(top = 12.dp, bottom = 12.dp),
        )
        if (filtered.isEmpty()) {
            LibraryMessage(R.string.library_search_empty, R.string.library_search_empty_hint) {
                TextButton(onClick = onClearQuery) { Text(stringResource(R.string.library_search_clear)) }
            }
            return@Column
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(112.dp),
            contentPadding = PaddingValues(
                start = gutter,
                end = gutter,
                top = 4.dp,
                bottom = if (busy) 24.dp else 96.dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            items(filtered, key = { it.id }) { series ->
                var menuOpen by remember(series.id) { mutableStateOf(false) }
                val coverFile = remember(series.id) { model.mangaRepository.coverFile(series.id) }
                val bitmap by produceState<Bitmap?>(null, coverFile.path) {
                    value = withContext(Dispatchers.IO) {
                        if (coverFile.isFile) BitmapFactory.decodeFile(coverFile.path) else null
                    }
                }
                val actionsLabel = stringResource(R.string.manga_actions, series.title)
                val completedCount = series.completedChapterIds.size
                val started = completedCount > 0 || series.lastChapterId != null || series.chapterPositions.isNotEmpty()
                val progressFraction = if (series.chapterCount > 0 && started) {
                    (completedCount.toFloat() / series.chapterCount.toFloat()).coerceIn(0f, 1f)
                } else null
                val allCompleted = series.chapterCount > 0 && completedCount >= series.chapterCount
                Column(
                    Modifier.fillMaxWidth()
                        .combinedClickable(
                            enabled = !busy,
                            onClick = { onOpen(series) },
                            onLongClickLabel = actionsLabel,
                            onLongClick = { menuOpen = true },
                        ),
                ) {
                    Box {
                        CoverFrame(bitmap = bitmap, modifier = Modifier.fillMaxWidth())
                        Box(Modifier.align(Alignment.TopEnd)) {
                            IconButton(onClick = { menuOpen = true }, enabled = !busy) {
                                Box(
                                    Modifier.size(28.dp)
                                        .clip(CircleShape)
                                        .background(scheme.surface.copy(alpha = 0.84f))
                                        .border(1.dp, scheme.outlineVariant.copy(alpha = 0.45f), CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        painterResource(R.drawable.ic_book_more),
                                        actionsLabel,
                                        modifier = Modifier.size(18.dp),
                                        tint = scheme.onSurface,
                                    )
                                }
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.book_delete)) },
                                    enabled = !busy,
                                    onClick = { menuOpen = false; onDelete(series) },
                                )
                            }
                        }
                    }
                    if (progressFraction != null && !allCompleted) {
                        Spacer(Modifier.height(6.dp))
                        ThinProgressBar(progress = progressFraction, height = 3.dp)
                        Spacer(Modifier.height(6.dp))
                    } else {
                        Spacer(Modifier.height(8.dp))
                    }
                    Text(
                        series.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = scheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        when {
                            allCompleted -> stringResource(R.string.library_status_completed)
                            completedCount > 0 -> stringResource(R.string.manga_chapter_progress, completedCount, series.chapterCount)
                            else -> stringResource(R.string.manga_chapter_count, series.chapterCount)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (started && !allCompleted) scheme.primary else scheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
