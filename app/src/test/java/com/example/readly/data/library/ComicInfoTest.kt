package com.example.readly.data.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComicInfoTest {
    @Test fun parsesStandardMangaComicInfoAndRtlFlag() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <ComicInfo xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
              <Title>  Romance   Dawn  </Title>
              <Series>One Piece</Series>
              <Number>1</Number>
              <Writer>Eiichiro Oda</Writer>
              <Penciller>Eiichiro Oda</Penciller>
              <Manga>YesAndRightToLeft</Manga>
            </ComicInfo>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val info = ComicInfo.parse(xml)!!
        assertEquals("One Piece #1 — Romance Dawn", info.displayTitle("fallback"))
        assertEquals("Eiichiro Oda", info.displayAuthor())
        assertEquals(true, info.mangaRtl)
    }

    @Test fun combinesDistinctWriterAndPencillerAndHandlesNoManga() {
        val xml = """
            <ComicInfo>
              <Series>Watchmen</Series>
              <Writer>Alan Moore</Writer>
              <Penciller>Dave Gibbons</Penciller>
              <Manga>No</Manga>
            </ComicInfo>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val info = ComicInfo.parse(xml)!!
        assertEquals("Watchmen", info.displayTitle("fallback"))
        assertEquals("Alan Moore, Dave Gibbons", info.displayAuthor())
        assertEquals(false, info.mangaRtl)
    }

    @Test fun avoidsDuplicatingSeriesAndTitleAndLeavesMangaYesUnspecified() {
        val xml = """
            <ComicInfo>
              <Title>Berserk</Title>
              <Series>Berserk</Series>
              <Manga>Yes</Manga>
            </ComicInfo>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val info = ComicInfo.parse(xml)!!
        assertEquals("Berserk", info.displayTitle("fallback"))
        assertEquals("", info.displayAuthor())
        assertNull(info.mangaRtl)
    }

    @Test fun ignoresNestedFieldsAndRejectsDoctypeAndMalformedXml() {
        val nested = """
            <ComicInfo>
              <Pages>
                <Title>Wrong</Title>
              </Pages>
              <Title>Right</Title>
            </ComicInfo>
        """.trimIndent().toByteArray(Charsets.UTF_8)
        assertEquals("Right", ComicInfo.parse(nested)!!.displayTitle("fallback"))

        val withDtd = """
            <?xml version="1.0"?>
            <!DOCTYPE ComicInfo [ <!ENTITY x "boom"> ]>
            <ComicInfo><Title>&x;</Title></ComicInfo>
        """.trimIndent().toByteArray(Charsets.UTF_8)
        assertNull(ComicInfo.parse(withDtd))

        assertNull(ComicInfo.parse("<ComicInfo><Title>broken".toByteArray(Charsets.UTF_8)))
        assertNull(ComicInfo.parse("<Other><Title>nope</Title></Other>".toByteArray(Charsets.UTF_8)))
        assertNull(ComicInfo.parse(ByteArray(0)))
    }
}
