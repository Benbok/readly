package com.example.readly.domain.pdf

internal const val PDF_ROLE_LIMIT = 1_200
internal const val PDF_ROLE_TITLE_LIMIT = 80
internal const val PDF_TEMPLATE_TITLE_LIMIT = 80
internal const val PDF_TEMPLATE_PROMPT_LIMIT = 4_000
internal const val PDF_BRIEF_SECTION_LIMIT = 8
internal const val PDF_BRIEF_POINTS_LIMIT = 16
internal const val PDF_BRIEF_POINT_LIMIT = 800

private val presetId = Regex("[a-z0-9-]{1,40}")

internal data class PdfBriefRole(val id: String, val title: String, val instruction: String) {
    fun valid() = presetId.matches(id) && title.isNotBlank() && title.length <= PDF_ROLE_TITLE_LIMIT &&
        instruction.isNotBlank() && instruction.length <= PDF_ROLE_LIMIT
}

internal data class PdfBriefTemplate(val id: String, val title: String, val instruction: String) {
    fun valid() = presetId.matches(id) &&
        title.isNotBlank() && title.length <= PDF_TEMPLATE_TITLE_LIMIT &&
        instruction.isNotBlank() && instruction.length <= PDF_TEMPLATE_PROMPT_LIMIT
}

internal data class PdfBriefPoint(val text: String, val pages: List<Int>)
internal data class PdfBriefSection(val title: String, val points: List<PdfBriefPoint>)
internal data class PdfBriefContent(val sections: List<PdfBriefSection>, val limitations: String = "")
internal data class SavedPdfBrief(
    val template: PdfBriefTemplate, val role: String, val createdAt: Long, val content: PdfBriefContent,
)
internal data class PdfBriefState(
    val role: String = "",
    val saved: List<SavedPdfBrief> = emptyList(),
    val roleId: String? = null,
)
