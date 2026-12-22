package com.example.readly

import android.graphics.Bitmap
import android.graphics.Color
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Self-contained RAR4 fixture with two uncompressed, generated PNGs in reverse order. */
internal object ComicFixture {
    fun zip(folder: String): ByteArray = ByteArrayOutputStream().apply {
        ZipOutputStream(this).use { zip ->
            fun entry(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            entry("$folder/10.png", png(Color.RED))
            entry("ComicInfo.xml", "<ComicInfo/>".toByteArray())
            entry("$folder/2.png", png(Color.BLUE))
        }
    }.toByteArray()

    fun rar(folder: String = "pages"): ByteArray = ByteArrayOutputStream().apply {
        write(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1a, 7, 0))
        header(0x73, 0, ByteArray(6))
        for ((name, color) in listOf("pages/10.png" to Color.RED, "pages/2.png" to Color.BLUE)) {
            val png = png(color)
            val path = "$folder/${name.substringAfterLast('/')}".toByteArray()
            val body = le(25 + path.size).putInt(png.size).putInt(png.size).put(2)
                .putInt(crc(png)).putInt(0x50210000).put(20).put(0x30).putShort(path.size.toShort())
                .putInt(0x20).put(path).array()
            header(0x74, 0x8000, body)
            write(png)
        }
        header(0x7b, 0x4000, ByteArray(0))
    }.toByteArray()

    private fun png(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(24, 32, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            ByteArrayOutputStream().apply { bitmap.compress(Bitmap.CompressFormat.PNG, 100, this) }.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private fun ByteArrayOutputStream.header(type: Int, flags: Int, body: ByteArray) {
        val rest = le(5 + body.size).put(type.toByte()).putShort(flags.toShort())
            .putShort((7 + body.size).toShort()).put(body).array()
        write(le(2).putShort(crc(rest).toShort()).array())
        write(rest)
    }

    private fun le(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
    private fun crc(bytes: ByteArray) = CRC32().apply { update(bytes) }.value.toInt()
}
