package com.example.readly

import android.content.Intent

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import com.example.readly.data.library.Book
import com.example.readly.data.library.BookFormat
import com.example.readly.data.library.BookRepository
import com.example.readly.data.library.CatalogItem
import com.example.readly.data.library.isComic
import com.example.readly.data.library.ComicImportException
import com.example.readly.data.library.DuplicateBookException
import com.example.readly.data.library.Fb2ImportException
import com.example.readly.data.library.LibraryEntry
import com.example.readly.data.library.PdfImportException
import com.example.readly.data.library.PdfLockedException
import com.example.readly.data.library.LibrarySection
import com.example.readly.data.library.ShelfItemKey
import com.example.readly.data.library.ShelfScope
import com.example.readly.data.library.UserShelf
import com.example.readly.data.library.UserShelfStore
import com.example.readly.data.library.section
import com.example.readly.data.manga.DuplicateMangaException
import com.example.readly.data.manga.MangaImportException
import com.example.readly.data.manga.MangaImportFailure
import com.example.readly.data.manga.MangaRepository
import com.example.readly.feature.library.LibraryScreen
import com.example.readly.feature.companion.CompanionModel
import com.example.readly.feature.companion.CompanionIntro
import com.example.readly.feature.companion.CompanionScreen
import com.example.readly.feature.manga.MangaReaderActivity
import com.example.readly.feature.reader.ComicReaderActivity
import com.example.readly.feature.profile.ProfileActivity
import com.example.readly.feature.profile.WhatsNewDialog
import com.example.readly.data.updates.AppUpdates
import com.example.readly.data.updates.InstalledNotes
import com.example.readly.feature.reader.PdfReaderActivity
import com.example.readly.feature.reader.ReaderActivity
import com.example.readly.ui.theme.ReadlyTheme
import kotlinx.coroutines.CancellationException

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch


class MainActivity : ComponentActivity() {
    private val model by lazy { ViewModelProvider(this)[LibraryViewModel::class.java] }
    private val companion by lazy { ViewModelProvider(this)[CompanionModel::class.java] }
    private val updates by lazy { AppUpdates(applicationContext) }
    private var ordinaryLaunch by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        ordinaryLaunch = intent.action == Intent.ACTION_MAIN
        if (ordinaryLaunch) companion.firstLaunch()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) { model.externalOpens.collect(::openBook) }
        }
        setContent {
            val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
                if (it != null) model.import(it)
            }
            val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
                if (it != null) model.importFolder(it)
            }
            ReadlyTheme {
                LaunchedEffect(model.section) {
                    if (model.section == LibrarySection.READLYBOT) companion.open() else companion.leaveTab()
                }
                LibraryScreen(
                    model = model,
                    onProfile = { startActivity(Intent(this, ProfileActivity::class.java)) },
                    open = ::openBook,
                    openManga = ::openManga,
                    // Providers do not consistently assign the same MIME type to .cbr files.
                    choose = { picker.launch(arrayOf("*/*")) },
                    chooseFolder = { folderPicker.launch(null) },
                    companionContent = { active ->
                        val localBooks = remember(model.entries) { model.entries.associate { it.book.id to it.book } }
                        CompanionScreen(companion, openLink = ::openTelegram,
                            download = { item -> companion.download(item, model.repository, model::refresh) },
                            localBooks = localBooks,
                            export = { book -> companion.export(book, model.repository) },
                            isActive = active,
                            openBook = ::openBook,
                        )
                    },
                )
                CompanionIntro(companion) { model.section = LibrarySection.READLYBOT }
                var notes by remember { mutableStateOf<InstalledNotes?>(null) }
                LaunchedEffect(ordinaryLaunch, companion.showIntro) {
                    notes = if (ordinaryLaunch && !companion.showIntro) updates.unseenNotes() else null
                }
                if (ordinaryLaunch && !companion.showIntro) notes?.let { current ->
                    val version = remember { packageManager.getPackageInfo(packageName, 0).versionName.orEmpty() }
                    WhatsNewDialog(version, current.text) {
                        updates.acknowledge(current)
                        notes = null
                    }
                }
            }
        }
        if (savedInstanceState == null) receiveBook(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        ordinaryLaunch = intent.action == Intent.ACTION_MAIN
        if (intent.action == Intent.ACTION_VIEW || intent.action == Intent.ACTION_SEND) companion.closeForExternalImport()
        receiveBook(intent)
    }

    private fun openTelegram(link: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
            companion.telegramOpened()
        } catch (_: android.content.ActivityNotFoundException) {
            companion.linkUnavailable()
        }
    }

    private fun receiveBook(intent: Intent) {
        if (intent.action != Intent.ACTION_VIEW && intent.action != Intent.ACTION_SEND) return
        val uri = try {
            if (intent.action == Intent.ACTION_VIEW) intent.data else {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    ?: intent.clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)?.uri
                    ?: intent.data
            }
        } catch (_: RuntimeException) {
            null
        }
        if (uri?.scheme != "content" || uri.authority.isNullOrBlank()) {
            model.unreadableExternalFile()
            return
        }
        model.openExternal(uri, intent.type)
    }

    private fun openBook(book: Book) {
        val reader = when {
            book.format == BookFormat.PDF -> PdfReaderActivity::class.java
            book.format.isComic -> ComicReaderActivity::class.java
            else -> ReaderActivity::class.java
        }
        startActivity(Intent(this, reader).putExtra(ReaderActivity.BOOK_ID, book.id))
    }

    private fun openManga(seriesId: String, chapterId: String) {
        startActivity(
            Intent(this, MangaReaderActivity::class.java)
                .putExtra(MangaReaderActivity.SERIES_ID, seriesId)
                .putExtra(MangaReaderActivity.CHAPTER_ID, chapterId),
        )
    }

    override fun onResume() {
        super.onResume()
        companion.resumed()
        model.refresh()
        model.cleanDeletedBooks()
    }
}

class LibraryViewModel(app: android.app.Application) : AndroidViewModel(app) {
    val repository = BookRepository(app)
    internal val mangaRepository = MangaRepository(app)
    internal val shelfStore = UserShelfStore(app)
    internal var entries by mutableStateOf(repository.catalog())
        private set
    internal var mangaSeries by mutableStateOf(mangaRepository.seriesList())
        private set
    internal var shelfState by mutableStateOf(shelfStore.read())
        private set
    internal var section by mutableStateOf(
        if ((entries.isNotEmpty() && entries.all { it.book.format.section == LibrarySection.COMICS_MANGA }) ||
            (entries.isEmpty() && mangaSeries.isNotEmpty())
        ) LibrarySection.COMICS_MANGA else LibrarySection.BOOKS,
    )
    internal var importRevision by mutableStateOf(0)
        private set
    var busy by mutableStateOf(false)
        private set
    var importing by mutableStateOf(false)
        private set
    var importingFolder by mutableStateOf(false)
        private set
    private val notices = Channel<LibraryNotice>(Channel.BUFFERED)
    internal val events = notices.receiveAsFlow()
    private val opens = Channel<Book>(Channel.CONFLATED)
    internal val externalOpens = opens.receiveAsFlow()
    private val pendingImports = ArrayDeque<ImportRequest>()

    private data class ImportRequest(val uri: Uri, val open: Boolean, val mime: String? = null)

    fun refresh() {
        entries = repository.catalog()
        mangaSeries = mangaRepository.seriesList()
        shelfState = shelfStore.read()
        val hasVisual = entries.any { it.book.format.section == LibrarySection.COMICS_MANGA } || mangaSeries.isNotEmpty()
        if (section == LibrarySection.COMICS_MANGA && !hasVisual) {
            section = LibrarySection.BOOKS
        }
    }

    internal fun createShelf(scope: ShelfScope, name: String, assignItemKey: String? = null): UserShelf {
        val created = shelfStore.createShelf(scope, name)
        if (assignItemKey != null) {
            shelfState = shelfStore.assignItem(assignItemKey, scope, created.id)
            notices.trySend(LibraryNotice(R.string.library_shelf_moved, created.name))
        } else {
            shelfState = shelfStore.read()
            notices.trySend(LibraryNotice(R.string.library_shelf_created, created.name))
        }
        return created
    }

    internal fun renameShelf(shelfId: String, name: String) {
        shelfState = shelfStore.renameShelf(shelfId, name)
        notices.trySend(LibraryNotice(R.string.library_shelf_renamed))
    }

    internal fun deleteShelf(shelfId: String) {
        shelfState = shelfStore.deleteShelf(shelfId)
        notices.trySend(LibraryNotice(R.string.library_shelf_deleted))
    }

    internal fun assignToShelf(itemKey: String, scope: ShelfScope, shelfId: String?) {
        shelfState = shelfStore.assignItem(itemKey, scope, shelfId)
        if (shelfId == null) {
            notices.trySend(LibraryNotice(R.string.library_shelf_removed_item))
        } else {
            shelfState.shelfById(shelfId)?.let { shelf ->
                notices.trySend(LibraryNotice(R.string.library_shelf_moved, shelf.name))
            }
        }
    }

    internal fun assignItemsToShelf(itemKeys: Collection<String>, scope: ShelfScope, shelfId: String) {
        if (itemKeys.isEmpty()) return
        shelfState = shelfStore.assignItems(itemKeys, scope, shelfId)
        notices.trySend(LibraryNotice(R.string.library_shelf_added_count, itemKeys.size.toString()))
    }
    fun cleanDeletedBooks() {
        viewModelScope.launch {
            repository.retryDeletedCleanup()
            mangaRepository.cleanupTempDirs()
        }
    }

    internal fun setFavorite(entry: LibraryEntry) {
        repository.setFavorite(entry.book.id, !entry.favorite)
        refresh()
    }

    internal fun setCompleted(entry: LibraryEntry) {
        repository.setCompleted(entry.book.id, !entry.completed)
        refresh()
    }

    internal fun renameItem(item: CatalogItem, title: String) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                val saved = when (item) {
                    is CatalogItem.BookItem -> repository.renameBook(item.entry.book.id, title)
                    is CatalogItem.MangaItem -> mangaRepository.renameSeries(item.series.id, title)
                }
                refresh()
                notices.trySend(LibraryNotice(if (saved) R.string.library_renamed else R.string.library_rename_error))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notices.trySend(LibraryNotice(R.string.library_rename_error))
            } finally {
                busy = false
                importPending()
            }
        }
    }

    fun import(uri: Uri) {
        if (busy) return
        pendingImports.addLast(ImportRequest(uri, open = false))
        importPending()
    }

    internal fun openExternal(uri: Uri, mime: String?) {
        if (pendingImports.size >= 8) {
            notices.trySend(LibraryNotice(R.string.external_import_queue_full, retry = true))
            return
        }
        pendingImports.addLast(ImportRequest(uri, open = true, mime = mime))
        importPending()
    }

    internal fun unreadableExternalFile() {
        notices.trySend(LibraryNotice(R.string.external_import_unreadable, retry = true))
    }

    private fun importPending() {
        if (busy || pendingImports.isEmpty()) return
        busy = true
        importing = true
        viewModelScope.launch {
            try {
                var bookToOpen: Book? = null
                while (pendingImports.isNotEmpty()) {
                    val request = pendingImports.removeFirst()
                    val book = importOne(request)
                    if (request.open) bookToOpen = book
                }
                bookToOpen?.let { opens.trySend(it) }
            } finally {
                importing = false
                busy = false
            }
        }
    }

    private suspend fun importOne(request: ImportRequest): Book? {
        val book = try {
            repository.importBook(request.uri, request.mime)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (duplicate: DuplicateBookException) {
            if (!request.open) {
                notices.trySend(LibraryNotice(R.string.import_duplicate, duplicate.existing.title))
                return null
            }
            duplicate.existing
        } catch (error: Exception) {
            val message = when (error) {
                is ComicImportException -> R.string.comic_import_error
                is Fb2ImportException -> R.string.fb2_import_error
                is PdfLockedException -> R.string.pdf_locked_error
                is PdfImportException -> R.string.pdf_import_error
                is SecurityException -> if (request.open) R.string.external_import_unreadable else R.string.import_error
                else -> R.string.import_error
            }
            notices.trySend(LibraryNotice(message, retry = true))
            return null
        }
        refresh()
        section = book.format.section
        importRevision++
        return book
    }

    internal fun importFolder(treeUri: Uri) {
        if (busy) return
        busy = true
        importingFolder = true
        val untitled = getApplication<android.app.Application>().getString(R.string.manga_untitled)
        viewModelScope.launch {
            try {
                mangaRepository.importFolder(treeUri, untitled)
                refresh()
                section = LibrarySection.COMICS_MANGA
                importRevision++
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (duplicate: DuplicateMangaException) {
                notices.trySend(LibraryNotice(R.string.manga_import_duplicate, duplicate.existing.title))
            } catch (error: MangaImportException) {
                val message = when (error.reason) {
                    MangaImportFailure.EMPTY -> R.string.manga_import_empty
                    MangaImportFailure.CORRUPTED_FILE -> R.string.manga_import_corrupted
                    MangaImportFailure.TOO_LARGE -> R.string.manga_import_too_large
                    MangaImportFailure.IO_ERROR -> R.string.manga_import_error
                }
                notices.trySend(LibraryNotice(message, retry = true, retryFolder = true))
            } catch (_: Exception) {
                notices.trySend(LibraryNotice(R.string.manga_import_error, retry = true, retryFolder = true))
            } finally {
                importingFolder = false
                busy = false
            }
        }
    }

    internal fun setMangaChapterCompleted(seriesId: String, chapterId: String, completed: Boolean) {
        mangaRepository.setChapterCompleted(seriesId, chapterId, completed)
        refresh()
    }

    internal fun deleteManga(seriesId: String) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            val message = try {
                if (mangaRepository.deleteSeries(seriesId)) {
                    shelfStore.removeItem(ShelfItemKey.manga(seriesId))
                    R.string.manga_deleted
                } else R.string.manga_delete_error
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                R.string.manga_delete_error
            } finally {
                refresh()
                busy = false
            }
            notices.trySend(LibraryNotice(message))
        }
    }

    fun delete(id: String) {
        if (busy) return
        busy = true
        val comic = entries.any { it.book.id == id && it.book.format.isComic }
        viewModelScope.launch {
            val message = try {
                if (repository.deleteBook(id)) {
                    if (comic) R.string.comic_deleted else R.string.book_deleted
                } else {
                    if (comic) R.string.comic_cleanup_pending else R.string.book_cleanup_pending
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (comic) R.string.comic_delete_error else R.string.book_delete_error
            } finally {
                refresh()
                busy = false
            }
            notices.trySend(LibraryNotice(message))
            importPending()
        }
    }
}

internal data class LibraryNotice(
    val message: Int,
    val argument: String? = null,
    val retry: Boolean = false,
    val retryFolder: Boolean = false,
)
