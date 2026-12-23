package com.example.readly

import androidx.test.platform.app.InstrumentationRegistry
import com.example.readly.data.ai.DeepSeekClient
import com.example.readly.data.ai.PdfBriefResult
import com.example.readly.data.pdf.PdfBriefStore
import com.example.readly.domain.pdf.*
import com.example.readly.feature.reader.PdfBriefController
import kotlinx.coroutines.delay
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

class PdfBriefsTest {
    private val template = PdfBriefTemplate("summary", "Краткий разбор", "Выбери главное")
    private val doc = PdfDocumentText.Ready(8, listOf(PdfTextPage(1, "Введение"), PdfTextPage(8, "Итог: этап завершён.")))
    private val valid = """{"status":"found","sections":[{"title":"Итог","points":[{"text":"Этап завершён.","sources":[{"fragmentId":"f1","quote":"этап завершён"}]}]}]}"""

    @Test fun payloadUsesOneDocumentAndOnlyVerifiedLocalPageNumbers() {
        val connection = Reply(valid)
        val answer = DeepSeekClient { connection }.briefPdf("fixture", "Редактор для специалиста", template, doc)
        assertEquals(listOf(8), (answer as PdfBriefResult.Found).content.sections.single().points.single().pages)
        val payload = JSONObject(connection.output.toString("UTF-8")).getJSONArray("messages")
        val data = JSONObject(payload.getJSONObject(1).getString("content"))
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
            val extra = saved.copy(template = template.copy(id = "steps"))
            store().saveBrief(first, extra)
            store().saveTemplate(template.copy(instruction = "Новый промпт"))
            assertEquals(setOf(saved, extra), store().document(first).saved.toSet())
            assertEquals("Новый промпт", store().templates().single().instruction)
            assertEquals(PdfBriefState("Инженер"), store().document(second))
            store().saveBrief(first, saved.copy(createdAt = 2))
            assertEquals(setOf(saved.copy(createdAt = 2), extra), store().document(first).saved.toSet())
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
        val client = DeepSeekClient { Reply(if (calls.getAndIncrement() < 2) valid else """{"status":"not_enough"}""") }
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
            assertEquals(first, storage.document(id).saved.first { it.template == template })
            assertEquals(R.string.chat_no_context, controller.message)
            assertEquals(3, calls.get())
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
            val after = JSONObject(requests.last().output.toString("UTF-8")).getJSONArray("messages").getJSONObject(1)
            assertEquals(changed.instruction, JSONObject(after.getString("content")).getString("role"))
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

    private class Reply(content: String) : HttpURLConnection(URL("https://example.invalid")) {
        val output = ByteArrayOutputStream()
        private val body = JSONObject().put("choices", org.json.JSONArray().put(JSONObject()
            .put("finish_reason", "stop").put("message", JSONObject().put("content", content)))).toString()
        override fun getOutputStream() = output
        override fun getInputStream() = body.byteInputStream()
        override fun getResponseCode() = 200
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
    }
}
