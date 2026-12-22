package com.example.readly.data.booktext

import com.example.readly.domain.bookchat.TextPosition

/** WordReading uses the original UTF-16 offset, not progression within the resource. */
internal fun resolveInfothequeWord(
    index: BookTextIndex, order: List<String>, href: String, selector: String?, offset: Int?,
    word: String, before: String, after: String,
): TextPosition? {
    if (offset == null || offset < 0 || word.isBlank()) return null
    val path = href.substringBefore('#')
    val resource = order.indices.singleOrNull { order[it].substringBefore('#') == path } ?: return null
    val match = index.blocks.singleOrNull { block ->
        block.resource == resource && (selector.isNullOrBlank() || selector == block.selector) &&
            offset in before.length..block.text.length &&
            block.text.startsWith(before + word + after, offset - before.length)
    } ?: return null
    return TextPosition(resource, match.block, offset + word.length)
}
