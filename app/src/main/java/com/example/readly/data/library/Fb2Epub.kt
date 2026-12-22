package com.example.readly.data.library

import android.graphics.BitmapFactory
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Converts once at import. The stored XHTML paths and IDs must stay stable for saved Locators. */
internal object Fb2Epub {
    const val MAX_SOURCE_BYTES = 24L * 1024 * 1024
    private const val FB2 = "http://www.gribuser.ru/xml/fictionbook/2.0"
    private const val XLINK = "http://www.w3.org/1999/xlink"
    private const val EPUB = "http://www.idpf.org/2007/ops"
    private const val XHTML = "http://www.w3.org/1999/xhtml"

    fun convert(source: File, target: File, id: String, fallbackTitle: String) {
        val book = parse(source)
        val info = book.child("description")?.child("title-info")
        val title = info?.child("book-title")?.text()?.trim().orEmpty().ifBlank { fallbackTitle }
        val language = info?.child("lang")?.text()?.trim().orEmpty().ifBlank { "und" }
        val authors = info?.elements()?.filter { it.name == "author" }?.mapNotNull { author ->
            listOf("first-name", "middle-name", "last-name").mapNotNull { author.child(it)?.text()?.trim() }
                .filter(String::isNotBlank).joinToString(" ")
                .ifBlank { author.child("nickname")?.text()?.trim().orEmpty() }.takeIf(String::isNotBlank)
        }.orEmpty()
        val chapters = book.elements().filter { it.name == "body" }.flatMap { body ->
            buildList {
                val intro = mutableListOf<Node>()
                for (element in body.elements()) {
                    if (element.name == "section") {
                        if (intro.isNotEmpty()) { add(intro.toList()); intro.clear() }
                        add(listOf(element))
                    } else intro.add(element)
                }
                if (intro.isNotEmpty()) add(intro.toList())
            }
        }
        if (chapters.none { nodes -> nodes.any(Node::hasReadingText) }) throw IOException("FB2 has no reading text")

        val anchors = mutableMapOf<Node, String>()
        val links = mutableMapOf<String, String>()
        fun index(node: Node, chapter: String) {
            if (node.name == "section" || node.id != null) {
                val anchor = "n${anchors.size}"
                anchors[node] = anchor
                node.id?.let { links.putIfAbsent(it, "$chapter#$anchor") }
            }
            node.elements().forEach { index(it, chapter) }
        }
        chapters.forEachIndexed { i, nodes -> nodes.forEach { index(it, chapter(i)) } }

        ZipOutputStream(target.outputStream().buffered()).use { zip ->
            val mime = "application/epub+zip".toByteArray()
            zip.putNextEntry(ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = mime.size.toLong()
                compressedSize = size
                crc = CRC32().apply { update(mime) }.value
            })
            zip.write(mime)
            zip.closeEntry()
            zip.entry("META-INF/container.xml", """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")

            val images = mutableMapOf<String, Image>()
            for (binary in book.elements().filter { it.name == "binary" }) {
                val key = binary.id ?: continue
                if (key in images) continue
                val image = image(binary, images.size) ?: continue
                val bytes = decodeImage(binary) ?: continue
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outMimeType != image.mime || bounds.outWidth !in 1..6000 || bounds.outHeight !in 1..6000 ||
                    bounds.outWidth.toLong() * bounds.outHeight > 16_000_000) continue
                zip.entry(image.path, bytes)
                images[key] = image
            }
            val cover = images[info?.child("coverpage")?.child("image")?.reference]
            val renderer = Renderer(anchors, links, images)
            chapters.forEachIndexed { i, nodes ->
                val label = nodes.firstOrNull()?.heading().orEmpty().ifBlank { title }
                zip.entry(chapter(i), xhtml(label, language, buildString {
                    nodes.forEach { with(renderer) { render(it, chapter(i), 1) } }
                }))
            }
            val toc = buildString {
                chapters.forEachIndexed { i, nodes -> nodes.forEach { append(toc(it, chapter(i), anchors)) } }
            }.ifBlank { "<li><a href=\"${chapter(0)}\">${xml(title)}</a></li>" }
            zip.entry("nav.xhtml", xhtml(title, language, """<nav epub:type="toc"><ol>$toc</ol></nav>"""))
            zip.entry("book.opf", buildString {
                append("""<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/">""")
                append("<dc:identifier id=\"id\">urn:uuid:$id</dc:identifier><dc:title>${xml(title)}</dc:title><dc:language>${xml(language)}</dc:language>")
                authors.forEach { append("<dc:creator>${xml(it)}</dc:creator>") }
                // Internal rendition; a fixed timestamp keeps it independent of the import clock.
                append("""<meta property="dcterms:modified">2000-01-01T00:00:00Z</meta></metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>""")
                chapters.indices.forEach { append("""<item id="c$it" href="${chapter(it)}" media-type="application/xhtml+xml"/>""") }
                images.values.forEach { image ->
                    append("""<item id="${image.id}" href="${image.path}" media-type="${image.mime}"""")
                    if (image == cover) append(""" properties="cover-image"""")
                    append("/>")
                }
                append("</manifest><spine>")
                chapters.indices.forEach { append("""<itemref idref="c$it"/>""") }
                append("</spine></package>")
            })
        }
    }

    private fun parse(source: File): Node = try {
        source.inputStream().buffered().use { input ->
            val parser = Xml.newPullParser().apply {
                setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
                setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
                setInput(input, null)
            }
            val stack = ArrayDeque<Node>()
            var root: Node? = null
            var elements = 0
            do {
                when (parser.nextToken()) {
                    XmlPullParser.START_TAG -> {
                        if (parser.depth > 64 || ++elements > 150_000) throw IOException("FB2 is too complex")
                        val name = parser.name.takeIf { parser.namespace.isEmpty() || parser.namespace == FB2 }.orEmpty()
                        val node = Node(name, parser.getAttributeValue("", "id"),
                            parser.getAttributeValue(XLINK, "href") ?: parser.getAttributeValue("", "href"),
                            parser.getAttributeValue("", "content-type"), parser.getAttributeValue("", "alt"))
                        if (stack.isEmpty()) {
                            if (root != null || name != "FictionBook") throw IOException("Not an FB2 document")
                            root = node
                        } else stack.last().content.add(node)
                        stack.addLast(node)
                    }
                    XmlPullParser.END_TAG -> stack.removeLast()
                    XmlPullParser.DOCDECL -> throw IOException("Document type declarations are not allowed in FB2")
                    XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> {
                        val text = parser.text ?: throw IOException("Unknown XML entity in FB2")
                        if (stack.isNotEmpty()) stack.last().content.add(text)
                        else if (text.isNotBlank()) throw IOException("Text outside the FB2 root")
                    }
                }
            } while (parser.eventType != XmlPullParser.END_DOCUMENT)
            root ?: throw IOException("Empty FB2 document")
        }
    } catch (invalid: XmlPullParserException) {
        throw IOException("Invalid FB2 XML", invalid)
    }

    private class Node(val name: String, val id: String?, val href: String?, val mime: String?, val alt: String?) {
        val content = mutableListOf<Any>()
        val reference: String? get() = href?.takeIf { it.startsWith('#') }?.substring(1)
        fun elements() = content.filterIsInstance<Node>()
        fun child(name: String) = elements().firstOrNull { it.name == name }
        fun heading() = (if (name == "title") this else child("title"))?.elements()
            ?.joinToString(" ") { it.text().trim() }.orEmpty().trim()
        fun text(): String = buildString { appendText(this) }
        private fun appendText(out: StringBuilder) { content.forEach { if (it is Node) it.appendText(out) else out.append(it) } }
        fun hasReadingText(): Boolean = name !in nonContent && content.any {
            if (it is Node) it.hasReadingText() else (it as String).isNotBlank()
        }
    }

    private data class Image(val id: String, val path: String, val mime: String)
    private fun image(binary: Node, index: Int): Image? {
        val suffix = when (binary.mime) {
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "image/gif" -> "gif"
            else -> return null
        }
        return Image("im$index", "im$index.$suffix", binary.mime)
    }

    private fun decodeImage(binary: Node): ByteArray? = try {
        val base64 = binary.text().filterNot(Char::isWhitespace)
        Base64.getDecoder().decode(base64)
    } catch (_: IllegalArgumentException) {
        null
    }

    private class Renderer(val anchors: Map<Node, String>, val links: Map<String, String>, val images: Map<String, Image>) {
        fun StringBuilder.render(node: Node, chapter: String, depth: Int) {
            if (node.name in nonContent) return
            val id = anchors[node]?.let { " id=\"$it\"" }.orEmpty()
            if (node.name == "image") {
                images[node.reference]?.let { append("<img$id src=\"${it.path}\" alt=\"${xml(node.alt.orEmpty())}\"/>") }
                return
            }
            if (node.name == "empty-line") { append("<br$id/>"); return }
            // Only emit known safe elements and local references; never copy attributes/styles wholesale.
            val tag = when (node.name) {
                "section" -> "section"
                "title" -> "h${depth.coerceIn(1, 6)}"
                "subtitle" -> "h${(depth + 1).coerceIn(2, 6)}"
                "p", "v", "text-author" -> "p"
                "emphasis" -> "em"
                "strikethrough" -> "s"
                "strong", "code", "sup", "sub", "table", "tr", "td", "th" -> node.name
                "cite", "epigraph" -> "blockquote"
                "poem", "stanza", "annotation" -> "div"
                "a" -> if (links[node.reference] != null) "a" else "span"
                else -> "span"
            }
            val href = if (tag == "a") " href=\"${links.getValue(node.reference!!).let { if (it.startsWith("$chapter#")) it.removePrefix(chapter) else it }}\"" else ""
            append("<$tag$id$href>")
            var titleLine = 0
            node.content.forEach { child ->
                when {
                    child is String -> append(xml(child))
                    node.name == "title" && child is Node && child.name == "p" -> {
                        anchors[child]?.let { append("<span id=\"$it\"></span>") }
                        if (titleLine++ > 0) append("<br/>")
                        child.content.forEach { if (it is Node) render(it, chapter, depth) else append(xml(it as String)) }
                    }
                    child is Node -> render(child, chapter, if (node.name == "section" && child.name == "section") depth + 1 else depth)
                }
            }
            append("</$tag>")
        }
    }

    private val nonContent = setOf("", "binary", "description", "stylesheet", "script", "style")
    private fun chapter(index: Int) = "chapter-$index.xhtml"
    private fun toc(node: Node, chapter: String, anchors: Map<Node, String>): String {
        if (node.name != "section") return ""
        val children = node.elements().joinToString("") { toc(it, chapter, anchors) }
        val heading = node.heading().ifBlank { return children }
        return "<li><a href=\"$chapter#${anchors.getValue(node)}\">${xml(heading)}</a>" +
            (if (children.isEmpty()) "" else "<ol>$children</ol>") + "</li>"
    }

    private fun xhtml(title: String, language: String, body: String) =
        """<html xmlns="$XHTML" xmlns:epub="$EPUB" xml:lang="${xml(language)}"><head><title>${xml(title)}</title></head><body>$body</body></html>"""

    private fun xml(text: String): String = buildString(text.length) {
        text.forEach { char -> append(when (char) { '&' -> "&amp;"; '<' -> "&lt;"; '>' -> "&gt;"; '"' -> "&quot;"; else -> char }) }
    }

    private fun ZipOutputStream.entry(path: String, text: String) = entry(path, text.toByteArray(Charsets.UTF_8))
    private fun ZipOutputStream.entry(path: String, bytes: ByteArray) {
        putNextEntry(ZipEntry(path))
        write(bytes)
        closeEntry()
    }
}
