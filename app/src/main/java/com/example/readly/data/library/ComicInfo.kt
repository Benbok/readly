package com.example.readly.data.library

import org.xml.sax.Attributes
import org.xml.sax.EntityResolver
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.ext.DefaultHandler2
import java.io.ByteArrayInputStream
import javax.xml.parsers.SAXParserFactory

internal data class ComicInfo(
    val title: String? = null,
    val series: String? = null,
    val number: String? = null,
    val writer: String? = null,
    val penciller: String? = null,
    val mangaRtl: Boolean? = null,
) {
    fun displayTitle(fallback: String): String {
        val cleanSeries = series
        val cleanNumber = number
        val cleanTitle = title
        val base = when {
            cleanSeries != null && cleanNumber != null -> "$cleanSeries #$cleanNumber"
            cleanSeries != null -> cleanSeries
            else -> null
        }
        val combined = when {
            base != null && cleanTitle != null && !cleanTitle.equals(cleanSeries, ignoreCase = true) ->
                "$base — $cleanTitle"
            base != null -> base
            cleanTitle != null -> cleanTitle
            else -> fallback
        }
        return combined.trim().take(MAX_FIELD_CHARS).ifBlank { fallback }
    }

    fun displayAuthor(): String =
        listOfNotNull(writer, penciller)
            .distinctBy { it.lowercase() }
            .joinToString(", ")
            .take(MAX_FIELD_CHARS)

    companion object {
        const val MAX_BYTES = 256 * 1024
        private const val MAX_ELEMENTS = 10_000
        private const val MAX_DEPTH = 32
        private const val MAX_FIELD_CHARS = 240
        private val whitespace = Regex("\\s+")

        fun parse(bytes: ByteArray): ComicInfo? {
            if (bytes.isEmpty() || bytes.size > MAX_BYTES) return null
            return try {
                val factory = SAXParserFactory.newInstance().apply {
                    isNamespaceAware = true
                    isValidating = false
                    runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                    runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                    runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
                    runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
                }
                val handler = Handler()
                val reader = factory.newSAXParser().xmlReader
                reader.entityResolver = EntityResolver { _, _ -> throw SAXException("External entities are not allowed") }
                reader.contentHandler = handler
                runCatching { reader.setProperty("http://xml.org/sax/properties/lexical-handler", handler) }
                reader.parse(InputSource(ByteArrayInputStream(bytes)))
                handler.build()
            } catch (_: Exception) {
                null
            }
        }

        private fun normalize(raw: String): String? =
            raw.replace(whitespace, " ").trim().take(MAX_FIELD_CHARS).takeIf { it.isNotEmpty() }

        private class Handler : DefaultHandler2() {
            private var depth = 0
            private var elements = 0
            private var inComicInfo = false
            private var activeField: String? = null
            private val buffer = StringBuilder()

            private var title: String? = null
            private var series: String? = null
            private var number: String? = null
            private var writer: String? = null
            private var penciller: String? = null
            private var manga: String? = null

            override fun startDTD(name: String?, publicId: String?, systemId: String?) {
                throw SAXException("DTD is not allowed")
            }

            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                depth++
                if (depth > MAX_DEPTH || ++elements > MAX_ELEMENTS) {
                    throw SAXException("ComicInfo XML is too complex")
                }
                val name = localName?.takeIf { it.isNotEmpty() } ?: qName?.substringAfter(':').orEmpty()
                if (depth == 1) {
                    inComicInfo = name.equals("ComicInfo", ignoreCase = true)
                    return
                }
                if (inComicInfo && depth == 2) {
                    activeField = name.lowercase()
                    buffer.setLength(0)
                }
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (activeField == null || length <= 0 || buffer.length >= MAX_FIELD_CHARS * 2) return
                val take = minOf(length, MAX_FIELD_CHARS * 2 - buffer.length)
                buffer.append(ch, start, take)
            }

            override fun endElement(uri: String?, localName: String?, qName: String?) {
                if (inComicInfo && depth == 2 && activeField != null) {
                    val value = normalize(buffer.toString())
                    when (activeField) {
                        "title" -> if (title == null) title = value
                        "series" -> if (series == null) series = value
                        "number" -> if (number == null) number = value
                        "writer" -> if (writer == null) writer = value
                        "penciller" -> if (penciller == null) penciller = value
                        "manga" -> if (manga == null) manga = value
                    }
                    activeField = null
                    buffer.setLength(0)
                }
                if (depth == 1) inComicInfo = false
                depth--
            }

            fun build(): ComicInfo? {
                val rtl = when (manga?.lowercase()) {
                    "yesandrighttoleft" -> true
                    "no" -> false
                    else -> null
                }
                val result = ComicInfo(
                    title = title,
                    series = series,
                    number = number,
                    writer = writer,
                    penciller = penciller,
                    mangaRtl = rtl,
                )
                return result.takeIf {
                    it.title != null || it.series != null || it.number != null ||
                        it.writer != null || it.penciller != null || it.mangaRtl != null
                }
            }
        }
    }
}
