package com.example.readly.feature.library

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import com.example.readly.LibraryViewModel
import com.example.readly.R
import com.example.readly.data.library.Book
import com.example.readly.data.library.CatalogItem
import com.example.readly.data.library.LibraryEntry
import com.example.readly.data.library.LibrarySection
import com.example.readly.data.library.LibraryShelf
import com.example.readly.data.library.LibraryStatus
import com.example.readly.data.library.ShelfScope
import com.example.readly.data.library.ShelfItemKey
import com.example.readly.data.library.isComic
import com.example.readly.data.library.searchCatalog
import com.example.readly.data.library.section
import com.example.readly.data.library.selectItems
import com.example.readly.data.library.shelfScope
import com.example.readly.feature.manga.MangaDetailSheet
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface LibraryDestination {
    data object Root : LibraryDestination
    data class SystemShelf(val shelf: LibraryShelf) : LibraryDestination
    data object Unassigned : LibraryDestination
    data class UserShelfView(val shelfId: String) : LibraryDestination

    companion object {
        fun encode(destination: LibraryDestination): String? = when (destination) {
            Root -> null
            is SystemShelf -> "sys:${destination.shelf.name}"
            Unassigned -> "unassigned"
            is UserShelfView -> "shelf:${destination.shelfId}"
        }

        fun decode(raw: String?): LibraryDestination = when {
            raw == null -> Root
            raw == "unassigned" -> Unassigned
            raw.startsWith("sys:") -> LibraryShelf.entries.firstOrNull { it.name == raw.removePrefix("sys:") }
                ?.let(::SystemShelf) ?: Root
            raw.startsWith("shelf:") -> raw.removePrefix("shelf:").takeIf { it.isNotBlank() }
                ?.let(::UserShelfView) ?: Root
            else -> Root
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryScreen(
    model: LibraryViewModel,
    onProfile: () -> Unit,
    open: (Book) -> Unit,
    openManga: (String, String) -> Unit,
    choose: () -> Unit,
    chooseFolder: () -> Unit,
    companionContent: @Composable (Boolean) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val catalog = model.entries
    val mangaList = model.mangaSeries
    val shelfState = model.shelfState
    val hasComics = catalog.any { it.book.format.isComic }
    val hasManga = mangaList.isNotEmpty()
    val hasVisual = hasComics || hasManga
    val visibleSections = remember(hasVisual) {
        buildList {
            add(LibrarySection.BOOKS)
            if (hasVisual) add(LibrarySection.COMICS_MANGA)
            add(LibrarySection.READLYBOT)
        }
    }
    val section = if (model.section in visibleSections) model.section else LibrarySection.BOOKS
    val bookItems = remember(catalog) {
        catalog.filter { it.book.format.section == LibrarySection.BOOKS }.map(CatalogItem::BookItem)
    }
    val visualItems = remember(catalog, mangaList) {
        buildList {
            catalog.filter { it.book.format.section == LibrarySection.COMICS_MANGA }.forEach {
                add(CatalogItem.BookItem(it))
            }
            mangaList.forEach { add(CatalogItem.MangaItem(it)) }
        }
    }
    fun itemsFor(target: LibrarySection): List<CatalogItem> = when (target) {
        LibrarySection.BOOKS -> bookItems
        LibrarySection.COMICS_MANGA -> visualItems
        LibrarySection.READLYBOT -> emptyList()
    }
    val activeItems = itemsFor(section)
    val activeScope = section.shelfScope
    val showSections = visibleSections.size > 1
    val allLabel = if (section == LibrarySection.COMICS_MANGA) R.string.library_all_comics else R.string.library_all
    val importLabel = if (hasComics) R.string.comic_import else R.string.import_book
    val busy = model.busy

    var query by rememberSaveable { mutableStateOf("") }
    var destinationKey by rememberSaveable { mutableStateOf<String?>(null) }
    val destination = LibraryDestination.decode(destinationKey)
    val setDestination: (LibraryDestination) -> Unit = { destinationKey = LibraryDestination.encode(it) }

    var confirmationId by rememberSaveable { mutableStateOf<String?>(null) }
    var renameItemKey by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteMangaId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedMangaId by rememberSaveable { mutableStateOf<String?>(null) }
    var importSheetOpen by rememberSaveable { mutableStateOf(false) }

    var assignItemKey by rememberSaveable { mutableStateOf<String?>(null) }
    var createShelfScopeName by rememberSaveable { mutableStateOf<String?>(null) }
    var createShelfAssignKey by rememberSaveable { mutableStateOf<String?>(null) }
    var renameShelfId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteShelfId by rememberSaveable { mutableStateOf<String?>(null) }
    var addItemsShelfId by rememberSaveable { mutableStateOf<String?>(null) }
    var shelfMenuOpen by remember { mutableStateOf(false) }

    val focus = LocalFocusManager.current
    val searching = query.isNotBlank()
    val clearSearch = { query = ""; focus.clearFocus() }
    val goBack = { if (destination != LibraryDestination.Root) setDestination(LibraryDestination.Root) else clearSearch() }
    BackHandler(enabled = destination != LibraryDestination.Root || searching, onBack = goBack)

    val resources = LocalContext.current.resources
    val snackbars = remember { SnackbarHostState() }
    val state = rememberSaveableStateHolder()
    val scope = rememberCoroutineScope()

    val openUserShelf = (destination as? LibraryDestination.UserShelfView)?.shelfId?.let(shelfState::shelfById)
    LaunchedEffect(destination, openUserShelf, section) {
        if (destination is LibraryDestination.UserShelfView && openUserShelf == null) {
            setDestination(LibraryDestination.Root)
        }
        if (destination != LibraryDestination.Root && section == LibrarySection.READLYBOT) {
            setDestination(LibraryDestination.Root)
        }
    }
    LaunchedEffect(model.importRevision) {
        if (model.importRevision > 0) {
            setDestination(LibraryDestination.Root)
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

    assignItemKey?.let { itemKey ->
        val item = activeItems.firstOrNull { it.itemKey == itemKey }
            ?: (bookItems + visualItems).firstOrNull { it.itemKey == itemKey }
        if (item == null) {
            assignItemKey = null
        } else {
            val scopeItems = if (item.scope == ShelfScope.BOOKS) bookItems else visualItems
            val availableKeys = remember(scopeItems) { scopeItems.map { it.itemKey } }
            val scopeShelves = remember(shelfState, item.scope) { shelfState.shelvesIn(item.scope) }
            val counts = remember(scopeShelves, availableKeys, shelfState) {
                scopeShelves.associate { it.id to shelfState.countOnShelf(it.id, availableKeys, item.scope) }
            }
            AssignShelfSheet(
                itemTitle = item.title,
                currentShelfId = shelfState.shelfFor(item.itemKey, item.scope)?.id,
                shelves = scopeShelves,
                shelfCounts = counts,
                onDismiss = { assignItemKey = null },
                onSelectShelf = { targetId ->
                    assignItemKey = null
                    model.assignToShelf(item.itemKey, item.scope, targetId)
                },
                onCreateAndAssign = {
                    val key = item.itemKey
                    val targetScope = item.scope
                    assignItemKey = null
                    createShelfAssignKey = key
                    createShelfScopeName = targetScope.name
                },
            )
        }
    }

    createShelfScopeName?.let { scopeName ->
        val targetScope = ShelfScope.entries.firstOrNull { it.name == scopeName }
        if (targetScope == null) {
            createShelfScopeName = null
            createShelfAssignKey = null
        } else {
            ShelfNameDialog(
                scope = targetScope,
                shelfState = shelfState,
                isRename = false,
                onDismiss = {
                    createShelfScopeName = null
                    createShelfAssignKey = null
                },
                onConfirm = { name ->
                    val assignKey = createShelfAssignKey
                    createShelfScopeName = null
                    createShelfAssignKey = null
                    model.createShelf(targetScope, name, assignItemKey = assignKey)
                },
            )
        }
    }

    renameShelfId?.let { targetId ->
        val targetShelf = shelfState.shelfById(targetId)
        if (targetShelf == null) {
            renameShelfId = null
        } else {
            ShelfNameDialog(
                scope = targetShelf.scope,
                shelfState = shelfState,
                initialName = targetShelf.name,
                excludeShelfId = targetShelf.id,
                isRename = true,
                onDismiss = { renameShelfId = null },
                onConfirm = { newName ->
                    renameShelfId = null
                    model.renameShelf(targetShelf.id, newName)
                },
            )
        }
    }

    deleteShelfId?.let { targetId ->
        val targetShelf = shelfState.shelfById(targetId)
        if (targetShelf == null) {
            deleteShelfId = null
        } else {
            DeleteShelfDialog(
                shelf = targetShelf,
                onDismiss = { deleteShelfId = null },
                onConfirm = {
                    deleteShelfId = null
                    if ((destination as? LibraryDestination.UserShelfView)?.shelfId == targetShelf.id) {
                        setDestination(LibraryDestination.Root)
                    }
                    model.deleteShelf(targetShelf.id)
                },
            )
        }
    }

    addItemsShelfId?.let { targetId ->
        val targetShelf = shelfState.shelfById(targetId)
        if (targetShelf == null) {
            addItemsShelfId = null
        } else {
            val sectionList = if (targetShelf.scope == ShelfScope.BOOKS) bookItems else visualItems
            AddItemsToShelfSheet(
                targetShelf = targetShelf,
                allSectionItems = sectionList,
                shelfState = shelfState,
                onDismiss = { addItemsShelfId = null },
                onAddSelected = { keys ->
                    addItemsShelfId = null
                    model.assignItemsToShelf(keys, targetShelf.scope, targetShelf.id)
                },
            )
        }
    }

    renameItemKey?.let { key ->
        val item = (bookItems + visualItems).firstOrNull { it.itemKey == key }
        if (item != null) {
            RenameLibraryItemDialog(
                itemKey = key,
                title = item.title,
                busy = busy,
                onDismiss = { renameItemKey = null },
                onSave = { title ->
                    renameItemKey = null
                    model.renameItem(item, title)
                },
            )
        } else {
            LaunchedEffect(key) { renameItemKey = null }
        }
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
            onRenameSeries = {
                selectedMangaId = null
                renameItemKey = ShelfItemKey.manga(series.id)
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

    val tile: @Composable (CatalogItem, BookLayout, Modifier, Boolean) -> Unit = { item, layout, modifier, inUserShelf ->
        val currentShelf = shelfState.shelfFor(item.itemKey, item.scope)
        when (item) {
            is CatalogItem.BookItem -> BookTile(
                entry = item.entry,
                layout = layout,
                model = model,
                modifier = modifier,
                currentShelfName = currentShelf?.name,
                showRemoveFromShelf = inUserShelf,
                open = {
                    focus.clearFocus()
                    open(item.entry.book)
                },
                onMenu = { focus.clearFocus() },
                onAssignShelf = { assignItemKey = item.itemKey },
                onRemoveFromShelf = { model.assignToShelf(item.itemKey, item.scope, null) },
                onRename = { renameItemKey = item.itemKey },
                delete = { confirmationId = item.entry.book.id },
            )
            is CatalogItem.MangaItem -> MangaTile(
                item = item,
                layout = layout,
                model = model,
                modifier = modifier,
                currentShelfName = currentShelf?.name,
                showRemoveFromShelf = inUserShelf,
                open = {
                    focus.clearFocus()
                    selectedMangaId = item.series.id
                },
                onMenu = { focus.clearFocus() },
                onAssignShelf = { assignItemKey = item.itemKey },
                onRemoveFromShelf = { model.assignToShelf(item.itemKey, item.scope, null) },
                onRename = { renameItemKey = item.itemKey },
                delete = { deleteMangaId = item.series.id },
            )
        }
    }

    val topBarTitle = when (destination) {
        LibraryDestination.Root -> stringResource(R.string.library)
        LibraryDestination.Unassigned -> stringResource(R.string.library_shelf_unassigned)
        is LibraryDestination.SystemShelf -> stringResource(if (destination.shelf == LibraryShelf.ALL) allLabel else destination.shelf.label)
        is LibraryDestination.UserShelfView -> openUserShelf?.name ?: stringResource(R.string.library)
    }

    Scaffold(
        modifier = Modifier.imePadding(),
        containerColor = scheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        topBarTitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    if (destination != LibraryDestination.Root) {
                        IconButton(onClick = goBack) {
                            Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back))
                        }
                    }
                },
                actions = {
                    when {
                        destination == LibraryDestination.Root -> {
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
                        destination is LibraryDestination.UserShelfView && openUserShelf != null -> {
                            TextButton(
                                onClick = { addItemsShelfId = openUserShelf.id },
                                enabled = !busy,
                            ) {
                                Icon(
                                    painterResource(R.drawable.ic_plus),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.library_shelf_add_items))
                            }
                            Box {
                                IconButton(onClick = { shelfMenuOpen = true }) {
                                    Icon(
                                        painterResource(R.drawable.ic_book_more),
                                        contentDescription = stringResource(R.string.library_shelf_actions, openUserShelf.name),
                                        tint = scheme.onSurfaceVariant,
                                    )
                                }
                                DropdownMenu(expanded = shelfMenuOpen, onDismissRequest = { shelfMenuOpen = false }) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.library_shelf_rename)) },
                                        onClick = { shelfMenuOpen = false; renameShelfId = openUserShelf.id },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.library_shelf_delete)) },
                                        onClick = { shelfMenuOpen = false; deleteShelfId = openUserShelf.id },
                                    )
                                }
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = scheme.background),
            )
        },
        snackbarHost = { SnackbarHost(snackbars) },
        floatingActionButton = {
            if (section != LibrarySection.READLYBOT && activeItems.isNotEmpty() && !busy && !searching && destination == LibraryDestination.Root) {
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

                val pageContent: @Composable (LibrarySection, List<CatalogItem>) -> Unit = { pageSection, pageItems ->
                    val pageScope = pageSection.shelfScope ?: ShelfScope.BOOKS
                    val pageShelves = remember(shelfState, pageScope) { shelfState.shelvesIn(pageScope) }
                    val pageKeys = remember(pageItems) { pageItems.map { it.itemKey } }
                    val shelfCounts = remember(pageShelves, pageKeys, shelfState, pageScope) {
                        pageShelves.associate { it.id to shelfState.countOnShelf(it.id, pageKeys, pageScope) }
                    }
                    val unassignedCount = remember(pageKeys, shelfState, pageScope) {
                        shelfState.unassigned(pageKeys, pageScope).size
                    }
                    Column(Modifier.fillMaxSize()) {
                        if (pageItems.isNotEmpty()) {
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
                            pageItems.isEmpty() && !busy -> {
                                val (title, hint) = when {
                                    catalog.isEmpty() && mangaList.isEmpty() -> R.string.library_empty to R.string.library_hint
                                    pageSection == LibrarySection.COMICS_MANGA -> R.string.library_comics_empty to R.string.library_comics_hint
                                    else -> R.string.library_books_empty to R.string.library_books_hint
                                }
                                LibraryMessage(title, hint) {
                                    FilledTonalButton(onClick = { importSheetOpen = true }) {
                                        Text(stringResource(importLabel))
                                    }
                                    if (catalog.isEmpty() && mangaList.isEmpty()) {
                                        TextButton(onClick = chooseFolder) {
                                            Text(stringResource(R.string.import_choice_folder))
                                        }
                                    }
                                }
                            }
                            pageSection == section && searching -> {
                                val results = remember(query, pageItems) { pageItems.searchCatalog(query) }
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
                                                results.forEachIndexed { index, item ->
                                                    if (index > 0) {
                                                        HorizontalDivider(
                                                            Modifier.padding(start = 76.dp, end = 16.dp),
                                                            color = scheme.outlineVariant.copy(alpha = 0.55f),
                                                        )
                                                    }
                                                    tile(item, BookLayout.RESULT, Modifier.fillMaxWidth(), false)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            pageItems.isNotEmpty() -> state.SaveableStateProvider("${pageSection.name}-shelves") {
                                val readingItems = remember(pageItems) { LibraryShelf.READING.selectItems(pageItems) }
                                val otherShelves = remember(pageItems) {
                                    LibraryShelf.entries.asSequence()
                                        .filterNot { it == LibraryShelf.ALL || it == LibraryShelf.READING }
                                        .map { it to it.selectItems(pageItems) }
                                        .filter { it.second.isNotEmpty() }
                                        .toList()
                                }
                                val pageAllLabel = if (pageSection == LibrarySection.COMICS_MANGA) {
                                    R.string.library_all_comics
                                } else {
                                    R.string.library_all
                                }
                                LazyColumn(
                                    modifier = Modifier.padding(bottom = if (busy) 0.dp else 80.dp),
                                    contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp),
                                    verticalArrangement = Arrangement.spacedBy(24.dp),
                                ) {
                                    if (readingItems.isNotEmpty()) {
                                        item(LibraryShelf.READING.name) {
                                            val hero = readingItems.first()
                                            val row = readingItems.drop(1)
                                            val rowWidth = coverWidth * row.size + 12.dp * (row.size - 1).coerceAtLeast(0)
                                            Column {
                                                ShelfHeading(
                                                    shelf = LibraryShelf.READING,
                                                    count = readingItems.size,
                                                    gutter = gutter,
                                                    showAll = rowWidth > shelfWidth - gutter * 2,
                                                ) { setDestination(LibraryDestination.SystemShelf(LibraryShelf.READING)) }
                                                tile(hero, BookLayout.HERO, Modifier.padding(horizontal = gutter).fillMaxWidth(), false)
                                                if (row.isNotEmpty()) {
                                                    Spacer(Modifier.height(16.dp))
                                                    LazyRow(
                                                        contentPadding = PaddingValues(horizontal = gutter),
                                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                                    ) {
                                                        items(row, key = { it.itemKey }) {
                                                            tile(it, BookLayout.COVER, Modifier.width(coverWidth), false)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    item("my-shelves") {
                                        MyShelvesBlock(
                                            scope = pageScope,
                                            shelves = pageShelves,
                                            shelfCounts = shelfCounts,
                                            unassignedCount = unassignedCount,
                                            modifier = Modifier.padding(horizontal = gutter),
                                            onOpenShelf = { setDestination(LibraryDestination.UserShelfView(it.id)) },
                                            onOpenUnassigned = { setDestination(LibraryDestination.Unassigned) },
                                            onCreateShelf = {
                                                createShelfAssignKey = null
                                                createShelfScopeName = pageScope.name
                                            },
                                            onRenameShelf = { renameShelfId = it.id },
                                            onDeleteShelf = { deleteShelfId = it.id },
                                        )
                                    }
                                    otherShelves.forEach { (shelfItem, shelfItems) ->
                                        item(shelfItem.name) {
                                            val rowWidth = coverWidth * shelfItems.size + 12.dp * (shelfItems.size - 1).coerceAtLeast(0)
                                            Column {
                                                ShelfHeading(
                                                    shelf = shelfItem,
                                                    count = shelfItems.size,
                                                    gutter = gutter,
                                                    showAll = rowWidth > shelfWidth - gutter * 2,
                                                ) { setDestination(LibraryDestination.SystemShelf(shelfItem)) }
                                                LazyRow(
                                                    contentPadding = PaddingValues(horizontal = gutter),
                                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                                ) {
                                                    items(shelfItems, key = { it.itemKey }) {
                                                        tile(it, BookLayout.COVER, Modifier.width(coverWidth), false)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    item("catalog") {
                                        CatalogFooterRow(
                                            labelRes = pageAllLabel,
                                            count = pageItems.size,
                                            modifier = Modifier.padding(horizontal = gutter),
                                            onClick = { setDestination(LibraryDestination.SystemShelf(LibraryShelf.ALL)) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                when (destination) {
                    is LibraryDestination.SystemShelf -> state.SaveableStateProvider("${section.name}-${destination.shelf.name}") {
                        val gridItems = remember(destination.shelf, activeItems) { destination.shelf.selectItems(activeItems) }
                        if (gridItems.isEmpty()) {
                            LibraryMessage(R.string.library_shelf_empty)
                        } else {
                            CatalogGrid(gridItems, gutter, tile, inUserShelf = false)
                        }
                    }
                    LibraryDestination.Unassigned -> state.SaveableStateProvider("${section.name}-unassigned") {
                        val targetScope = activeScope ?: ShelfScope.BOOKS
                        val gridItems = remember(activeItems, shelfState, targetScope) {
                            val keys = shelfState.unassigned(activeItems.map { it.itemKey }, targetScope)
                            activeItems.filter { it.itemKey in keys }
                        }
                        if (gridItems.isEmpty()) {
                            LibraryMessage(R.string.library_shelf_unassigned_empty)
                        } else {
                            CatalogGrid(gridItems, gutter, tile, inUserShelf = false)
                        }
                    }
                    is LibraryDestination.UserShelfView -> state.SaveableStateProvider("user-shelf-${destination.shelfId}") {
                        val shelfObj = openUserShelf
                        val gridItems = remember(shelfObj, activeItems, shelfState) {
                            if (shelfObj == null) emptyList()
                            else {
                                val keys = shelfState.itemsOnShelf(shelfObj.id, activeItems.map { it.itemKey }, shelfObj.scope)
                                activeItems.filter { it.itemKey in keys }
                            }
                        }
                        if (shelfObj != null && gridItems.isEmpty()) {
                            LibraryMessage(R.string.library_shelf_empty_items) {
                                FilledTonalButton(onClick = { addItemsShelfId = shelfObj.id }) {
                                    Text(stringResource(R.string.library_shelf_add_items))
                                }
                            }
                        } else {
                            CatalogGrid(gridItems, gutter, tile, inUserShelf = true)
                        }
                    }
                    LibraryDestination.Root -> if (showSections) {
                        val activeIndex = visibleSections.indexOf(section).coerceAtLeast(0)
                        val pagerState = rememberPagerState(initialPage = activeIndex) { visibleSections.size }
                        var tabScrollJob by remember { mutableStateOf<Job?>(null) }
                        var pendingTabIndex by remember { mutableStateOf<Int?>(null) }
                        val selectedIndex = (pendingTabIndex ?: pagerState.currentPage)
                            .coerceIn(0, visibleSections.lastIndex)

                        LaunchedEffect(section, visibleSections) {
                            val targetIndex = visibleSections.indexOf(section).coerceAtLeast(0)
                            if (tabScrollJob == null && pagerState.targetPage != targetIndex) {
                                val distance = abs(targetIndex - pagerState.currentPage)
                                pagerState.animateScrollToPage(
                                    page = targetIndex,
                                    animationSpec = tween(
                                        durationMillis = if (distance <= 1) 260 else 320,
                                        easing = FastOutSlowInEasing,
                                    ),
                                )
                            }
                        }
                        LaunchedEffect(pagerState, visibleSections) {
                            snapshotFlow { pagerState.settledPage }.drop(1).collect { page ->
                                val target = visibleSections.getOrNull(page) ?: return@collect
                                if (model.section != target) {
                                    model.section = target
                                    clearSearch()
                                }
                            }
                        }
                        PrimaryTabRow(
                            selectedTabIndex = selectedIndex,
                            containerColor = scheme.background,
                            indicator = {
                                TabRowDefaults.PrimaryIndicator(
                                    modifier = Modifier.tabIndicatorLayout { measurable, constraints, tabPositions ->
                                        if (tabPositions.isEmpty()) {
                                            return@tabIndicatorLayout layout(0, 0) {}
                                        }
                                        val position = (pagerState.currentPage + pagerState.currentPageOffsetFraction)
                                            .coerceIn(0f, tabPositions.lastIndex.toFloat())
                                        val fromIndex = floor(position).toInt().coerceIn(0, tabPositions.lastIndex)
                                        val toIndex = ceil(position).toInt().coerceIn(0, tabPositions.lastIndex)
                                        val fraction = position - fromIndex
                                        val from = tabPositions[fromIndex]
                                        val to = tabPositions[toIndex]
                                        val fromWidth = from.contentWidth.coerceAtMost(from.width)
                                        val toWidth = to.contentWidth.coerceAtMost(to.width)
                                        val width = lerp(fromWidth, toWidth, fraction)
                                        val fromLeft = from.left + (from.width - fromWidth) / 2
                                        val toLeft = to.left + (to.width - toWidth) / 2
                                        val offset = lerp(fromLeft, toLeft, fraction)
                                        val widthPx = width.roundToPx()
                                        val placeable = measurable.measure(
                                            constraints.copy(minWidth = widthPx, maxWidth = widthPx),
                                        )
                                        layout(constraints.maxWidth, placeable.height) {
                                            placeable.placeRelative(offset.roundToPx(), 0)
                                        }
                                    },
                                    width = Dp.Unspecified,
                                )
                            },
                            divider = { HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.55f)) },
                        ) {
                            visibleSections.forEachIndexed { index, tab ->
                                Tab(
                                    selected = selectedIndex == index,
                                    onClick = {
                                        if (pagerState.targetPage != index || pendingTabIndex != index) {
                                            if (pagerState.currentPage == index && pagerState.currentPageOffsetFraction == 0f) {
                                                return@Tab
                                            }
                                            val distance = abs(index - pagerState.currentPage)
                                            val duration = if (distance <= 1) 260 else 320
                                            pendingTabIndex = index
                                            tabScrollJob?.cancel()
                                            tabScrollJob = scope.launch {
                                                val currentJob = coroutineContext[Job]
                                                try {
                                                    pagerState.animateScrollToPage(
                                                        page = index,
                                                        animationSpec = tween(
                                                            durationMillis = duration,
                                                            easing = FastOutSlowInEasing,
                                                        ),
                                                    )
                                                } finally {
                                                    if (tabScrollJob === currentJob) {
                                                        pendingTabIndex = null
                                                        tabScrollJob = null
                                                    }
                                                }
                                            }
                                        }
                                    },
                                    text = {
                                        Text(
                                            stringResource(
                                                when (tab) {
                                                    LibrarySection.BOOKS -> R.string.library_books
                                                    LibrarySection.COMICS_MANGA -> R.string.library_comics
                                                    LibrarySection.READLYBOT -> R.string.companion_catalog
                                                },
                                            ),
                                            textAlign = TextAlign.Center,
                                            style = MaterialTheme.typography.labelMedium,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                )
                            }
                        }
                        HorizontalPager(
                            state = pagerState,
                            modifier = Modifier.fillMaxSize(),
                            beyondViewportPageCount = (visibleSections.size - 1).coerceAtLeast(1),
                        ) { page ->
                            when (val pageSection = visibleSections.getOrNull(page) ?: LibrarySection.BOOKS) {
                                LibrarySection.READLYBOT -> {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                                        state.SaveableStateProvider("readlybot-catalog") {
                                            companionContent(section == LibrarySection.READLYBOT)
                                        }
                                    }
                                }
                                LibrarySection.BOOKS, LibrarySection.COMICS_MANGA -> {
                                    pageContent(pageSection, itemsFor(pageSection))
                                }
                            }
                        }
                    } else {
                        pageContent(section, activeItems)
                    }
                }
            }
        }
    }
}

@Composable
private fun CatalogGrid(
    items: List<CatalogItem>,
    gutter: Dp,
    tile: @Composable (CatalogItem, BookLayout, Modifier, Boolean) -> Unit,
    inUserShelf: Boolean,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(112.dp),
        contentPadding = PaddingValues(start = gutter, end = gutter, top = 8.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        items(items, key = { it.itemKey }) { item ->
            tile(item, BookLayout.COVER, Modifier.fillMaxWidth(), inUserShelf)
        }
    }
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
    onRename: () -> Unit,
    layout: BookLayout,
    model: LibraryViewModel,
    modifier: Modifier,
    currentShelfName: String?,
    showRemoveFromShelf: Boolean,
    open: () -> Unit,
    onMenu: () -> Unit,
    onAssignShelf: () -> Unit,
    onRemoveFromShelf: () -> Unit,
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
                text = {
                    Text(
                        if (currentShelfName != null) stringResource(R.string.library_shelf_assign_current, currentShelfName)
                        else stringResource(R.string.library_shelf_assign),
                    )
                },
                onClick = { menuOpen = false; onAssignShelf() },
                enabled = !busy,
            )
            if (showRemoveFromShelf) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.library_shelf_remove_item)) },
                    onClick = { menuOpen = false; onRemoveFromShelf() },
                    enabled = !busy,
                )
            }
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
                text = { Text(stringResource(R.string.library_rename_action)) },
                enabled = !busy,
                onClick = { menuOpen = false; onRename() },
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
                Icon(painterResource(R.drawable.ic_book_more), actionsLabel, tint = scheme.onSurfaceVariant)
            }
            dropdownMenu()
        }
    }
    val coverMenuButton: @Composable () -> Unit = {
        Box(contentAlignment = Alignment.Center) {
            IconButton(onClick = showMenu, enabled = !busy) {
                CoverMorePill(actionsLabel)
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
                    FormatBadge(book.format.extension.uppercase())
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
                BookText(entry, showStatus = true, showFavoriteDot = false, showFormat = false, shelfName = null)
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
                BookText(entry, showStatus = true, showFavoriteDot = true, showFormat = true, shelfName = currentShelfName)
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
            BookText(entry, showStatus = false, showFavoriteDot = true, showFormat = false, shelfName = null)
        }
    }
}

@Composable
private fun MangaTile(
    item: CatalogItem.MangaItem,
    onRename: () -> Unit,
    layout: BookLayout,
    model: LibraryViewModel,
    modifier: Modifier,
    currentShelfName: String?,
    showRemoveFromShelf: Boolean,
    open: () -> Unit,
    onMenu: () -> Unit,
    onAssignShelf: () -> Unit,
    onRemoveFromShelf: () -> Unit,
    delete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val series = item.series
    val busy = model.busy
    var menuOpen by remember(series.id) { mutableStateOf(false) }
    val actionsLabel = stringResource(R.string.manga_actions, series.title)
    val showMenu = { onMenu(); menuOpen = true }
    val click = Modifier.combinedClickable(
        enabled = !busy,
        onClick = open,
        onLongClickLabel = actionsLabel,
        onLongClick = showMenu,
    )
    val coverFile = remember(series.id) { model.mangaRepository.coverFile(series.id) }
    val bitmap by produceState<Bitmap?>(null, coverFile.path) {
        value = withContext(Dispatchers.IO) {
            if (coverFile.isFile) BitmapFactory.decodeFile(coverFile.path) else null
        }
    }
    val statusText = when {
        item.allCompleted -> stringResource(R.string.library_status_completed)
        item.completedCount > 0 -> stringResource(R.string.manga_chapter_progress, item.completedCount, series.chapterCount)
        else -> stringResource(R.string.manga_chapter_count, series.chapterCount)
    }
    val statusColor = if (item.status == LibraryStatus.READING) scheme.primary else scheme.onSurfaceVariant

    val dropdownMenu: @Composable () -> Unit = {
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = {
                    Text(
                        if (currentShelfName != null) stringResource(R.string.library_shelf_assign_current, currentShelfName)
                        else stringResource(R.string.library_shelf_assign),
                    )
                },
                onClick = { menuOpen = false; onAssignShelf() },
                enabled = !busy,
            )
            if (showRemoveFromShelf) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.library_shelf_remove_item)) },
                    onClick = { menuOpen = false; onRemoveFromShelf() },
                    enabled = !busy,
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.library_rename_action)) },
                enabled = !busy,
                onClick = { menuOpen = false; onRename() },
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
                Icon(painterResource(R.drawable.ic_book_more), actionsLabel, tint = scheme.onSurfaceVariant)
            }
            dropdownMenu()
        }
    }
    val coverMenuButton: @Composable () -> Unit = {
        Box(contentAlignment = Alignment.Center) {
            IconButton(onClick = showMenu, enabled = !busy) {
                CoverMorePill(actionsLabel)
            }
            dropdownMenu()
        }
    }

    when (layout) {
        BookLayout.HERO -> Row(
            modifier.clip(MaterialTheme.shapes.large)
                .background(scheme.surfaceContainerLow)
                .then(click)
                .padding(start = 14.dp, top = 14.dp, bottom = 14.dp, end = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoverFrame(bitmap = bitmap, modifier = Modifier.width(92.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FormatBadge(stringResource(R.string.library_manga))
                Text(
                    series.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = scheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(statusText, style = MaterialTheme.typography.bodySmall, color = statusColor)
                item.progress?.let { ThinProgressBar(progress = it, height = 4.dp) }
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
            CoverFrame(bitmap = bitmap, modifier = Modifier.width(48.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    series.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = scheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val details = listOfNotNull(
                    statusText,
                    stringResource(R.string.library_manga),
                    currentShelfName,
                ).joinToString(" · ")
                Text(details, style = MaterialTheme.typography.bodySmall, color = statusColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            plainMenuButton()
        }
        BookLayout.COVER -> Column(modifier.then(click)) {
            Box {
                CoverFrame(bitmap = bitmap, modifier = Modifier.fillMaxWidth())
                Box(Modifier.align(Alignment.TopEnd)) { coverMenuButton() }
            }
            if (item.progress != null) {
                Spacer(Modifier.height(6.dp))
                ThinProgressBar(progress = item.progress!!, height = 3.dp)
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
            Text(statusText, style = MaterialTheme.typography.bodySmall, color = statusColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun CoverMorePill(actionsLabel: String) {
    val scheme = MaterialTheme.colorScheme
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
private fun FormatBadge(label: String) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.clip(MaterialTheme.shapes.extraSmall)
            .background(scheme.surfaceContainerHigh)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            label,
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
    shelfName: String?,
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
    if (shouldShowStatus || shouldShowFavorite || showFormat || shelfName != null) {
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
            if (shelfName != null) {
                Text(
                    shelfName,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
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
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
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
            Text(stringResource(hint), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
        }
        Icon(
            painterResource(R.drawable.ic_profile_chevron),
            contentDescription = null,
            tint = scheme.onSurfaceVariant,
        )
    }
}
