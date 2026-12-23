package com.example.readly.data.companion

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionCoverTest {
    @Test fun coverContentTypeAllowsOnlyJpegAndPng() {
        assertTrue(isCompanionCoverContentType("image/jpeg"))
        assertTrue(isCompanionCoverContentType("image/png; charset=binary"))
        assertTrue(isCompanionCoverContentType(" IMAGE/PNG "))
        assertFalse(isCompanionCoverContentType("image/webp"))
        assertFalse(isCompanionCoverContentType("image/jpg"))
        assertFalse(isCompanionCoverContentType("text/html"))
        assertFalse(isCompanionCoverContentType(null))
    }

    @Test fun sampleSizeKeepsDecodedDimensionsWithinBounds() {
        val cases = listOf(
            Triple(Triple(1000, 1500, 192), 288, 8),
            Triple(Triple(384, 576, 192), 288, 2),
            Triple(Triple(192, 288, 192), 288, 1),
            Triple(Triple(100, 150, 192), 288, 1),
            Triple(Triple(4000, 6000, 192), 288, 32),
        )
        for ((input, maxHeight, expected) in cases) {
            val (width, height, maxWidth) = input
            val sample = companionCoverSampleSize(width, height, maxWidth, maxHeight)
            assertEquals(expected, sample)
            assertTrue(width / sample <= maxWidth)
            assertTrue(height / sample <= maxHeight)
        }
        val sampled = companionCoverSampleSize(10_000, 15_000, 192, 288)
        assertEquals(64, sampled)
        assertTrue(10_000 / sampled <= 192)
        assertTrue(15_000 / sampled <= 288)
    }

    @Test fun coverReadAcceptsExactBodiesAndRejectsBoundedViolations() {
        val bytes = byteArrayOf(1, 2, 3, 4)
        assertArrayEquals(bytes, readCompanionCover(ByteArrayInputStream(bytes)))
        assertArrayEquals(bytes, readCompanionCover(ByteArrayInputStream(bytes), declaredLength = 4))
        assertEquals(MAX_COMPANION_COVER_BYTES, 1_048_576)

        assertThrows(IOException::class.java) { readCompanionCover(ByteArrayInputStream(ByteArray(0)), 0) }
        assertThrows(IOException::class.java) { readCompanionCover(ByteArrayInputStream(bytes), declaredLength = 3) }
        assertThrows(IOException::class.java) { readCompanionCover(ByteArrayInputStream(bytes), declaredLength = 5) }
        assertThrows(IOException::class.java) {
            readCompanionCover(ByteArrayInputStream(ByteArray(MAX_COMPANION_COVER_BYTES + 1)))
        }
        assertThrows(IOException::class.java) {
            readCompanionCover(InputStream.nullInputStream(), declaredLength = MAX_COMPANION_COVER_BYTES + 1L)
        }
        val largest = ByteArray(MAX_COMPANION_COVER_BYTES) { it.toByte() }
        assertArrayEquals(largest, readCompanionCover(ByteArrayInputStream(largest), largest.size.toLong()))
    }

    @Test fun catalogTitlePrefersMetadataWithoutChangingImportName() {
        val withMetadata = CompanionItem(
            id = 7, name = "  Файл с диска.fb2", format = "fb2", size = 12, ready = true,
            title = "  Настоящее название  ", author = "  Автор книги  ", hasCover = true,
        )
        assertEquals("Настоящее название", companionCatalogTitle(withMetadata))
        assertEquals("Автор книги", companionCatalogAuthor(withMetadata))
        assertEquals("Файл с диска", companionDisplayTitle(withMetadata.name, withMetadata.format, fallback = "ReadlyBot-7"))

        val legacy = withMetadata.copy(title = null, author = null, hasCover = false)
        assertEquals("Файл с диска", companionCatalogTitle(legacy))
        assertEquals(null, companionCatalogAuthor(legacy))
        val blank = legacy.copy(title = "   ", author = "  ")
        assertEquals("Файл с диска", companionCatalogTitle(blank))
        assertEquals(null, companionCatalogAuthor(blank))
    }
}
