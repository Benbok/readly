package com.example.readly.feature.companion

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.lazy.LazyListState
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.readly.MainActivity
import com.example.readly.R
import com.example.readly.data.ai.DeepSeekKeyStore
import com.example.readly.data.companion.CompanionAddress
import com.example.readly.data.companion.CompanionConnection
import com.example.readly.data.companion.CompanionItem
import com.example.readly.data.companion.CompanionPage
import com.example.readly.data.companion.CompanionShelf
import com.example.readly.data.companion.CompanionShelves
import com.example.readly.data.companion.CompanionUpload
import com.example.readly.data.companion.Pairing
import com.example.readly.ui.theme.ReadlyTheme
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompanionCatalogUiTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app: Application
        get() = instrumentation.targetContext.applicationContext as Application

    @Test fun catalogShowsMetadataAndFallsBackWhenCoverIsUnavailable(): Unit = runBlocking {
        val fake = FakeConnection()
        val withCover = CompanionItem(
            41, "scan_0042.epub", "epub", 2_048, true,
            title = "Тихий берег", author = "Анна Автор", hasCover = true,
        )
        val noCover = CompanionItem(42, "Без обложки.fb2", "fb2", null, true)
        val broken = CompanionItem(
            43, "broken.epub", "epub", 100, true,
            title = "Сломанная обложка", author = null, hasCover = true,
        )
        fake.items = listOf(broken, noCover, withCover)
        fake.coverHandler = { id ->
            if (id == 43L) throw IOException("corrupted cover")
            coverBytes(60, 90, Color.rgb(47, 93, 75))
        }
        val h = harness(fake, "fixture_session_ui_00001")
        try {
            h.act { open() }
            assertTrue(h.model.connected)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        ReadlyTheme {
                            CompanionScreen(
                                model = h.model,
                                openLink = {},
                                download = { error("Unexpected download") },
                                localBooks = emptyMap(),
                                openBook = {},
                            )
                        }
                    }
                }
                label("Тихий берег")
                label("Анна Автор")
                label("Без обложки")
                label("Сломанная обложка")
                label("Добавить в библиотеку")
                assertNull(find { it.text?.toString() == "scan_0042.epub" })

                withContext(Dispatchers.Main) {
                    withTimeout(5_000) { while (h.model.cover(41) == null) delay(10) }
                    withTimeout(5_000) {
                        while (fake.coverCalls.none { it.second == 43L } || h.model.coverPending(43)) delay(10)
                    }
                }
                assertTrue(fake.coverCalls.contains("fixture_session_ui_00001" to 41L))
                assertTrue(fake.coverCalls.any { it.second == 43L })
                assertFalse(fake.coverCalls.any { it.second == 42L })
                assertNull(h.model.cover(43))
                assertNull(h.model.message)
                assertFalse(h.model.busy)
                assertEquals(3, h.model.items.size)
                label("Тихий берег")
                if (InstrumentationRegistry.getArguments().getString("captureCompanionCatalog") == "true") {
                    val shot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                    try {
                        File(app.cacheDir, "companion-catalog-qa.png").outputStream().use {
                            check(shot.compress(Bitmap.CompressFormat.PNG, 100, it))
                        }
                    } finally {
                        shot.recycle()
                    }
                }
            }
        } finally {
            h.close()
        }
    }

    @Test fun coverRequestsAreLazyForVisibleRows(): Unit = runBlocking {
        val fake = FakeConnection()
        val items = (60 downTo 1).map { index ->
            CompanionItem(
                100L + index, "book-$index.epub", "epub", 100, true,
                title = "Книга $index", author = "Автор $index", hasCover = true,
            )
        }
        fake.items = items
        fake.coverHandler = { coverBytes(30, 45, Color.rgb(20, 70, 100)) }
        val h = harness(fake, "fixture_session_lazy_001")
        try {
            h.act { open() }
            assertEquals(60, h.model.items.size)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        ReadlyTheme {
                            CompanionScreen(
                                model = h.model,
                                openLink = {},
                                download = { error("Unexpected download") },
                                localBooks = emptyMap(),
                                openBook = {},
                            )
                        }
                    }
                }
                label("Книга 60")
                val requested = withContext(Dispatchers.Main) {
                    withTimeout(5_000) { while (fake.coverCalls.isEmpty()) delay(10) }
                    delay(400)
                    fake.coverCalls.map { it.second }.distinct()
                }
                assertTrue(requested.isNotEmpty())
                assertTrue("requested=${requested.size}", requested.size < items.size / 2)
                assertTrue(requested.all { it in 101L..160L })
                assertTrue(fake.coverCalls.all { it.first == "fixture_session_lazy_001" })
                assertFalse(h.model.busy)
                assertNull(h.model.message)
            }
        } finally {
            h.close()
        }
    }

    @Test fun quietRefreshKeepsTheCatalogAndActionsVisibleOnFailure() = runBlocking {
        val fake = FakeConnection()
        fake.items = listOf(CompanionItem(20, "file.epub", "epub", 2048, true, "Книга в кеше"))
        var now = 0L
        val h = harness(fake, "fixture_quiet_ui_catalog") { now }
        try {
            h.act { open() }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        ReadlyTheme { CompanionScreen(h.model, {}, {}, emptyMap(), openBook = {}) }
                    }
                }
                label("Книга в кеше")
                val release = CompletableDeferred<Unit>()
                val started = CompletableDeferred<Unit>()
                h.act {
                    now += CATALOG_CHECK_INTERVAL_MS
                    fake.catalogHandler = {
                        started.complete(Unit)
                        release.await()
                        throw java.net.ConnectException()
                    }
                    resumed()
                }
                withTimeout(5_000) { started.await() }
                assertTrue(label(app.getString(R.string.companion_refresh)).isEnabled)
                assertNull(find { it.text?.toString() == app.getString(R.string.companion_loading) })
                label("Книга в кеше")
                release.complete(Unit)
                label("Сохранённый каталог")
                label("Книга в кеше")
                assertNull(find { it.text?.toString() == app.getString(R.string.companion_server_offline) })
                if (InstrumentationRegistry.getArguments().getString("captureCompanionCatalog") == "true") {
                    val shot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                    try {
                        File(app.cacheDir, "companion-catalog-offline-qa.png").outputStream().use {
                            check(shot.compress(Bitmap.CompressFormat.PNG, 100, it))
                        }
                    } finally {
                        shot.recycle()
                    }
                }
            }
        } finally {
            h.close()
        }
    }

    @Test fun quietInsertionsKeepTheVisibleBookAndScrollOffset() = runBlocking {
        fun item(id: Long) = CompanionItem(id, "$id.epub", "epub", null, true, "Книга $id")
        val fake = FakeConnection()
        fake.items = (30L downTo 1L).map(::item)
        var now = 0L
        val h = harness(fake, "fixture_quiet_ui_scroll") { now }
        val scroll = LazyListState()
        try {
            h.act { open() }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        ReadlyTheme { CompanionScreen(h.model, {}, {}, emptyMap(), catalogScroll = scroll, openBook = {}) }
                    }
                }
                label("Книга 30")
                withContext(Dispatchers.Main) {
                    scroll.scrollToItem(12, 16)
                    withTimeout(5_000) { while (scroll.firstVisibleItemIndex != 12) delay(10) }
                    val anchor = scroll.layoutInfo.visibleItemsInfo.first().key
                    val offset = scroll.firstVisibleItemScrollOffset
                    fake.items = listOf(item(33), item(32), item(31)) + fake.items
                    now += CATALOG_CHECK_INTERVAL_MS
                    h.model.resumed()
                    withTimeout(5_000) { while (scroll.firstVisibleItemIndex != 15) delay(10) }
                    assertEquals(anchor, scroll.layoutInfo.visibleItemsInfo.first().key)
                    assertEquals(offset, scroll.firstVisibleItemScrollOffset)
                }
            }
        } finally {
            h.close()
        }
    }

    @Test fun shelfSelectorFiltersByServerShelvesKeepsActiveSelectionAndShowsEmptyShelfState() = runBlocking {
        val fake = FakeConnection()
        val all = listOf(
            CompanionItem(30, "all-30.epub", "epub", 100, true, "Общая книга"),
            CompanionItem(29, "sf-29.epub", "epub", 100, true, "Фантастика книга"),
            CompanionItem(28, "loose-28.epub", "epub", 100, true, "Без полки книга"),
        )
        fake.shelves = CompanionShelves(
            listOf(CompanionShelf(7, "Фантастика", 1), CompanionShelf(8, "Пустая", 0)),
            unassignedCount = 1,
        )
        fake.filteredCatalogHandler = { _, shelf ->
            when (shelf) {
                null -> CompanionPage(all, null)
                7L -> CompanionPage(listOf(all[1]), null)
                8L -> CompanionPage(emptyList(), null)
                0L -> CompanionPage(listOf(all[2]), null)
                else -> error("Unexpected shelf $shelf")
            }
        }
        val h = harness(fake, "fixture_session_shelf_ui1")
        try {
            h.act { open() }
            assertTrue(h.model.connected)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        ReadlyTheme {
                            CompanionScreen(h.model, {}, {}, emptyMap(), openBook = {})
                        }
                    }
                }
                label(app.getString(R.string.companion_shelf_all))
                label("Общая книга")
                label("Фантастика книга")
                label("Без полки книга")
                label(app.getString(R.string.companion_shelf_label))

                clickLabel(app.getString(R.string.companion_shelf_all))
                label("Фантастика")
                label(app.getString(R.string.companion_shelf_unassigned))
                label("Пустая")
                clickLabel("Фантастика")
                label("Фантастика книга")
                assertNull(find { it.text?.toString() == "Общая книга" })
                assertNull(find { it.text?.toString() == "Без полки книга" })
                label("Фантастика")

                clickLabel("Фантастика")
                clickLabel("Пустая")
                label(app.getString(R.string.companion_shelf_empty))
                assertNull(find { it.text?.toString() == "Фантастика книга" })
                assertNull(find { it.text?.toString() == "Общая книга" })
                label("Пустая")

                clickLabel("Пустая")
                clickLabel(app.getString(R.string.companion_shelf_unassigned))
                label("Без полки книга")
                assertNull(find { it.text?.toString() == "Общая книга" })
                label(app.getString(R.string.companion_shelf_unassigned))

                clickLabel(app.getString(R.string.companion_shelf_unassigned))
                clickLabel(app.getString(R.string.companion_shelf_all))
                label("Общая книга")
                label("Фантастика книга")
                label("Без полки книга")

                withContext(Dispatchers.Main) {
                    withTimeout(5_000) { while (h.model.busy) delay(10) }
                }
                assertEquals(listOf(null, 7L, 8L, 0L, null), fake.shelfRequests)
                assertFalse(h.model.busy)
                assertNull(h.model.message)
                if (InstrumentationRegistry.getArguments().getString("captureCompanionCatalog") == "true") {
                    val shot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                    try {
                        File(app.cacheDir, "companion-shelves-qa.png").outputStream().use {
                            check(shot.compress(Bitmap.CompressFormat.PNG, 100, it))
                        }
                    } finally {
                        shot.recycle()
                    }
                }
            }
        } finally {
            h.close()
        }
    }

    private suspend fun harness(
        fake: FakeConnection,
        token: String,
        clock: () -> Long = SystemClock::elapsedRealtime,
    ): Harness {
        val application = app
        val name = "readlybot-ui-${UUID.randomUUID()}"
        val session = DeepSeekKeyStore(application, name)
        val links = application.getSharedPreferences("$name-links", Context.MODE_PRIVATE)
        val settings = application.getSharedPreferences(name, Context.MODE_PRIVATE)
        val address = CompanionAddress(READLYBOT_ORIGIN, null)
        session.save("${address.origin}|$token")
        val model = CompanionModel(application, session, links, address, fake, settings, elapsedMs = clock)
        return Harness(application, name, session, links, settings, address, model)
    }

    private class Harness(
        val app: Application,
        val name: String,
        val session: DeepSeekKeyStore,
        val links: android.content.SharedPreferences,
        val settings: android.content.SharedPreferences,
        val address: CompanionAddress,
        val model: CompanionModel,
    ) {
        suspend fun act(action: CompanionModel.() -> Unit) = withContext(Dispatchers.Main) {
            model.action()
            withTimeout(5_000) { while (model.busy) delay(10) }
        }

        fun close() {
            session.delete()
            app.deleteSharedPreferences("$name-links")
            app.deleteSharedPreferences(name)
        }
    }

    private class FakeConnection : CompanionConnection {
        var items: List<CompanionItem> = emptyList()
        var shelves: CompanionShelves? = null
        var catalogHandler: suspend () -> CompanionPage = { CompanionPage(items, null) }
        var filteredCatalogHandler: (suspend (Long?, Long?) -> CompanionPage)? = null
        val shelfRequests = mutableListOf<Long?>()
        var coverHandler: suspend (Long) -> ByteArray? = { null }
        val coverCalls = mutableListOf<Pair<String, Long>>()

        override suspend fun startPairing() = Pairing(
            "fixture_pairing_id", "fixture_pairing_secret", "123456",
            "https://t.me/ReadlyBot?start=fixture_pairing_id",
        )

        override suspend fun exchange(pairing: Pairing): String? = error("Unexpected exchange")
        override suspend fun revoke(token: String) = error("Unexpected revocation")
        override suspend fun shelves(token: String): CompanionShelves? = shelves

        override suspend fun catalog(token: String, before: Long?): CompanionPage = catalogHandler()

        override suspend fun catalog(token: String, before: Long?, shelf: Long?): CompanionPage {
            shelfRequests += shelf
            return filteredCatalogHandler?.invoke(before, shelf) ?: catalogHandler()
        }

        override suspend fun cover(token: String, itemId: Long): ByteArray? {
            coverCalls += token to itemId
            return coverHandler(itemId)
        }

        override suspend fun download(token: String, item: CompanionItem, file: File, progress: (Long, Long) -> Unit) =
            error("Catalog previews must not request files")

        override suspend fun upload(
            token: String, file: File, title: String, format: String, progress: (Long, Long) -> Unit,
        ): CompanionUpload = error("Unexpected upload")
    }

    private fun label(text: String): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            find { it.text?.toString() == text || it.contentDescription?.toString() == text }?.let { return it }
            SystemClock.sleep(100)
        }
        throw AssertionError("Node not found: $text")
    }

    private fun clickLabel(text: String) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            var current = find { it.text?.toString() == text || it.contentDescription?.toString() == text }
            while (current != null && !current.isClickable) current = current.parent
            if (current?.isEnabled == true && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
            SystemClock.sleep(100)
        }
        throw AssertionError("Not clickable: $text")
    }

    private fun find(matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        instrumentation.uiAutomation.rootInActiveWindow?.let(queue::addLast)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser && matches(node)) return node
            repeat(node.childCount) { node.getChild(it)?.let(queue::addLast) }
        }
        return null
    }

    companion object {
        private fun coverBytes(width: Int, height: Int, color: Int): ByteArray {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(color)
                return ByteArrayOutputStream().also {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }.toByteArray()
            } finally {
                bitmap.recycle()
            }
        }
    }
}
