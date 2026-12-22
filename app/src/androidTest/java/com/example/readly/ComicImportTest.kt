package com.example.readly

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.provider.MediaStore
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.readly.data.library.BookRepository
import com.example.readly.data.library.BookFormat
import com.example.readly.feature.reader.ComicReaderActivity
import com.example.readly.feature.reader.ReaderActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.zip.CRC32

@RunWith(AndroidJUnit4::class)
class ComicImportTest {
    @Test
    fun importsRarComicInPageOrderAndKeepsPositionWithoutOriginal(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val title = "Тестовый комикс ${UUID.randomUUID()}"
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "$title.cbr")
            put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
        }))
        val repo = BookRepository(context)
        var id: String? = null
        try {
            requireNotNull(resolver.openOutputStream(uri)).use { it.write(fixture()) }
            val book = repo.importBook(uri).also { id = it.id }
            assertEquals(title, book.title)
            assertEquals(BookFormat.CBR, book.format)
            assertTrue(repo.cover(book.id).length() > 0)
            assertTrue(resolver.delete(uri, null, null) > 0)
            assertEquals(2, repo.comicPageCount(book.id))
            for ((page, expected) in listOf(Color.BLUE, Color.RED).withIndex()) {
                val bitmap = requireNotNull(repo.comicPage(book.id, page, 512))
                try { assertEquals(expected, bitmap.getPixel(0, 0)) } finally { bitmap.recycle() }
            }
            repo.saveComicPosition(book.id, 1, 2, reachedFromEarlier = true)
            val reopened = BookRepository(context)
            assertEquals(1, reopened.comicPosition(book.id))
            assertTrue(reopened.catalog().single { it.book.id == book.id }.completed)
            assertTrue(reopened.deleteBook(book.id))
            assertNull(reopened.book(book.id))
            assertFalse(reopened.hasComicPosition(book.id))
            assertFalse(File(context.noBackupFilesDir, "library/${book.id}-pages").exists())
        } finally {
            id?.let { repo.deleteBook(it) }
            resolver.delete(uri, null, null)
        }
    }

    @Test
    fun doubleTapZoomsWithoutHidingControlsAndSwipeOnlyTurnsAtFit(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "readly-zoom-${UUID.randomUUID()}.cbr")
            put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
        }))
        val repo = BookRepository(context)
        var bookId: String? = null
        try {
            requireNotNull(resolver.openOutputStream(uri)).use { it.write(fixture()) }
            val book = repo.importBook(uri).also { bookId = it.id }
            val intent = Intent(context, ComicReaderActivity::class.java).putExtra(ReaderActivity.BOOK_ID, book.id)
            ActivityScenario.launch<ComicReaderActivity>(intent).use {
                val bounds = Rect().also { awaitNode { it.contentDescription?.toString() == "Страница 1 из 2" }.getBoundsInScreen(it) }
                val x = bounds.left + bounds.width() * 0.63f
                val y = bounds.exactCenterY()
                doubleTap(x, y)
                awaitNode { it.stateDescription?.toString() == "Страница увеличена" }
                awaitNode { it.text?.toString() == "Страница 1 из 2" }
                swipe(bounds, y)
                swipe(bounds, y)
                awaitNode { it.stateDescription?.toString() == "Страница увеличена" && it.contentDescription?.toString() == "Страница 1 из 2" }
                doubleTap(x, y)
                awaitNode { it.stateDescription?.toString() == "Целая страница" && it.contentDescription?.toString() == "Страница 1 из 2" }
                SystemClock.sleep(300)
                swipe(bounds, y)
                awaitNode { it.stateDescription?.toString() == "Целая страница" && it.contentDescription?.toString() == "Страница 2 из 2" }
                val settleDeadline = SystemClock.uptimeMillis() + 5_000
                while (repo.comicPosition(book.id) != 1 && SystemClock.uptimeMillis() < settleDeadline) {
                    SystemClock.sleep(50)
                }
                assertEquals(1, repo.comicPosition(book.id))
            }
        } finally {
            bookId?.let { repo.deleteBook(it) }
            resolver.delete(uri, null, null)
        }
    }

    private val automation get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    private fun doubleTap(x: Float, y: Float) {
        touch(x, y)
        SystemClock.sleep(70)
        touch(x, y)
    }

    private fun touch(x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        motion(down, MotionEvent.ACTION_DOWN, x, y)
        SystemClock.sleep(20)
        motion(down, MotionEvent.ACTION_UP, x, y)
    }

    private fun swipe(bounds: Rect, y: Float) {
        val down = SystemClock.uptimeMillis()
        val start = bounds.left + bounds.width() * 0.85f
        val distance = bounds.width() * 0.7f
        motion(down, MotionEvent.ACTION_DOWN, start, y)
        for (step in 1..15) {
            SystemClock.sleep(16)
            motion(down, MotionEvent.ACTION_MOVE, start - distance * step / 15, y)
        }
        motion(down, MotionEvent.ACTION_UP, start - distance, y)
    }

    private fun motion(down: Long, action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
        try {
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            assertTrue(automation.injectInputEvent(event, true))
        } finally { event.recycle() }
    }

    private fun awaitNode(matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            findNode(matches)?.let { return it }
            SystemClock.sleep(50)
        }
        throw AssertionError("Comic page or zoom state not found")
    }

    private fun findNode(matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val nodes = ArrayDeque<AccessibilityNodeInfo>()
        automation.rootInActiveWindow?.let(nodes::addLast)
        while (nodes.isNotEmpty()) {
            val node = nodes.removeFirst()
            if (node.isVisibleToUser && matches(node)) return node
            repeat(node.childCount) { node.getChild(it)?.let(nodes::addLast) }
        }
        return null
    }

    private fun fixture(): ByteArray = ComicFixture.rar()
}
