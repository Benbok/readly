package com.example.readly.data.pdf

import com.example.readly.domain.pdf.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID

class PdfBriefAccumulationTest {
    private val template = PdfBriefTemplate("diagnosis", "Диагностика", "Опиши диагностику")
    private fun point(text: String, page: Int) = PdfBriefPoint(text, listOf(page))
    private fun brief(vararg points: PdfBriefPoint) = SavedPdfBrief(template, "Для редактора", 1,
        PdfBriefContent(listOf(PdfBriefSection("Выводы", points.toList()))))

    @Test fun repeatsAppendNewPointsWithoutReplacingOriginalText() = withStore { store, id ->
        val old = point("Порог 1,5", 2)
        val different = point("Порог 15", 4)
        val first = brief(old)
        store.saveBrief(id, first)
        val repeated = brief(point(old.text, 3), different).copy(createdAt = 2, updatedAt = 2)
        store.saveBrief(id, repeated)
        val merged = store.document(id).saved.single()
        assertEquals(listOf(old, different), merged.content.sections.single().points)
        assertEquals(first.recordId, merged.recordId)
        assertEquals(1L, merged.createdAt)
        assertEquals(2L, merged.updatedAt)
    }

    @Test fun changedInstructionsCreateIndependentRecords() = withStore { store, id ->
        val first = brief(point("Диагностика", 2))
        val changedPrompt = first.copy(template = template.copy(title = "Лечение", instruction = "Опиши лечение"))
        val changedRole = first.copy(role = "Для пациента")
        store.saveBrief(id, first)
        store.saveBrief(id, changedPrompt)
        store.saveBrief(id, changedRole)
        val saved = store.document(id).saved
        assertEquals(setOf(first, changedPrompt, changedRole), saved.map { it.copy(recordId = first.recordId) }.toSet())
        assertEquals(3, saved.map { it.recordId }.distinct().size)
        assertEquals(first, saved.single { it.matchesVersion(template, first.role) })
    }

    @Test fun renameReusesRecordAndLaterSuccessDoesNotClearOmissions() = withStore { store, id ->
        val first = brief(point("Первый пункт", 2)).copy(hasOmissions = true)
        val renamed = template.copy(title = "Диагностика по шагам")
        store.saveBrief(id, first)
        assertTrue(store.document(id).saved.single().hasOmissions)
        val second = brief(point("Новый пункт", 8)).copy(template = renamed)
        store.saveBrief(id, second)
        val merged = store.document(id).saved.single()
        assertEquals(first.recordId, merged.recordId)
        assertEquals(renamed, merged.template)
        assertTrue(merged.hasOmissions)
        assertEquals(listOf("Первый пункт", "Новый пункт"), merged.content.sections.single().points.map { it.text })
        assertEquals(merged, store.saveBrief(id, second).saved.single())
    }

    @Test fun legacyEntryWithoutNewFieldsCanBeReopenedAndExtended() = withDirectory { directory, store, id ->
        val first = brief(point("Старый пункт", 2))
        store.saveBrief(id, first)
        val path = directory.resolve("pdf-briefs-$id.json")
        val legacy = JSONObject(path.readText()).apply {
            getJSONArray("saved").getJSONObject(0).apply {
                remove("recordId"); remove("hasOmissions"); remove("updatedAt")
            }
        }
        path.writeText(legacy.toString())
        val reopened = store.document(id).saved.single()
        assertEquals(first.content, reopened.content)
        assertFalse(reopened.hasOmissions)
        store.saveBrief(id, brief(point("Дополнение", 8)))
        val extended = store.document(id).saved.single()
        assertEquals(reopened.recordId, extended.recordId)
        assertEquals(listOf("Старый пункт", "Дополнение"), extended.content.sections.single().points.map { it.text })
    }

    @Test fun accumulationLimitIsDistinguishedFromDiskErrorAndLeavesRecordIntact() = withStore { store, id ->
        val full = brief(*Array(1_000) { point("Пункт $it", 2) })
        store.saveBrief(id, full)
        val error = runCatching { store.saveBrief(id, brief(point("Ещё пункт", 2))) }.exceptionOrNull()
        assertEquals(listOf(full), store.document(id).saved)
        assertTrue(error is PdfBriefCapacityExceeded)
    }

    private fun withStore(block: suspend (PdfBriefStore, String) -> Unit) = withDirectory { _, store, id -> block(store, id) }

    private fun withDirectory(block: suspend (File, PdfBriefStore, String) -> Unit) = runBlocking {
        val directory = Files.createTempDirectory("readly-brief-merge").toFile()
        val id = UUID.randomUUID().toString()
        try { block(directory, PdfBriefStore(directory) { it == id }, id) } finally { directory.deleteRecursively() }
    }
}
