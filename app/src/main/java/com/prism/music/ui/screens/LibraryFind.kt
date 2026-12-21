package com.prism.music.ui.screens

/** From how many entries a Library tab gets its search field (#357): a short list is read at a glance. */
internal const val LIBRARY_SEARCH_FROM = 8

/**
 * Whether what's typed is in these names, for filtering a Library tab as you type (#357): every word, anywhere, in any
 * order, without minding capitals or accents ("beyonce" finds "Beyoncé", "ac dc" finds "AC/DC"). A search of only
 * punctuation ("!!!" is a band) goes by the characters themselves.
 */
internal fun libraryMatches(query: String, vararg names: String): Boolean {
    val words = phoneNorm(query).split(' ').filter { it.isNotBlank() }
    if (words.isEmpty()) return names.any { it.contains(query.trim(), ignoreCase = true) }
    val hay = names.joinToString(" ") { phoneNorm(it) }
    return words.all { it in hay }
}

/** The names of an album's subtitle, without the kind it starts with ("Album • An artist • 2024": searching "album" shouldn't find them all). */
internal fun albumNames(subtitle: String, single: String): List<String> =
    subtitle.split(" • ").filter { it != "Album" && it != "Single" && it != "EP" && it != single }

/** What the slider's bubble says for a name: its first letter (a whole character, whatever the script). */
internal fun scrollLetter(name: String): String? {
    val t = name.trim()
    if (t.isEmpty()) return null
    return String(Character.toChars(t.codePointAt(0))).uppercase()
}

/**
 * What the slider's bubble says for each row, by the row's key: the first letter of the [name] the list goes by, or how far
 * down the list it is when it has none (not going by a name, or that row has no album, say).
 */
internal fun <T> scrollMarks(list: List<T>, key: (T) -> String, name: (T) -> String?): Map<String, String> =
    list.withIndex().associate { (i, t) -> key(t) to (name(t)?.let(::scrollLetter) ?: "${i + 1}") }

/**
 * The part of an artist's name that A–Z sort goes by (#703): leading whitespace, invisible characters and symbols
 * ("*NSYNC", " Mavuthela", "\u200BMavuthela") are skipped when a letter or digit follows, and a leading "The " is
 * dropped (not "The" alone). A name of only symbols ("!!!") stays as trimmed so it doesn't vanish.
 */
internal fun artistSortKey(name: String): String {
    val trimmed = name.trim()
    val start = trimmed.indexOfFirst { it.isLetterOrDigit() }
    val core = if (start >= 0) trimmed.substring(start) else trimmed
    return if (core.length > 4 && core.startsWith("the ", ignoreCase = true)) {
        val rest = core.substring(4).trimStart()
        val restStart = rest.indexOfFirst { it.isLetterOrDigit() }
        if (restStart >= 0) rest.substring(restStart) else rest.ifEmpty { core }
    } else core
}

/**
 * Library → Artists by Name (#703): favorites first, then locale-aware A–Z by [artistSortKey] (primary strength so
 * case and accents sort together, tertiary tie-breaker for stability).
 */
internal fun <T> sortArtistsByName(
    artists: List<T>,
    isFavorite: (T) -> Boolean,
    title: (T) -> String,
    locale: java.util.Locale = java.util.Locale.getDefault(),
): List<T> {
    val primary = java.text.Collator.getInstance(locale).apply { strength = java.text.Collator.PRIMARY }
    val tertiary = java.text.Collator.getInstance(locale).apply { strength = java.text.Collator.TERTIARY }
    return artists.sortedWith(
        compareByDescending<T> { isFavorite(it) }
            .then { a, b -> primary.compare(artistSortKey(title(a)), artistSortKey(title(b))) }
            .then { a, b -> tertiary.compare(title(a).trim(), title(b).trim()) },
    )
}

/** What A to Z goes by for a name (#736): trimmed, leading emoji, symbols and spaces skipped when a letter or digit follows. */
internal fun nameSortKey(s: String): String {
    val t = s.trim()
    val i = t.indexOfFirst { it.isLetterOrDigit() }
    return if (i >= 0) t.substring(i) else t
}

/** A–Z sort for playlist pickers (#736), skipping leading emoji/symbols/spaces when a letter or digit follows. */
internal fun <T> sortByNameAZ(
    items: List<T>,
    title: (T) -> String,
    locale: java.util.Locale = java.util.Locale.getDefault(),
): List<T> {
    val primary = java.text.Collator.getInstance(locale).apply { strength = java.text.Collator.PRIMARY }
    val tertiary = java.text.Collator.getInstance(locale).apply { strength = java.text.Collator.TERTIARY }
    return items.sortedWith(
        Comparator<T> { a, b -> primary.compare(nameSortKey(title(a)), nameSortKey(title(b))) }
            .then { a, b -> tertiary.compare(title(a).trim(), title(b).trim()) },
    )
}
