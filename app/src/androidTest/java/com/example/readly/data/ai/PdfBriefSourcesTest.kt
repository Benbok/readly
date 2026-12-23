package com.example.readly.data.ai

import com.example.readly.domain.pdf.PdfDocumentText
import com.example.readly.domain.pdf.PdfBriefTemplate
import com.example.readly.domain.pdf.PdfTextPage
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

class PdfBriefSourcesTest {
    private val document = PdfDocumentText.Ready(12, listOf(
        PdfTextPage(2, "Начало процедуры."),
        PdfTextPage(12, "Проверка завершена; сигнал принят."),
    ))

    @Test fun badCitationDoesNotHideOtherPointsWithValidCitations() {
        val result = parsePdfBrief(body(
            point("Первый вывод", "f2", "Начало процедуры"),
            point("Лишний вывод", "f12", "Сигнал отклонён"),
            point("Последний вывод", "f12", "Проверка завершена"),
        ), document)
        assertTrue("Expected the two supported points, got $result", result is PdfBriefResult.Found)
        result as PdfBriefResult.Found
        assertEquals(1, result.omittedPoints)
        val shown = result.content.sections.single().points
        assertEquals(listOf("Первый вывод", "Последний вывод"), shown.map { it.text })
        assertEquals(listOf(listOf(2), listOf(12)), shown.map { it.pages })
    }

    @Test fun aQuoteOnAnotherPageDoesNotValidateThePoint() {
        val result = parsePdfBrief(body(point("Вывод", "f2", "Проверка завершена")), document)
        assertEquals(QuoteReplyError.InvalidSelection, (result as PdfBriefResult.Failed).error.error)
    }

    @Test fun aGoodQuoteDoesNotExcuseAnotherBadCitationOnTheSamePoint() {
        val mixed = point("Смешанный вывод", "f12", "Проверка завершена")
        mixed.getJSONArray("sources").put(JSONObject().put("fragmentId", "f12").put("quote", "Сигнал отклонён"))
        val good = point("Допустимый вывод", "f12", "сигнал принят")
        val result = parsePdfBrief(body(mixed, good), document) as PdfBriefResult.Found
        assertEquals(1, result.omittedPoints)
        assertEquals("Допустимый вывод", result.content.sections.single().points.single().text)
    }

    @Test fun fullySourcedBriefIsNotMarkedPartial() {
        val result = parsePdfBrief(body(point("Вывод", "f12", "Проверка завершена")), document) as PdfBriefResult.Found
        assertEquals(0, result.omittedPoints)
    }

    @Test fun reportsDifferentCausesForMissingSectionsAndMalformedPoint() {
        val missing = parsePdfBrief(completion("""{"status":"found"}"""), document) as PdfBriefResult.Failed
        val malformed = parsePdfBrief(body(JSONObject().put("text", 1)), document) as PdfBriefResult.Failed
        assertEquals(PdfFormatIssue.Sections, missing.error.pdfFormatIssue)
        assertEquals(PdfFormatIssue.Point, malformed.error.pdfFormatIssue)
    }

    @Test fun distinguishesProviderEnvelopeFromGeneratedJsonAndStatus() {
        for ((input, issue) in listOf(
            "not-json" to PdfFormatIssue.Envelope,
            completion("{}", "unexpected") to PdfFormatIssue.FinishReason,
            completion("not-json") to PdfFormatIssue.JsonContent,
            completion("{}") to PdfFormatIssue.Status,
        )) {
            val result = parsePdfBrief(input, document) as PdfBriefResult.Failed
            assertEquals(issue, result.error.pdfFormatIssue)
        }
        val truncatedBody = JSONObject(completion("{", "length")).put("usage", JSONObject()
            .put("prompt_tokens", 12_345)
            .put("completion_tokens", 24_576)
            .put("completion_tokens_details", JSONObject().put("reasoning_tokens", 128))).toString()
        val truncated = parsePdfBrief(truncatedBody, document, maxTokens = 24_576) as PdfBriefResult.Failed
        assertEquals(QuoteReplyError.Truncated, truncated.error.error)
        assertNull(truncated.error.pdfFormatIssue)
        assertEquals(PdfTokenUsage(12_345, 24_576, 128, 24_576), truncated.error.tokenUsage)
    }

    @Test fun unwrapsCommonJsonWrappersAndReportsSafeDiagnosticForBrokenJson() {
        val rawValid = JSONObject().put("status", "found").put("sections", JSONArray().put(
            JSONObject().put("title", "Результаты").put("points", JSONArray().put(point("Вывод", "f12", "Проверка завершена")))
        )).toString()
        val fenced = "```json\n$rawValid\n```"
        assertTrue(parsePdfBrief(completion(fenced), document) is PdfBriefResult.Found)
        val bomAndTrailing = "\uFEFF" + rawValid.replace("}}]}", "}},]}")
        assertTrue(parsePdfBrief(completion(bomAndTrailing), document) is PdfBriefResult.Found)
        val rawNewline = rawValid.replace("Проверка завершена", "Проверка\nзавершена")
        assertTrue(parsePdfBrief(completion(rawNewline), document) is PdfBriefResult.Found)
        val doubleEncoded = JSONObject.quote(rawValid)
        assertTrue(parsePdfBrief(completion(doubleEncoded), document) is PdfBriefResult.Found)
        val missingKey = rawValid.replace("{\"fragmentId\":\"f12\",\"quote\":", "{\"f12\",\"quote\":")
        val repaired = parsePdfBrief(completion(missingKey), document) as PdfBriefResult.Found
        assertEquals(listOf(12), repaired.content.sections.single().points.single().pages)

        val brokenBody = JSONObject(completion("{\"status\":\"found\"")).put("usage", JSONObject()
            .put("prompt_tokens", 100)
            .put("completion_tokens", 20)).toString()
        val broken = parsePdfBrief(brokenBody, document, maxTokens = 24_576) as PdfBriefResult.Failed
        assertEquals(PdfFormatIssue.JsonContent, broken.error.pdfFormatIssue)
        assertEquals(PdfJsonIssue.TruncatedSyntax, broken.error.jsonDiagnostic?.issue)
        assertEquals(PdfTokenUsage(100, 20, null, 24_576), broken.error.tokenUsage)
    }

    @Test fun distinguishesResponseByteCapFromUnreadableJson() {
        val client = DeepSeekClient {
            object : HttpURLConnection(URL("https://example.invalid")) {
                override fun getOutputStream() = ByteArrayOutputStream()
                override fun getInputStream() = " ".repeat(256 * 1024 + 1).byteInputStream()
                override fun getResponseCode() = 200
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
            }
        }
        val template = PdfBriefTemplate("summary", "Разбор", "Выбери главное")
        val result = client.briefPdf("fixture", "", template, document) as PdfBriefResult.Failed
        assertEquals(PdfFormatIssue.ResponseBytes, result.error.pdfFormatIssue)
        val question = client.askPdf("fixture", "Что произошло?", document) as BookQuoteResult.Failed
        assertEquals(PdfFormatIssue.ResponseBytes, question.pdfFormatIssue)
    }

    private fun point(text: String, id: String, quote: String) = JSONObject().put("text", text)
        .put("sources", JSONArray().put(JSONObject().put("fragmentId", id).put("quote", quote)))

    private fun body(vararg points: JSONObject): String {
        val section = JSONObject().put("title", "Результаты").put("points", JSONArray(points.toList()))
        val reply = JSONObject().put("status", "found").put("sections", JSONArray().put(section))
        return completion(reply.toString())
    }

    private fun completion(content: String, finish: String = "stop") = JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("finish_reason", finish).put("message", JSONObject().put("content", content)))).toString()
}
