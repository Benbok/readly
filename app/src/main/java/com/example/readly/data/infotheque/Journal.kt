package com.example.readly.data.infotheque

import com.example.readly.domain.bookchat.TextPosition
import com.example.readly.domain.bookchat.TextRange
import com.example.readly.domain.infotheque.InfothequeEntry
import com.example.readly.domain.infotheque.Origin
import java.io.*
import java.util.zip.CRC32

internal data class Journal(
    // Legacy V1 field, retained on disk for compatibility; no longer a setting.
    val consent: Boolean? = null,
    val epoch: String = "",
    val entries: List<InfothequeEntry> = emptyList(),
)

private const val VERSION = 1

private fun DataOutputStream.position(p: TextPosition) {
    writeInt(p.resource)
    writeInt(p.block)
    writeInt(p.offset)
}
private fun DataInputStream.position() = TextPosition(readInt(), readInt(), readInt())

// Each string is bounded by the card contract or the verified answer limit (12000 UTF-16 units).
internal fun Journal.encode(book: String): ByteArray {
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).use { out ->
        out.writeInt(VERSION)
        out.writeUTF(book)
        out.writeUTF(epoch)
        out.writeByte(when (consent) { null -> 0; false -> 1; true -> 2 })
        out.writeInt(entries.size)
        for (row in entries) {
            require(row.bookId == book)
            out.writeUTF(row.id)
            out.writeUTF(row.revision)
            out.position(row.through)
            out.writeInt(row.sources.size)
            row.sources.forEach { out.position(it.start); out.position(it.end) }
            listOf(row.origin.name, row.kind, row.name, row.identity, row.section, row.key, row.text,
                row.status, row.alias.orEmpty(), row.related.orEmpty(), row.manualGroup.orEmpty()).forEach(out::writeUTF)
        }
        out.writeLong(CRC32().apply { update(bytes.toByteArray()) }.value)
    }
    return bytes.toByteArray()
}

internal fun decodeJournal(bytes: ByteArray, book: String): Journal = try {
    DataInputStream(bytes.inputStream()).use { input ->
        require(bytes.size >= 8 && input.readInt() == VERSION && input.readUTF() == book)
        val epoch = input.readUTF()
        val consent = when (input.readByte().toInt()) { 0 -> null; 1 -> false; 2 -> true; else -> throw IOException() }
        val count = input.readInt()
        require(count in 0..bytes.size / 48)
        val entries = List(count) {
            val id = input.readUTF()
            val revision = input.readUTF()
            val through = input.position()
            val n = input.readInt()
            require(n in 1..3)
            val sources = List(n) { TextRange(input.position(), input.position()) }
            require(sources.all { !it.isEmpty && it.end <= through })
            fun optional() = input.readUTF().ifEmpty { null }
            InfothequeEntry(id, book, revision, through, sources, Origin.valueOf(input.readUTF()),
                input.readUTF(), input.readUTF(), input.readUTF(), input.readUTF(), input.readUTF(),
                input.readUTF(), input.readUTF(), optional(), optional(), optional())
        }
        require(input.readLong() == CRC32().apply { update(bytes, 0, bytes.size - 8) }.value && input.read() == -1)
        Journal(consent, epoch, entries)
    }
} catch (bad: IllegalArgumentException) {
    throw IOException("Invalid infotheque journal", bad)
}
