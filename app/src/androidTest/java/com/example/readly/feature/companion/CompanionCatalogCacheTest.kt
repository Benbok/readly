package com.example.readly.feature.companion

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.readly.R
import com.example.readly.data.ai.DeepSeekKeyStore
import com.example.readly.data.companion.CompanionAddress
import com.example.readly.data.companion.CompanionCatalogCache
import com.example.readly.data.companion.CompanionConnection
import com.example.readly.data.companion.CompanionItem
import com.example.readly.data.companion.CompanionPage
import com.example.readly.data.companion.CompanionShelf
import com.example.readly.data.companion.CompanionShelves
import com.example.readly.data.companion.CompanionStatus
import com.example.readly.data.companion.Pairing
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ConnectException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompanionCatalogCacheTest {
    @Test fun restoredCatalogShowsPreviouslyLoadedCoverWithoutCallingTheBot() = runBlocking {
        fixture {
            val initial = page(9)
            client.handler = { initial.copy(items = initial.items.map { it.copy(hasCover = true) }) }
            client.coverHandler = {
                val bitmap = Bitmap.createBitmap(12, 18, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(Color.BLUE)
                    ByteArrayOutputStream().also {
                        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }.toByteArray()
                } finally {
                    bitmap.recycle()
                }
            }
            val first = model()
            first.open()
            await { !first.busy }
            first.ensureCover(first.items.single())
            await { !first.coverPending(9) }
            assertEquals(Color.BLUE, first.cover(9)?.getPixel(0, 0))
            first.viewModelScope.cancel()

            client.handler = { throw ConnectException() }
            client.coverHandler = { throw ConnectException() }
            val reopened = model()
            reopened.open()
            await { reopened.savedCatalog }
            reopened.ensureCover(reopened.items.single())
            await { !reopened.coverPending(9) }
            assertEquals(Color.BLUE, reopened.cover(9)?.getPixel(0, 0))
            assertEquals(1, client.coverRequests)
            assertNotNull(cache.readCover(address, TOKEN, 9))
            assertNull(cache.readCover(address, "fixture_catalog_session_other", 9))
            assertNull(cache.readCover(CompanionAddress("https://other.example", null), TOKEN, 9))

            reopened.disconnect()
            await { !reopened.busy }
            assertNull(reopened.cover(9))
            assertNull(cache.readCover(address, TOKEN, 9))
        }
    }

    @Test fun restoredCatalogIsVisibleWhileOfflineAndManualRefreshReportsFailure() = runBlocking {
        fixture {
            val initial = page(9L, 8L)
            client.handler = { initial }
            val first = model()
            first.open()
            await { !first.busy }
            assertEquals(initial, cache.read(address, TOKEN))
            val release = CompletableDeferred<Unit>()
            client.handler = { release.await(); throw ConnectException() }
            val reopened = model()
            reopened.open()
            await { client.requests.size == 2 }
            assertEquals(initial.items, reopened.items)
            assertFalse(reopened.busy)
            assertFalse(reopened.showOperationProgress)
            assertNull(reopened.message)
            reopened.resumed()
            reopened.open()
            assertEquals(2, client.requests.size)
            release.complete(Unit)
            await { reopened.savedCatalog }
            assertEquals(initial.items, reopened.items)
            assertNull(reopened.message)
            reopened.refresh()
            await { !reopened.busy }
            assertEquals(3, client.requests.size)
            assertEquals(R.string.companion_server_offline, reopened.message)
            assertEquals(initial.items, reopened.items)
        }
    }

    @Test fun refreshingUpdatesLoadedPagesTogetherIncludingNewAndDeletedRows() = runBlocking {
        fixture {
            client.handler = { cursor -> when (cursor) {
                null -> page(9, 8, next = 8)
                8L -> page(7, 6, next = 6)
                else -> error("Unexpected cursor $cursor")
            } }
            val vm = model()
            vm.open()
            await { !vm.busy }
            vm.refresh(more = true)
            await { !vm.busy }
            assertEquals(listOf(9L, 8L, 7L, 6L), vm.items.map { it.id })
            now += CATALOG_CHECK_INTERVAL_MS
            val release = CompletableDeferred<Unit>()
            client.handler = { cursor -> when (cursor) {
                null -> page(10, 9, next = 9)
                9L -> { release.await(); page(7, 6, next = 6) }
                else -> error("Unexpected cursor $cursor")
            } }
            vm.leaveTab()
            vm.resumed()
            assertEquals(listOf(null, 8L), client.requests)
            vm.open()
            await { client.requests.size == 4 }
            assertEquals(listOf(null, 8L, null, 9L), client.requests)
            assertEquals(listOf(9L, 8L, 7L, 6L), vm.items.map { it.id })
            assertFalse(vm.showOperationProgress)
            release.complete(Unit)
            await { vm.items.first().id == 10L }
            assertEquals(listOf(10L, 9L, 7L, 6L), vm.items.map { it.id })
            assertTrue(vm.canLoadMore)
        }
    }

    @Test fun invalidSessionRemovesSnapshotAndOtherSessionsCannotReadIt() = runBlocking {
        fixture {
            cache.write(address, TOKEN, page(9))
            cache.writeCover(address, TOKEN, 9, byteArrayOf(1))
            assertNotNull(cache.readCover(address, TOKEN, 9))
            assertFalse(file.readText().contains(TOKEN))
            assertNull(cache.read(address, "fixture_catalog_session_other"))
            assertNull(cache.read(CompanionAddress("https://other.example", null), TOKEN))
            client.handler = { throw CompanionStatus(401) }
            val vm = model()
            vm.open()
            await { vm.message == R.string.companion_revoked }
            assertFalse(vm.connected)
            assertTrue(vm.items.isEmpty())
            assertFalse(file.exists())
            assertNull(cache.readCover(address, TOKEN, 9))
            assertNull(session.read())
        }
    }

    @Test fun emptySnapshotIsNotMistakenForMissingDataAndDisconnectRemovesIt() = runBlocking {
        fixture {
            cache.write(address, TOKEN, page())
            val release = CompletableDeferred<Unit>()
            client.handler = { release.await(); page() }
            val vm = model()
            vm.open()
            await { client.requests.size == 1 }
            assertTrue(vm.hasCatalogSnapshot)
            assertTrue(vm.items.isEmpty())
            assertFalse(vm.showOperationProgress)
            vm.disconnect()
            await { !vm.busy }
            assertFalse(vm.connected)
            assertFalse(vm.hasCatalogSnapshot)
            assertFalse(file.exists())
        }
    }

    @Test fun pdfCatalogRowsAndCapabilitySurviveCacheRoundTrip() = runBlocking {
        fixture {
            val snapshot = CompanionPage(
                listOf(CompanionItem(12, "Отчёт.pdf", "pdf", 50, true)),
                next = null,
                supportsPdf = true,
            )
            cache.write(address, TOKEN, snapshot)
            assertEquals(snapshot, cache.read(address, TOKEN))
        }
    }

    @Test fun rejectsACachedCursorThatWouldSkipRows() = runBlocking {
        fixture {
            val initial = page(9, 8, next = 8)
            cache.write(address, TOKEN, initial)
            assertEquals(initial, cache.read(address, TOKEN))
            val malformed = JSONObject(file.readText()).put("next_before", 6)
            file.writeText(malformed.toString())
            assertNull(cache.read(address, TOKEN))
        }
    }

    @Test fun rejectsANetworkCursorThatWouldSkipRowsWithoutReplacingTheCatalog() = runBlocking {
        fixture {
            val initial = page(9, 8, next = 8)
            client.handler = { initial }
            val vm = model()
            vm.open()
            await { !vm.busy }
            client.handler = { before ->
                assertEquals(8L, before)
                page(7, 6, next = 4)
            }
            vm.refresh(more = true)
            await { !vm.busy }
            assertEquals(initial.items, vm.items)
            assertTrue(vm.canLoadMore)
            assertEquals(initial, cache.read(address, TOKEN))
        }
    }

    @Test fun malformedSnapshotFallsBackToFirstLoad() = runBlocking {
        fixture {
            file.writeText("{broken")
            val release = CompletableDeferred<Unit>()
            client.handler = { release.await(); page(4) }
            val vm = model()
            vm.open()
            await { client.requests.size == 1 }
            assertFalse(vm.hasCatalogSnapshot)
            assertTrue(vm.showOperationProgress)
            release.complete(Unit)
            await { !vm.busy }
            assertEquals(page(4), cache.read(address, TOKEN))
        }
    }

    @Test fun shelfMetadataIsCachedAndFilteredRowsNeverReplaceTheBaselineSnapshot() = runBlocking {
        fixture {
            val baseline = page(9, 8)
            client.shelvesResult = CompanionShelves(
                listOf(CompanionShelf(7, "Фантастика", 5), CompanionShelf(2, "Архив", 0)),
                unassignedCount = 2,
            )
            client.filteredHandler = { cursor, shelf ->
                when (shelf) {
                    null -> baseline
                    7L -> when (cursor) {
                        null -> page(5, 4, next = 4)
                        4L -> page(3)
                        else -> error("Unexpected cursor $cursor")
                    }
                    else -> error("Unexpected shelf $shelf")
                }
            }
            val vm = model()
            vm.open()
            await { !vm.busy }
            assertNull(vm.selectedShelf)
            assertEquals(client.shelvesResult?.shelves, vm.shelves)
            assertEquals(2, vm.unassignedCount)
            assertEquals(client.shelvesResult, cache.readShelves(address, TOKEN))
            assertEquals(baseline, cache.read(address, TOKEN))

            vm.selectShelf(7)
            await { !vm.busy }
            assertEquals(7L, vm.selectedShelf)
            assertEquals(listOf(5L, 4L), vm.items.map { it.id })
            assertTrue(vm.canLoadMore)
            assertEquals(listOf(null, 7L), client.shelfRequests)
            assertEquals(baseline, cache.read(address, TOKEN))

            vm.refresh(more = true)
            await { !vm.busy }
            assertEquals(listOf(5L, 4L, 3L), vm.items.map { it.id })
            assertFalse(vm.canLoadMore)
            assertEquals(listOf(null, 7L, 7L), client.shelfRequests)
            assertEquals(baseline, cache.read(address, TOKEN))

            client.filteredHandler = null
            client.handler = { throw ConnectException() }
            client.shelvesError = ConnectException()
            val reopened = model()
            reopened.open()
            await { reopened.savedCatalog }
            assertEquals(baseline.items, reopened.items)
            assertNull(reopened.selectedShelf)
            assertEquals(client.shelvesResult?.shelves, reopened.shelves)
            assertEquals(2, reopened.unassignedCount)
            assertNull(reopened.message)
        }
    }

    @Test fun failedShelfSelectionKeepsThePreviousScopeAndEmptyShelfIsNotReplacedByAll() = runBlocking {
        fixture {
            val baseline = page(9, 8)
            client.shelvesResult = CompanionShelves(
                listOf(CompanionShelf(7, "Битая", 1), CompanionShelf(8, "Пустая", 0), CompanionShelf(5, "Без полки?", 1)),
                unassignedCount = 0,
            )
            var shelf7Fails = true
            client.filteredHandler = { _, shelf ->
                when (shelf) {
                    null -> baseline
                    7L -> if (shelf7Fails) throw ConnectException() else page(1)
                    8L -> page()
                    else -> error("Unexpected shelf $shelf")
                }
            }
            val vm = model()
            vm.open()
            await { !vm.busy }
            vm.selectShelf(7)
            await { !vm.busy }
            assertNull(vm.selectedShelf)
            assertEquals(listOf(9L, 8L), vm.items.map { it.id })
            assertEquals(R.string.companion_server_offline, vm.message)
            assertEquals(baseline, cache.read(address, TOKEN))
            assertNull(cache.readShelves(address, "fixture_catalog_session_other"))

            shelf7Fails = false
            vm.selectShelf(8)
            await { !vm.busy }
            assertEquals(8L, vm.selectedShelf)
            assertTrue(vm.items.isEmpty())
            assertTrue(vm.hasCatalogSnapshot)
            assertNull(vm.message)
            assertEquals(baseline, cache.read(address, TOKEN))
            assertEquals(listOf(null, 7L, 8L), client.shelfRequests)

            vm.selectShelf(null)
            await { !vm.busy }
            assertNull(vm.selectedShelf)
            assertEquals(listOf(9L, 8L), vm.items.map { it.id })
            assertEquals(listOf(null, 7L, 8L, null), client.shelfRequests)
            assertEquals(baseline, cache.read(address, TOKEN))
        }
    }

    @Test fun oldServerWithoutShelfEndpointKeepsTheUnfilteredCatalogAndIgnoresShelfSelection() = runBlocking {
        fixture {
            client.shelvesResult = null
            client.handler = { page(9, 8) }
            val vm = model()
            vm.open()
            await { !vm.busy }
            assertNull(vm.shelves)
            assertEquals(0, vm.unassignedCount)
            assertNull(vm.selectedShelf)
            assertEquals(listOf(9L, 8L), vm.items.map { it.id })
            assertEquals(listOf<Long?>(null), client.shelfRequests)
            assertNull(vm.message)

            vm.selectShelf(7)
            await { !vm.busy }
            assertNull(vm.selectedShelf)
            assertEquals(listOf(9L, 8L), vm.items.map { it.id })
            assertEquals(listOf<Long?>(null), client.shelfRequests)
        }
    }

    @Test fun selectingAShelfCancelsAQuietRefreshSoStaleUnfilteredRowsNeverWin() = runBlocking {
        fixture {
            client.shelvesResult = CompanionShelves(listOf(CompanionShelf(7, "Полка", 1)), unassignedCount = 0)
            client.filteredHandler = { _, shelf -> when (shelf) {
                null -> page(9)
                7L -> page(1)
                else -> error("Unexpected shelf $shelf")
            } }
            val vm = model()
            vm.open()
            await { !vm.busy }
            now += CATALOG_CHECK_INTERVAL_MS
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            client.filteredHandler = { _, shelf -> when (shelf) {
                null -> {
                    started.complete(Unit)
                    withContext(NonCancellable) { release.await() }
                    page(10, 9)
                }
                7L -> page(1)
                else -> error("Unexpected shelf $shelf")
            } }
            vm.resumed()
            await { started.isCompleted }
            vm.selectShelf(7)
            release.complete(Unit)
            await { !vm.busy }
            assertEquals(7L, vm.selectedShelf)
            assertEquals(listOf(1L), vm.items.map { it.id })
            assertNull(vm.message)
        }
    }

    @Test fun malformedShelfCacheFallsBackToMissingShelfMetadata() = runBlocking {
        fixture {
            val shelfFile = File(app.noBackupFilesDir, "$name-shelves.json")
            val snapshot = CompanionShelves(listOf(CompanionShelf(4, "Полка", 1)), unassignedCount = 3)
            cache.writeShelves(address, TOKEN, snapshot)
            assertEquals(snapshot, cache.readShelves(address, TOKEN))
            assertFalse(shelfFile.readText().contains(TOKEN))
            shelfFile.writeText("{broken")
            assertNull(cache.readShelves(address, TOKEN))
            cache.writeShelves(address, TOKEN, snapshot)
            JSONObject(shelfFile.readText()).put("unassigned_count", -1).toString().let { shelfFile.writeText(it) }
            assertNull(cache.readShelves(address, TOKEN))
        }
    }

    private suspend fun fixture(block: suspend Fixture.() -> Unit) = withContext(Dispatchers.Main) {
        val fixture = Fixture()
        try {
            fixture.session.save("${fixture.address.setupAddress}|$TOKEN")
            fixture.block()
        } finally {
            fixture.close()
        }
    }

    private class Fixture {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val name = "readlybot-catalog-test-${UUID.randomUUID()}"
        val address = CompanionAddress("https://fixture.example", null)
        val session = DeepSeekKeyStore(app, name)
        val file = File(app.noBackupFilesDir, "$name.json")
        val cache = CompanionCatalogCache(file)
        val client = FakeConnection()
        private val prefs = app.getSharedPreferences(name, Context.MODE_PRIVATE)
        private val models = mutableListOf<CompanionModel>()
        var now = 0L
        fun model() = CompanionModel(app, session, prefs, address, client, prefs, CompanionCatalogCache(file)) { now }
            .also(models::add)
        fun close() {
            models.forEach { it.viewModelScope.cancel() }
            cache.clear()
            session.delete()
            app.deleteSharedPreferences(name)
        }
    }

    private class FakeConnection : CompanionConnection {
        val requests = mutableListOf<Long?>()
        val shelfRequests = mutableListOf<Long?>()
        var shelvesRequests = 0
        var shelvesResult: CompanionShelves? = null
        var shelvesError: Exception? = null
        var handler: suspend (Long?) -> CompanionPage = { error("Unexpected catalog") }
        var filteredHandler: (suspend (Long?, Long?) -> CompanionPage)? = null
        var coverRequests = 0
        var coverHandler: suspend () -> ByteArray? = { null }
        override suspend fun shelves(token: String): CompanionShelves? {
            assertEquals(TOKEN, token)
            shelvesRequests++
            shelvesError?.let { throw it }
            return shelvesResult
        }
        override suspend fun catalog(token: String, before: Long?): CompanionPage {
            assertEquals(TOKEN, token)
            requests.add(before)
            return handler(before)
        }
        override suspend fun catalog(token: String, before: Long?, shelf: Long?): CompanionPage {
            shelfRequests.add(shelf)
            val filtered = filteredHandler ?: return catalog(token, before)
            assertEquals(TOKEN, token)
            requests.add(before)
            return filtered(before, shelf)
        }
        override suspend fun revoke(token: String) = Unit
        override suspend fun cover(token: String, itemId: Long): ByteArray? {
            coverRequests++
            return coverHandler()
        }
        override suspend fun startPairing(): Pairing = error("Unexpected pairing")
        override suspend fun exchange(pairing: Pairing): String = error("Unexpected exchange")
        override suspend fun download(token: String, item: CompanionItem, file: File, progress: (Long, Long) -> Unit) =
            error("Unexpected download")
        override suspend fun upload(token: String, file: File, title: String, format: String, progress: (Long, Long) -> Unit) =
            error("Unexpected upload")
    }

    private companion object {
        const val TOKEN = "fixture_catalog_session_token"
        fun page(vararg ids: Long, next: Long? = null) = CompanionPage(
            ids.map { CompanionItem(it, "book-$it.epub", "epub", it, true, "Книга $it", "Автор") }, next,
        )
        suspend fun await(condition: () -> Boolean) = withTimeout(5_000) { while (!condition()) delay(10) }
    }
}
