package com.example.readly.domain.infotheque

import com.example.readly.domain.bookchat.*
import org.junit.Assert.*
import org.junit.Test

class InfothequeTest {
    private val raw = mapOf("kind" to "person", "name" to "Мара", "identity" to "старший мастер",
        "section" to "profile", "key" to "роль", "text" to "Вела смену", "status" to "fact", "refs" to listOf(2, 1))

    @Test fun strictCandidate() {
        assertEquals(listOf(2, 1), CardCandidate.parse(raw, 2)!!.refs)
        raw.keys.forEach { assertNull(CardCandidate.parse(raw - it, 2)) }
        for (bad in listOf(true, "1", 1.0, 3, 0, listOf(true), listOf(1.0), listOf("1"),
            listOf(0), listOf(3), emptyList<Int>(), listOf(1, 1))) {
            assertNull(CardCandidate.parse(raw + ("refs" to bad), 2))
        }
        for ((field, value) in listOf("name" to " ", "identity" to "a".repeat(101), "key" to "a\n",
            "unknown" to "x", "status" to "maybe", "section" to "aliases", "kind" to "animal",
            "alias" to "Эхо", "text" to "a".repeat(501))) assertNull(CardCandidate.parse(raw + (field to value), 2))
        assertNotNull(CardCandidate.parse(raw + ("name" to "😀".repeat(100)), 2))
        for ((section, attr) in mapOf("aliases" to "alias", "relations" to "related")) {
            val fields = raw + mapOf("section" to section, attr to "Эхо")
            assertNotNull(CardCandidate.parse(fields, 2))
            assertNull(CardCandidate.parse(fields + ("kind" to "place"), 2))
            assertNull(CardCandidate.parse(fields + ("status" to "suspicion"), 2))
        }
    }
}
