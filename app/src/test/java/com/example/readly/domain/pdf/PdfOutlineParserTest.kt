package com.example.readly.domain.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater

class PdfOutlineParserTest {

    @Test
    fun parsesNestedClassicXrefWithUtf16AndGotoActions() {
        val pdf = buildClassicPdf(
            objects = mapOf(
                1 to "<< /Type /Catalog /Pages 2 0 R /Outlines 6 0 R >>",
                2 to "<< /Type /Pages /Kids [3 0 R 4 0 R 5 0 R] /Count 3 >>",
                3 to "<< /Type /Page /Parent 2 0 R >>",
                4 to "<< /Type /Page /Parent 2 0 R >>",
                5 to "<< /Type /Page /Parent 2 0 R >>",
                6 to "<< /Type /Outlines /First 7 0 R /Last 9 0 R /Count 3 >>",
                7 to "<< /Title ${utf16BeHex("Введение")} /Parent 6 0 R /Next 8 0 R /Dest [3 0 R /XYZ 0 0 0] >>",
                8 to "<< /Title ${utf16BeHex("Глава 1")} /Parent 6 0 R /Prev 7 0 R /Next 9 0 R /First 10 0 R /Last 10 0 R /A << /S /GoTo /D [4 0 R /Fit] >> >>",
                9 to "<< /Title (Appendix \\(A\\)) /Parent 6 0 R /Prev 8 0 R /Dest [5 0 R /FitH 100] >>",
                10 to "<< /Title (Section 1.1) /Parent 8 0 R /Dest [4 0 R /Fit] >>",
            ),
            rootObj = 1,
        )
        val items = PdfOutlineParser.parse(ByteArrayPdfByteSource(pdf))
        assertEquals(
            listOf(
                PdfOutlineItem("Введение", 0, 0),
                PdfOutlineItem("Глава 1", 1, 0),
                PdfOutlineItem("Section 1.1", 1, 1),
                PdfOutlineItem("Appendix (A)", 2, 0),
            ),
            items,
        )
    }

    @Test
    fun parsesNamedDestinationsFromNamesTreeAndDestsDict() {
        val pdf = buildClassicPdf(
            objects = mapOf(
                1 to "<< /Type /Catalog /Pages 2 0 R /Outlines 6 0 R /Names << /Dests 9 0 R >> /Dests << /end [5 0 R /Fit] >> >>",
                2 to "<< /Type /Pages /Kids [3 0 R 4 0 R 5 0 R] /Count 3 >>",
                3 to "<< /Type /Page /Parent 2 0 R >>",
                4 to "<< /Type /Page /Parent 2 0 R >>",
                5 to "<< /Type /Page /Parent 2 0 R >>",
                6 to "<< /Type /Outlines /First 7 0 R /Last 8 0 R >>",
                7 to "<< /Title (Chapter One) /Parent 6 0 R /Next 8 0 R /A << /S /GoTo /D (ch1) >> >>",
                8 to "<< /Title (End) /Parent 6 0 R /Prev 7 0 R /Dest /end >>",
                9 to "<< /Names [(ch1) << /D [4 0 R /Fit] >>] >>",
            ),
            rootObj = 1,
        )
        val items = PdfOutlineParser.parse(ByteArrayPdfByteSource(pdf))
        assertEquals(
            listOf(
                PdfOutlineItem("Chapter One", 1, 0),
                PdfOutlineItem("End", 2, 0),
            ),
            items,
        )
    }

    @Test
    fun parsesPdf15XrefStreamWithPngUpPredictorAndObjStm() {
        val out = ByteArrayOutputStream()
        fun emit(text: String) = out.write(text.toByteArray(Charsets.ISO_8859_1))
        val offsets = HashMap<Int, Long>()

        emit("%PDF-1.5\n%\u00e2\u00e3\u00cf\u00d3\n")

        // Object 1 (Catalog), 2 (Pages), 3 (Page1), 4 (Page2), 5 (Outlines), 6 (Item1) live inside ObjStm 7.
        val bodyDefs = listOf(
            1 to "<< /Type /Catalog /Pages 2 0 R /Outlines 5 0 R >>",
            2 to "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>",
            3 to "<< /Type /Page /Parent 2 0 R >>",
            4 to "<< /Type /Page /Parent 2 0 R >>",
            5 to "<< /Type /Outlines /First 6 0 R /Last 6 0 R >>",
            6 to "<< /Title ${utf16BeHex("Глава из потока")} /Parent 5 0 R /Dest [4 0 R /Fit] >>",
        )
        val header = StringBuilder()
        val bodies = StringBuilder()
        for ((num, content) in bodyDefs) {
            header.append("$num ${bodies.length} ")
            bodies.append(content).append('\n')
        }
        val objStmRaw = (header.toString() + bodies.toString()).toByteArray(Charsets.ISO_8859_1)
        val objStmCompressed = deflate(objStmRaw)
        offsets[7] = out.size().toLong()
        emit("7 0 obj\n<< /Type /ObjStm /N ${bodyDefs.size} /First ${header.length} /Filter /FlateDecode /Length ${objStmCompressed.size} >>\nstream\n")
        out.write(objStmCompressed)
        emit("\nendstream\nendobj\n")

        // Build XRef stream with /W [1 2 1] and PNG Up predictor (/Predictor 12 /Columns 4).
        val xrefOffset = out.size().toLong()
        val rows = ArrayList<ByteArray>()
        rows.add(byteArrayOf(0, 0, 0, 0)) // obj 0 free
        for (i in 1..6) {
            rows.add(byteArrayOf(2, 0, 7, (i - 1).toByte())) // compressed in objStm 7
        }
        val off7 = offsets[7]!!.toInt()
        rows.add(byteArrayOf(1, (off7 ushr 8).toByte(), (off7 and 0xFF).toByte(), 0))
        rows.add(byteArrayOf(1, (xrefOffset.toInt() ushr 8).toByte(), (xrefOffset.toInt() and 0xFF).toByte(), 0))

        val encodedRows = ByteArrayOutputStream()
        var prev = ByteArray(4)
        for (row in rows) {
            encodedRows.write(2) // PNG Up filter
            for (c in 0 until 4) {
                encodedRows.write(((row[c].toInt() and 0xFF) - (prev[c].toInt() and 0xFF)) and 0xFF)
            }
            prev = row
        }
        val xrefCompressed = deflate(encodedRows.toByteArray())
        emit("8 0 obj\n<< /Type /XRef /Size 9 /Root 1 0 R /W [1 2 1] /Filter /FlateDecode /DecodeParms << /Predictor 12 /Columns 4 >> /Length ${xrefCompressed.size} >>\nstream\n")
        out.write(xrefCompressed)
        emit("\nendstream\nendobj\nstartxref\n$xrefOffset\n%%EOF\n")

        val items = PdfOutlineParser.parse(ByteArrayPdfByteSource(out.toByteArray()))
        assertEquals(listOf(PdfOutlineItem("Глава из потока", 1, 0)), items)
    }

    @Test
    fun handlesCyclicOutlineAndInvalidDataSafely() {
        val cyclic = buildClassicPdf(
            objects = mapOf(
                1 to "<< /Type /Catalog /Pages 2 0 R /Outlines 4 0 R >>",
                2 to "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                3 to "<< /Type /Page /Parent 2 0 R >>",
                4 to "<< /Type /Outlines /First 5 0 R >>",
                5 to "<< /Title (Loop) /Parent 4 0 R /Next 5 0 R /Dest [3 0 R /Fit] >>",
            ),
            rootObj = 1,
        )
        assertEquals(listOf(PdfOutlineItem("Loop", 0, 0)), PdfOutlineParser.parse(ByteArrayPdfByteSource(cyclic)))
        assertTrue(PdfOutlineParser.parse(ByteArrayPdfByteSource(ByteArray(0))).isEmpty())
        assertTrue(PdfOutlineParser.parse(ByteArrayPdfByteSource("%PDF-1.7\ngarbage".toByteArray())).isEmpty())
    }

    private fun utf16BeHex(text: String): String {
        val bytes = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + text.toByteArray(Charsets.UTF_16BE)
        return bytes.joinToString(prefix = "<", postfix = ">", separator = "") { "%02X".format(it) }
    }

    private fun deflate(input: ByteArray): ByteArray {
        val deflater = Deflater()
        deflater.setInput(input)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!deflater.finished()) {
            val count = deflater.deflate(buf)
            out.write(buf, 0, count)
        }
        deflater.end()
        return out.toByteArray()
    }

    private fun buildClassicPdf(objects: Map<Int, String>, rootObj: Int): ByteArray {
        val out = ByteArrayOutputStream()
        fun emit(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))
        emit("%PDF-1.4\n")
        val maxObj = objects.keys.maxOrNull() ?: 0
        val offsets = LongArray(maxObj + 1)
        for (i in 1..maxObj) {
            val body = objects[i] ?: continue
            offsets[i] = out.size().toLong()
            emit("$i 0 obj\n$body\nendobj\n")
        }
        val xrefPos = out.size().toLong()
        emit("xref\n0 ${maxObj + 1}\n")
        emit("0000000000 65535 f \n")
        for (i in 1..maxObj) {
            if (objects.containsKey(i)) {
                emit("%010d 00000 n \n".format(offsets[i]))
            } else {
                emit("0000000000 65535 f \n")
            }
        }
        emit("trailer\n<< /Size ${maxObj + 1} /Root $rootObj 0 R >>\nstartxref\n$xrefPos\n%%EOF\n")
        return out.toByteArray()
    }
}
