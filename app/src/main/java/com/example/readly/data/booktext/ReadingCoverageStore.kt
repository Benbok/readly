package com.example.readly.data.booktext

import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
import com.example.readly.data.library.bookDataLock
import com.example.readly.data.library.readingCoverageFile
import com.example.readly.data.library.writeChatFile
import com.example.readly.domain.bookchat.ReadingCoverage
import com.example.readly.domain.bookchat.TextPosition
import com.example.readly.domain.bookchat.TextRange
import org.json.JSONArray
import org.json.JSONObject

/** Долговечное подтверждённое покрытие просмотра: не перестраивается вместе с поисковым индексом. */
internal class ReadingCoverageStore(context: Context, private val bookId: String) {
    private val app = context.applicationContext
    private val file = readingCoverageFile(app, bookId)
    private val catalogue = app.getSharedPreferences("readly", Context.MODE_PRIVATE)
    private val lock = Any()
    private var loaded = false
    private var revision: String? = null
    private var coverage: ReadingCoverage = ReadingCoverage.Empty
    private var dirty = false
    private var lastPersist = 0L

    fun load(): Pair<String, ReadingCoverage>? = synchronized(lock) {
        ensureLoaded()
        revision?.let { it to coverage }
    }

    /**
     * Обновляет покрытие. [immediate] = false допускает отложенную запись для частых обновлений
     * (пословный режим); накопленное сбрасывается через [flush].
     */
    fun update(revision: String, immediate: Boolean = true, transform: (ReadingCoverage) -> ReadingCoverage): ReadingCoverage =
        synchronized(lock) {
            ensureLoaded()
            if (this.revision != revision) {
                this.revision = revision
                coverage = ReadingCoverage.Empty
                dirty = true
            }
            val next = transform(coverage)
            if (next != coverage) {
                coverage = next
                dirty = true
            }
            if (dirty && (immediate || SystemClock.elapsedRealtime() - lastPersist >= PERSIST_INTERVAL_MS)) {
                persist()
            }
            coverage
        }

    fun flush() {
        synchronized(lock) {
            if (dirty && revision != null) persist()
        }
    }

    fun update(revision: String, next: ReadingCoverage) {
        update(revision) { existing -> existing.addAll(next.ranges) }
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
            val savedRevision = json.optString("revision")
            if (savedRevision.isEmpty()) return
            val ranges = json.optJSONArray("ranges") ?: return
            val list = ArrayList<TextRange>(ranges.length())
            for (index in 0 until ranges.length()) {
                val row = ranges.optJSONArray(index) ?: continue
                if (row.length() != 4) continue
                val range = TextRange.block(row.getInt(0), row.getInt(1), row.getInt(2), row.getInt(3)) ?: continue
                list.add(range)
            }
            revision = savedRevision
            coverage = ReadingCoverage.of(list)
        } catch (_: Exception) {
            revision = null
            coverage = ReadingCoverage.Empty
        }
    }

    private fun persist() {
        val rev = revision ?: return
        dirty = false
        lastPersist = SystemClock.elapsedRealtime()
        val payload = JSONObject().apply {
            put("version", VERSION)
            put("revision", rev)
            put("ranges", JSONArray().apply {
                coverage.ranges.forEach { range ->
                    put(JSONArray().put(range.resource).put(range.block).put(range.start.offset).put(range.end.offset))
                }
            })
        }
        synchronized(bookDataLock) {
            if (!catalogue.contains("book:$bookId")) return
            writeChatFile(file, payload.toString().toByteArray()) { catalogue.contains("book:$bookId") }
        }
    }

    companion object {
        const val VERSION = 1
        private const val PERSIST_INTERVAL_MS = 1_500L

        fun rangeJson(range: TextRange): JSONArray = JSONArray()
            .put(range.resource).put(range.block).put(range.start.offset).put(range.end.offset)

        fun rangeFromJson(row: JSONArray): TextRange? =
            if (row.length() == 4) TextRange.block(row.getInt(0), row.getInt(1), row.getInt(2), row.getInt(3)) else null

        fun positionJson(position: TextPosition): JSONObject = JSONObject()
            .put("resource", position.resource).put("block", position.block).put("offset", position.offset)

        fun positionFromJson(json: JSONObject): TextPosition =
            TextPosition(json.getInt("resource"), json.getInt("block"), json.optInt("offset", 0))
    }
}
