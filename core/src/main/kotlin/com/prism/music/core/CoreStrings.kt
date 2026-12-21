package com.prism.music.core

/**
 * :core's text in the listener's language. Each app sets [source] once at start (the phone app from its R.string table,
 * `PrismApp`; the desktop app from strings.xml); unset, as in plain JVM tests, every text is its English. Read each time
 * it's shown (as the phone's own `tr` is), so labels follow the language Prism runs in.
 */
object CoreStrings {
    /** Looks [CoreText]s and [CorePlural]s up in the listener's language; null for one it doesn't have (English shows). */
    interface Source {
        fun text(text: CoreText, args: Array<out Any?>): String?
        fun plural(plural: CorePlural, n: Int, args: Array<out Any?>): String?
    }

    @Volatile var source: Source? = null

    /** [text] in the listener's language, formatted with [args] as `String.format` does. */
    fun text(text: CoreText, vararg args: Any?): String =
        source?.let { s -> runCatching { s.text(text, args) }.getOrNull() } ?: english(text, args)

    /** [plural]'s form for [n]; with no [args], [n] fills it in. */
    fun plural(plural: CorePlural, n: Int, vararg args: Any?): String =
        source?.let { s -> runCatching { s.plural(plural, n, args) }.getOrNull() } ?: englishPlural(plural, n, args)

    fun english(text: CoreText, args: Array<out Any?> = emptyArray()): String =
        if (args.isEmpty()) text.english else text.english.format(*args)

    fun englishPlural(plural: CorePlural, n: Int, args: Array<out Any?> = emptyArray()): String =
        (if (n == 1) plural.one else plural.other).format(*(if (args.isEmpty()) arrayOf<Any?>(n) else args))
}
