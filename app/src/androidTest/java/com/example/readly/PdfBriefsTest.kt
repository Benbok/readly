package com.example.readly

import androidx.test.platform.app.InstrumentationRegistry
import com.example.readly.data.ai.BookQuoteResult
import com.example.readly.data.ai.DeepSeekClient
import com.example.readly.data.ai.PdfBriefResult
import com.example.readly.data.ai.QuoteReplyError
import com.example.readly.data.pdf.PdfBriefStore
import com.example.readly.domain.pdf.*
import com.example.readly.feature.reader.PdfBriefController
import com.example.readly.feature.reader.pdfErrorMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class PdfBriefsTest {
    private val template = PdfBriefTemplate("summary", "Краткий разбор", "Выбери главное")
    private val doc = PdfDocumentText.Ready(8, listOf(PdfTextPage(1, "Введение"), PdfTextPage(8, "Итог: этап завершён.")))
    private val valid = """{"status":"found","sections":[{"title":"Итог","points":[{"text":"Этап завершён.","sources":[{"fragmentId":"f8","quote":"этап завершён"}]}]}]}"""

    @Test fun payloadUsesOneDocumentAndOnlyVerifiedLocalPageNumbers() {
        val connection = Reply(valid)
        val answer = DeepSeekClient { connection }.briefPdf("fixture", "Редактор для специалиста", template, doc)
        assertEquals(listOf(8), (answer as PdfBriefResult.Found).content.sections.single().points.single().pages)
        val payload = JSONObject(connection.output.toString("UTF-8"))
        assertEquals(24_576, payload.getInt("max_output_tokens"))
        assertEquals("json_schema", payload.getJSONObject("text").getJSONObject("format").getString("type"))
        assertEquals("none", payload.getJSONObject("reasoning").getString("effort"))
        assertFalse(payload.getBoolean("store"))
        val data = JSONObject(payload.getString("input"))
        assertEquals("Редактор для специалиста", data.getString("role"))
        assertEquals(template.instruction, data.getString("instruction"))
        assertEquals(2, data.getJSONArray("fragments").length())
        assertFalse(data.has("history"))
        val falseQuote = valid.replace("этап завершён\"", "другой результат\"")
        assertTrue(DeepSeekClient { Reply(falseQuote) }.briefPdf("fixture", "", template, doc) is PdfBriefResult.Failed)
    }

    @Test fun savedBriefsAreIsolatedAndKeepTheOriginalSettings() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.cacheDir, "pdf-briefs-${UUID.randomUUID()}").apply { mkdirs() }
        val first = UUID.randomUUID().toString()
        val second = UUID.randomUUID().toString()
        var exists = true
        fun store() = PdfBriefStore(dir) { exists && (it == first || it == second) }
        try {
            val content = (DeepSeekClient { Reply(valid) }.briefPdf("fixture", "", template, doc) as PdfBriefResult.Found).content
            store().saveRole(first, "Редактор")
            store().saveRole(second, "Инженер")
            val saved = SavedPdfBrief(template, "Редактор", 1, content)
            store().saveBrief(first, saved)
            val extra = SavedPdfBrief(template.copy(id = "steps"), saved.role, saved.createdAt, content)
            store().saveBrief(first, extra)
            store().saveTemplate(template.copy(instruction = "Новый промпт"))
            assertEquals(setOf(saved, extra), store().document(first).saved.toSet())
            assertEquals("Новый промпт", store().templates().single().instruction)
            assertEquals(PdfBriefState("Инженер"), store().document(second))
            store().saveBrief(first, saved.copy(createdAt = 2))
            assertEquals(setOf(saved, extra), store().document(first).saved.toSet())
            exists = false
            assertTrue(runCatching { store().saveBrief(first, saved) }.exceptionOrNull() is IOException)
        } finally { dir.deleteRecursively() }
        Unit
    }

    @Test fun explicitGenerationSavesAutomaticallyAndFailedUpdateKeepsPreviousBrief() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(app.cacheDir, "pdf-briefs-${UUID.randomUUID()}").apply { mkdirs() }
        val id = UUID.randomUUID().toString()
        val storage = PdfBriefStore(dir) { it == id }
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val partial = JSONObject(valid).apply {
            getJSONArray("sections").getJSONObject(0).getJSONArray("points").put(JSONObject().put("text", "Нет опоры"))
        }.toString()
        val client = DeepSeekClient {
            Reply(when (calls.getAndIncrement()) {
                0, 1 -> valid
                2 -> partial
                else -> """{"status":"not_enough"}"""
            })
        }
        val controller = PdfBriefController(app, storage, this, client) { "fixture" }
        suspend fun await(predicate: () -> Boolean) = withTimeout(3_000) { while (!predicate()) delay(10) }
        try {
            controller.load(id)
            await { controller.canGenerate }
            controller.prepare()
            assertEquals(0, calls.get())
            controller.generate(template, doc)
            await { !controller.sending }
            val first = storage.document(id).saved.single()
            assertEquals(controller.latest, first)
            val second = template.copy(id = "another")
            controller.generate(second, doc)
            await { !controller.sending }
            assertEquals(setOf(template, second), storage.document(id).saved.map { it.template }.toSet())
            controller.generate(template, doc)
            await { !controller.sending }
            val partialSaved = requireNotNull(controller.latest)
            assertTrue(partialSaved.hasOmissions)
            assertEquals(first.recordId, partialSaved.recordId)
            assertEquals(first.content, partialSaved.content)
            assertEquals(partialSaved, storage.document(id).saved.first { it.template == template })
            controller.generate(template, doc)
            await { !controller.sending }
            assertNull(controller.latest)
            assertEquals(partialSaved, storage.document(id).saved.first { it.template == template })
            assertEquals(R.string.chat_no_context, controller.message)
            assertEquals(4, calls.get())
        } finally { dir.deleteRecursively() }
        Unit
    }

    @Test fun partialAutomaticallyPersistsOnlyVerifiedPoints() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(app.cacheDir, "pdf-briefs-${UUID.randomUUID()}").apply { mkdirs() }
        val id = UUID.randomUUID().toString()
        val storage = PdfBriefStore(dir) { it == id }
        val partial = JSONObject(valid).apply {
            getJSONArray("sections").getJSONObject(0).getJSONArray("points").put(JSONObject().put("text", "Нет опоры"))
        }.toString()
        val controller = PdfBriefController(app, storage, this, DeepSeekClient { Reply(partial) }) { "fixture" }
        suspend fun await(predicate: () -> Boolean) = withTimeout(3_000) { while (!predicate()) delay(10) }
        try {
            controller.load(id)
            await { controller.canGenerate }
            controller.generate(template, doc)
            await { !controller.sending }
            val saved = storage.document(id).saved.single()
            assertTrue(saved.hasOmissions)
            assertEquals(saved, controller.latest)
            assertEquals("Этап завершён.", saved.content.sections.single().points.single().text)
        } finally { dir.deleteRecursively() }
        Unit
    }

    @Test fun namedRolesAreReusableButSelectionAndSavedRoleTextBelongToTheDocument() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(app.cacheDir, "pdf-roles-${UUID.randomUUID()}").apply { mkdirs() }
        val first = UUID.randomUUID().toString()
        val second = UUID.randomUUID().toString()
        fun storage() = PdfBriefStore(dir) { it == first || it == second }
        val store = storage()
        val editor = PdfBriefRole("editor", "Редактор", "Пиши кратко")
        val reviewer = PdfBriefRole("reviewer", "Рецензент", "Отметь неясности")
        val requests = java.util.concurrent.ConcurrentLinkedQueue<Reply>()
        val controller = PdfBriefController(app, store, this, DeepSeekClient { Reply(valid).also(requests::add) }) { "fixture" }
        suspend fun await(predicate: () -> Boolean) = withTimeout(3_000) { while (!predicate()) delay(10) }
        try {
            // Old format: role text, no roleId. It must still be usable.
            store.saveRole(first, "Старая роль")
            store.saveNamedRole(editor)
            store.saveNamedRole(reviewer)
            assertEquals("Старая роль", storage().document(first).role)
            assertEquals(setOf(editor, reviewer), storage().roles().toSet())
            store.selectRole(first, editor.id)
            store.selectRole(second, reviewer.id)
            controller.load(first)
            await { controller.canGenerate }
            assertEquals(editor.instruction, controller.role)
            controller.generate(template, doc)
            await { !controller.sending }
            val previous = storage().document(first).saved.single()
            val changed = editor.copy(title = "Редактор клинрека", instruction = "Пиши тезисами")
            controller.saveNamedRole(editor, changed.title, changed.instruction) {}
            await { !controller.busy }
            assertEquals(changed.instruction, controller.role)
            assertEquals(editor.id, storage().document(first).roleId)
            assertEquals(editor.instruction, previous.role)
            assertEquals(previous, storage().document(first).saved.single())
            controller.generate(template.copy(id = "another"), doc)
            await { !controller.sending }
            val after = JSONObject(requests.last().output.toString("UTF-8")).getString("input")
            assertEquals(changed.instruction, JSONObject(after).getString("role"))
            controller.load(second)
            await { controller.canGenerate }
            assertEquals(reviewer.instruction, controller.role)
            controller.selectRole(null) {}
            await { !controller.busy }
            assertEquals(PdfBriefState(), storage().document(second))
            assertEquals(setOf(changed, reviewer), storage().roles().toSet())
        } finally { dir.deleteRecursively() }
        Unit
    }

    @Test fun createsAndEditsPromptsWithoutNetworkAndKeepsBuiltInIdentity() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(app.cacheDir, "pdf-prompts-${UUID.randomUUID()}").apply { mkdirs() }
        val id = UUID.randomUUID().toString()
        fun storage() = PdfBriefStore(dir) { it == id }
        val controller = PdfBriefController(app, storage(), this, DeepSeekClient { error("Unexpected network") }) {
            error("Unexpected key access")
        }
        suspend fun await(predicate: () -> Boolean) = withTimeout(3_000) { while (!predicate()) delay(10) }
        try {
            controller.load(id)
            await { controller.canGenerate }
            val builtIn = controller.templates.first()
            controller.saveTemplate(null, "Мой промпт", "Первая инструкция") {}
            await { !controller.busy }
            val custom = storage().templates().single()
            controller.saveTemplate(custom, "Новое название", "Новая инструкция") {}
            await { !controller.busy }
            controller.saveTemplate(builtIn, builtIn.title, "Изменённая инструкция") {}
            await { !controller.busy }
            assertEquals(setOf(custom.copy(title = "Новое название", instruction = "Новая инструкция"),
                builtIn.copy(instruction = "Изменённая инструкция")), storage().templates().toSet())
            assertEquals(1, controller.templates.count { it.id == builtIn.id })
        } finally { dir.deleteRecursively() }
        Unit
    }

    @Test fun distinguishesContextOverflowFromAnOrdinaryProviderRejection() {
        fun failure(message: String, code: Int = 400): PdfBriefResult.Failed {
            val error = JSONObject().put("error", JSONObject().put("message", message)).toString()
            return DeepSeekClient { Reply("", status = code, error = error) }
                .briefPdf("fixture", "", template, doc) as PdfBriefResult.Failed
        }
        assertEquals(QuoteReplyError.ContextTooLarge,
            failure("The context length of the request exceeds the model limit").error.error)
        assertEquals(R.string.pdf_ai_request_rejected, failure("Invalid parameter", 422).error.pdfErrorMessage(brief = true))
        assertEquals(R.string.pdf_ai_provider_unavailable, failure("Overloaded", 503).error.pdfErrorMessage(brief = true))
        assertEquals(R.string.pdf_ai_timeout, failure("Timeout", 504).error.pdfErrorMessage(brief = true))
        assertEquals(R.string.pdf_ai_filtered, failure("Content Exists Risk").error.pdfErrorMessage(brief = true))
    }

    @Test fun distinguishesCutOffEmptyAndInvalidStructuredReplies() {
        fun message(reply: Reply): Int {
            val result = DeepSeekClient { reply }.briefPdf("fixture", "", template, doc) as PdfBriefResult.Failed
            return result.error.pdfErrorMessage(brief = true)
        }
        assertEquals(R.string.pdf_ai_truncated, message(Reply(valid, respStatus = "incomplete", reason = "max_output_tokens")))
        assertEquals(R.string.pdf_ai_empty, message(Reply("   ")))
        assertEquals(R.string.pdf_ai_format_content, message(Reply("not a JSON object")))
        assertEquals(R.string.pdf_ai_provider_unavailable, message(Reply("", respStatus = "failed")))
        assertEquals(R.string.pdf_ai_filtered, message(Reply("", respStatus = "incomplete", reason = "content_filter")))
        val freeQuestion = DeepSeekClient { Reply("", finish = "content_filter") }.askPdf("fixture", "Вопрос?", doc)
        assertEquals(R.string.pdf_ai_filtered, (freeQuestion as BookQuoteResult.Failed).pdfErrorMessage())
    }

    @Test fun acceptsNullLimitationsAndNormalizesPdfLineWrapsAndLigatures() {
        val withNull = valid.dropLast(1) + ",\"limitations\":null}"
        val wrapped = doc.copy(pages = listOf(doc.pages.first(), PdfTextPage(8, "Итог: этап завер-\nшён, ﬁnal.")))
        val result = DeepSeekClient { Reply(withNull.replace("этап завершён\"", "этап завершён, final\"")) }
            .briefPdf("fixture", "", template, wrapped) as PdfBriefResult.Found
        assertEquals("", result.content.limitations)
        assertEquals(listOf(8), result.content.sections.single().points.single().pages)
    }

    @Test fun compactRequestChangesOutputInstructionsButKeepsEveryInputPage() {
        val full = Reply(valid)
        val compact = Reply(valid)
        DeepSeekClient { full }.briefPdf("fixture", "Редактор", template, doc)
        DeepSeekClient { compact }.briefPdf("fixture", "Редактор", template, doc, compact = true)
        fun payload(connection: Reply) = JSONObject(connection.output.toString("UTF-8"))
        assertEquals(payload(full).getString("input"), payload(compact).getString("input"))
        assertTrue(payload(compact).getString("instructions").contains("at most 3 sections and 6 points"))
    }

    @Test fun cancellationDisconnectsAndKeepsTheSlotUntilHttpHasStopped() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val disconnected = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val second = CompletableDeferred<Unit>()
        val connection = object : Reply(valid) {
            override fun getResponseCode(): Int {
                entered.complete(Unit)
                check(release.await(10, TimeUnit.SECONDS))
                return super.getResponseCode()
            }
            override fun disconnect() { disconnected.complete(Unit) }
        }
        val client = DeepSeekClient { connection }
        val initial = launch {
            com.example.readly.data.ai.pdfHttpRequest { client.briefPdf("fixture", "", template, doc, onConnection = it) }
        }
        try {
            withTimeout(3_000) { entered.await() }
            initial.cancel()
            withTimeout(3_000) { disconnected.await() }
            assertFalse(initial.isCompleted)
            val queued = launch(start = CoroutineStart.UNDISPATCHED) {
                com.example.readly.data.ai.pdfHttpRequest { second.complete(Unit) }
            }
            assertFalse(second.isCompleted)
            release.countDown()
            withTimeout(3_000) { initial.join(); queued.join() }
            assertTrue(second.isCompleted)
        } finally { release.countDown() }
    }

    @Test fun rejectsPunctuationAndDuplicateSources() {
        val punct = valid.replace("этап завершён\"", ".\"")
        val duplicate = valid.replace("\"quote\":\"этап завершён\"}",
            "\"quote\":\"этап завершён\"},{\"fragmentId\":\"f8\",\"quote\":\" этап  завершён \"}")
        for (body in listOf(punct, duplicate)) {
            val result = DeepSeekClient { Reply(body) }.briefPdf("fixture", "", template, doc) as PdfBriefResult.Failed
            assertEquals(QuoteReplyError.InvalidSelection, result.error.error)
        }
    }

    private open class Reply(
        content: String, finish: String = "stop", private val status: Int = 200,
        private val error: String? = null, respStatus: String = "completed", reason: String? = null,
    ) : HttpURLConnection(URL("https://example.invalid")) {
        val output = ByteArrayOutputStream()
        private val chatBody = JSONObject().put("choices", org.json.JSONArray().put(JSONObject()
            .put("finish_reason", finish).put("message", JSONObject().put("content", content)))).toString()
        private val responsesBody = JSONObject()
            .put("status", respStatus)
            .apply { reason?.let { put("incomplete_details", JSONObject().put("reason", it)) } }
            .put("output", org.json.JSONArray().put(JSONObject()
                .put("type", "message")
                .put("content", org.json.JSONArray().put(JSONObject()
                    .put("type", "output_text")
                    .put("text", content)))))
            .toString()
        override fun getOutputStream() = output
        override fun getInputStream() = (if (output.toString("UTF-8").contains("\"instructions\"")) responsesBody else chatBody).byteInputStream()
        override fun getResponseCode() = status
        override fun getErrorStream() = error?.byteInputStream()
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
    }
}
