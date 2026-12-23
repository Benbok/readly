package com.example.readly.data.companion

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.abs
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompanionCatalogMediaTest {
    @Test fun legacyAndExtendedCatalogRowsAreParsedBackwardCompatibly() {
        val page = parseCompanionCatalog(JSONObject("""
            {"items":[
              {"id":7,"name":"Legacy.epub","format":"epub","size":123,"ready":true},
              {"id":8,"name":"scan.fb2","format":"fb2","size":null,"ready":false,
               "title":"  Название  ","author":" Автор ","has_cover":true},
              {"id":9,"name":"x.cbz","format":"cbz","size":0,"ready":true,
               "title":"   ","author":42,"has_cover":"true"}
            ],"next_before":7}
        """.trimIndent()))
        assertEquals(7L, page.next)
        assertEquals(3, page.items.size)
        assertEquals(CompanionItem(7, "Legacy.epub", "epub", 123, true), page.items[0])
        assertEquals("Legacy", companionCatalogTitle(page.items[0]))
        assertNull(companionCatalogAuthor(page.items[0]))
        val extended = page.items[1]
        assertEquals(8L, extended.id)
        assertEquals("scan.fb2", extended.name)
        assertEquals("fb2", extended.format)
        assertNull(extended.size)
        assertFalse(extended.ready)
        assertEquals("Название", extended.title)
        assertEquals("Автор", extended.author)
        assertTrue(extended.hasCover)
        assertEquals("Название", companionCatalogTitle(extended))
        val malformed = page.items[2]
        assertNull(malformed.title)
        assertNull(malformed.author)
        assertFalse(malformed.hasCover)
    }

    @Test fun pdfRowsAndOptionalCapabilityRootAreParsed() {
        val page = parseCompanionCatalog(JSONObject("""
            {"items":[{"id":10,"name":"Отчёт.pdf","format":"pdf","size":321,"ready":true}],
             "next_before":null,"supports_pdf":true}
        """.trimIndent()))
        assertEquals(true, page.supportsPdf)
        assertEquals(CompanionItem(10, "Отчёт.pdf", "pdf", 321, true), page.items.single())
        assertNull(parseCompanionCatalog(JSONObject("""{"items":[],"next_before":null}""")).supportsPdf)
        assertThrows(IOException::class.java) {
            parseCompanionCatalog(JSONObject("""{"items":[],"next_before":null,"supports_pdf":"yes"}"""))
        }
    }

    @Test fun catalogLimitsAndRowValidationAreUnchanged() {
        assertThrows(IOException::class.java) {
            parseCompanionCatalog(JSONObject("""{"items":[{"id":1,"name":"a.epub","format":"exe","size":1,"ready":true}]}"""))
        }
        assertThrows(IOException::class.java) {
            parseCompanionCatalog(JSONObject("""{"items":[{"id":0,"name":"a.epub","format":"epub","size":1,"ready":true}]}"""))
        }
        val tooMany = buildString {
            append("""{"items":[""")
            repeat(101) { index ->
                if (index > 0) append(',')
                append("""{"id":${index + 1},"name":"b$index.epub","format":"epub","size":1,"ready":true}""")
            }
            append("]}")
        }
        assertThrows(IOException::class.java) { parseCompanionCatalog(JSONObject(tooMany)) }
    }

    @Test fun coverDecodingSamplesAndBoundsLargeImages() {
        val png = coverBytes(1000, 1500, Color.rgb(47, 93, 75), Bitmap.CompressFormat.PNG)
        val decoded = decodeCompanionCover(png)
        assertNotNull(decoded)
        decoded!!
        assertTrue(decoded.width in 1..MAX_COMPANION_COVER_WIDTH)
        assertTrue(decoded.height in 1..MAX_COMPANION_COVER_HEIGHT)
        assertTrue(abs(decoded.width.toFloat() / decoded.height - 2f / 3f) < 0.05f)
        decoded.recycle()

        val jpeg = coverBytes(400, 600, Color.rgb(140, 90, 60), Bitmap.CompressFormat.JPEG)
        val smaller = decodeCompanionCover(jpeg, maxWidth = 100, maxHeight = 100)
        assertNotNull(smaller)
        smaller!!
        assertTrue(smaller.width in 1..100)
        assertTrue(smaller.height in 1..100)
        smaller.recycle()
    }

    @Test fun coverDecodingRejectsNonImagesAndOversizedPayloads() {
        assertNull(decodeCompanionCover(ByteArray(0)))
        assertNull(decodeCompanionCover("not an image".toByteArray()))
        assertNull(decodeCompanionCover(ByteArray(MAX_COMPANION_COVER_BYTES + 1)))
        val png = coverBytes(8, 12, Color.BLACK, Bitmap.CompressFormat.PNG)
        val small = decodeCompanionCover(png)
        assertNotNull(small)
        small?.recycle()
        val truncated = png.copyOf(png.size / 2)
        assertNull(decodeCompanionCover(truncated))
    }

    private fun coverBytes(width: Int, height: Int, color: Int, format: Bitmap.CompressFormat): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            return ByteArrayOutputStream().also { check(bitmap.compress(format, 100, it)) }.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }
}
