package com.example.readly.data.companion

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CompanionDownloadTest {
    @Test fun copiesOnlyCompleteBody() {
        val bytes = byteArrayOf(5, 10, 15)
        val out = ByteArrayOutputStream()
        copyCompanionBody(ByteArrayInputStream(bytes), out, 3) { }
        assertArrayEquals(bytes, out.toByteArray())
        assertThrows(IOException::class.java) {
            copyCompanionBody(ByteArrayInputStream(bytes), ByteArrayOutputStream(), 4) { }
        }
        assertThrows(IOException::class.java) {
            copyCompanionBody(ByteArrayInputStream(bytes), ByteArrayOutputStream(), 2) { }
        }
    }
}
