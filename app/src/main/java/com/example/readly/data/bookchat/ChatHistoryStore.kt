package com.example.readly.data.bookchat

import android.content.Context
import android.util.AtomicFile
import com.example.readly.data.booktext.BookTextIndex
import com.example.readly.data.booktext.IndexedBlock
import com.example.readly.data.booktext.ReadingCoverageStore
import com.example.readly.data.library.bookChatFile
import com.example.readly.data.library.bookChatHistoryFile
import com.example.readly.data.library.bookDataLock
import com.example.readly.data.library.writeChatFile
import com.example.readly.domain.bookchat.ReadingCoverage
import com.example.readly.domain.bookchat.ReadingScope
import com.example.readly.domain.bookchat.ScopePolicy
import com.example.readly.domain.bookchat.TextPosition
import com.example.readly.domain.bookchat.TextRange
import com.example.readly.domain.bookchat.normalizeText
import org.json.JSONArray
import org.json.JSONObject
import org.readium.r2.shared.publication.Locator

internal data class StoredCitation(
    val fragmentId: String,
    val range: TextRange,
    val text: String,
    val locator: Locator,
)

/** Сохранённый обмен: граница запроса, вопрос, ответ модели и проверенные источники с привязками. */
internal data class StoredExchange(
    val through: TextPosition,
    val question: String,
    val answer: String? = null,
    val sources: List<StoredCitation>,
)

internal data class LegacyMigration(
    val coverage: ReadingCoverage,
    val exchanges: List<StoredExchange>,
)

/** Локальная история обменов. Не вызывает модель и не отправляет ничего наружу. */
internal class ChatHistoryStore(context: Context, private val bookId: String) {
    private val app = context.applicationContext
    private val file = bookChatHistoryFile(app, bookId)
    private val catalogue = app.getSharedPreferences("readly", Context.MODE_PRIVATE)
    private val lock = Any()
    private var loaded = false
    private var parsed: Loaded? = null
    private var revision: String? = null
    private var exchanges: List<StoredExchange> = emptyList()

    data class Loaded(val revision: String, val exchanges: List<StoredExchange>, val migratedFromV1: Boolean)

    fun read(): Loaded? = synchronized(lock) {
        ensureLoaded()
        parsed?.copy(exchanges = exchanges)
    }

    fun initialize(revision: String, exchanges: List<StoredExchange>, migratedFromV1: Boolean) = synchronized(lock) {
        this.revision = revision
        this.exchanges = exchanges
        parsed = Loaded(revision, emptyList(), migratedFromV1)
        persist()
    }

    /** Сбрасывает историю, привязанную к другой ревизии текста. */
    fun reset(revision: String) = synchronized(lock) {
        this.revision = revision
        exchanges = emptyList()
        parsed = Loaded(revision, emptyList(), false)
        persist()
    }

    fun append(revision: String, exchange: StoredExchange) = synchronized(lock) {
        if (this.revision != revision) reset(revision)
        exchanges = (exchanges + exchange).takeLast(MAX_EXCHANGES)
        persist()
    }

    fun visible(scope: ReadingScope): List<StoredExchange> = synchronized(lock) {
        if (this.revision != scope.revision) return emptyList()
        exchanges.filter { ScopePolicy.exchangeVisible(scope, it.through, it.sources.map(StoredCitation::range)) }
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val bytes = try {
            AtomicFile(file).readFully()
        } catch (_: Exception) {
            return
        }
        try {
            val json = JSONObject(bytes.decodeToString())
            if (json.optInt("version") != VERSION) return
            val rev = json.optString("revision")
            if (rev.isEmpty()) return
            val list = json.optJSONArray("exchanges") ?: JSONArray()
            val rows = ArrayList<StoredExchange>(list.length())
            for (index in 0 until list.length()) rows.add(parseExchange(list.getJSONObject(index)))
            revision = rev
            exchanges = rows
            parsed = Loaded(rev, emptyList(), json.optBoolean("migratedFromV1", false))
        } catch (_: Exception) {
            parsed = null
            revision = null
            exchanges = emptyList()
        }
    }

    private fun persist() {
        val rev = revision ?: return
        val payload = JSONObject().apply {
            put("version", VERSION)
            put("revision", rev)
            put("migratedFromV1", parsed?.migratedFromV1 == true)
            put("exchanges", JSONArray().apply {
                exchanges.forEach { exchange ->
                    put(JSONObject().apply {
                        put("through", ReadingCoverageStore.positionJson(exchange.through))
                        put("question", exchange.question)
                        exchange.answer?.let { put("answer", it) }
                        put("sources", JSONArray().apply {
                            exchange.sources.forEach { source ->
                                put(JSONObject().apply {
                                    put("fragmentId", source.fragmentId)
                                    put("range", ReadingCoverageStore.rangeJson(source.range))
                                    put("text", source.text)
                                    put("locator", source.locator.toJSON())
                                })
                            }
                        })
                    })
                }
            })
        }
        synchronized(bookDataLock) {
            if (!catalogue.contains("book:$bookId")) return
            writeChatFile(file, payload.toString().toByteArray()) { catalogue.contains("book:$bookId") }
        }
    }

    private fun parseExchange(json: JSONObject): StoredExchange {
        val sourcesJson = json.getJSONArray("sources")
        val sources = ArrayList<StoredCitation>(sourcesJson.length())
        for (index in 0 until sourcesJson.length()) {
            val item = sourcesJson.getJSONObject(index)
            val range = requireNotNull(ReadingCoverageStore.rangeFromJson(item.getJSONArray("range")))
            val locator = requireNotNull(Locator.fromJSON(item.getJSONObject("locator")))
            sources.add(StoredCitation(item.optString("fragmentId"), range, item.getString("text"), locator))
        }
        return StoredExchange(
            through = ReadingCoverageStore.positionFromJson(json.getJSONObject("through")),
            question = json.getString("question"),
            answer = json.optString("answer").takeIf { it.isNotBlank() },
            sources = sources,
        )
    }

    companion object {
        const val VERSION = 2
        private const val MAX_EXCHANGES = 50

        /**
         * Переносит старый JSON прототипа только при однозначном совпадении текста с индексом.
         * Повторяемый: старый файл не изменяется до успешной записи новой истории.
         */
        fun migrateLegacy(index: BookTextIndex, legacy: JSONObject): LegacyMigration {
            fun resolve(resource: Int, block: Int, text: String): IndexedBlock? {
                val target = normalizeText(text).text
                if (target.isBlank()) return null
                val candidates = index.blocks.filter {
                    it.resource == resource && normalizeText(it.text).text == target
                }
                return candidates.singleOrNull()
            }
            fun fullRange(block: IndexedBlock) = TextRange(
                TextPosition(block.resource, block.block, 0),
                TextPosition(block.resource, block.block, block.text.length),
            )
            val coverage = ArrayList<TextRange>()
            val visible = legacy.optJSONArray("visible") ?: JSONArray()
            for (i in 0 until visible.length()) {
                val row = visible.optJSONObject(i) ?: continue
                val block = resolve(row.optInt("resource", -1), row.optInt("block", -1), row.optString("text")) ?: continue
                coverage.add(fullRange(block))
            }
            val exchanges = ArrayList<StoredExchange>()
            val history = legacy.optJSONArray("history") ?: JSONArray()
            for (i in 0 until history.length()) {
                val row = history.optJSONObject(i) ?: continue
                val question = row.optString("question")
                if (question.isBlank()) continue
                val sourcesJson = row.optJSONArray("sources") ?: continue
                val sources = ArrayList<StoredCitation>(sourcesJson.length())
                var valid = sourcesJson.length() > 0
                for (j in 0 until sourcesJson.length()) {
                    val source = sourcesJson.optJSONObject(j) ?: run { valid = false; continue }
                    val block = resolve(source.optInt("resource", -1), source.optInt("block", -1), source.optString("text"))
                    val locator = block?.locator
                    if (block == null || locator == null) { valid = false; continue }
                    val range = fullRange(block)
                    coverage.add(range)
                    sources.add(StoredCitation("legacy-$j", range, block.text, locator))
                }
                if (!valid || sources.isEmpty()) continue
                exchanges.add(StoredExchange(sources.maxOf { it.range.end }, question, answer = null, sources = sources))
            }
            return LegacyMigration(ReadingCoverage.of(coverage), exchanges)
        }

        fun readLegacy(context: Context, bookId: String): JSONObject? = try {
            JSONObject(AtomicFile(bookChatFile(context, bookId)).readFully().decodeToString())
        } catch (_: Exception) {
            null
        }
    }
}
