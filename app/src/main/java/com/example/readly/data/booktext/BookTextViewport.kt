package com.example.readly.data.booktext

import com.example.readly.domain.bookchat.NormalizedText
import com.example.readly.domain.bookchat.TextPosition
import com.example.readly.domain.bookchat.TextRange
import com.example.readly.domain.bookchat.normalizeText
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import java.net.URI

/** Проверенный результат наблюдения за читалкой: граница, видимые диапазоны и, если просили, выделение. */
internal data class AnchorCapture(
    val resource: Int,
    val boundary: TextPosition,
    val visible: List<TextRange>,
    val selection: TextRange? = null,
    val selectionText: String? = null,
)

internal data class BlockReport(
    val selector: String,
    val normalizedText: String,
    val start: Int,
    val end: Int,
    val full: Boolean,
)

internal data class SelectionReport(
    val selector: String,
    val normalizedText: String,
    val start: Int,
    val end: Int,
    val highlight: String,
)

internal data class ViewportReport(
    val resource: Int,
    val first: Int,
    val blocks: List<BlockReport>,
    val selection: SelectionReport?,
)

internal fun parseViewportReport(resource: Int, raw: String): ViewportReport? {
    return try {
        val json = JSONObject(raw)
        val first = json.getInt("first")
        if (first < 0) return null
        val visible = json.getJSONArray("visible")
        val blocks = ArrayList<BlockReport>(visible.length())
        for (index in 0 until visible.length()) {
            val item = visible.getJSONObject(index)
            blocks.add(
                BlockReport(
                    selector = item.getString("selector"),
                    normalizedText = item.getString("text"),
                    start = item.getInt("start"),
                    end = item.getInt("end"),
                    full = item.optBoolean("full", false),
                ),
            )
        }
        if (blocks.isEmpty()) return null
        val selection = json.optJSONObject("selected")?.let { item ->
            SelectionReport(
                selector = item.getString("selector"),
                normalizedText = item.getString("text"),
                start = item.getInt("start"),
                end = item.getInt("end"),
                highlight = item.optString("highlight"),
            )
        }
        ViewportReport(resource, first, blocks, selection)
    } catch (_: Exception) {
        null
    }
}

/**
 * Сопоставляет отчёт браузера с каноническим текстом индекса.
 * Блок без точного совпадения нормализованного текста исключается; если не подтверждается
 * первый видимый блок, граница не определяется и чат не получает область.
 */
internal fun mapViewportReport(index: BookTextIndex, report: ViewportReport, selectionHighlight: String? = null): AnchorCapture? {
    fun resolve(block: BlockReport): Pair<IndexedBlock, NormalizedText>? {
        val bySelector = index.indexedBlockBySelector(report.resource, block.selector)
        val indexed = if (bySelector != null) {
            bySelector
        } else {
            // Запасной путь: однозначное совпадение текста в том же ресурсе (если селекты DOM и парсера разошлись).
            val candidates = index.blocks.filter {
                it.resource == report.resource && it.selector.isNotBlank() && normalizeText(it.text).text == block.normalizedText
            }
            candidates.singleOrNull() ?: return null
        }
        val normalized = normalizeText(indexed.text)
        if (normalized.text != block.normalizedText) return null
        return indexed to normalized
    }
    val first = report.blocks.firstOrNull() ?: return null
    val (firstIndexed, firstNormalized) = resolve(first) ?: return null
    val firstRange = firstNormalized.canonicalRange(first.start, first.end) ?: return null
    val boundary = TextPosition(report.resource, firstIndexed.block, firstRange.first)
    val ranges = ArrayList<TextRange>()
    val verified = HashMap<String, Pair<IndexedBlock, NormalizedText>>()
    verified[first.selector] = firstIndexed to firstNormalized
    ranges.add(TextRange(
        TextPosition(report.resource, firstIndexed.block, firstRange.first),
        TextPosition(report.resource, firstIndexed.block, firstRange.last + 1),
    ))
    for (block in report.blocks.drop(1)) {
        if (verified.containsKey(block.selector)) continue
        val pair = resolve(block) ?: continue
        verified[block.selector] = pair
        val (indexed, normalized) = pair
        val canonical = normalized.canonicalRange(block.start, block.end) ?: continue
        ranges.add(TextRange(
            TextPosition(report.resource, indexed.block, canonical.first),
            TextPosition(report.resource, indexed.block, canonical.last + 1),
        ))
    }
    var selectionRange: TextRange? = null
    var selectionText: String? = null
    val selected = report.selection
    if (selected != null) {
        val pair = verified[selected.selector]
        if (pair != null) {
            val (indexed, normalized) = pair
            val expected = normalizeText(selectionHighlight.orEmpty()).text
            if (expected.isNotEmpty() && selected.normalizedText == expected) {
                val canonical = normalized.canonicalRange(selected.start, selected.end)
                if (canonical != null) {
                    selectionRange = TextRange(
                        TextPosition(report.resource, indexed.block, canonical.first),
                        TextPosition(report.resource, indexed.block, canonical.last + 1),
                    )
                    selectionText = indexed.text.substring(canonical.first, canonical.last + 1)
                }
            }
        }
    }
    return AnchorCapture(report.resource, boundary, ranges, selectionRange, selectionText)
}

internal suspend fun evaluateViewportRaw(nav: EpubNavigatorFragment, paginated: Boolean): String? {
    val script = VIEWPORT_SCRIPT.replace("__PAGINATED__", if (paginated) "true" else "false")
    return withTimeoutOrNull(900) { nav.evaluateJavascript(script) }
}

internal suspend fun captureBookTextViewport(
    nav: EpubNavigatorFragment,
    publication: Publication,
    index: BookTextIndex,
    paginated: Boolean,
    selection: Locator? = null,
): AnchorCapture? {
    val before = nav.currentLocator.value
    val href = before.href.toString().substringBefore('#')
    val resource = publication.readingOrder.indexOfFirst { it.href.toString().substringBefore('#') == href }
    if (resource < 0) return null
    val raw = evaluateViewportRaw(nav, paginated) ?: return null
    if (before != nav.currentLocator.value) return null
    val url = try { JSONObject(raw).getString("url") } catch (_: Exception) { return null }
    val origin = URI("https://readium/publication/")
    val expected = origin.resolve(before.href.toString()).normalize()
    val actual = URI(url).normalize()
    if (expected.scheme != actual.scheme || expected.host != actual.host || expected.path != actual.path) return null
    val report = parseViewportReport(resource, raw) ?: return null
    val highlight = selection?.text?.highlight
    return mapViewportReport(index, report, highlight)
}

/**
 * Возвращает видимый диапазон текста блока в нормализованных смещениях.
 * Скрипт не знает индекс и не принимает решений о допустимости текста — только измеряет вёрстку.
 */
private val VIEWPORT_SCRIPT = """
    (() => {
      const paginated = __PAGINATED__;
      const blocks = [...document.querySelectorAll('p,h1,h2,h3,h4,h5,h6,li,blockquote,pre')];
      const w = document.documentElement.clientWidth, h = document.documentElement.clientHeight;
      const normalize = raw => {
        let out = '', map = [];
        let pending = -1;
        for (let i = 0; i < raw.length; i++) {
          const c = raw[i];
          if (c === '\u200B' || c === '\uFEFF' || c === '\u00AD') continue;
          if (/\s/.test(c)) { if (pending < 0 && out.length) pending = i; continue; }
          if (pending >= 0) { out += ' '; map.push(pending); pending = -1; }
          out += c; map.push(i);
        }
        return {text: out, map};
      };
      const fits = r => r.left >= -1 && r.top >= -1 && r.right <= w + 1 && r.bottom <= h + 1;
      const intersects = r => r.width > 0 && r.height > 0 && r.right > 0 && r.bottom > 0 && r.left < w && r.top < h;
      // Повторяет Element.cssSelector() из jsoup, которым Readium строит cssSelector в Locator.
      function selector(node) {
        function escapeId(s) { return s.replace(/([^a-zA-Z0-9_-])/g, '\\$1'); }
        const id = node.getAttribute && node.getAttribute('id');
        if (id) {
          const escaped = '#' + escapeId(id);
          try {
            const matches = document.querySelectorAll(escaped);
            if (matches.length === 1 && matches[0] === node) return escaped;
          } catch (e) { }
        }
        const parts = [];
        for (let el = node; el && el.nodeType === 1; el = el.parentElement) {
          let seg = el.localName;
          const classes = el.classList ? [...el.classList] : [];
          if (classes.length) seg += '.' + classes.join('.');
          const parent = el.parentElement;
          if (parent && parent.nodeType === 1) {
            let sameTag = 0;
            for (const child of parent.children) if (child.localName === el.localName) sameTag++;
            if (sameTag > 1) {
              let index = 0;
              for (const child of parent.children) { if (child === el) break; index++; }
              seg += ':nth-child(' + (index + 1) + ')';
            }
          }
          parts.unshift(seg);
          if (el.localName === 'html') break;
        }
        return parts.join(' > ');
      }
      function textInfo(node) {
        const walker = document.createTreeWalker(node, NodeFilter.SHOW_TEXT);
        let raw = '', points = [], t;
        while ((t = walker.nextNode())) {
          for (let i = 0; i < t.data.length; i++) points.push([t, i]);
          raw += t.data;
        }
        return {raw, points, ...normalize(raw)};
      }
      function rangeOfRaw(info, from, to) {
        if (from < 0 || to <= from || to > info.points.length) return null;
        const a = info.points[from], b = info.points[to - 1];
        const r = document.createRange();
        try { r.setStart(a[0], a[1]); r.setEnd(b[0], b[1] + 1); } catch (e) { return null; }
        return r;
      }
      function rectOfNormChar(info, k) {
        if (k < 0 || k >= info.map.length) return null;
        for (const d of [0, 1, -1, 2, -2, 3, -3, 4, -4]) {
          const j = k + d;
          if (j < 0 || j >= info.map.length) continue;
          const r = rangeOfRaw(info, info.map[j], info.map[j] + 1);
          if (!r) continue;
          const box = r.getBoundingClientRect();
          if (box && box.height > 0) return box;
        }
        return null;
      }
      function visibleRange(info) {
        const n = info.text.length;
        if (!n) return null;
        const full = rangeOfRaw(info, 0, info.raw.length);
        const boxes = full ? [...full.getClientRects()].filter(r => r.width > 0 && r.height > 0) : [];
        if (!boxes.length || !boxes.some(intersects)) return null;
        if (boxes.every(fits)) return {start: 0, end: n, full: true};
        if (!paginated) {
          let lo = 0, hi = n - 1, first = n;
          while (lo <= hi) {
            const mid = (lo + hi) >> 1;
            const b = rectOfNormChar(info, mid);
            if (!b) { lo = mid + 1; continue; }
            if (b.bottom > 0) { first = mid; hi = mid - 1; } else lo = mid + 1;
          }
          lo = 0; hi = n - 1; let last = -1;
          while (lo <= hi) {
            const mid = (lo + hi) >> 1;
            const b = rectOfNormChar(info, mid);
            if (!b) { hi = mid - 1; continue; }
            if (b.top < h) { last = mid; lo = mid + 1; } else hi = mid - 1;
          }
          if (first >= n || last < first) return {start: 0, end: 0, full: false};
          return {start: first, end: last + 1, full: false};
        }
        let start = -1, last = -1, bestStart = -1, bestLast = -1;
        for (let k = 0; k < n; k++) {
          const b = rectOfNormChar(info, k);
          const vis = !!b && b.right > 0 && b.bottom > 0 && b.left < w && b.top < h;
          if (vis) {
            if (start < 0) start = k;
            last = k;
          } else if (start >= 0) {
            if (last - start > bestLast - bestStart) { bestStart = start; bestLast = last; }
            start = -1; last = -1;
          }
        }
        if (start >= 0 && last - start > bestLast - bestStart) { bestStart = start; bestLast = last; }
        if (bestStart < 0) return {start: 0, end: 0, full: false};
        return {start: bestStart, end: bestLast + 1, full: false};
      }
      const sel = window.getSelection();
      const selectedRange = sel && sel.rangeCount === 1 && !sel.isCollapsed ? sel.getRangeAt(0) : null;
      const visible = [];
      let first = -1, selected = null;
      for (let order = 0; order < blocks.length; order++) {
        const node = blocks[order];
        if (!node.getClientRects().length || getComputedStyle(node).visibility !== 'visible') continue;
        const box = node.getBoundingClientRect();
        if (!(box.width > 0 && box.height > 0 && box.right > 0 && box.bottom > 0 && box.left < w && box.top < h)) continue;
        if (node.querySelector('p,h1,h2,h3,h4,h5,h6,li,blockquote,pre')) continue;
        if (node.querySelector('script,style,[hidden]')) continue;
        const info = textInfo(node);
        if (!info.text) continue;
        const vr = visibleRange(info);
        if (!vr || vr.end <= vr.start) continue;
        if (first === -1) first = order;
        if (visible.length < 24) visible.push({order, selector: selector(node), text: info.text, start: vr.start, end: vr.end, full: vr.full});
        if (selectedRange && node.contains(selectedRange.startContainer) && node.contains(selectedRange.endContainer)) {
          const rawOffset = (container, offset) => {
            let total = 0;
            for (const p of info.points) {
              if (p[0] === container) return total + Math.min(offset, p[0].data.length);
              total += p[0].data.length;
            }
            return -1;
          };
          const rs = rawOffset(selectedRange.startContainer, selectedRange.startOffset);
          const re = rawOffset(selectedRange.endContainer, selectedRange.endOffset);
          if (rs >= 0 && re > rs) {
            let ns = -1, ne = -1;
            for (let k = 0; k < info.map.length; k++) {
              const r = info.map[k];
              if (r >= rs && r < re) { if (ns < 0) ns = k; ne = k + 1; }
            }
            const sboxes = [...selectedRange.getClientRects()].filter(r => r.width > 0 && r.height > 0);
            if (ns >= 0 && ne > ns && sboxes.length && sboxes.every(fits)) {
              selected = {order, selector: selector(node), text: info.text.slice(ns, ne), start: ns, end: ne, highlight: sel.toString()};
            }
          }
        }
      }
      return {url: location.href, first, visible, selected};
    })()
""".trimIndent()
