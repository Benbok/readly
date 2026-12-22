package com.example.readly.feature.reader

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import java.net.URI

/** The Readium percentage points to the viewport start, not the end of the visible page. */
internal suspend fun viewportAtBookEnd(
    navigator: EpubNavigatorFragment,
    lastResource: String,
    paginated: Boolean,
): Boolean? {
    val before = navigator.currentLocator.value
    if (before.href.toString().substringBefore('#') != lastResource) return false
    val raw = try {
        withTimeoutOrNull(500) {
            navigator.evaluateJavascript(END_SCRIPT.replace("__PAGINATED__", paginated.toString()))
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    } ?: return null
    if (navigator.currentLocator.value != before) return null
    return runCatching {
        val data = JSONObject(raw)
        val expected = URI("https://readium/publication/").resolve(lastResource).normalize()
        val actual = URI(data.getString("url")).normalize()
        if (expected.scheme != actual.scheme || expected.host != actual.host || expected.path != actual.path) null
        else data.getBoolean("atEnd")
    }.getOrNull()
}

private val END_SCRIPT = """
    (() => {
      const root = document.scrollingElement;
      if (!root || !root.clientWidth || !root.clientHeight) return null;
      const style = getComputedStyle(document.documentElement);
      const vertical = style.writingMode.startsWith('vertical');
      const horizontal = __PAGINATED__ || vertical;
      let remaining;
      if (horizontal) {
        const max = root.scrollWidth - root.clientWidth;
        if (vertical && style.writingMode === 'vertical-rl') {
          remaining = root.scrollLeft < 0 ? max + root.scrollLeft : root.scrollLeft;
        } else {
          remaining = max - Math.abs(root.scrollLeft);
        }
      } else {
        remaining = root.scrollHeight - root.clientHeight - root.scrollTop;
      }
      return {url: location.href, atEnd: remaining <= 2};
    })()
""".trimIndent()
