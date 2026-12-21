package desktop.ui.lyrics

import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.LyricWord
import com.prism.music.data.lyrics.roman.Cyrillic
import com.prism.music.data.lyrics.roman.Greek
import com.prism.music.data.lyrics.roman.Hangul
import com.prism.music.data.lyrics.roman.Kana
import com.prism.music.data.lyrics.roman.Script

/**
 * Local romanization for scripts covered directly by Prism's shared `roman` package
 * (Korean Hangul, Japanese Kana, Cyrillic, and Greek) without needing external downloads or network calls.
 * Preserves per-word timings on word-synced lines.
 */
object DesktopRomanizer {
    val supportedScripts: Set<Script> = setOf(
        Script.HANGUL,
        Script.KANA,
        Script.CYRILLIC,
        Script.GREEK,
    )

    /** True if any non-gap line contains a script this romanizer can spell out in Latin letters. */
    fun canRomanize(lines: List<LyricLine>): Boolean =
        lines.any { !it.isGap && hasSupportedScript(it.text) }

    fun hasSupportedScript(text: String): Boolean =
        Script.foreignIn(text).any { it in supportedScripts }

    /** Romanizes all supported scripts in [text] while leaving Latin and unsupported characters untouched. */
    fun romanizeText(text: String): String {
        val scripts = Script.foreignIn(text)
        if (scripts.none { it in supportedScripts }) return text
        var out = text
        if (Script.HANGUL in scripts) out = Hangul.romanize(out)
        if (Script.KANA in scripts) out = Kana.romanize(out)
        if (Script.CYRILLIC in scripts) out = Cyrillic.romanize(out)
        if (Script.GREEK in scripts) out = Greek.romanize(out)
        return out.replace(MULTI_SPACE, " ").trim()
    }

    /**
     * Romanizes a single [line], keeping word timings aligned when word-synced.
     * Returns `null` if the line is a gap or has no supported non-Latin script.
     */
    fun romanizeLine(line: LyricLine): LyricLine? {
        if (line.isGap || !hasSupportedScript(line.text)) return null
        val romanText = romanizeText(line.text)
        if (romanText.isBlank() || romanText == line.text) return null
        val romanWords = if (line.words.isEmpty()) emptyList() else romanizeWords(line.words)
        val romanBg = if (line.background.isEmpty()) emptyList() else romanizeWords(line.background)
        return line.copy(
            text = romanText,
            words = romanWords,
            background = romanBg,
        )
    }

    /** Romanizes every line in [lines]; entries that need no romanization are `null`. */
    fun romanizeLines(lines: List<LyricLine>): List<LyricLine?> = lines.map(::romanizeLine)

    private fun romanizeWords(words: List<LyricWord>): List<LyricWord> {
        val joined = words.joinToString("") { it.text }
        val scripts = Script.foreignIn(joined)
        if (scripts.none { it in supportedScripts }) return words
        // When a single supported script is present, use pieces() on the joined text so cross-word
        // boundary rules (e.g. Hangul assimilation or Kana small-tsu) stay aligned to each word span.
        val supportedPresent = scripts.filter { it in supportedScripts }
        if (supportedPresent.size == 1) {
            val pieces = when (supportedPresent.first()) {
                Script.HANGUL -> Hangul.pieces(joined)
                Script.KANA -> Kana.pieces(joined)
                Script.CYRILLIC -> Cyrillic.pieces(joined)
                Script.GREEK -> Greek.pieces(joined)
                else -> return words
            }
            val out = ArrayList<LyricWord>(words.size)
            var at = 0
            for (w in words) {
                val end = (at + w.text.length).coerceAtMost(pieces.size)
                val spelled = if (at < end) pieces.subList(at, end).joinToString("") else w.text
                out += w.copy(text = spelled)
                at += w.text.length
            }
            return out
        }
        // Mixed supported scripts in one line: romanize each word independently, preserving trailing space.
        return words.map { w ->
            val trailingSpace = if (w.text.endsWith(' ')) " " else ""
            val core = romanizeText(w.text)
            w.copy(text = if (core.isEmpty()) w.text else core + trailingSpace)
        }
    }

    private val MULTI_SPACE = Regex(" {2,}")
}
