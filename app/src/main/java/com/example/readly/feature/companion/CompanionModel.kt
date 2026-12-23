package com.example.readly.feature.companion

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.readly.R
import com.example.readly.data.ai.DeepSeekKeyStore
import com.example.readly.data.ai.UnreadableCredentialException
import com.example.readly.data.companion.COMPANION_COVER_CACHE_ENTRIES
import com.example.readly.data.companion.COMPANION_COVER_PARALLEL_LOADS
import com.example.readly.data.companion.CompanionAddress
import com.example.readly.data.companion.CompanionCatalogCache
import com.example.readly.data.companion.CompanionConnection
import com.example.readly.data.companion.CompanionItem
import com.example.readly.data.companion.CompanionPage
import com.example.readly.data.companion.CompanionShelf
import com.example.readly.data.companion.CompanionShelves
import com.example.readly.data.companion.CompanionStatus
import com.example.readly.data.companion.MAX_COMPANION_UPLOAD_BYTES
import com.example.readly.data.companion.Pairing
import com.example.readly.data.companion.companionClient
import com.example.readly.data.companion.companionDisplayTitle
import com.example.readly.data.companion.decodeCompanionCover
import com.example.readly.data.companion.parseCompanionAddress
import com.example.readly.data.companion.requireValidWindow
import com.example.readly.data.library.Book
import com.example.readly.data.library.BookRepository
import com.example.readly.data.library.DuplicateBookException
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal class CompanionModel(
    private val app: Application,
    private val credential: DeepSeekKeyStore,
    private val links: SharedPreferences,
    private val server: CompanionAddress,
    private val client: CompanionConnection,
    private val settings: SharedPreferences = app.getSharedPreferences("readlybot-ui", Context.MODE_PRIVATE),
    private val catalogCache: CompanionCatalogCache? = null,
    private val elapsedMs: () -> Long = SystemClock::elapsedRealtime,
) : AndroidViewModel(app) {
    constructor(app: Application) : this(
        app, DeepSeekKeyStore(app, "readlybot-session-v1"),
        app.getSharedPreferences("readlybot-links", Context.MODE_PRIVATE),
        CompanionAddress(READLYBOT_ORIGIN, null),
        companionClient(READLYBOT_ORIGIN, app.noBackupFilesDir, Build.MODEL),
        catalogCache = CompanionCatalogCache(File(app.noBackupFilesDir, "readlybot-catalog-v1.json")),
    )

    private var restored = false
    private var localIds by mutableStateOf<Map<String, *>>(emptyMap<String, String>())
    private var covers by mutableStateOf<Map<Long, Bitmap>>(emptyMap())
    private var failedCovers = emptySet<Long>()
    private var coverEpoch = 0
    private val coverJobs = mutableMapOf<Long, Job>()
    private val coverGate = Semaphore(COMPANION_COVER_PARALLEL_LOADS)
    var coverRevision by mutableStateOf(0)
        private set

    fun localId(item: CompanionItem): String? = localIds[item.id.toString()] as? String
    fun cover(id: Long): Bitmap? = covers[id]
    internal fun coverPending(id: Long): Boolean = coverJobs[id]?.isActive == true
    private var token: String? = null
    private var waitingForTelegram = false
    private var next: Long? = null
    private var work: Job? = null
    private var quietRefresh: Job? = null
    private var lastCatalogCheck: Long? = null
    var showIntro by mutableStateOf(false)
        private set
    var visible by mutableStateOf(false)
        private set
    var connected by mutableStateOf(false)
        private set
    var pairing by mutableStateOf<Pairing?>(null)
        private set
    var telegramLaunch by mutableStateOf<String?>(null)
        private set
    var items by mutableStateOf<List<CompanionItem>>(emptyList())
        private set
    var shelves by mutableStateOf<List<CompanionShelf>?>(null)
        private set
    var unassignedCount by mutableStateOf(0)
        private set
    var selectedShelf by mutableStateOf<Long?>(null)
        private set
    var canLoadMore by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var showOperationProgress by mutableStateOf(false)
        private set
    var hasCatalogSnapshot by mutableStateOf(false)
        private set
    var savedCatalog by mutableStateOf(false)
        private set
    var progress by mutableStateOf<Float?>(null)
        private set
    var transferLabel by mutableStateOf<Int?>(null)
        private set
    var message by mutableStateOf<Int?>(null)
        private set

    fun firstLaunch() { if (!visible) showIntro = !settings.getBoolean("intro-seen", false) }
    fun finishIntro(connect: Boolean) {
        showIntro = false
        settings.edit().putBoolean("intro-seen", true).apply()
        if (connect) {
            visible = true
            start()
        }
    }

    fun open() {
        visible = true
        if (pairing == null) restoreOrRefresh()
    }

    fun leaveTab() {
        visible = false
        quietRefresh?.cancel()
        if (!connected) resetPairing()
    }

    private fun restoreOrRefresh() {
        if (busy) return
        if (connected) {
            checkCatalogOnEntry()
            return
        }
        if (restored || pairing != null) return
        runWork(announce = false) {
            if (restoreSession() && visible) {
                if (hasCatalogSnapshot) refreshQuietly()
                else {
                    showOperationProgress = true
                    update(false)
                }
            }
        }
    }

    private fun checkCatalogOnEntry() {
        if (quietRefresh?.isCompleted == false ||
            lastCatalogCheck?.let { elapsedMs() - it < CATALOG_CHECK_INTERVAL_MS } == true) return
        if (hasCatalogSnapshot) refreshQuietly() else refresh()
    }

    private fun refreshQuietly() {
        quietRefresh = viewModelScope.launch {
            try {
                update(false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (error is CompanionStatus && error.status == 401) {
                    clearSession()
                    message = R.string.companion_revoked
                }
            }
        }
    }

    private suspend fun restoreSession(): Boolean {
        if (restored) return connected
        val saved = try {
            withContext(Dispatchers.IO) { credential.read() }
        } catch (_: UnreadableCredentialException) {
            clearSession()
            restored = true
            message = R.string.companion_session_reset
            return false
        }
        if (saved != null) {
            val host = parseCompanionAddress(saved.substringBefore('|'))
            val access = saved.substringAfter('|', "").takeIf { it.matches(Regex("[A-Za-z0-9_-]{16,128}")) }
            if (host == server && access != null) {
                val snapshot = withContext(Dispatchers.IO) { catalogCache?.read(server, access) }
                if (snapshot != null) applyCatalog(snapshot)
                withContext(Dispatchers.IO) { catalogCache?.readShelves(server, access) }?.let(::applyShelves)
                localIds = links.all
                token = access
                connected = true
            } else {
                // A session from another origin or trust configuration must not be reused.
                clearSession()
            }
        } else {
            withContext(Dispatchers.IO) { catalogCache?.clear() }
        }
        restored = true
        return connected
    }

    fun closeForExternalImport() {
        showIntro = false
        if (!connected) {
            resetPairing()
            work?.cancel()
        }
    }

    fun consumeTelegramLaunch(): String? = telegramLaunch.also { telegramLaunch = null }
    fun linkUnavailable() { message = R.string.companion_telegram_unavailable }
    fun telegramOpened() { waitingForTelegram = true }

    fun resumed() {
        if (!visible) return
        if (!waitingForTelegram) {
            if (!showIntro && !busy && pairing == null) restoreOrRefresh()
            return
        }
        waitingForTelegram = false
        if (pairing != null) exchange()
    }

    fun start() = runWork {
        if (restoreSession()) {
            if (visible) update(false)
        } else if (visible && pairing == null) {
            val request = client.startPairing()
            if (visible) {
                pairing = request
                telegramLaunch = request.link
            }
        }
    }

    fun cancelPairing() { if (!busy) { resetPairing(); message = null } }

    private fun resetPairing() {
        pairing = null
        telegramLaunch = null
        waitingForTelegram = false
    }

    fun exchange() = runWork {
        val request = pairing ?: return@runWork
        val access = client.exchange(request)
        if (access == null) { message = R.string.companion_pending; return@runWork }
        withContext(Dispatchers.IO) {
            check(links.edit().clear().commit())
            catalogCache?.clear()
            credential.save("${server.setupAddress}|$access")
        }
        restored = true
        resetCovers()
        localIds = emptyMap<String, String>()
        applyShelves(null)
        token = access
        connected = true
        resetPairing()
        update(false)
    }

    fun refresh(more: Boolean = false) = runWork { update(more) }

    fun selectShelf(shelf: Long?) = runWork {
        val target = when {
            shelf == null -> null
            shelf == 0L -> if (shelves != null) 0L else return@runWork
            shelf > 0L -> shelf.takeIf { id -> shelves?.any { it.id == id } == true } ?: return@runWork
            else -> return@runWork
        }
        val previous = selectedShelf
        if (target == previous) return@runWork
        val access = checkNotNull(token)
        val page = readCatalog(access, null, target)
        currentCoroutineContext().ensureActive()
        if (token != access || selectedShelf != previous) return@runWork
        selectedShelf = target
        applyCatalog(page)
        savedCatalog = false
        lastCatalogCheck = elapsedMs()
        retryFailedCovers()
    }

    private fun retryFailedCovers() {
        if (failedCovers.isEmpty()) return
        failedCovers = emptySet()
        coverRevision++
    }

    private suspend fun update(more: Boolean) {
        val cursor = if (more) next ?: return else null
        val access = checkNotNull(token)
        val filter = selectedShelf
        try {
            var target = filter
            var fetchedShelves: ShelvesFetch? = null
            if (!more) {
                fetchedShelves = fetchShelves(access)
                if (fetchedShelves.updated) {
                    val loaded = fetchedShelves.result
                    target = when {
                        loaded == null -> null
                        target != null && target > 0 && loaded.shelves.none { it.id == target } -> null
                        else -> target
                    }
                }
            }
            val updated = if (more) {
                val page = readCatalog(access, cursor, filter)
                CompanionPage((items + page.items).distinctBy { it.id }, page.next, page.supportsPdf)
            } else reloadCatalogWindow(access, target, items.lastOrNull()?.id.takeIf { target == filter })
            currentCoroutineContext().ensureActive()
            if (token != access || selectedShelf != filter) return
            if (!more && fetchedShelves?.updated == true) {
                applyShelves(fetchedShelves.result)
                selectedShelf = target
            }
            applyCatalog(updated)
            if (!more) {
                savedCatalog = false
                lastCatalogCheck = elapsedMs()
            }
            if (!more) retryFailedCovers()
            withContext(Dispatchers.IO) {
                try {
                    if (!more && fetchedShelves?.updated == true) {
                        val loaded = fetchedShelves.result
                        if (loaded != null) catalogCache?.writeShelves(server, access, loaded)
                        else catalogCache?.clearShelves()
                    }
                    // Only the unfiltered All view is the baseline snapshot; filtered rows never replace it.
                    if (selectedShelf == null) catalogCache?.write(server, access, updated)
                } catch (_: IOException) {
                    // Offline cache is optional; a storage error must not hide a successful result.
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (!more) lastCatalogCheck = elapsedMs()
            if (hasCatalogSnapshot && (error !is CompanionStatus || error.status != 401)) savedCatalog = true
            throw error
        }
    }

    private class ShelvesFetch(val updated: Boolean, val result: CompanionShelves?)

    private suspend fun fetchShelves(access: String): ShelvesFetch = try {
        ShelvesFetch(updated = true, result = client.shelves(access))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: CompanionStatus) {
        if (error.status == 401) throw error
        ShelvesFetch(updated = false, result = null)
    } catch (_: Exception) {
        // Keep the last known shelf metadata when the optional metadata request fails.
        ShelvesFetch(updated = false, result = null)
    }

    private suspend fun reloadCatalogWindow(access: String, shelf: Long?, bottom: Long?): CompanionPage {
        // Reconcile the whole visible window before publishing it. Stop only once the
        // cursor has crossed its old bottom, so insertions don't discard older rows.
        val refreshed = mutableListOf<CompanionItem>()
        var cursor: Long? = null
        var supportsPdf: Boolean? = null
        val maxPages = items.size.coerceAtLeast(1) + 20
        repeat(maxPages) {
            val page = readCatalog(access, cursor, shelf)
            if (page.supportsPdf != null) supportsPdf = page.supportsPdf
            refreshed.addAll(page.items)
            val nextPage = page.next
            if (nextPage == null || bottom == null || nextPage <= bottom) {
                return CompanionPage(refreshed.toList(), nextPage, supportsPdf)
            }
            cursor = nextPage
        }
        throw IOException("Catalog changed too much during refresh")
    }

    private suspend fun readCatalog(access: String, before: Long?, shelf: Long?): CompanionPage {
        val page = client.catalog(access, before, shelf)
        currentCoroutineContext().ensureActive()
        return page.requireValidWindow(before)
    }

    private fun applyShelves(snapshot: CompanionShelves?) {
        shelves = snapshot?.shelves
        unassignedCount = snapshot?.unassignedCount ?: 0
        if (snapshot == null) selectedShelf = null
    }

    private fun applyCatalog(snapshot: CompanionPage) {
        if (items != snapshot.items) {
            items = snapshot.items
            val keep = items.filter { it.hasCover }.mapTo(HashSet()) { it.id }
            if (covers.keys.any { it !in keep }) covers = covers.filterKeys { it in keep }
            coverJobs.filterKeys { it !in keep }.values.forEach { it.cancel() }
        }
        next = snapshot.next
        canLoadMore = snapshot.next != null
        hasCatalogSnapshot = true
    }

    /**
     * Loads a cover for a visible catalog row. Covers are independent from catalog/transfer work:
     * failures stay silent and only leave the icon fallback, and results from a previous session
     * are never cached after the token or epoch changes.
     */
    fun ensureCover(item: CompanionItem) {
        if (!item.hasCover || !connected) return
        val access = token ?: return
        if (item.id in covers || item.id in failedCovers) return
        if (coverJobs[item.id]?.isActive == true) return
        val epoch = coverEpoch
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                coverGate.withPermit {
                    if (epoch != coverEpoch || token != access) return@withPermit
                    val bitmap = loadCover(access, item.id)
                    if (epoch == coverEpoch && token == access) {
                        if (bitmap != null) cacheCover(item.id, bitmap)
                        else failedCovers = failedCovers + item.id
                    }
                }
            } finally {
                if (coverJobs[item.id] === coroutineContext[Job]) coverJobs.remove(item.id)
            }
        }
        coverJobs[item.id] = job
        job.start()
    }

    private suspend fun loadCover(access: String, id: Long): Bitmap? {
        val cached = withContext(Dispatchers.IO) { catalogCache?.readCover(server, access, id) }
        if (cached != null) {
            withContext(Dispatchers.Default) { decodeCompanionCover(cached) }?.let { return it }
        }
        val bytes = try {
            client.cover(access, id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return null
        val bitmap = withContext(Dispatchers.Default) { decodeCompanionCover(bytes) } ?: return null
        withContext(Dispatchers.IO) {
            try { catalogCache?.writeCover(server, access, id, bytes) } catch (_: IOException) {
                // A storage failure must not hide the downloaded cover.
            }
        }
        return bitmap
    }

    private fun cacheCover(id: Long, bitmap: Bitmap) {
        val updated = LinkedHashMap(covers)
        updated[id] = bitmap
        while (updated.size > COMPANION_COVER_CACHE_ENTRIES) {
            updated.remove(updated.keys.first())
        }
        covers = updated
    }

    private fun resetCovers() {
        coverJobs.values.forEach { it.cancel() }
        coverJobs.clear()
        coverEpoch++
        failedCovers = emptySet()
        covers = emptyMap()
        coverRevision++
    }

    fun disconnect() = runWork {
        var remoteFailed = false
        try {
            client.revoke(checkNotNull(token))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: CompanionStatus) {
            if (error.status != 401) remoteFailed = true
        } catch (_: Exception) {
            remoteFailed = true
        }
        clearSession()
        if (remoteFailed) message = R.string.companion_disconnected_offline
    }

    private suspend fun clearSession() {
        resetCovers()
        localIds = emptyMap<String, String>()
        token = null
        connected = false
        resetPairing()
        items = emptyList()
        shelves = null
        unassignedCount = 0
        selectedShelf = null
        next = null
        canLoadMore = false
        hasCatalogSnapshot = false
        savedCatalog = false
        lastCatalogCheck = null
        withContext(NonCancellable + Dispatchers.IO) {
            catalogCache?.clear()
            credential.delete()
            links.edit().clear().apply()
        }
    }

    fun download(item: CompanionItem, repository: BookRepository, onImported: () -> Unit) = runWork {
        val file = withContext(Dispatchers.IO) { File.createTempFile("readlybot-", ".pending", app.cacheDir) }
        try {
            transferLabel = R.string.companion_importing
            progress = 0f
            client.download(checkNotNull(token), item, file, progressReporter())
            transferLabel = R.string.companion_saving
            progress = null
            val name = companionDisplayTitle(item.name, item.format, fallback = "ReadlyBot-${item.id}")
            val book = try {
                repository.importDownloadedFile(file, "$name.${item.format}").also {
                    message = R.string.companion_imported
                }
            } catch (duplicate: DuplicateBookException) {
                message = R.string.companion_duplicate
                duplicate.existing
            }
            links.edit().putString(item.id.toString(), book.id).apply()
            localIds = links.all
            onImported()
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { file.delete() }
        }
    }

    fun export(book: Book, repository: BookRepository) = runWork {
        val source = withContext(Dispatchers.IO) { repository.originalFile(book.id) }
        if (source == null) { message = R.string.companion_export_missing; return@runWork }
        val size = withContext(Dispatchers.IO) { source.length() }
        if (size < 1) { message = R.string.companion_export_missing; return@runWork }
        if (size > MAX_COMPANION_UPLOAD_BYTES) { message = R.string.companion_export_too_large; return@runWork }
        transferLabel = R.string.companion_exporting
        progress = 0f
        val result = client.upload(checkNotNull(token), source, book.title, book.format.extension, progressReporter())
        transferLabel = null
        progress = null
        links.edit().putString(result.id.toString(), book.id).apply()
        localIds = links.all
        message = if (result.created) R.string.companion_exported else R.string.companion_export_duplicate
        try {
            update(false)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: CompanionStatus) {
            if (error.status == 401) {
                clearSession()
                message = R.string.companion_revoked
            }
        } catch (_: Exception) {
            // Upload succeeded and link is saved; keep the success message visible.
        }
    }

    private fun progressReporter(): (Long, Long) -> Unit {
        var last = 0f
        return { done, total ->
            if (total > 0L) {
                val value = (done.toFloat() / total).coerceIn(0f, 1f)
                if ((value - last) >= 0.01f || done == total) {
                    last = value
                    progress = value
                }
            }
        }
    }

    fun cancelTransfer() { if (progress != null) work?.cancel() }

    private fun runWork(announce: Boolean = true, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        showOperationProgress = announce
        message = null
        work = viewModelScope.launch {
            try {
                quietRefresh?.cancelAndJoin()
                quietRefresh = null
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: javax.net.ssl.SSLHandshakeException) {
                message = R.string.companion_tls_error
            } catch (_: javax.net.ssl.SSLPeerUnverifiedException) {
                message = R.string.companion_tls_error
            } catch (_: java.net.ConnectException) {
                message = R.string.companion_server_offline
            } catch (_: java.net.SocketTimeoutException) {
                message = R.string.companion_server_offline
            } catch (_: java.net.UnknownHostException) {
                message = R.string.companion_server_offline
            } catch (error: CompanionStatus) {
                val state = when (error.status) {
                    401 -> {
                        if (connected) clearSession() else resetPairing()
                        R.string.companion_revoked
                    }
                    410 -> { resetPairing(); R.string.companion_revoked }
                    404, 405, 501 -> when {
                        transferLabel == R.string.companion_exporting -> R.string.companion_export_not_supported
                        connected -> R.string.companion_unavailable
                        else -> R.string.companion_server_offline
                    }
                    400 -> when {
                        transferLabel == R.string.companion_exporting -> R.string.companion_export_invalid
                        else -> R.string.companion_error
                    }
                    413 -> R.string.companion_export_too_large
                    415, 422 -> R.string.companion_export_invalid
                    507 -> R.string.companion_export_no_space
                    502, 503, 504 -> R.string.companion_server_offline
                    else -> R.string.companion_error
                }
                message = state
            } catch (_: Exception) {
                message = R.string.companion_error
            } finally {
                busy = false
                showOperationProgress = false
                progress = null
                transferLabel = null
            }
        }
    }
}

internal const val READLYBOT_ORIGIN = "https://witty-plover-1047.a.tuna.free"
internal const val CATALOG_CHECK_INTERVAL_MS = 30_000L
