package com.example.readly.data.companion

import java.io.IOException
import org.json.JSONException
import org.json.JSONObject

internal const val MAX_COMPANION_SHELVES = 200

internal data class CompanionShelf(
    val id: Long,
    val name: String,
    val count: Int,
)

internal data class CompanionShelves(
    val shelves: List<CompanionShelf>,
    val unassignedCount: Int,
)

internal fun companionShelvesPath(includePdf: Boolean = true): String =
    "/v1/shelves" + if (includePdf) "?include_pdf=1" else ""

internal fun parseCompanionShelves(root: JSONObject): CompanionShelves = try {
    val rows = root.getJSONArray("shelves")
    if (rows.length() > MAX_COMPANION_SHELVES) throw IOException("Too many shelves")
    val shelves = (0 until rows.length()).map { index ->
        val row = rows.getJSONObject(index)
        val id = row.getLong("id").takeIf { it > 0 } ?: throw IOException("Invalid shelf id")
        val name = row.getString("name").trim().take(240)
        if (name.isEmpty()) throw IOException("Invalid shelf name")
        val count = row.getInt("count")
        if (count < 0) throw IOException("Invalid shelf count")
        CompanionShelf(id, name, count)
    }
    if (shelves.map { it.id }.toSet().size != shelves.size) throw IOException("Duplicate shelf id")
    val unassigned = root.getInt("unassigned_count")
    if (unassigned < 0) throw IOException("Invalid unassigned count")
    CompanionShelves(shelves, unassigned)
} catch (error: JSONException) {
    throw IOException("Invalid shelf metadata", error)
}
