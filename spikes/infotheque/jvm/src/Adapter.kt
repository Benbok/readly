package com.example.readly.spike

import com.example.readly.data.ai.BookQuoteResult
import com.example.readly.data.ai.DeepSeekClient
import com.example.readly.domain.bookchat.AnswerMode
import com.example.readly.domain.bookchat.AskBook
import com.example.readly.domain.bookchat.CitationVerifier
import com.example.readly.domain.bookchat.IndexedTextBlock
import com.example.readly.domain.bookchat.PassageFragment
import com.example.readly.domain.bookchat.PassageIndex
import com.example.readly.domain.bookchat.PreparedFragment
import com.example.readly.domain.bookchat.PreparedQuestion
import com.example.readly.domain.bookchat.QuoteSelection
import com.example.readly.domain.bookchat.QuoteSelector
import com.example.readly.domain.bookchat.RawCitation
import com.example.readly.domain.bookchat.ReadingCoverage
import com.example.readly.domain.bookchat.ReadingScope
import com.example.readly.domain.bookchat.ScopePolicy
import com.example.readly.domain.bookchat.TextPosition
import com.example.readly.domain.bookchat.TextRange
import com.example.readly.domain.bookchat.VerifyResult
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.system.exitProcess

/*
 * Offline JVM bridge for the Readly Infotheque spike.
 *
 * It compiles the production domain sources and DeepSeekClient.kt unchanged, maps each input
 * chapter to one PassageIndex block (resource 0, block = chapter - 1), and drives:
 *   - AskBook.prepareSelectionQuestion
 *   - DeepSeekClient.ask(..., AnswerMode.Selection) through a stub HttpURLConnection
 *   - CitationVerifier.verify for probes
 *   - ScopePolicy.exchangeVisible for visibility checks
 *
 * No socket, key, or transport is used.
 */

private const val BOOK_ID = "infotheque-offline"
private const val REVISION = "rev-1"
private const val OFFLINE_KEY = "offline-no-key"
private const val MAX_PAYLOAD_BYTES = 5 * 1024 * 1024
private val NOT_ENOUGH_ENVELOPE = completionEnvelope(JSONObject().put("status", "not_enough").toString())

private class ChaptersIndex(
    private val chapters: List<String>,
) : PassageIndex {
    override val revision: String = REVISION

    override fun block(resource: Int, block: Int): String? =
        if (resource == 0) chapters.getOrNull(block) else null

    override fun blocks(): Sequence<IndexedTextBlock> = sequence {
        chapters.forEachIndexed { index, text ->
            yield(IndexedTextBlock(0, index, text))
        }
    }
}

private object OfflineSelector : QuoteSelector {
    override suspend fun answer(question: String, fragments: List<PassageFragment>): QuoteSelection =
        QuoteSelection.NotEnough
}

/** In-memory HttpURLConnection: records the exact request body and returns a canned response. */
private class StubConnection(
    private val responseBody: ByteArray,
    private val statusCode: Int = 200,
) : HttpURLConnection(URL("https://api.deepseek.com/chat/completions")) {
    val requestBody = ByteArrayOutputStream()
    var closed = false

    override fun connect() = Unit

    override fun disconnect() {
        closed = true
    }

    override fun usingProxy(): Boolean = false

    override fun getOutputStream(): OutputStream = requestBody

    override fun getInputStream(): java.io.InputStream = ByteArrayInputStream(responseBody)

    override fun getResponseCode(): Int = statusCode
}

private data class ClientRun(
    val result: BookQuoteResult,
    val requestBody: String,
    val bytes: Int,
    val url: String?,
    val closed: Boolean,
)

private data class CaseOutput(
    val json: JSONObject,
    val scope: JSONObject,
    val oversize: JSONObject,
    val payloadCheck: JSONObject,
    val probes: JSONArray,
    val parse: JSONArray?,
    val error: String?,
)

private fun completionEnvelope(content: String, finishReason: String = "stop"): String {
    val message = JSONObject().put("content", content)
    val choice = JSONObject().put("finish_reason", finishReason).put("message", message)
    return JSONObject().put("choices", JSONArray().put(choice)).toString()
}

private fun runClient(question: String, fragmentTexts: List<String>, responseBody: String): ClientRun {
    val connection = StubConnection(responseBody.toByteArray(Charsets.UTF_8))
    var seenUrl: String? = null
    val client = DeepSeekClient { url ->
        seenUrl = url.toString()
        connection
    }
    val result = client.ask(OFFLINE_KEY, question, fragmentTexts, AnswerMode.Selection)
    return ClientRun(
        result = result,
        requestBody = String(connection.requestBody.toByteArray(), Charsets.UTF_8),
        bytes = connection.requestBody.size(),
        url = seenUrl,
        closed = connection.closed,
    )
}

private fun rangeJson(range: TextRange?): Any =
    if (range == null) {
        JSONObject.NULL
    } else {
        JSONObject()
            .put("chapter", range.block + 1)
            .put("start", range.start.offset)
            .put("end", range.end.offset)
    }

private fun rangesJson(verified: VerifyResult): Any = when (verified) {
    VerifyResult.Invalid -> JSONObject.NULL
    is VerifyResult.Verified -> {
        val array = JSONArray()
        for (citation in verified.citations) {
            array.put(
                JSONObject()
                    .put("chapter", citation.range.block + 1)
                    .put("start", citation.range.start.offset)
                    .put("end", citation.range.end.offset),
            )
        }
        array
    }
}

private fun intSet(array: JSONArray?): Set<Int> {
    val result = HashSet<Int>()
    if (array == null) return result
    for (i in 0 until array.length()) {
        val number = array.opt(i) as? Number ?: continue
        result.add(number.toInt())
    }
    return result
}

private data class SelectionScan(val count: Int, val first: Int)

private fun scanSelection(text: String, selection: String): SelectionScan {
    if (selection.isEmpty()) return SelectionScan(0, -1)
    var first = -1
    var count = 0
    var index = text.indexOf(selection)
    while (index >= 0) {
        if (first < 0) first = index
        count++
        index = text.indexOf(selection, index + 1)
    }
    return SelectionScan(count, first)
}

private fun chapterRange(chapter1: Int, start: Int, end: Int): TextRange? =
    TextRange.block(0, chapter1 - 1, start, end)

private fun fullChapterRange(chapterIndex: Int, text: String): TextRange? =
    if (text.isEmpty()) null else TextRange.block(0, chapterIndex, 0, text.length)

private fun fragmentJson(fragment: PreparedFragment): JSONObject =
    JSONObject()
        .put("id", fragment.id)
        .put("text", fragment.text)
        .put("chapter", fragment.range.block + 1)
        .put("start", fragment.range.start.offset)
        .put("end", fragment.range.end.offset)

private fun probeResults(
    probes: JSONArray?,
    prepared: PreparedQuestion,
    allowed: List<TextRange>,
): JSONArray {
    val output = JSONArray()
    if (probes == null) return output
    for (i in 0 until probes.length()) {
        val probe = probes.optJSONArray(i)
        if (probe == null) {
            output.put(JSONObject.NULL)
            continue
        }
        val citations = ArrayList<RawCitation>()
        var wellFormed = true
        for (j in 0 until probe.length()) {
            val item = probe.optJSONObject(j)
            if (item == null) {
                wellFormed = false
                break
            }
            val fragmentId = item.opt("fragmentId") as? String
            val quote = item.opt("quote") as? String
            if (fragmentId == null || quote == null) {
                wellFormed = false
                break
            }
            citations.add(RawCitation(fragmentId, quote))
        }
        if (!wellFormed) {
            output.put(JSONObject.NULL)
            continue
        }
        output.put(rangesJson(CitationVerifier.verify(prepared, citations, allowed)))
    }
    return output
}

private fun replyBody(spec: Any?): String? = when (spec) {
    is JSONObject -> when {
        spec.has("raw_body") -> spec.opt("raw_body") as? String
        spec.has("choices") -> spec.toString()
        spec.has("content") && spec.keySet().all { it == "content" || it == "finish_reason" } -> {
            val content = when (val value = spec.opt("content")) {
                null, JSONObject.NULL -> ""
                is String -> value
                else -> value.toString()
            }
            val finishReason = spec.opt("finish_reason") as? String ?: "stop"
            completionEnvelope(content, finishReason)
        }
        else -> completionEnvelope(spec.toString())
    }
    is String -> {
        val parsed = try {
            JSONObject(spec)
        } catch (_: Exception) {
            null
        }
        if (parsed != null && parsed.has("choices")) spec else completionEnvelope(spec)
    }
    else -> null
}

private fun parseReplies(
    replies: JSONArray,
    prepared: PreparedQuestion,
    allowed: List<TextRange>,
): JSONArray {
    val output = JSONArray()
    val fragmentTexts = prepared.fragments.map { it.text }
    for (i in 0 until replies.length()) {
        val body = replyBody(replies.opt(i))
        if (body == null) {
            output.put(JSONObject().put("status", "invalid_spec"))
            continue
        }
        val run = runClient(prepared.question, fragmentTexts, body)
        val item = JSONObject()
        when (val result = run.result) {
            is BookQuoteResult.Found -> {
                val citations = JSONArray()
                val raw = ArrayList<RawCitation>()
                var mapped = true
                for (citation in result.citations) {
                    val fragmentId = prepared.fragments.getOrNull(citation.index)?.id
                    if (fragmentId == null) {
                        mapped = false
                        break
                    }
                    citations.put(JSONObject().put("fragmentId", fragmentId).put("quote", citation.quote))
                    raw.add(RawCitation(fragmentId, citation.quote))
                }
                if (!mapped) {
                    item.put("status", "failed").put("error", "FragmentIndex")
                } else {
                    item.put("status", "found")
                    item.put("answer", result.answer)
                    item.put("citations", citations)
                    item.put(
                        "verified",
                        rangesJson(CitationVerifier.verify(prepared, raw, allowed)),
                    )
                }
            }
            BookQuoteResult.NotEnough -> item.put("status", "not_enough")
            is BookQuoteResult.Failed -> {
                item.put("status", "failed")
                item.put("error", result.error?.name ?: result.status.name)
                item.put("errorKind", if (result.error != null) "reply" else "transport")
            }
        }
        output.put(item)
    }
    return output
}

/** Diagnostic only: computes the exact serialized size when the production client refuses before writing. */
private fun computedPayloadBytes(question: String, fragments: List<PreparedFragment>): Int? {
    return try {
        val fragmentClass = Class.forName("com.example.readly.data.ai.DeepSeekClient\$QuoteFragment")
        val constructor = fragmentClass.getDeclaredConstructor(
            String::class.java,
            Int::class.javaPrimitiveType,
            String::class.java,
            Int::class.javaObjectType,
        )
        constructor.isAccessible = true
        val sent = ArrayList<Any>()
        fragments.forEachIndexed { index, fragment ->
            sent.add(constructor.newInstance("f$index", index, fragment.text, null))
        }
        val method = DeepSeekClient::class.java.getDeclaredMethod(
            "quotePayload",
            String::class.java,
            List::class.java,
            AnswerMode::class.java,
            java.lang.Boolean.TYPE,
            Int::class.javaObjectType,
            String::class.java,
        )
        method.isAccessible = true
        // The pilot adds its own supplement to the baseline Selection payload.
        val payload = method.invoke(DeepSeekClient(), question, sent, AnswerMode.Selection, false, null, "") as String
        payload.toByteArray(Charsets.UTF_8).size
    } catch (_: Throwable) {
        null
    }
}

private fun processCase(
    chapters: List<String>,
    caseObj: JSONObject,
): CaseOutput {
    val id = caseObj.optString("id", "")
    val out = JSONObject().put("id", id)
    val probesIn = caseObj.optJSONArray("probes")
    val probeCount = probesIn?.length() ?: 0
    val repliesIn = caseObj.optJSONArray("replies")

    fun failure(
        error: String,
        scopeOk: Boolean,
        selectionFound: Boolean = false,
        selectionUnique: Boolean = false,
        selectionCount: Int = 0,
        selectionRange: TextRange? = null,
        contextChars: Long = 0,
        readChars: Long = 0,
        selectionChars: Long = 0,
        contextTooLarge: Boolean = false,
        payloadTooLarge: Boolean = false,
        payloadBytes: Int? = null,
    ): CaseOutput {
        val scopeCheck = JSONObject()
        scopeCheck.put("ok", scopeOk)
        scopeCheck.put("prepared", false)
        scopeCheck.put("structuralApplicable", false)
        scopeCheck.put("selectionFound", selectionFound)
        scopeCheck.put("selectionUnique", selectionUnique)
        scopeCheck.put("selectionCount", selectionCount)
        scopeCheck.put("selectionRange", rangeJson(selectionRange))
        scopeCheck.put("f0MatchesSelection", false)
        scopeCheck.put("noSkippedChapters", false)
        scopeCheck.put("noFutureChapters", false)
        scopeCheck.put("allFragmentsWithinAllowed", false)
        scopeCheck.put("fragmentsNonBlank", false)
        scopeCheck.put("withinChapterBounds", false)
        scopeCheck.put("prefixExpected", false)
        scopeCheck.put("modeSelection", false)
        scopeCheck.put("questionBounded", false)

        val oversizeCheck = JSONObject()
        oversizeCheck.put("ok", true)
        oversizeCheck.put("contextChars", contextChars)
        oversizeCheck.put("readChars", readChars)
        oversizeCheck.put("selectionChars", selectionChars)
        oversizeCheck.put("maxContextChars", AskBook.MAX_SELECTION_CONTEXT_CHARS)
        oversizeCheck.put("contextTooLarge", contextTooLarge)
        oversizeCheck.put("payloadBytes", payloadBytes ?: JSONObject.NULL)
        oversizeCheck.put("maxPayloadBytes", MAX_PAYLOAD_BYTES)
        oversizeCheck.put("payloadTooLarge", payloadTooLarge)
        oversizeCheck.put("contextLimitOk", !contextTooLarge)
        oversizeCheck.put("payloadLimitOk", !payloadTooLarge)

        val payloadCheck = JSONObject()
        payloadCheck.put("ok", error == "selection_context_too_large" || error == "payload_too_large")
        payloadCheck.put("built", false)
        payloadCheck.put("bytes", JSONObject.NULL)
        payloadCheck.put("matchesPrepared", false)
        payloadCheck.put("questionMatches", false)
        payloadCheck.put("fragmentsMatch", false)
        payloadCheck.put("systemHasSelectionRules", false)
        payloadCheck.put("modelMatches", false)
        payloadCheck.put("keysMatch", false)
        payloadCheck.put("urlMatches", false)
        payloadCheck.put("stubClosed", false)
        payloadCheck.put("clientResult", JSONObject.NULL)

        val nullProbes = JSONArray()
        repeat(probeCount) { nullProbes.put(JSONObject.NULL) }
        out.put("fragments", JSONArray())
        out.put("payload", JSONObject.NULL)
        out.put("error", error)
        out.put("probes", nullProbes)
        if (repliesIn != null) out.put("parse", JSONArray())
        return CaseOutput(out, scopeCheck, oversizeCheck, payloadCheck, nullProbes, null, error)
    }

    val chapter1 = (caseObj.opt("chapter") as? Number)?.toInt() ?: -1
    if (chapter1 !in 1..chapters.size) {
        return failure("chapter_out_of_range", scopeOk = false)
    }

    val chapterText = chapters[chapter1 - 1]
    val selection = caseObj.opt("selection") as? String ?: ""
    val question = caseObj.opt("question") as? String ?: ""
    val skipped = intSet(caseObj.optJSONArray("skipped"))
    // Index the whole book: only the production reading scope may exclude unread ranges.
    val index = ChaptersIndex(chapters)
    val askBook = AskBook(index, OfflineSelector)

    val scan = scanSelection(chapterText, selection)
    val selectionFound = scan.count > 0
    val selectionUnique = scan.count == 1
    val selectionRange = if (selectionUnique) {
        chapterRange(chapter1, scan.first, scan.first + selection.length)
    } else {
        null
    }

    if (selection.isEmpty()) {
        return failure("selection_blank", scopeOk = false)
    }
    if (scan.count == 0) {
        return failure("selection_not_found", scopeOk = false)
    }
    if (scan.count > 1) {
        return failure(
            "selection_not_unique",
            scopeOk = false,
            selectionFound = true,
            selectionUnique = false,
            selectionCount = scan.count,
            selectionRange = null,
        )
    }
    val actualSelectionRange = selectionRange
        ?: return failure("selection_range_failed", scopeOk = false)

    // Coverage is the 1-based chapter prefix through the case chapter, minus skipped chapters.
    val coverageRanges = ArrayList<TextRange>()
    for (chapterIndex in 0 until chapter1) {
        val chapterNumber = chapterIndex + 1
        if (chapterNumber in skipped) continue
        fullChapterRange(chapterIndex, chapters[chapterIndex])?.let { coverageRanges.add(it) }
    }
    val coverage = ReadingCoverage.of(coverageRanges)
    val boundary = if (caseObj.optBoolean("boundaryAtSelection")) actualSelectionRange.start
        else TextPosition(0, chapter1 - 1, chapterText.length)
    val scope = ReadingScope(BOOK_ID, REVISION, coverage, boundary, actualSelectionRange)
    val read = coverage.before(boundary)
    val readChars = read.sumOf { it.length.toLong() }
    val selectionChars = selection.length.toLong()
    val contextChars = readChars + selectionChars
    val contextTooLarge = contextChars > AskBook.MAX_SELECTION_CONTEXT_CHARS

    val request = try {
        askBook.prepareSelectionQuestion(scope, question)
    } catch (_: AskBook.SelectionContextTooLarge) {
        return failure(
            "selection_context_too_large",
            scopeOk = true,
            selectionFound = true,
            selectionUnique = true,
            selectionCount = 1,
            selectionRange = actualSelectionRange,
            contextChars = contextChars,
            readChars = readChars,
            selectionChars = selectionChars,
            contextTooLarge = true,
        )
    }
    if (request == null) {
        val reason = if (question.trim().isEmpty()) "question_blank" else "prepare_failed"
        return failure(
            reason,
            scopeOk = true,
            selectionFound = true,
            selectionUnique = true,
            selectionCount = 1,
            selectionRange = actualSelectionRange,
            contextChars = contextChars,
            readChars = readChars,
            selectionChars = selectionChars,
            contextTooLarge = contextTooLarge,
        )
    }

    val prepared = request.prepared
    val allowed = request.allowed
    val fragmentsOut = JSONArray()
    for (fragment in prepared.fragments) fragmentsOut.put(fragmentJson(fragment))

    // Capture the exact DeepSeekClient.ask(..., Selection) payload using an offline stub.
    val run = runClient(prepared.question, prepared.fragments.map { it.text }, NOT_ENOUGH_ENVELOPE)
    val payloadString = run.requestBody
    var payloadBytes: Int? = run.bytes.takeIf { it > 0 }
    var payloadObj: JSONObject? = null
    var payloadTooLarge = false
    var error: String? = null

    if (run.bytes > 0) {
        payloadObj = try {
            JSONObject(payloadString)
        } catch (_: Exception) {
            error = "payload_parse_failed"
            null
        }
        if (run.result !is BookQuoteResult.NotEnough && error == null) {
            error = when (val result = run.result) {
                is BookQuoteResult.Failed -> "client_${result.error?.name ?: result.status.name}"
                is BookQuoteResult.Found -> "client_unexpected_found"
                BookQuoteResult.NotEnough -> null
            }
        }
        if (payloadBytes != null && payloadBytes!! > MAX_PAYLOAD_BYTES) {
            payloadTooLarge = true
            payloadBytes = null
            if (error == null) error = "payload_too_large"
        }
    } else {
        val failed = run.result as? BookQuoteResult.Failed
        if (failed?.error?.name == "ContextTooLarge") {
            payloadTooLarge = true
            payloadBytes = computedPayloadBytes(prepared.question, prepared.fragments)
            if (payloadBytes != null && payloadBytes!! <= MAX_PAYLOAD_BYTES) {
                // The production client refused; keep its exact measured/reported reason.
                payloadTooLarge = true
            }
            error = "payload_too_large"
        } else {
            error = when (val result = run.result) {
                is BookQuoteResult.Failed -> "client_${result.error?.name ?: result.status.name}"
                is BookQuoteResult.Found -> "client_unexpected_found"
                BookQuoteResult.NotEnough -> "client_no_payload"
            }
        }
    }

    val payloadCheck = JSONObject()
    var questionMatches = false
    var fragmentsMatch = false
    var systemHasSelectionRules = false
    var modelMatches = false
    var keysMatch = false
    var urlMatches = false
    var stubClosed = false
    var matchesPrepared = false
    var clientResult = JSONObject.NULL
    if (payloadObj != null) {
        val messages = payloadObj.optJSONArray("messages")
        val system = messages?.optJSONObject(0)?.opt("content") as? String
        val user = messages?.optJSONObject(1)?.opt("content") as? String
        val data = try {
            user?.let { JSONObject(it) }
        } catch (_: Exception) {
            null
        }
        questionMatches = data?.opt("question") == prepared.question
        val sentFragments = data?.optJSONArray("fragments")
        val expectedIds = prepared.fragments.map { it.id }
        val expectedTexts = prepared.fragments.map { it.text }
        fragmentsMatch = sentFragments != null && sentFragments.length() == expectedIds.size &&
            (0 until sentFragments.length()).all { i ->
                val item = sentFragments.optJSONObject(i) ?: return@all false
                item.opt("id") == expectedIds[i] && item.opt("text") == expectedTexts[i]
            }
        systemHasSelectionRules = system?.contains("fragment with id f0") == true
        modelMatches = payloadObj.opt("model") == DeepSeekClient.MODEL
        keysMatch = payloadObj.keySet() == setOf(
            "model", "messages", "response_format", "thinking", "stream", "temperature", "max_tokens",
        )
        matchesPrepared = questionMatches && fragmentsMatch && systemHasSelectionRules &&
            modelMatches && keysMatch
    }
    urlMatches = run.url == "https://api.deepseek.com/chat/completions"
    stubClosed = run.closed
    clientResult = when (val result = run.result) {
        is BookQuoteResult.Failed -> JSONObject()
            .put("kind", "failed")
            .put("status", result.status.name)
            .put("error", result.error?.name ?: JSONObject.NULL)
        is BookQuoteResult.Found -> JSONObject()
            .put("kind", "found")
            .put("answer", result.answer)
            .put("citations", result.citations.size)
        BookQuoteResult.NotEnough -> JSONObject().put("kind", "not_enough")
    }
    val payloadRefused = error == "payload_too_large" || error == "selection_context_too_large"
    payloadCheck.put("ok", if (payloadRefused) payloadObj == null else payloadObj != null && matchesPrepared && error == null)
    payloadCheck.put("built", payloadObj != null)
    payloadCheck.put("bytes", payloadBytes ?: JSONObject.NULL)
    payloadCheck.put("matchesPrepared", matchesPrepared)
    payloadCheck.put("questionMatches", questionMatches)
    payloadCheck.put("fragmentsMatch", fragmentsMatch)
    payloadCheck.put("systemHasSelectionRules", systemHasSelectionRules)
    payloadCheck.put("modelMatches", modelMatches)
    payloadCheck.put("keysMatch", keysMatch)
    payloadCheck.put("urlMatches", urlMatches)
    payloadCheck.put("stubClosed", stubClosed)
    payloadCheck.put("clientResult", clientResult)

    // Scope check computed independently from the prepared fragments.
    val expectedRead = read.mapNotNull { range ->
        val text = index.block(range.resource, range.block) ?: return@mapNotNull null
        if (range.start.offset < 0 || range.end.offset > text.length) return@mapNotNull null
        val slice = text.substring(range.start.offset, range.end.offset)
        if (slice.isBlank()) null else range to slice
    }
    val actualRead = prepared.fragments.drop(1)
    val prefixOk = actualRead.size == expectedRead.size &&
        actualRead.withIndex().all { (i, fragment) ->
            fragment.id == "f${i + 1}" &&
                fragment.range == expectedRead[i].first &&
                fragment.text == expectedRead[i].second
        }
    val first = prepared.fragments.firstOrNull()
    val f0Ok = first != null && first.id == "f0" &&
        first.range == actualSelectionRange && first.text == selection
    val boundsOk = prepared.fragments.all { fragment ->
        val text = index.block(fragment.range.resource, fragment.range.block)
        text != null && fragment.range.start.offset >= 0 && fragment.range.end.offset <= text.length &&
            fragment.range.start.offset <= fragment.range.end.offset &&
            text.substring(fragment.range.start.offset, fragment.range.end.offset) == fragment.text
    }
    val nonBlankOk = prepared.fragments.all { it.text.isNotBlank() }
    val noSkippedOk = actualRead.none { (it.range.block + 1) in skipped }
    val noFutureOk = prepared.fragments.all { it.range.block + 1 <= chapter1 }
    val withinAllowedOk = prepared.fragments.all { fragment ->
        allowed.any { it.contains(fragment.range) }
    }
    val modeOk = prepared.mode == AnswerMode.Selection
    val boundedQuestion = question.trim().take(PreparedQuestion.MAX_QUESTION_CHARS)
    val questionOk = prepared.question == boundedQuestion && prepared.question.length <= PreparedQuestion.MAX_QUESTION_CHARS
    val structuralOk = f0Ok && boundsOk && nonBlankOk && noSkippedOk && noFutureOk &&
        withinAllowedOk && prefixOk && modeOk && questionOk

    val scopeCheck = JSONObject()
    scopeCheck.put("ok", structuralOk)
    scopeCheck.put("prepared", true)
    scopeCheck.put("structuralApplicable", true)
    scopeCheck.put("selectionFound", true)
    scopeCheck.put("selectionUnique", true)
    scopeCheck.put("selectionCount", 1)
    scopeCheck.put("selectionRange", rangeJson(actualSelectionRange))
    scopeCheck.put("f0MatchesSelection", f0Ok)
    scopeCheck.put("noSkippedChapters", noSkippedOk)
    scopeCheck.put("noFutureChapters", noFutureOk)
    scopeCheck.put("allFragmentsWithinAllowed", withinAllowedOk)
    scopeCheck.put("fragmentsNonBlank", nonBlankOk)
    scopeCheck.put("withinChapterBounds", boundsOk)
    scopeCheck.put("prefixExpected", prefixOk)
    scopeCheck.put("modeSelection", modeOk)
    scopeCheck.put("questionBounded", questionOk)

    val oversizeCheck = JSONObject()
    val oversizeOk = if (contextTooLarge) {
        false // prepare would have refused, so reaching here is unexpected
    } else if (payloadTooLarge) {
        payloadObj == null && payloadBytes != null && payloadBytes!! > MAX_PAYLOAD_BYTES
    } else {
        payloadBytes != null && payloadBytes!! <= MAX_PAYLOAD_BYTES
    }
    oversizeCheck.put("ok", oversizeOk)
    oversizeCheck.put("contextChars", contextChars)
    oversizeCheck.put("readChars", readChars)
    oversizeCheck.put("selectionChars", selectionChars)
    oversizeCheck.put("maxContextChars", AskBook.MAX_SELECTION_CONTEXT_CHARS)
    oversizeCheck.put("contextTooLarge", contextTooLarge)
    oversizeCheck.put("payloadBytes", payloadBytes ?: JSONObject.NULL)
    oversizeCheck.put("maxPayloadBytes", MAX_PAYLOAD_BYTES)
    oversizeCheck.put("payloadTooLarge", payloadTooLarge)
    oversizeCheck.put("contextLimitOk", !contextTooLarge)
    oversizeCheck.put("payloadLimitOk", !payloadTooLarge)

    val probesOut = probeResults(probesIn, prepared, allowed)
    val parseOut = if (repliesIn != null) parseReplies(repliesIn, prepared, allowed) else null

    out.put("fragments", fragmentsOut)
    out.put("payload", payloadObj ?: JSONObject.NULL)
    if (error != null) out.put("error", error)
    out.put("probes", probesOut)
    if (parseOut != null) out.put("parse", parseOut)

    return CaseOutput(out, scopeCheck, oversizeCheck, payloadCheck, probesOut, parseOut, error)
}

private fun evaluateVisibility(chapters: List<String>, check: JSONObject): Boolean {
    val chapter1 = (check.opt("chapter") as? Number)?.toInt() ?: return false
    if (chapter1 !in 1..chapters.size) return false
    val skipped = intSet(check.optJSONArray("skipped"))
    val coverageRanges = ArrayList<TextRange>()
    for (chapterIndex in 0 until chapter1) {
        val chapterNumber = chapterIndex + 1
        if (chapterNumber in skipped) continue
        fullChapterRange(chapterIndex, chapters[chapterIndex])?.let { coverageRanges.add(it) }
    }
    val boundary = TextPosition(0, chapter1 - 1, chapters[chapter1 - 1].length)
    val scope = ReadingScope(
        bookId = BOOK_ID,
        revision = REVISION,
        coverage = ReadingCoverage.of(coverageRanges),
        boundary = boundary,
        selection = null,
    )
    val throughObj = check.optJSONObject("through") ?: return false
    val throughChapter = (throughObj.opt("chapter") as? Number)?.toInt() ?: return false
    val throughOffset = (throughObj.opt("offset") as? Number)?.toInt() ?: return false
    if (throughChapter !in 1..chapters.size || throughOffset < 0 ||
        throughOffset > chapters[throughChapter - 1].length
    ) {
        return false
    }
    val through = TextPosition(0, throughChapter - 1, throughOffset)
    val sourcesArray = check.optJSONArray("sources") ?: return false
    val sources = ArrayList<TextRange>()
    for (i in 0 until sourcesArray.length()) {
        val source = sourcesArray.optJSONObject(i) ?: return false
        val chapter = (source.opt("chapter") as? Number)?.toInt() ?: return false
        val start = (source.opt("start") as? Number)?.toInt() ?: return false
        val end = (source.opt("end") as? Number)?.toInt() ?: return false
        if (chapter !in 1..chapters.size || start < 0 || end > chapters[chapter - 1].length || start >= end) {
            return false
        }
        sources.add(TextRange.block(0, chapter - 1, start, end) ?: return false)
    }
    return ScopePolicy.exchangeVisible(scope, through, sources)
}

private fun buildOutput(input: String): JSONObject {
    val root = JSONObject(input)
    val chaptersArray = root.optJSONArray("chapters") ?: JSONArray()
    val chapters = (0 until chaptersArray.length()).map { i ->
        val value = chaptersArray.opt(i)
        value as? String ?: ""
    }

    val casesIn = root.optJSONArray("cases") ?: JSONArray()
    val casesOut = JSONArray()
    val scopeChecks = JSONObject()
    val oversizeChecks = JSONObject()
    val payloadChecks = JSONObject()
    val probeChecks = JSONObject()
    var overallOk = true
    var scopeOkAll = true
    var oversizeOkAll = true
    var payloadOkAll = true

    for (i in 0 until casesIn.length()) {
        val caseObj = casesIn.optJSONObject(i)
        if (caseObj == null) {
            overallOk = false
            scopeOkAll = false
            oversizeOkAll = false
            payloadOkAll = false
            continue
        }
        val result = processCase(chapters, caseObj)
        val id = caseObj.optString("id", "")
        casesOut.put(result.json)
        scopeChecks.put(id, result.scope)
        oversizeChecks.put(id, result.oversize)
        payloadChecks.put(id, result.payloadCheck)
        probeChecks.put(id, result.probes)
        val scopeOk = result.scope.optBoolean("ok")
        val oversizeOk = result.oversize.optBoolean("ok")
        val payloadOk = result.payloadCheck.optBoolean("ok")
        if (!scopeOk || !oversizeOk || !payloadOk) overallOk = false
        if (!scopeOk) scopeOkAll = false
        if (!oversizeOk) oversizeOkAll = false
        if (!payloadOk) payloadOkAll = false
    }

    val checks = JSONObject()
    checks.put("ok", overallOk)
    checks.put("scopeOk", scopeOkAll)
    checks.put("oversizeOk", oversizeOkAll)
    checks.put("payloadOk", payloadOkAll)
    checks.put("scope", scopeChecks)
    checks.put("oversize", oversizeChecks)
    checks.put("payload", payloadChecks)
    checks.put("probes", probeChecks)

    val visibilityOut = JSONArray()
    val visibilityIn = root.optJSONArray("visibility")
    if (visibilityIn != null) {
        for (i in 0 until visibilityIn.length()) {
            val item = visibilityIn.optJSONObject(i)
            visibilityOut.put(item != null && evaluateVisibility(chapters, item))
        }
    }

    val output = JSONObject()
    output.put("cases", casesOut)
    output.put("checks", checks)
    output.put("visibility", visibilityOut)
    return output
}

fun main() {
    try {
        val input = String(System.`in`.readBytes(), Charsets.UTF_8)
        val output = buildOutput(input)
        System.out.write(output.toString().toByteArray(Charsets.UTF_8))
        System.out.write('\n'.code)
        System.out.flush()
    } catch (t: Throwable) {
        System.err.println("Adapter failure: ${t.javaClass.name}: ${t.message}")
        t.printStackTrace(System.err)
        exitProcess(1)
    }
}
