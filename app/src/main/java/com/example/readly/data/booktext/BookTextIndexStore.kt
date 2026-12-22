package com.example.readly.data.booktext

import android.content.Context
import android.util.AtomicFile
import com.example.readly.data.library.bookDataLock
import com.example.readly.data.library.bookTextIndexFile
import com.example.readly.data.library.writeChatFile
import com.example.readly.domain.bookchat.IndexedTextBlock
import com.example.readly.domain.bookchat.PassageIndex
import org.json.JSONArray
import org.json.JSONObject
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.content.Content
import org.readium.r2.shared.publication.services.content.content
import java.security.MessageDigest

internal data class IndexedBlock(
    val resource: Int,
    val block: Int,
    val selector: String,
    val href: String,
    val text: String,
    val locator: Locator?,
)

/** Готовая ревизия локального текстового индекса книги. Неизменяема после публикации. */
internal class BookTextIndex(
    val bookId: String,
    override val revision: String,
    val blocks: List<IndexedBlock>,
) : PassageIndex {
    private val byPosition = blocks.associateBy { it.resource to it.block }
    private val bySelector = blocks.filter { it.selector.isNotBlank() }
        .associateBy { it.resource to it.selector }

    override fun block(resource: Int, block: Int): String? = byPosition[resource to block]?.text

    override fun blocks(): Sequence<IndexedTextBlock> =
        blocks.asSequence().map { IndexedTextBlock(it.resource, it.block, it.text) }

    fun indexedBlock(resource: Int, block: Int): IndexedBlock? = byPosition[resource to block]

    fun indexedBlockBySelector(resource: Int, selector: String): IndexedBlock? = bySelector[resource to selector]

    fun toJson(): JSONObject = JSONObject().apply {
        put("version", VERSION)
        put("bookId", bookId)
        put("revision", revision)
        put("blocks", JSONArray().apply {
            blocks.forEach { block ->
                put(JSONObject().apply {
                    put("resource", block.resource)
                    put("block", block.block)
                    put("selector", block.selector)
                    put("href", block.href)
                    put("text", block.text)
                    block.locator?.let { put("locator", it.toJSON()) }
                })
            }
        })
    }

    companion object {
        const val VERSION = 1

        fun fromJson(json: JSONObject): BookTextIndex? {
            if (json.optInt("version") != VERSION) return null
            val bookId = json.optString("bookId")
            val revision = json.optString("revision")
            val array = json.optJSONArray("blocks") ?: return null
            if (bookId.isEmpty() || revision.isEmpty()) return null
            val blocks = ArrayList<IndexedBlock>(array.length())
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: return null
                val text = item.optString("text")
                if (text.isBlank()) return null
                blocks.add(
                    IndexedBlock(
                        resource = item.optInt("resource", -1),
                        block = item.optInt("block", -1),
                        selector = item.optString("selector"),
                        href = item.optString("href"),
                        text = text,
                        locator = item.optJSONObject("locator")?.let { Locator.fromJSON(it) },
                    ),
                )
            }
            if (blocks.isEmpty()) return null
            return BookTextIndex(bookId, revision, blocks)
        }

        fun revisionOf(blocks: List<IndexedBlock>): String {
            val digest = MessageDigest.getInstance("SHA-256")
            blocks.forEach { block ->
                digest.update("${block.resource}:${block.block}:${block.selector}:".toByteArray())
                digest.update(block.text.toByteArray(Charsets.UTF_8))
                digest.update(0)
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}

internal class BookTextIndexStore(context: Context, private val bookId: String) {
    private val app = context.applicationContext
    private val file = bookTextIndexFile(app, bookId)
    private val catalogue = app.getSharedPreferences("readly", Context.MODE_PRIVATE)

    fun load(): BookTextIndex? {
        val bytes = try {
            AtomicFile(file).readFully()
        } catch (_: java.io.FileNotFoundException) {
            return null
        } catch (_: Exception) {
            return null
        }
        return try {
            BookTextIndex.fromJson(JSONObject(bytes.decodeToString()))
                ?.takeIf { it.bookId == bookId }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Строит готовую ревизию индекса из EPUB и публикует её атомарно.
     * Обычное чтение не зависит от этой операции; при удалении книги запись отменяется.
     */
    suspend fun build(publication: Publication): BookTextIndex? {
        val order = publication.readingOrder
        val indexByHref = HashMap<String, Int>()
        order.forEachIndexed { index, link ->
            val href = link.href.toString().substringBefore('#')
            indexByHref.putIfAbsent(href, index)
        }
        val blocks = ArrayList<IndexedBlock>()
        val counters = HashMap<Int, Int>()
        val iterator = publication.content()?.iterator() ?: return null
        while (true) {
            val element = iterator.nextOrNull() ?: break
            if (element !is Content.TextElement) continue
            val text = element.text
            if (text.isBlank()) continue
            val locator = element.locator
            val href = locator.href.toString()
            val resource = indexByHref[href.substringBefore('#')] ?: continue
            val block = counters.getOrDefault(resource, 0)
            counters[resource] = block + 1
            val selector = (locator.locations["cssSelector"] as? String).orEmpty()
            blocks.add(IndexedBlock(resource, block, selector, href, text, locator))
        }
        if (blocks.isEmpty()) return null
        val index = BookTextIndex(bookId, BookTextIndex.revisionOf(blocks), blocks)
        synchronized(bookDataLock) {
            if (!catalogue.contains("book:$bookId")) return null
            writeChatFile(file, index.toJson().toString().toByteArray()) { catalogue.contains("book:$bookId") }
        }
        return index.takeIf { catalogue.contains("book:$bookId") }
    }

    suspend fun loadOrBuild(publication: Publication): BookTextIndex? = load() ?: build(publication)
}
