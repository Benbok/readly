package com.example.readly.data.companion

import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionDeviceTest {
    @Test fun modelHeaderEncodesTrimmedSanitizedModelAsUnpaddedBase64UrlUtf8() {
        assertEquals("Pixel 8 Pro", decodeModelHeader(companionModelHeader("  Pixel 8 Pro  ")))
        assertEquals(
            "Pixel 8 Pro",
            decodeModelHeader(companionModelHeader("  Pixel\u200b\t8\r\nPro\u0000  ")),
        )
        assertEquals("Телефон", decodeModelHeader(companionModelHeader("  Телефон  ")))
        val ascii80 = "A".repeat(80)
        assertEquals(ascii80, decodeModelHeader(companionModelHeader(ascii80)))
        val emoji60 = "😀".repeat(60)
        assertEquals(emoji60, decodeModelHeader(companionModelHeader(emoji60)))
        val headers = listOf(
            companionModelHeader("Pixel 8 Pro")!!,
            companionModelHeader("Телефон")!!,
            companionModelHeader(emoji60)!!,
        )
        for (header in headers) {
            assertTrue(header.matches(Regex("[A-Za-z0-9_-]+")))
            assertFalse(header.contains('='))
        }
    }

    @Test fun modelHeaderOmittedForBlankOversizedOrUnprintableNames() {
        assertNull(companionModelHeader(null))
        assertNull(companionModelHeader(""))
        assertNull(companionModelHeader("   \t\r\n"))
        assertNull(companionModelHeader("\u0000\u200b\ud800"))
        assertNull(companionModelHeader("A".repeat(81)))
        assertNull(companionModelHeader("😀".repeat(61)))
        assertFalse(companionPairingHeaders(SAMPLE_ID, "😀".repeat(61)).containsKey("X-Readly-Model"))
        assertFalse(companionPairingHeaders(SAMPLE_ID, null).containsKey("X-Readly-Model"))
    }

    @Test fun installationIdIsCanonicalUuidV4PersistedAcrossInstances() {
        val firstDir = Files.createTempDirectory("readly-installation-first").toFile()
        val secondDir = Files.createTempDirectory("readly-installation-second").toFile()
        try {
            val first = CompanionInstallationStore(firstDir)
            val id = first.get()
            assertTrue(id.matches(CANONICAL_UUID_V4))
            assertEquals(id, id.lowercase())
            assertEquals(4, UUID.fromString(id).version())
            val file = File(firstDir, COMPANION_INSTALLATION_FILE)
            assertTrue(file.isFile)
            assertEquals(id, file.readText(Charsets.UTF_8))

            assertEquals(id, CompanionInstallationStore(firstDir).get())
            assertEquals(id, first.get())

            val reinstalled = CompanionInstallationStore(secondDir).get()
            assertTrue(reinstalled.matches(CANONICAL_UUID_V4))
            assertNotEquals(id, reinstalled)
        } finally {
            firstDir.deleteRecursively()
            secondDir.deleteRecursively()
        }
    }

    @Test fun invalidPersistedInstallationFileIsReplacedWithFreshCanonicalId() {
        for (corrupt in listOf("", "not-a-uuid", "AAAAAAAA-AAAA-4AAA-AAAA-AAAAAAAAAAAA", "123e4567-e89b-12d3-a456-426614174000")) {
            val dir = Files.createTempDirectory("readly-installation-corrupt").toFile()
            try {
                val file = File(dir, COMPANION_INSTALLATION_FILE)
                file.writeText(corrupt)
                val id = CompanionInstallationStore(dir).get()
                assertTrue(id.matches(CANONICAL_UUID_V4))
                assertNotEquals(corrupt, id)
                assertEquals(id, file.readText(Charsets.UTF_8))
                assertEquals(id, CompanionInstallationStore(dir).get())
            } finally {
                dir.deleteRecursively()
            }
        }
    }

    @Test fun pairingHeadersContainInstallationAndOptionalModel() {
        val headers = companionPairingHeaders(SAMPLE_ID, "Pixel 8 Pro")
        assertEquals(SAMPLE_ID, headers["X-Readly-Installation"])
        assertEquals(
            Base64.getUrlEncoder().withoutPadding().encodeToString("Pixel 8 Pro".encodeToByteArray()),
            headers["X-Readly-Model"],
        )
        assertEquals(mapOf("X-Readly-Installation" to SAMPLE_ID), companionPairingHeaders(SAMPLE_ID, null))
    }

    private fun decodeModelHeader(encoded: String?): String? = encoded?.let {
        Base64.getUrlDecoder().decode(it).decodeToString(throwOnInvalidSequence = true)
    }

    private companion object {
        const val SAMPLE_ID = "123e4567-e89b-42d3-a456-426614174000"
        val CANONICAL_UUID_V4 = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
    }
}
