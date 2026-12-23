package com.example.readly.data.companion

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompanionShelvesTest {
    @Test fun shelvesKeepServerOrderNamesCountsAndUnassignedCount() {
        val parsed = parseCompanionShelves(JSONObject("""
            {"shelves":[
              {"id":9,"name":"  Фантастика  ","count":3},
              {"id":2,"name":"Архив","count":0}
            ],"unassigned_count":4}
        """.trimIndent()))
        assertEquals(
            CompanionShelves(
                listOf(CompanionShelf(9, "Фантастика", 3), CompanionShelf(2, "Архив", 0)),
                unassignedCount = 4,
            ),
            parsed,
        )
        assertEquals(
            CompanionShelves(emptyList(), unassignedCount = 0),
            parseCompanionShelves(JSONObject("""{"shelves":[],"unassigned_count":0}""")),
        )
    }

    @Test fun malformedShelfMetadataIsRejected() {
        val invalid = listOf(
            """{"shelves":[{"id":0,"name":"A","count":1}],"unassigned_count":0}""",
            """{"shelves":[{"id":-1,"name":"A","count":1}],"unassigned_count":0}""",
            """{"shelves":[{"id":1,"name":"   ","count":1}],"unassigned_count":0}""",
            """{"shelves":[{"id":1,"name":"A","count":-1}],"unassigned_count":0}""",
            """{"shelves":[{"id":1,"name":"A","count":1}],"unassigned_count":-1}""",
            """{"shelves":[{"id":1,"name":"A","count":1},{"id":1,"name":"B","count":2}],"unassigned_count":0}""",
            """{"shelves":[{"id":1,"name":"A","count":"много"}],"unassigned_count":0}""",
            """{"shelves":{},"unassigned_count":0}""",
            """{"shelves":[],"unassigned_count":"нет"}""",
            """{"unassigned_count":0}""",
        )
        invalid.forEach { json ->
            assertThrows(json, IOException::class.java) { parseCompanionShelves(JSONObject(json)) }
        }
        val tooMany = (0..MAX_COMPANION_SHELVES).joinToString(",") { index ->
            """{"id":${index + 1},"name":"Полка $index","count":1}"""
        }
        assertThrows(IOException::class.java) {
            parseCompanionShelves(JSONObject("""{"shelves":[$tooMany],"unassigned_count":0}"""))
        }
    }
}
