package com.example.readly.data.library

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.PdfRendererPreV
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.os.SharedMemory
import android.os.ext.SdkExtensions
import android.system.ErrnoException
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresExtension
import com.example.readly.domain.pdf.NormalizedPdfRect
import com.example.readly.domain.pdf.PDF_DOCUMENT_TEXT_MAX_CHARS
import com.example.readly.domain.pdf.PDF_MAX_OUTLINE_ITEMS
import com.example.readly.domain.pdf.PDF_MAX_SEARCH_TERMS
import com.example.readly.domain.pdf.PDF_QUERY_LIMIT
import com.example.readly.domain.pdf.PdfByteSource
import com.example.readly.domain.pdf.PdfOutlineItem
import com.example.readly.domain.pdf.PdfOutlineParser
import com.example.readly.domain.pdf.PdfSearchHit
import com.example.readly.domain.pdf.PdfTextMatcher
import com.example.readly.domain.pdf.hasPdfText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.nio.CharBuffer
import kotlin.math.abs
import kotlin.math.roundToInt

private const val TAG = "PdfRenderService"
private const val FILE = "file"
private const val BITMAP = "bitmap"
private const val ERROR = "error"
private const val OK = 1
private const val LOCKED = 2
private const val FAILED = 3
private const val RENDER = 0
private const val SEARCH = 4
private const val OUTLINE = 5
private const val MATCH_BOUNDS = 6
private const val EXTRACT_TEXT = 7
private const val TEXT_MEMORY = "textMemory"
private const val TEXT_LENGTHS = "textLengths"
private const val QUERY = "query"
private const val SNIPPETS = "snippets"
private const val MATCH_COUNTS = "matchCounts"
private const val MATCH_TERMS = "matchTerms"
private const val TERMS = "terms"
private const val BOUNDS = "bounds"
private const val HAS_TEXT = "hasText"
private const val PARTIAL = "partial"
private const val OUTLINE_TITLES = "outlineTitles"
private const val OUTLINE_PAGES = "outlinePages"
private const val OUTLINE_LEVELS = "outlineLevels"
private const val PDF_MAX_HIGHLIGHT_RECTS = 500
private const val IDLE_UNBIND_MS = 10_000L
private const val CONNECT_TIMEOUT_MS = 15_000L
private const val REQUEST_TIMEOUT_MS = 30_000L
private const val RETRY_DELAY_MS = 150L
internal const val PDF_SEARCH_BATCH = 12

internal fun supportsPdfTextSearch(): Boolean = Build.VERSION.SDK_INT >= 35 ||
    SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13

internal data class PdfSearchBatch(val hits: List<PdfSearchHit>, val hasText: Boolean, val partial: Boolean)

internal class PdfLockedException : IOException()
internal class PdfImportException(cause: IOException) : IOException(cause)
internal data class RenderedPdfPage(val pageCount: Int, val bitmap: Bitmap)

/** The renderer sees only a read-only descriptor, not app files or network permissions. */
class PdfRenderService : Service() {
    private val worker = HandlerThread("pdf-render")
    private lateinit var messenger: Messenger

    override fun onCreate() {
        super.onCreate()
        worker.start()
        messenger = Messenger(Handler(worker.looper) { message ->
            val response = try {
                val descriptor = message.data.getParcelable(FILE, ParcelFileDescriptor::class.java) ?: throw IOException()
                when (message.what) {
                    RENDER -> render(descriptor, message.arg1, message.arg2)
                    SEARCH -> search(descriptor, message)
                    OUTLINE -> outline(descriptor)
                    MATCH_BOUNDS -> matchBounds(descriptor, message)
                    EXTRACT_TEXT -> extractText(descriptor, message)
                    else -> { descriptor.close(); throw IOException() }
                }
            } catch (_: SecurityException) {
                Message.obtain(null, LOCKED)
            } catch (error: IOException) {
                Log.w(TAG, "PDF op ${message.what} failed (${error.javaClass.simpleName}): ${error.message}")
                failedMessage(error)
            } catch (error: RuntimeException) {
                Log.w(TAG, "PDF op ${message.what} crashed (${error.javaClass.simpleName}): ${error.message}")
                failedMessage(error)
            }
            try {
                message.replyTo?.send(response)
            } catch (_: RemoteException) {
                // The requesting screen or process has gone away.
            }
            true
        })
    }

    private fun render(descriptor: ParcelFileDescriptor, index: Int, resolution: Int): Message =
        openRenderer(descriptor, ::PdfRenderer).use { pdf ->
            val bitmap = pdf.openPage(index).use { page ->
                val target = resolution.coerceIn(1, 2304)
                val ratio = target.toDouble() / maxOf(page.width, page.height).coerceAtLeast(1)
                val image = Bitmap.createBitmap(
                    (page.width * ratio).roundToInt().coerceAtLeast(1),
                    (page.height * ratio).roundToInt().coerceAtLeast(1),
                    Bitmap.Config.ARGB_8888,
                )
                try {
                    image.eraseColor(Color.WHITE)
                    page.render(image, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    image.asShared()
                } finally {
                    image.recycle()
                }
            }
            Message.obtain(null, OK, pdf.pageCount, 0).apply {
                data = Bundle().apply { putParcelable(BITMAP, bitmap) }
            }
        }

    private fun extractText(descriptor: ParcelFileDescriptor, message: Message): Message {
        val start = message.arg1
        val count = message.arg2
        return message.data.getParcelable(TEXT_MEMORY, SharedMemory::class.java).use { output ->
            if (output == null || start < 0 || count !in 1..PDF_SEARCH_BATCH ||
                output.size !in 2..(2 * (PDF_DOCUMENT_TEXT_MAX_CHARS + 1)) || output.size % 2 != 0
            ) {
                descriptor.close()
                throw IOException("Invalid PDF text request")
            }
            val mapped = try {
                output.mapReadWrite()
            } catch (error: ErrnoException) {
                descriptor.close()
                throw IOException("Cannot map PDF text buffer", error)
            }
            try {
                val text = mapped.asCharBuffer()
                // Keep the buffer mappable even when no text budget remains.
                text.limit(text.capacity() - 1)
                val lengths = if (Build.VERSION.SDK_INT >= 35) {
                    openRenderer(descriptor, ::PdfRenderer).use { pdf ->
                        writePdfText(start, count, pdf.pageCount, text) { index ->
                            pdf.openPage(index).use { page -> page.textContents.map { it.text } }
                        }
                    }
                } else if (SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13) {
                    val pdf = openRenderer(descriptor, ::PdfRendererPreV)
                    try {
                        writePdfText(start, count, pdf.pageCount, text) { index ->
                            val page = pdf.openPage(index)
                            try { page.textContents.map { it.text } } finally { page.close() }
                        }
                    } finally { pdf.close() }
                } else {
                    descriptor.close()
                    throw IOException("PDF text is unavailable")
                }
                Message.obtain(null, OK).apply {
                    data = Bundle().apply {
                        putBoolean(PARTIAL, lengths == null)
                        putIntArray(TEXT_LENGTHS, lengths)
                    }
                }
            } finally {
                SharedMemory.unmap(mapped)
            }
        }
    }

    private fun writePdfText(
        start: Int, count: Int, pages: Int, output: CharBuffer, read: (Int) -> List<String>,
    ): IntArray? {
        if (start >= pages || count > pages - start) throw IOException("Invalid PDF page range")
        val lengths = IntArray(count)
        for (offset in lengths.indices) {
            val blocks = read(start + offset)
            if (!blocks.any { it.hasPdfText() }) continue
            val size = blocks.sumOf { it.length.toLong() } + blocks.size - 1
            if (size > output.remaining()) return null
            blocks.forEachIndexed { index, block ->
                if (index != 0) output.put('\n')
                output.put(block)
            }
            lengths[offset] = size.toInt()
        }
        return lengths
    }

    private fun search(descriptor: ParcelFileDescriptor, message: Message): Message {
        val start = message.arg1
        val count = message.arg2
        val query = message.data.getString(QUERY)
        if (start < 0 || count !in 1..PDF_SEARCH_BATCH || query.isNullOrEmpty() || query.length > PDF_QUERY_LIMIT) {
            descriptor.close()
            throw IOException("Invalid PDF search request")
        }
        val matcher = PdfTextMatcher(query)
        return when {
            Build.VERSION.SDK_INT >= 35 -> modernSearch(descriptor, start, count, matcher)
            SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13 -> extendedSearch(descriptor, start, count, matcher)
            else -> { descriptor.close(); throw IOException("PDF search is unavailable") }
        }
    }

    @RequiresApi(35)
    private fun modernSearch(descriptor: ParcelFileDescriptor, start: Int, count: Int, matcher: PdfTextMatcher): Message =
        openRenderer(descriptor, ::PdfRenderer).use { pdf ->
            scanPages(start, count, pdf.pageCount, matcher) { index ->
                pdf.openPage(index).use { page -> page.textContents.map { it.text } }
            }
        }

    @RequiresExtension(extension = Build.VERSION_CODES.S, version = 13)
    private fun extendedSearch(descriptor: ParcelFileDescriptor, start: Int, count: Int, matcher: PdfTextMatcher): Message {
        val pdf = openRenderer(descriptor, ::PdfRendererPreV)
        return try {
            scanPages(start, count, pdf.pageCount, matcher) { index ->
                val page = pdf.openPage(index)
                try { page.textContents.map { it.text } } finally { page.close() }
            }
        } finally { pdf.close() }
    }

    private fun scanPages(start: Int, count: Int, pages: Int, matcher: PdfTextMatcher, text: (Int) -> List<String>): Message {
        if (start >= pages || count > pages - start) throw IOException("Invalid PDF page range")
        var hasText = false
        var partial = false
        val snippets = ArrayList<String>(count)
        val matchCounts = IntArray(count)
        val matchTerms = ArrayList<String>(count)
        repeat(count) { offset ->
            val result = matcher.scan(text(start + offset).asSequence())
            hasText = hasText || result.hasText
            partial = partial || result.partial
            snippets.add(result.snippet.orEmpty())
            matchCounts[offset] = result.matchCount
            matchTerms.add(result.terms.joinToString("\n"))
        }
        return Message.obtain(null, OK).apply {
            data = Bundle().apply {
                putStringArrayList(SNIPPETS, snippets)
                putIntArray(MATCH_COUNTS, matchCounts)
                putStringArrayList(MATCH_TERMS, matchTerms)
                putBoolean(HAS_TEXT, hasText)
                putBoolean(PARTIAL, partial)
            }
        }
    }

    private fun matchBounds(descriptor: ParcelFileDescriptor, message: Message): Message {
        val pageIndex = message.arg1
        val terms = message.data.getStringArrayList(TERMS)
            ?.mapNotNull { it.trim().takeIf { t -> t.isNotEmpty() && t.length <= PDF_QUERY_LIMIT } }
            ?.distinct()
            ?.take(PDF_MAX_SEARCH_TERMS)
            .orEmpty()
        if (pageIndex < 0 || terms.isEmpty()) {
            descriptor.close()
            return Message.obtain(null, OK).apply {
                data = Bundle().apply { putFloatArray(BOUNDS, FloatArray(0)) }
            }
        }
        return when {
            Build.VERSION.SDK_INT >= 35 -> modernMatchBounds(descriptor, pageIndex, terms)
            SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13 -> extendedMatchBounds(descriptor, pageIndex, terms)
            else -> { descriptor.close(); throw IOException("PDF search is unavailable") }
        }
    }

    @RequiresApi(35)
    private fun modernMatchBounds(descriptor: ParcelFileDescriptor, pageIndex: Int, terms: List<String>): Message =
        openRenderer(descriptor, ::PdfRenderer).use { pdf ->
            if (pageIndex >= pdf.pageCount) throw IOException("Invalid PDF page index")
            pdf.openPage(pageIndex).use { page ->
                packMatchBounds(page.width.toFloat(), page.height.toFloat(), terms) { term ->
                    page.searchText(term).flatMap { it.bounds }
                }
            }
        }

    @RequiresExtension(extension = Build.VERSION_CODES.S, version = 13)
    private fun extendedMatchBounds(descriptor: ParcelFileDescriptor, pageIndex: Int, terms: List<String>): Message {
        val pdf = openRenderer(descriptor, ::PdfRendererPreV)
        return try {
            if (pageIndex >= pdf.pageCount) throw IOException("Invalid PDF page index")
            val page = pdf.openPage(pageIndex)
            try {
                packMatchBounds(page.width.toFloat(), page.height.toFloat(), terms) { term ->
                    page.searchText(term).flatMap { it.bounds }
                }
            } finally {
                page.close()
            }
        } finally {
            pdf.close()
        }
    }

    private fun packMatchBounds(
        pageWidth: Float,
        pageHeight: Float,
        terms: List<String>,
        search: (String) -> List<android.graphics.RectF>,
    ): Message {
        if (pageWidth <= 0f || pageHeight <= 0f) {
            return Message.obtain(null, OK).apply {
                data = Bundle().apply { putFloatArray(BOUNDS, FloatArray(0)) }
            }
        }
        val rects = ArrayList<NormalizedPdfRect>()
        for (term in terms) {
            val found = try {
                search(term)
            } catch (_: RuntimeException) {
                continue
            }
            for (raw in found) {
                if (rects.size >= PDF_MAX_HIGHLIGHT_RECTS) break
                val l = (raw.left / pageWidth).coerceIn(0f, 1f)
                val t = (raw.top / pageHeight).coerceIn(0f, 1f)
                val r = (raw.right / pageWidth).coerceIn(0f, 1f)
                val b = (raw.bottom / pageHeight).coerceIn(0f, 1f)
                if (!l.isFinite() || !t.isFinite() || !r.isFinite() || !b.isFinite()) continue
                if (r <= l || b <= t) continue
                val duplicate = rects.any {
                    abs(it.left - l) < 0.002f && abs(it.top - t) < 0.002f &&
                        abs(it.right - r) < 0.002f && abs(it.bottom - b) < 0.002f
                }
                if (!duplicate) rects.add(NormalizedPdfRect(l, t, r, b))
            }
            if (rects.size >= PDF_MAX_HIGHLIGHT_RECTS) break
        }
        val packed = FloatArray(rects.size * 4)
        rects.forEachIndexed { index, rect ->
            val base = index * 4
            packed[base] = rect.left
            packed[base + 1] = rect.top
            packed[base + 2] = rect.right
            packed[base + 3] = rect.bottom
        }
        return Message.obtain(null, OK).apply {
            data = Bundle().apply { putFloatArray(BOUNDS, packed) }
        }
    }

    private fun outline(descriptor: ParcelFileDescriptor): Message {
        val items = ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { stream ->
            val channel = stream.channel
            val source = object : PdfByteSource {
                override val length: Long get() = channel.size()
                override fun read(offset: Long, dest: ByteArray, destOffset: Int, len: Int): Int {
                    val buf = ByteBuffer.wrap(dest, destOffset, len)
                    return channel.read(buf, offset).coerceAtLeast(0)
                }
            }
            PdfOutlineParser.parse(source).take(PDF_MAX_OUTLINE_ITEMS)
        }
        return Message.obtain(null, OK).apply {
            data = Bundle().apply {
                putStringArrayList(OUTLINE_TITLES, ArrayList(items.map { it.title }))
                putIntegerArrayList(OUTLINE_PAGES, ArrayList(items.map { it.page }))
                putIntegerArrayList(OUTLINE_LEVELS, ArrayList(items.map { it.level }))
            }
        }
    }

    override fun onBind(intent: Intent): IBinder = messenger.binder

    override fun onDestroy() {
        worker.quitSafely()
        super.onDestroy()
    }
}

private inline fun <T> openRenderer(descriptor: ParcelFileDescriptor, open: (ParcelFileDescriptor) -> T): T =
    try { open(descriptor) } catch (error: Exception) { descriptor.close(); throw error }

internal suspend fun renderPdfPage(context: Context, file: File, index: Int, target: Int): RenderedPdfPage =
    requestPdf(context, file, RENDER, index, target) { message ->
        val bitmap = message.data.getParcelable(BITMAP, Bitmap::class.java)
        if (bitmap == null || message.arg1 <= 0) throw IOException("Invalid PDF bitmap")
        RenderedPdfPage(message.arg1, bitmap)
    }

internal suspend fun searchPdfBatch(context: Context, file: File, start: Int, count: Int, query: String): PdfSearchBatch =
    requestPdf(context, file, SEARCH, start, count, query) { message ->
        val snippets = message.data.getStringArrayList(SNIPPETS)?.takeIf { it.size == count }
            ?: throw IOException("Invalid PDF search response")
        val counts = message.data.getIntArray(MATCH_COUNTS)
        val termsList = message.data.getStringArrayList(MATCH_TERMS)
        val hits = snippets.mapIndexedNotNull { offset, snippet ->
            snippet.takeIf { it.isNotEmpty() }?.let {
                val matchCount = counts?.getOrNull(offset)?.coerceAtLeast(1) ?: 1
                val terms = termsList?.getOrNull(offset)
                    ?.split('\n')
                    ?.filter { t -> t.isNotEmpty() }
                    .orEmpty()
                PdfSearchHit(start + offset, it, matchCount, terms)
            }
        }
        PdfSearchBatch(hits, message.data.getBoolean(HAS_TEXT), message.data.getBoolean(PARTIAL))
    }

internal suspend fun pdfSearchBounds(
    context: Context,
    file: File,
    pageIndex: Int,
    terms: List<String>,
): List<NormalizedPdfRect> {
    val clean = terms.mapNotNull { it.trim().takeIf { t -> t.isNotEmpty() } }.distinct().take(PDF_MAX_SEARCH_TERMS)
    if (clean.isEmpty()) return emptyList()
    return requestPdf(
        context = context,
        file = file,
        operation = MATCH_BOUNDS,
        arg1 = pageIndex,
        arg2 = 0,
        extras = Bundle().apply { putStringArrayList(TERMS, ArrayList(clean)) },
    ) { message ->
        val packed = message.data.getFloatArray(BOUNDS) ?: return@requestPdf emptyList()
        val count = packed.size / 4
        (0 until count).map { i ->
            val base = i * 4
            NormalizedPdfRect(packed[base], packed[base + 1], packed[base + 2], packed[base + 3])
        }
    }
}

/** Only lengths travel back over Binder; the full text stays in anonymous memory. */
internal suspend fun extractPdfTextBatch(
    context: Context, file: File, start: Int, count: Int, remaining: Int,
): List<String>? {
    try {
        SharedMemory.create("readly-pdf-text", 2 * (remaining + 1)).use { memory ->
            val lengths = requestPdf(
                context, file, EXTRACT_TEXT, start, count,
                extras = Bundle().apply { putParcelable(TEXT_MEMORY, memory) },
            ) { message ->
                if (message.data.getBoolean(PARTIAL)) null
                else message.data.getIntArray(TEXT_LENGTHS) ?: throw IOException("Missing PDF page lengths")
            } ?: return null
            if (lengths.size != count || lengths.any { it < 0 } || lengths.sumOf { it.toLong() } > remaining) {
                throw IOException("Invalid PDF page lengths")
            }
            if (lengths.all { it == 0 }) return List(count) { "" }
            val mapped = memory.mapReadOnly()
            try {
                val buffer = mapped.asCharBuffer()
                return lengths.map { length -> String(CharArray(length).also { buffer.get(it) }) }
            } finally {
                SharedMemory.unmap(mapped)
            }
        }
    } catch (error: ErrnoException) {
        throw IOException("Cannot read PDF text buffer", error)
    }
}

internal suspend fun readPdfOutline(context: Context, file: File): List<PdfOutlineItem> =
    requestPdf(context, file, OUTLINE, 0, 0) { message ->
        val titles = message.data.getStringArrayList(OUTLINE_TITLES) ?: return@requestPdf emptyList()
        val pages = message.data.getIntegerArrayList(OUTLINE_PAGES) ?: return@requestPdf emptyList()
        val levels = message.data.getIntegerArrayList(OUTLINE_LEVELS) ?: return@requestPdf emptyList()
        val count = minOf(titles.size, pages.size, levels.size, PDF_MAX_OUTLINE_ITEMS)
        (0 until count).map { PdfOutlineItem(titles[it], pages[it], levels[it]) }
    }

private fun failedMessage(error: Exception): Message = Message.obtain(null, FAILED).apply {
    data = Bundle().apply { putString(ERROR, "${error.javaClass.simpleName}: ${error.message.orEmpty()}".take(160)) }
}

private class PdfRendererUnavailableException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Reuses a single bound isolated [PdfRenderService] connection across sequential requests (e.g.
 * search batches, page renders, thumbnails, highlights) and releases it after an idle timeout.
 * This avoids Zygote cold-start overhead and rapid unbind/rebind races on isolated processes.
 */
private object PdfRenderClient {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var appContextRef: WeakReference<Context>? = null
    private var activeSession: Session? = null
    private var inFlight = 0
    private val idleUnbind = Runnable { unbindIfIdle() }

    class Session : ServiceConnection {
        val messenger = CompletableDeferred<Messenger>()
        private val pending = LinkedHashSet<CompletableDeferred<*>>()
        private var dead = false

        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val remote = Messenger(binder)
            synchronized(lock) {
                if (dead) return
            }
            messenger.complete(remote)
        }

        override fun onServiceDisconnected(name: ComponentName) = invalidate("disconnected")
        override fun onBindingDied(name: ComponentName) = invalidate("binding died")
        override fun onNullBinding(name: ComponentName) = invalidate("null binding")

        fun register(response: CompletableDeferred<*>): Boolean = synchronized(lock) {
            if (dead) return false
            pending.add(response)
            true
        }

        fun unregister(response: CompletableDeferred<*>) = synchronized(lock) {
            pending.remove(response)
        }

        fun isDead(): Boolean = synchronized(lock) { dead }

        fun invalidate(reason: String) {
            val toFail: List<CompletableDeferred<*>>
            var shouldUnbind = false
            val app: Context?
            synchronized(lock) {
                if (dead) return
                dead = true
                app = appContextRef?.get()
                if (activeSession === this) {
                    activeSession = null
                    shouldUnbind = true
                }
                toFail = pending.toList()
                pending.clear()
            }
            val error = PdfRendererUnavailableException("PDF renderer $reason")
            messenger.completeExceptionally(error)
            toFail.forEach { it.completeExceptionally(error) }
            if (shouldUnbind && app != null) {
                Log.w(TAG, "Invalidating PDF renderer session: $reason")
                mainHandler.post { safeUnbind(app, this) }
            }
        }
    }

    fun acquire(context: Context): Session {
        val app = context.applicationContext
        synchronized(lock) {
            appContextRef = WeakReference(app)
            inFlight++
            mainHandler.removeCallbacks(idleUnbind)
            activeSession?.takeIf { !it.isDead() }?.let { return it }
            val session = Session()
            val bound = try {
                app.bindService(Intent(app, PdfRenderService::class.java), session, Context.BIND_AUTO_CREATE)
            } catch (error: RuntimeException) {
                inFlight--
                scheduleUnbindIfIdleLocked()
                throw IOException("Cannot bind PDF renderer", error)
            }
            if (!bound) {
                inFlight--
                scheduleUnbindIfIdleLocked()
                throw IOException("Cannot bind PDF renderer")
            }
            activeSession = session
            return session
        }
    }

    fun release() {
        synchronized(lock) {
            if (inFlight > 0) inFlight--
            scheduleUnbindIfIdleLocked()
        }
    }

    private fun scheduleUnbindIfIdleLocked() {
        if (inFlight == 0 && activeSession != null) {
            mainHandler.removeCallbacks(idleUnbind)
            mainHandler.postDelayed(idleUnbind, IDLE_UNBIND_MS)
        }
    }

    private fun unbindIfIdle() {
        val session: Session
        val context: Context?
        synchronized(lock) {
            if (inFlight > 0) return
            session = activeSession ?: return
            context = appContextRef?.get()
            activeSession = null
        }
        session.invalidate("idle")
        if (context != null) safeUnbind(context, session)
    }

    private fun safeUnbind(context: Context, session: ServiceConnection) {
        try {
            context.unbindService(session)
        } catch (_: IllegalArgumentException) {
            // Already unbound.
        }
    }
}

private suspend fun <T> requestPdf(
    context: Context, file: File, operation: Int, arg1: Int, arg2: Int, query: String? = null,
    extras: Bundle? = null,
    decode: (Message) -> T,
): T {
    var lastError: PdfRendererUnavailableException? = null
    repeat(2) { attempt ->
        try {
            return executePdfRequest(context, file, operation, arg1, arg2, query, extras, decode)
        } catch (error: PdfRendererUnavailableException) {
            lastError = error
            if (attempt == 0) {
                Log.w(TAG, "Retrying PDF op $operation after renderer drop: ${error.message}")
                delay(RETRY_DELAY_MS)
            }
        }
    }
    throw lastError ?: IOException("PDF renderer is unavailable")
}

private suspend fun <T> executePdfRequest(
    context: Context, file: File, operation: Int, arg1: Int, arg2: Int, query: String?,
    extras: Bundle?,
    decode: (Message) -> T,
): T {
    val session = PdfRenderClient.acquire(context)
    val response = CompletableDeferred<T>()
    val replyTo = Messenger(Handler(Looper.getMainLooper()) { message ->
        when (message.what) {
            OK -> try {
                if (!response.isCompleted) response.complete(decode(message))
            } catch (error: Exception) {
                response.completeExceptionally(IOException("Invalid PDF response", error))
            }
            LOCKED -> response.completeExceptionally(PdfLockedException())
            else -> {
                val reason = message.data?.getString(ERROR)
                Log.w(TAG, "PDF op $operation failed in service: ${reason ?: "unknown"}")
                response.completeExceptionally(IOException(reason ?: "PDF operation failed"))
            }
        }
        true
    })
    try {
        val remote = withTimeoutOrNull(CONNECT_TIMEOUT_MS) { session.messenger.await() }
            ?: run {
                session.invalidate("connect timed out")
                throw PdfRendererUnavailableException("PDF renderer connect timed out")
            }
        if (!session.register(response)) {
            throw PdfRendererUnavailableException("PDF renderer session closed")
        }
        try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                remote.send(Message.obtain(null, operation, arg1, arg2).apply {
                    this.replyTo = replyTo
                    data = Bundle().apply {
                        putParcelable(FILE, descriptor)
                        if (query != null) putString(QUERY, query)
                        if (extras != null) putAll(extras)
                    }
                })
            }
        } catch (error: RemoteException) {
            session.invalidate("remote send failed")
            throw PdfRendererUnavailableException("Could not send PDF to renderer", error)
        } catch (error: Exception) {
            throw IOException("Could not send PDF to renderer", error)
        }
        return withTimeoutOrNull(REQUEST_TIMEOUT_MS) { response.await() }
            ?: throw IOException("PDF operation timed out")
    } finally {
        session.unregister(response)
        response.cancel()
        PdfRenderClient.release()
    }
}
