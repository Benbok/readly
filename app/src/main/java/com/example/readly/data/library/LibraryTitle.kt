package com.example.readly.data.library

internal const val MAX_LIBRARY_TITLE_LENGTH = 240

/** Titles are display labels, never filesystem paths. Keep punctuation and internal spaces. */
internal fun normalizedLibraryTitle(input: String): String? = input.trim().takeIf { title ->
    title.isNotEmpty() && title.length <= MAX_LIBRARY_TITLE_LENGTH &&
        title.none { it.isISOControl() || it == '\u2028' || it == '\u2029' }
}
