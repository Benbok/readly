package com.example.readly.domain.pdf

import java.util.UUID

internal const val PDF_ROLE_LIMIT = 1_200
internal const val PDF_ROLE_TITLE_LIMIT = 80
internal const val PDF_TEMPLATE_TITLE_LIMIT = 80
internal const val PDF_TEMPLATE_PROMPT_LIMIT = 4_000
internal const val PDF_BRIEF_SECTION_LIMIT = 32
internal const val PDF_BRIEF_POINTS_LIMIT = 150
internal const val PDF_BRIEF_POINT_LIMIT = 2_000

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
    val recordId: String = UUID.randomUUID().toString(),
    val hasOmissions: Boolean = false,
    val updatedAt: Long = createdAt,
) {
    fun matchesVersion(template: PdfBriefTemplate, role: String): Boolean =
        this.template.id == template.id && this.template.instruction == template.instruction && this.role == role
}

/** Append conservatively: do not infer equivalence between different wording or numeric values. */
internal fun mergePdfBriefContent(previous: PdfBriefContent?, incoming: PdfBriefContent): PdfBriefContent {
    val sections = previous?.sections.orEmpty().toMutableList()
    val seen = sections.flatMap { it.points }.mapTo(hashSetOf()) { it.text.trim() }
    for (section in incoming.sections) {
        val additions = section.points.filter { seen.add(it.text.trim()) }
        if (additions.isEmpty()) continue
        val index = sections.indexOfFirst { it.title.trim() == section.title.trim() }
        if (index == -1) sections.add(section.copy(points = additions))
        else sections[index] = sections[index].let { it.copy(points = it.points + additions) }
    }
    return PdfBriefContent(sections, previous?.limitations?.takeIf { it.isNotBlank() } ?: incoming.limitations)
}
internal data class PdfBriefState(
    val role: String = "",
    val saved: List<SavedPdfBrief> = emptyList(),
    val roleId: String? = null,
)
