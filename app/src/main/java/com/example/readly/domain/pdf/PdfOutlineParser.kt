package com.example.readly.domain.pdf

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.zip.InflaterInputStream

internal const val PDF_MAX_OUTLINE_ITEMS = 1000
private const val PDF_MAX_OUTLINE_DEPTH = 16
private const val PDF_MAX_TREE_DEPTH = 64
private const val PDF_MAX_TREE_NODES = 20_000
private const val PDF_MAX_STREAM_BYTES = 4 * 1024 * 1024
private const val PDF_MAX_OBJECT_BYTES = 2 * 1024 * 1024
private const val PDF_TAIL_SCAN_BYTES = 4096
private const val PDF_MAX_PREV_HOPS = 64

internal data class PdfOutlineItem(
    val title: String,
    val page: Int,
    val level: Int,
)

internal interface PdfByteSource {
    val length: Long
    fun read(offset: Long, dest: ByteArray, destOffset: Int = 0, len: Int = dest.size - destOffset): Int
}

internal class ByteArrayPdfByteSource(private val data: ByteArray) : PdfByteSource {
    override val length: Long get() = data.size.toLong()
    override fun read(offset: Long, dest: ByteArray, destOffset: Int, len: Int): Int {
        if (offset < 0 || offset >= data.size || len <= 0) return 0
        val count = minOf(len.toLong(), data.size - offset).toInt()
        System.arraycopy(data, offset.toInt(), dest, destOffset, count)
        return count
    }
}

/**
 * Pure-Kotlin, read-only parser for PDF document outlines (/Catalog -> /Outlines).
 * Supports classic xref tables, PDF 1.5+ xref streams, object streams (/ObjStm),
 * direct /Dest arrays, /A /GoTo actions, named destinations (/Dests and /Names/Dests),
 * and UTF-16BE / UTF-16LE / UTF-8 / PDFDocEncoding titles.
 * Never throws on malformed documents: returns an empty list instead.
 */
internal object PdfOutlineParser {
    fun parse(source: PdfByteSource): List<PdfOutlineItem> = try {
        Parser(source).parse()
    } catch (_: Exception) {
        emptyList()
    }
}

private sealed interface PdfObj {
    data object Null : PdfObj
    data class Bool(val value: Boolean) : PdfObj
    data class Num(val value: Double) : PdfObj {
        fun toInt(): Int = value.toInt()
    }
    data class Name(val value: String) : PdfObj
    class Str(val bytes: ByteArray) : PdfObj
    data class Arr(val items: List<PdfObj>) : PdfObj
    data class Dict(val map: Map<String, PdfObj>) : PdfObj {
        operator fun get(key: String): PdfObj? = map[key]
        fun int(key: String): Int? = (map[key] as? Num)?.toInt()
        fun name(key: String): String? = (map[key] as? Name)?.value
    }
    data class Ref(val num: Int, val gen: Int) : PdfObj
    data class Stream(val dict: Dict, val dataOffset: Long, val length: Int) : PdfObj
}

private sealed interface XrefEntry {
    data class Uncompressed(val offset: Long) : XrefEntry
    data class Compressed(val objStmNum: Int, val index: Int) : XrefEntry
}

private class Parser(private val source: PdfByteSource) {
    private val xref = HashMap<Int, XrefEntry>()
    private val objectCache = HashMap<Int, PdfObj>()
    private val objStmCache = HashMap<Int, Map<Int, PdfObj>>()
    private val pageIndexByObj = HashMap<Int, Int>()
    private var rootRef: PdfObj.Ref? = null
    private var trailer: PdfObj.Dict? = null
    private var cachedNamedDests: Map<String, PdfObj>? = null

    fun parse(): List<PdfOutlineItem> {
        if (source.length < 32) return emptyList()
        val startXref = findStartXref() ?: return emptyList()
        if (!loadXrefChain(startXref)) return emptyList()
        if (trailer?.get("Encrypt") != null) return emptyList()
        val root = (rootRef?.let(::resolve)) as? PdfObj.Dict ?: return emptyList()
        val outlines = resolve(root["Outlines"]) as? PdfObj.Dict ?: return emptyList()
        val first = outlines["First"] ?: return emptyList()

        val pagesRoot = resolve(root["Pages"]) as? PdfObj.Dict ?: return emptyList()
        indexPages(pagesRoot, HashSet(), 0)
        if (pageIndexByObj.isEmpty()) return emptyList()

        val result = ArrayList<PdfOutlineItem>()
        val visited = HashSet<Int>()
        walkOutline(first, level = 0, root = root, visited = visited, out = result)
        return result
    }

    private fun readRange(offset: Long, len: Int): ByteArray {
        val safeLen = len.coerceAtLeast(0)
        val out = ByteArray(safeLen)
        var total = 0
        while (total < safeLen) {
            val read = source.read(offset + total, out, total, safeLen - total)
            if (read <= 0) break
            total += read
        }
        return if (total == safeLen) out else out.copyOf(total)
    }

    private fun findStartXref(): Long? {
        val scanLen = minOf(source.length, PDF_TAIL_SCAN_BYTES.toLong()).toInt()
        val tailOffset = source.length - scanLen
        val tail = readRange(tailOffset, scanLen).toString(Charsets.ISO_8859_1)
        val idx = tail.lastIndexOf("startxref")
        if (idx < 0) return null
        val after = tail.substring(idx + 9)
        val match = Regex("""\s+(\d+)""").find(after) ?: return null
        return match.groupValues[1].toLongOrNull()
    }

    private fun loadXrefChain(initialOffset: Long): Boolean {
        var offset: Long? = initialOffset
        val seenOffsets = HashSet<Long>()
        var hops = 0
        while (offset != null && offset >= 0 && offset < source.length && hops++ < PDF_MAX_PREV_HOPS) {
            if (!seenOffsets.add(offset)) break
            val headerBytes = readRange(offset, 64)
            val header = headerBytes.toString(Charsets.ISO_8859_1)
            val trimmedStart = header.indexOfFirst { !isWhitespace(it.code) }
            if (trimmedStart < 0) break
            val rest = header.substring(trimmedStart)
            val currentTrailer = if (rest.startsWith("xref")) {
                parseClassicXref(offset + trimmedStart)
            } else {
                parseXrefStream(offset)
            } ?: break
            if (trailer == null) {
                trailer = currentTrailer
                rootRef = currentTrailer["Root"] as? PdfObj.Ref
            } else if (rootRef == null) {
                rootRef = currentTrailer["Root"] as? PdfObj.Ref
            }
            if (currentTrailer["Encrypt"] != null) {
                trailer = currentTrailer
                return true
            }
            val prev = (currentTrailer["Prev"] as? PdfObj.Num)?.value?.toLong()
            offset = prev
        }
        return trailer != null && rootRef != null
    }

    private fun parseClassicXref(offset: Long): PdfObj.Dict? {
        val pos = offset + 4
        var chunk = readRange(pos, 64 * 1024)
        var cursor = Cursor(chunk, pos)

        fun ensure(minBytes: Int) {
            if (cursor.remaining() < minBytes && cursor.filePos < source.length) {
                val base = cursor.filePos
                chunk = readRange(base, maxOf(minBytes, 64 * 1024))
                cursor = Cursor(chunk, base)
            }
        }

        while (true) {
            ensure(64)
            cursor.skipWs()
            if (cursor.startsWith("trailer")) {
                cursor.pos += 7
                cursor.skipWs()
                ensure(4096)
                val trailerObj = parseObject(cursor, allowStream = false) as? PdfObj.Dict ?: return null
                // Hybrid-reference PDFs may store /XRefStm pointing to compressed object entries.
                val xrefStmOffset = (trailerObj["XRefStm"] as? PdfObj.Num)?.value?.toLong()
                if (xrefStmOffset != null && xrefStmOffset in 0 until source.length) {
                    parseXrefStream(xrefStmOffset)
                }
                return trailerObj
            }
            val firstObj = cursor.readInt() ?: return null
            cursor.skipWs()
            val count = cursor.readInt() ?: return null
            if (count < 0 || count > 1_000_000) return null
            for (i in 0 until count) {
                ensure(32)
                cursor.skipWs()
                val entryOffset = cursor.readLong() ?: return null
                cursor.skipWs()
                val gen = cursor.readInt() ?: return null
                cursor.skipWs()
                val type = cursor.readByte()
                if (type == 'n'.code && gen >= 0 && entryOffset in 0 until source.length) {
                    xref.putIfAbsent(firstObj + i, XrefEntry.Uncompressed(entryOffset))
                } else if (type != 'f'.code && type != 'n'.code) {
                    return null
                }
            }
        }
    }

    private fun parseXrefStream(offset: Long): PdfObj.Dict? {
        val obj = readIndirectObjectAt(offset) as? PdfObj.Stream ?: return null
        val dict = obj.dict
        if (dict.name("Type") != "XRef") return null
        val wArr = (dict["W"] as? PdfObj.Arr)?.items ?: return null
        if (wArr.size != 3) return null
        val w0 = (wArr[0] as? PdfObj.Num)?.toInt() ?: return null
        val w1 = (wArr[1] as? PdfObj.Num)?.toInt() ?: return null
        val w2 = (wArr[2] as? PdfObj.Num)?.toInt() ?: return null
        if (w0 !in 0..8 || w1 !in 0..8 || w2 !in 0..8) return null
        val entrySize = w0 + w1 + w2
        if (entrySize <= 0) return null

        val data = decodeStream(obj) ?: return null
        val size = dict.int("Size") ?: return null
        val indexItems = (dict["Index"] as? PdfObj.Arr)?.items
        val ranges = if (indexItems != null && indexItems.size >= 2 && indexItems.size % 2 == 0) {
            buildList {
                for (i in indexItems.indices step 2) {
                    val start = (indexItems[i] as? PdfObj.Num)?.toInt() ?: return null
                    val count = (indexItems[i + 1] as? PdfObj.Num)?.toInt() ?: return null
                    if (count >= 0) add(start to count)
                }
            }
        } else {
            listOf(0 to size)
        }

        var cursor = 0
        for ((start, count) in ranges) {
            for (i in 0 until count) {
                if (cursor + entrySize > data.size) break
                val type = if (w0 == 0) 1L else readBigEndian(data, cursor, w0)
                val f2 = if (w1 == 0) 0L else readBigEndian(data, cursor + w0, w1)
                val f3 = if (w2 == 0) 0L else readBigEndian(data, cursor + w0 + w1, w2)
                cursor += entrySize
                val objNum = start + i
                when (type) {
                    1L -> if (f2 in 0 until source.length) {
                        xref.putIfAbsent(objNum, XrefEntry.Uncompressed(f2))
                    }
                    2L -> if (f2 > 0 && f3 >= 0) {
                        xref.putIfAbsent(objNum, XrefEntry.Compressed(f2.toInt(), f3.toInt()))
                    }
                }
            }
        }
        return dict
    }

    private fun readBigEndian(data: ByteArray, offset: Int, width: Int): Long {
        var value = 0L
        for (i in 0 until width) {
            value = (value shl 8) or (data[offset + i].toLong() and 0xFFL)
        }
        return value
    }

    private fun resolve(obj: PdfObj?): PdfObj? {
        var current = obj
        var hops = 0
        while (current is PdfObj.Ref && hops++ < 16) {
            current = loadObject(current.num)
        }
        return current
    }

    private fun loadObject(num: Int): PdfObj? {
        objectCache[num]?.let { return it }
        val entry = xref[num] ?: return null
        val loaded = when (entry) {
            is XrefEntry.Uncompressed -> readIndirectObjectAt(entry.offset)
            is XrefEntry.Compressed -> loadFromObjStm(entry.objStmNum)?.get(num)
        } ?: return null
        if (objectCache.size < PDF_MAX_TREE_NODES) {
            objectCache[num] = loaded
        }
        return loaded
    }

    private fun loadFromObjStm(objStmNum: Int): Map<Int, PdfObj>? {
        objStmCache[objStmNum]?.let { return it }
        val stream = loadObject(objStmNum) as? PdfObj.Stream ?: return null
        if (stream.dict.name("Type") != "ObjStm") return null
        val n = stream.dict.int("N") ?: return null
        val first = stream.dict.int("First") ?: return null
        if (n <= 0 || n > 100_000 || first < 0) return null
        val data = decodeStream(stream) ?: return null
        if (first > data.size) return null

        val headerCursor = Cursor(data, 0, end = first)
        val entries = ArrayList<Pair<Int, Int>>(minOf(n, 4096))
        repeat(n) {
            headerCursor.skipWs()
            val num = headerCursor.readInt() ?: return@repeat
            headerCursor.skipWs()
            val relOffset = headerCursor.readInt() ?: return@repeat
            if (relOffset >= 0 && first + relOffset < data.size) {
                entries.add(num to (first + relOffset))
            }
        }
        val map = HashMap<Int, PdfObj>(entries.size)
        for ((num, off) in entries) {
            val c = Cursor(data, 0, start = off)
            val parsed = parseObject(c, allowStream = false)
            if (parsed != null) map[num] = parsed
        }
        objStmCache[objStmNum] = map
        return map
    }

    private fun readIndirectObjectAt(offset: Long): PdfObj? {
        if (offset < 0 || offset >= source.length) return null
        val len = minOf(PDF_MAX_OBJECT_BYTES.toLong(), source.length - offset, 64L * 1024).toInt()
        val buf = readRange(offset, len)
        val cursor = Cursor(buf, offset)
        cursor.skipWs()
        cursor.readInt() ?: return null
        cursor.skipWs()
        cursor.readInt() ?: return null
        cursor.skipWs()
        if (!cursor.startsWith("obj")) return null
        cursor.pos += 3
        cursor.skipWs()
        val obj = parseObject(cursor, allowStream = true, fullObjectOffset = offset)
        return obj
    }

    private fun decodeStream(stream: PdfObj.Stream): ByteArray? {
        if (stream.length <= 0 || stream.length > PDF_MAX_STREAM_BYTES) return null
        if (stream.dataOffset < 0 || stream.dataOffset + stream.length > source.length) return null
        val raw = readRange(stream.dataOffset, stream.length)
        val filterObj = resolve(stream.dict["Filter"])
        val filters = when (filterObj) {
            is PdfObj.Name -> listOf(filterObj.value)
            is PdfObj.Arr -> filterObj.items.mapNotNull { (resolve(it) as? PdfObj.Name)?.value }
            null -> emptyList()
            else -> return null
        }
        var data = raw
        for (filter in filters) {
            data = when (filter) {
                "FlateDecode", "Fl" -> inflateBounded(data) ?: return null
                else -> return null
            }
        }
        val decodeParms = resolve(stream.dict["DecodeParms"])
        val parms = when (decodeParms) {
            is PdfObj.Dict -> decodeParms
            is PdfObj.Arr -> decodeParms.items.firstOrNull()?.let { resolve(it) as? PdfObj.Dict }
            else -> null
        }
        val predictor = parms?.int("Predictor") ?: 1
        if (predictor in 10..15) {
            val columns = parms?.int("Columns") ?: 1
            val colors = parms?.int("Colors") ?: 1
            val bpc = parms?.int("BitsPerComponent") ?: 8
            data = applyPngPredictor(data, columns, colors, bpc) ?: return null
        } else if (predictor == 2) {
            val columns = parms?.int("Columns") ?: 1
            val colors = parms?.int("Colors") ?: 1
            val bpc = parms?.int("BitsPerComponent") ?: 8
            data = applyTiffPredictor(data, columns, colors, bpc) ?: return null
        }
        return data
    }

    private fun inflateBounded(input: ByteArray): ByteArray? = try {
        InflaterInputStream(ByteArrayInputStream(input)).use { inflater ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val read = inflater.read(buf)
                if (read < 0) break
                total += read
                if (total > PDF_MAX_STREAM_BYTES) return null
                out.write(buf, 0, read)
            }
            out.toByteArray()
        }
    } catch (_: Exception) {
        null
    }

    private fun applyPngPredictor(data: ByteArray, columns: Int, colors: Int, bpc: Int): ByteArray? {
        if (columns <= 0 || colors <= 0 || bpc <= 0) return null
        val bytesPerPixel = ((colors * bpc + 7) / 8).coerceAtLeast(1)
        val rowLength = (columns * colors * bpc + 7) / 8
        val stride = rowLength + 1
        if (rowLength <= 0 || data.size % stride != 0) return null
        val rows = data.size / stride
        val out = ByteArray(rows * rowLength)
        for (r in 0 until rows) {
            val filter = data[r * stride].toInt() and 0xFF
            val srcBase = r * stride + 1
            val dstBase = r * rowLength
            for (c in 0 until rowLength) {
                val raw = data[srcBase + c].toInt() and 0xFF
                val left = if (c >= bytesPerPixel) out[dstBase + c - bytesPerPixel].toInt() and 0xFF else 0
                val up = if (r > 0) out[dstBase - rowLength + c].toInt() and 0xFF else 0
                val upLeft = if (r > 0 && c >= bytesPerPixel) out[dstBase - rowLength + c - bytesPerPixel].toInt() and 0xFF else 0
                val value = when (filter) {
                    0 -> raw
                    1 -> raw + left
                    2 -> raw + up
                    3 -> raw + (left + up) / 2
                    4 -> raw + paeth(left, up, upLeft)
                    else -> return null
                }
                out[dstBase + c] = (value and 0xFF).toByte()
            }
        }
        return out
    }

    private fun applyTiffPredictor(data: ByteArray, columns: Int, colors: Int, bpc: Int): ByteArray? {
        if (bpc != 8 || columns <= 0 || colors <= 0) return null
        val rowLength = columns * colors
        if (rowLength <= 0 || data.size % rowLength != 0) return null
        val out = data.copyOf()
        val rows = data.size / rowLength
        for (r in 0 until rows) {
            val base = r * rowLength
            for (c in colors until rowLength) {
                out[base + c] = ((out[base + c].toInt() + out[base + c - colors].toInt()) and 0xFF).toByte()
            }
        }
        return out
    }

    private fun paeth(a: Int, b: Int, c: Int): Int {
        val p = a + b - c
        val pa = kotlin.math.abs(p - a)
        val pb = kotlin.math.abs(p - b)
        val pc = kotlin.math.abs(p - c)
        return when {
            pa <= pb && pa <= pc -> a
            pb <= pc -> b
            else -> c
        }
    }

    private fun indexPages(node: PdfObj.Dict, visited: MutableSet<Int>, depth: Int) {
        if (depth > PDF_MAX_TREE_DEPTH || pageIndexByObj.size >= PDF_MAX_TREE_NODES) return
        val kids = resolve(node["Kids"]) as? PdfObj.Arr ?: return
        for (kidRef in kids.items) {
            val objNum = (kidRef as? PdfObj.Ref)?.num
            if (objNum != null && !visited.add(objNum)) continue
            val kid = resolve(kidRef) as? PdfObj.Dict ?: continue
            val type = kid.name("Type")
            if (type == "Page" || (type == null && kid["Kids"] == null)) {
                if (objNum != null && !pageIndexByObj.containsKey(objNum)) {
                    pageIndexByObj[objNum] = pageIndexByObj.size
                }
            } else if (type == "Pages" || kid["Kids"] != null) {
                indexPages(kid, visited, depth + 1)
            }
        }
    }

    private fun walkOutline(
        first: PdfObj,
        level: Int,
        root: PdfObj.Dict,
        visited: MutableSet<Int>,
        out: MutableList<PdfOutlineItem>,
    ) {
        if (level > PDF_MAX_OUTLINE_DEPTH) return
        var currentRef: PdfObj? = first
        while (currentRef != null && out.size < PDF_MAX_OUTLINE_ITEMS) {
            val refNum = (currentRef as? PdfObj.Ref)?.num
            if (refNum != null && !visited.add(refNum)) break
            val item = resolve(currentRef) as? PdfObj.Dict ?: break
            val titleObj = resolve(item["Title"])
            val title = (titleObj as? PdfObj.Str)?.let { decodePdfString(it.bytes) }?.trim().orEmpty()
            val page = resolveDestinationPage(item, root)
            if (title.isNotEmpty() && page != null) {
                out.add(PdfOutlineItem(title = title, page = page, level = level))
            }
            val child = item["First"]
            if (child != null && level < PDF_MAX_OUTLINE_DEPTH) {
                walkOutline(child, level + 1, root, visited, out)
            }
            currentRef = item["Next"]
        }
    }

    private fun resolveDestinationPage(item: PdfObj.Dict, root: PdfObj.Dict): Int? {
        val directDest = item["Dest"]
        if (directDest != null) return resolveDestObject(directDest, root)
        val action = resolve(item["A"]) as? PdfObj.Dict ?: return null
        if (action.name("S") != "GoTo") return null
        val actionDest = action["D"] ?: return null
        return resolveDestObject(actionDest, root)
    }

    private fun resolveDestObject(destObj: PdfObj, root: PdfObj.Dict): Int? {
        val resolved = resolve(destObj) ?: return null
        return when (resolved) {
            is PdfObj.Arr -> {
                val pageRef = resolved.items.firstOrNull() as? PdfObj.Ref ?: return null
                pageIndexByObj[pageRef.num]
            }
            is PdfObj.Dict -> {
                val d = resolved["D"] ?: return null
                resolveDestObject(d, root)
            }
            is PdfObj.Str -> {
                val key = resolved.bytes.toString(Charsets.ISO_8859_1)
                val target = namedDestinations(root)[key] ?: namedDestinations(root)[decodePdfString(resolved.bytes)] ?: return null
                resolveDestObject(target, root)
            }
            is PdfObj.Name -> {
                val target = namedDestinations(root)[resolved.value] ?: return null
                resolveDestObject(target, root)
            }
            else -> null
        }
    }

    private fun namedDestinations(root: PdfObj.Dict): Map<String, PdfObj> {
        cachedNamedDests?.let { return it }
        val result = HashMap<String, PdfObj>()
        val destsDict = resolve(root["Dests"]) as? PdfObj.Dict
        if (destsDict != null) {
            for ((name, value) in destsDict.map) {
                result[name] = value
            }
        }
        val namesDict = resolve(root["Names"]) as? PdfObj.Dict
        val destsTree = resolve(namesDict?.get("Dests")) as? PdfObj.Dict
        if (destsTree != null) {
            readNameTree(destsTree, result, HashSet(), 0)
        }
        cachedNamedDests = result
        return result
    }

    private fun readNameTree(node: PdfObj.Dict, out: MutableMap<String, PdfObj>, visited: MutableSet<Int>, depth: Int) {
        if (depth > PDF_MAX_TREE_DEPTH || out.size >= PDF_MAX_TREE_NODES) return
        val namesArr = resolve(node["Names"]) as? PdfObj.Arr
        if (namesArr != null) {
            var i = 0
            while (i + 1 < namesArr.items.size && out.size < PDF_MAX_TREE_NODES) {
                val keyObj = resolve(namesArr.items[i])
                val valueObj = namesArr.items[i + 1]
                if (keyObj is PdfObj.Str) {
                    out[keyObj.bytes.toString(Charsets.ISO_8859_1)] = valueObj
                    val decoded = decodePdfString(keyObj.bytes)
                    if (decoded.isNotEmpty()) out.putIfAbsent(decoded, valueObj)
                }
                i += 2
            }
        }
        val kids = resolve(node["Kids"]) as? PdfObj.Arr ?: return
        for (kidRef in kids.items) {
            val objNum = (kidRef as? PdfObj.Ref)?.num
            if (objNum != null && !visited.add(objNum)) continue
            val kid = resolve(kidRef) as? PdfObj.Dict ?: continue
            readNameTree(kid, out, visited, depth + 1)
        }
    }

    private fun parseObject(cursor: Cursor, allowStream: Boolean, fullObjectOffset: Long? = null): PdfObj? {
        cursor.skipWs()
        if (cursor.isEof()) return null
        val ch = cursor.peek()
        val obj: PdfObj = when {
            ch == '<'.code && cursor.peek(1) == '<'.code -> parseDict(cursor) ?: return null
            ch == '<'.code -> parseHexString(cursor) ?: return null
            ch == '('.code -> parseLiteralString(cursor)
            ch == '['.code -> parseArray(cursor) ?: return null
            ch == '/'.code -> parseName(cursor) ?: return null
            cursor.startsWith("true") && isDelimiterOrWs(cursor.peek(4)) -> {
                cursor.pos += 4; PdfObj.Bool(true)
            }
            cursor.startsWith("false") && isDelimiterOrWs(cursor.peek(5)) -> {
                cursor.pos += 5; PdfObj.Bool(false)
            }
            cursor.startsWith("null") && isDelimiterOrWs(cursor.peek(4)) -> {
                cursor.pos += 4; PdfObj.Null
            }
            isNumberStart(ch) -> {
                val first = cursor.readNumber() ?: return null
                val saved = cursor.pos
                cursor.skipWs()
                if (first.isInt && first.value >= 0) {
                    val second = cursor.readNumber()
                    if (second != null && second.isInt && second.value >= 0) {
                        cursor.skipWs()
                        if (cursor.peek() == 'R'.code && isDelimiterOrWs(cursor.peek(1))) {
                            cursor.pos += 1
                            return PdfObj.Ref(first.value.toInt(), second.value.toInt())
                        }
                    }
                }
                cursor.pos = saved
                PdfObj.Num(first.value)
            }
            else -> return null
        }
        if (allowStream && obj is PdfObj.Dict) {
            cursor.skipWs()
            if (cursor.startsWith("stream")) {
                cursor.pos += 6
                val next = cursor.peek()
                if (next == '\r'.code) {
                    cursor.pos++
                    if (cursor.peek() == '\n'.code) cursor.pos++
                } else if (next == '\n'.code) {
                    cursor.pos++
                }
                val streamDataOffset = cursor.filePos
                val lengthObj = obj["Length"]
                val length = (resolve(lengthObj) as? PdfObj.Num)?.toInt() ?: return obj
                if (fullObjectOffset != null && length >= 0) {
                    return PdfObj.Stream(obj, streamDataOffset, length)
                }
            }
        }
        return obj
    }

    private fun parseDict(cursor: Cursor): PdfObj.Dict? {
        cursor.pos += 2
        val map = LinkedHashMap<String, PdfObj>()
        var count = 0
        while (count++ < 4096) {
            cursor.skipWs()
            if (cursor.isEof()) return null
            if (cursor.peek() == '>'.code && cursor.peek(1) == '>'.code) {
                cursor.pos += 2
                return PdfObj.Dict(map)
            }
            val key = parseName(cursor) ?: return null
            val value = parseObject(cursor, allowStream = false) ?: return null
            map[key.value] = value
        }
        return null
    }

    private fun parseArray(cursor: Cursor): PdfObj.Arr? {
        cursor.pos++
        val items = ArrayList<PdfObj>()
        var count = 0
        while (count++ < 8192) {
            cursor.skipWs()
            if (cursor.isEof()) return null
            if (cursor.peek() == ']'.code) {
                cursor.pos++
                return PdfObj.Arr(items)
            }
            items.add(parseObject(cursor, allowStream = false) ?: return null)
        }
        return null
    }

    private fun parseName(cursor: Cursor): PdfObj.Name? {
        if (cursor.peek() != '/'.code) return null
        cursor.pos++
        val sb = StringBuilder()
        while (!cursor.isEof()) {
            val b = cursor.peek()
            if (isDelimiterOrWs(b)) break
            cursor.pos++
            if (b == '#'.code && cursor.remaining() >= 2) {
                val h1 = hexDigit(cursor.peek())
                val h2 = hexDigit(cursor.peek(1))
                if (h1 >= 0 && h2 >= 0) {
                    cursor.pos += 2
                    sb.append(((h1 shl 4) or h2).toChar())
                    continue
                }
            }
            sb.append(b.toChar())
        }
        return PdfObj.Name(sb.toString())
    }

    private fun parseHexString(cursor: Cursor): PdfObj.Str? {
        cursor.pos++
        val out = ByteArrayOutputStream()
        var high = -1
        while (!cursor.isEof()) {
            val b = cursor.readByte()
            if (b == '>'.code) break
            if (isWhitespace(b)) continue
            val d = hexDigit(b)
            if (d < 0) return null
            if (high < 0) {
                high = d
            } else {
                out.write((high shl 4) or d)
                high = -1
            }
        }
        if (high >= 0) out.write(high shl 4)
        return PdfObj.Str(out.toByteArray())
    }

    private fun parseLiteralString(cursor: Cursor): PdfObj.Str {
        cursor.pos++
        val out = ByteArrayOutputStream()
        var depth = 1
        while (!cursor.isEof() && depth > 0) {
            val b = cursor.readByte()
            when (b) {
                '('.code -> { depth++; out.write(b) }
                ')'.code -> { depth--; if (depth > 0) out.write(b) }
                '\\'.code -> {
                    if (cursor.isEof()) break
                    when (val esc = cursor.readByte()) {
                        'n'.code -> out.write('\n'.code)
                        'r'.code -> out.write('\r'.code)
                        't'.code -> out.write('\t'.code)
                        'b'.code -> out.write('\b'.code)
                        'f'.code -> out.write('\u000C'.code)
                        '('.code, ')'.code, '\\'.code -> out.write(esc)
                        '\r'.code -> if (cursor.peek() == '\n'.code) cursor.pos++
                        '\n'.code -> Unit
                        in '0'.code..'7'.code -> {
                            var value = esc - '0'.code
                            repeat(2) {
                                val next = cursor.peek()
                                if (next in '0'.code..'7'.code) {
                                    cursor.pos++
                                    value = (value shl 3) or (next - '0'.code)
                                }
                            }
                            out.write(value and 0xFF)
                        }
                        else -> out.write(esc)
                    }
                }
                '\r'.code -> {
                    if (cursor.peek() == '\n'.code) cursor.pos++
                    out.write('\n'.code)
                }
                else -> out.write(b)
            }
        }
        return PdfObj.Str(out.toByteArray())
    }

    private data class ParsedNumber(val value: Double, val isInt: Boolean)

    private class Cursor(
        private val buf: ByteArray,
        private val baseFileOffset: Long,
        start: Int = 0,
        private val end: Int = buf.size,
    ) {
        var pos: Int = start
        val filePos: Long get() = baseFileOffset + pos

        fun isEof(): Boolean = pos >= end
        fun remaining(): Int = (end - pos).coerceAtLeast(0)
        fun peek(delta: Int = 0): Int = if (pos + delta in startZero until end) buf[pos + delta].toInt() and 0xFF else -1
        fun readByte(): Int = if (pos < end) buf[pos++].toInt() and 0xFF else -1

        fun startsWith(token: String): Boolean {
            if (pos + token.length > end) return false
            for (i in token.indices) {
                if ((buf[pos + i].toInt() and 0xFF) != token[i].code) return false
            }
            return true
        }

        fun skipWs() {
            while (pos < end) {
                val b = buf[pos].toInt() and 0xFF
                if (isWhitespace(b)) {
                    pos++
                } else if (b == '%'.code) {
                    pos++
                    while (pos < end) {
                        val c = buf[pos++].toInt() and 0xFF
                        if (c == '\n'.code || c == '\r'.code) break
                    }
                } else {
                    break
                }
            }
        }

        fun readInt(): Int? = readLong()?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()

        fun readLong(): Long? {
            skipWs()
            var negative = false
            var p = pos
            if (p < end && (buf[p] == '-'.code.toByte() || buf[p] == '+'.code.toByte())) {
                negative = buf[p] == '-'.code.toByte()
                p++
            }
            var digits = 0
            var value = 0L
            while (p < end) {
                val b = buf[p].toInt() and 0xFF
                if (b in '0'.code..'9'.code) {
                    value = value * 10 + (b - '0'.code)
                    digits++
                    p++
                } else {
                    break
                }
            }
            if (digits == 0) return null
            pos = p
            return if (negative) -value else value
        }

        fun readNumber(): ParsedNumber? {
            val start = pos
            var hasDot = false
            var hasDigit = false
            if (pos < end && (buf[pos] == '-'.code.toByte() || buf[pos] == '+'.code.toByte())) pos++
            while (pos < end) {
                val b = buf[pos].toInt() and 0xFF
                when {
                    b in '0'.code..'9'.code -> { hasDigit = true; pos++ }
                    b == '.'.code && !hasDot -> { hasDot = true; pos++ }
                    else -> break
                }
            }
            if (!hasDigit) {
                pos = start
                return null
            }
            val text = String(buf, start, pos - start, Charsets.ISO_8859_1)
            val value = text.toDoubleOrNull() ?: run { pos = start; return null }
            return ParsedNumber(value, !hasDot)
        }

        private val startZero = 0
    }
}

private fun isWhitespace(b: Int): Boolean =
    b == 0 || b == '\t'.code || b == '\n'.code || b == '\u000C'.code || b == '\r'.code || b == ' '.code

private fun isDelimiterOrWs(b: Int): Boolean =
    b < 0 || isWhitespace(b) || b == '('.code || b == ')'.code || b == '<'.code || b == '>'.code ||
        b == '['.code || b == ']'.code || b == '{'.code || b == '}'.code || b == '/'.code || b == '%'.code

private fun isNumberStart(b: Int): Boolean =
    b in '0'.code..'9'.code || b == '+'.code || b == '-'.code || b == '.'.code

private fun hexDigit(b: Int): Int = when (b) {
    in '0'.code..'9'.code -> b - '0'.code
    in 'a'.code..'f'.code -> b - 'a'.code + 10
    in 'A'.code..'F'.code -> b - 'A'.code + 10
    else -> -1
}

private fun decodePdfString(bytes: ByteArray): String {
    if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
        return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE).cleanControlChars()
    }
    if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
        return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE).cleanControlChars()
    }
    if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
        return String(bytes, 3, bytes.size - 3, Charset.forName("UTF-8")).cleanControlChars()
    }
    val sb = StringBuilder(bytes.size)
    for (b in bytes) {
        val code = b.toInt() and 0xFF
        sb.append(PDF_DOC_ENCODING[code])
    }
    return sb.toString().cleanControlChars()
}

private fun String.cleanControlChars(): String = buildString(length) {
    for (ch in this@cleanControlChars) {
        if (ch == '\r' || ch == '\n' || ch == '\t') append(' ')
        else if (ch >= ' ') append(ch)
    }
}.replace(Regex("\\s+"), " ").trim()

/** PDFDocEncoding table (ISO 32000-1, Annex D.2). */
private val PDF_DOC_ENCODING = CharArray(256) { code ->
    when (code) {
        in 0x00..0x17 -> code.toChar()
        0x18 -> '\u02D8'; 0x19 -> '\u02C7'; 0x1A -> '\u02C6'; 0x1B -> '\u02D9'
        0x1C -> '\u02DD'; 0x1D -> '\u02DB'; 0x1E -> '\u02DA'; 0x1F -> '\u02DC'
        in 0x20..0x7E -> code.toChar()
        0x7F -> '\u007F'
        0x80 -> '\u2022'; 0x81 -> '\u2020'; 0x82 -> '\u2021'; 0x83 -> '\u2026'
        0x84 -> '\u2014'; 0x85 -> '\u2013'; 0x86 -> '\u0192'; 0x87 -> '\u2044'
        0x88 -> '\u2039'; 0x89 -> '\u203A'; 0x8A -> '\u2212'; 0x8B -> '\u2030'
        0x8C -> '\u201E'; 0x8D -> '\u201C'; 0x8E -> '\u201D'; 0x8F -> '\u2018'
        0x90 -> '\u2019'; 0x91 -> '\u201A'; 0x92 -> '\u2122'; 0x93 -> '\uFB01'
        0x94 -> '\uFB02'; 0x95 -> '\u0141'; 0x96 -> '\u0152'; 0x97 -> '\u0160'
        0x98 -> '\u0178'; 0x99 -> '\u017D'; 0x9A -> '\u0131'; 0x9B -> '\u0142'
        0x9C -> '\u0153'; 0x9D -> '\u0161'; 0x9E -> '\u017E'; 0x9F -> '\uFFFD'
        0xA0 -> '\u20AC'
        else -> code.toChar()
    }
}
