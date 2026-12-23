package com.example.readly.feature.companion

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.readly.data.ai.DeepSeekKeyStore
import com.example.readly.data.companion.COMPANION_COVER_CACHE_ENTRIES
import com.example.readly.data.companion.CompanionAddress
import com.example.readly.data.companion.CompanionConnection
import com.example.readly.data.companion.CompanionItem
import com.example.readly.data.companion.CompanionPage
import com.example.readly.data.companion.CompanionUpload
import com.example.readly.data.companion.MAX_COMPANION_COVER_HEIGHT
import com.example.readly.data.companion.MAX_COMPANION_COVER_WIDTH
import com.example.readly.data.companion.Pairing
import com.example.readly.data.companion.companionCatalogAuthor
import com.example.readly.data.companion.companionCatalogTitle
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompanionCoverModelTest {
    private val app: Application
        get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application

    @Test fun catalogMetadataLoadsWithoutCoverRequestsUntilRequested() = runBlocking {
        val fake = FakeConnection()
        val withCover = CompanionItem(
            11, "scan_0042.epub", "epub", 2_048, true,
            title = "Тихий берег", author = "Анна Автор", hasCover = true,
        )
        val iconOnly = CompanionItem(10, "Без обложки.fb2", "fb2", null, true)
        fake.items = listOf(withCover, iconOnly)
        fake.coverHandler = { coverBytes(60, 90, Color.rgb(47, 93, 75)) }
        val h = harness(fake, TOKEN_A)
        try {
            h.act { open() }
            assertTrue(h.model.connected)
            assertEquals(listOf(withCover, iconOnly), h.model.items)
            assertEquals("Тихий берег", companionCatalogTitle(h.model.items[0]))
            assertEquals("Анна Автор", companionCatalogAuthor(h.model.items[0]))
            assertEquals("Без обложки", companionCatalogTitle(h.model.items[1]))
            assertTrue(fake.coverCalls.isEmpty())
            assertNull(h.model.cover(11))
            assertFalse(h.model.busy)
            assertNull(h.model.message)

            h.act { ensureCover(withCover) }
            h.awaitCover(11)
            val bitmap = h.model.cover(11)
            assertNotNull(bitmap)
            bitmap!!
            assertTrue(bitmap.width in 1..MAX_COMPANION_COVER_WIDTH)
            assertTrue(bitmap.height in 1..MAX_COMPANION_COVER_HEIGHT)
            assertEquals(listOf(TOKEN_A to 11L), fake.coverCalls)
            assertFalse(h.model.busy)
            assertNull(h.model.message)

            h.act { ensureCover(withCover); ensureCover(iconOnly) }
            assertEquals(1, fake.coverCalls.size)
            assertFalse(h.model.busy)
        } finally {
            h.close()
        }
    }

    @Test fun failedCoverKeepsCatalogAndRetriesAfterRefresh() = runBlocking {
        val fake = FakeConnection()
        val item = CompanionItem(
            13, "broken.epub", "epub", 100, true,
            title = "Сломанная обложка", author = "Автор", hasCover = true,
        )
        fake.items = listOf(item)
        fake.coverHandler = { throw IOException("cover unavailable") }
        val h = harness(fake, TOKEN_A)
        try {
            h.act { open() }
            h.act { ensureCover(item) }
            withTimeout(5_000) { while (fake.coverCalls.isEmpty()) delay(10) }
            h.awaitIdleCover(13)
            assertNull(h.model.cover(13))
            assertFalse(h.model.busy)
            assertNull(h.model.message)
            assertEquals(listOf(item), h.model.items)
            assertEquals(1, fake.coverCalls.size)

            h.act { ensureCover(item) }
            assertEquals(1, fake.coverCalls.size)

            fake.coverHandler = { coverBytes(60, 90, Color.rgb(10, 80, 120)) }
            h.act { refresh() }
            assertEquals(2, fake.catalogCalls)
            assertNull(h.model.message)
            h.act { ensureCover(h.model.items.single()) }
            h.awaitCover(13)
            assertNotNull(h.model.cover(13))
            assertEquals(2, fake.coverCalls.size)
            assertEquals(listOf(TOKEN_A to 13L, TOKEN_A to 13L), fake.coverCalls)
            assertNull(h.model.message)
        } finally {
            h.close()
        }
    }

    @Test fun coverCacheIsClearedBetweenSessionsAndUsesTheNewToken() = runBlocking {
        val fake = FakeConnection()
        val oldItem = CompanionItem(21, "old.epub", "epub", 10, true, title = "Старая", hasCover = true)
        val newItem = oldItem.copy(title = "Новая")
        fake.items = listOf(oldItem)
        fake.coverHandler = { coverBytes(60, 90, Color.RED) }
        val h = harness(fake, TOKEN_A)
        try {
            h.act { open() }
            h.act { ensureCover(oldItem) }
            h.awaitCover(21)
            assertEquals(listOf(TOKEN_A to 21L), fake.coverCalls)

            h.act { disconnect() }
            assertFalse(h.model.connected)
            assertNull(h.model.cover(21))
            assertEquals(listOf(TOKEN_A), fake.revokedTokens)
            assertNull(h.session.read())

            fake.items = listOf(newItem)
            fake.exchangeToken = TOKEN_B
            fake.coverHandler = { coverBytes(60, 90, Color.BLUE) }
            h.act { start() }
            assertNotNull(h.model.pairing)
            h.act { exchange() }
            assertTrue(h.model.connected)
            assertEquals(listOf(newItem), h.model.items)
            assertNull(h.model.cover(21))
            assertEquals(1, fake.coverCalls.size)

            h.act { ensureCover(newItem) }
            h.awaitCover(21)
            assertEquals(2, fake.coverCalls.size)
            assertEquals(TOKEN_B to 21L, fake.coverCalls.last())
            assertFalse(h.model.busy)
        } finally {
            h.close()
        }
    }

    @Test fun coverCacheRetainsOnlySmallSessionSet() = runBlocking {
        val fake = FakeConnection()
        val items = (119L downTo 100L).map { id ->
            CompanionItem(id, "book-$id.epub", "epub", 10, true, title = "Книга $id", hasCover = true)
        }
        fake.items = items
        fake.coverHandler = { coverBytes(30, 45, Color.rgb(30, 60, 90)) }
        val h = harness(fake, TOKEN_A)
        try {
            h.act { open() }
            withContext(Dispatchers.Main) {
                items.forEach { h.model.ensureCover(it) }
                withTimeout(10_000) {
                    while (fake.coverCalls.size < items.size || items.any { h.model.coverPending(it.id) }) delay(10)
                }
            }
            assertEquals(items.size, fake.coverCalls.size)
            assertEquals(COMPANION_COVER_CACHE_ENTRIES, items.count { h.model.cover(it.id) != null })
            assertFalse(h.model.busy)
            assertNull(h.model.message)
        } finally {
            h.close()
        }
    }

    private suspend fun harness(fake: FakeConnection, token: String): Harness {
        val application = app
        val name = "readlybot-covers-${UUID.randomUUID()}"
        val session = DeepSeekKeyStore(application, name)
        val links = application.getSharedPreferences("$name-links", Context.MODE_PRIVATE)
        val settings = application.getSharedPreferences(name, Context.MODE_PRIVATE)
        val address = CompanionAddress(READLYBOT_ORIGIN, null)
        session.save("${address.origin}|$token")
        val model = CompanionModel(application, session, links, address, fake, settings)
        return Harness(application, name, fake, session, links, settings, address, model)
    }

    private class Harness(
        val app: Application,
        val name: String,
        val fake: FakeConnection,
        val session: DeepSeekKeyStore,
        val links: SharedPreferences,
        val settings: SharedPreferences,
        val address: CompanionAddress,
        val model: CompanionModel,
    ) {
        suspend fun act(action: CompanionModel.() -> Unit) = withContext(Dispatchers.Main) {
            model.action()
            withTimeout(5_000) { while (model.busy) delay(10) }
        }

        suspend fun awaitCover(id: Long) = withContext(Dispatchers.Main) {
            withTimeout(5_000) { while (model.cover(id) == null) delay(10) }
        }

        suspend fun awaitIdleCover(id: Long) = withContext(Dispatchers.Main) {
            withTimeout(5_000) { while (model.coverPending(id)) delay(10) }
        }

        fun close() {
            session.delete()
            app.deleteSharedPreferences("$name-links")
            app.deleteSharedPreferences(name)
        }
    }

    private class FakeConnection : CompanionConnection {
        var items: List<CompanionItem> = emptyList()
        var catalogCalls = 0
        var coverCalls = mutableListOf<Pair<String, Long>>()
        var coverHandler: suspend (Long) -> ByteArray? = { null }
        var exchangeToken: String? = TOKEN_B
        val revokedTokens = mutableListOf<String>()

        override suspend fun startPairing() = Pairing(
            "fixture_pairing_id", "fixture_pairing_secret", "123456",
            "https://t.me/ReadlyBot?start=fixture_pairing_id",
        )

        override suspend fun exchange(pairing: Pairing): String? = exchangeToken

        override suspend fun revoke(token: String) {
            revokedTokens += token
        }

        override suspend fun catalog(token: String, before: Long?): CompanionPage {
            catalogCalls++
            return CompanionPage(items, null)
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

    companion object {
        private const val TOKEN_A = "fixture_session_alpha_0001"
        private const val TOKEN_B = "fixture_session_beta_00002"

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
