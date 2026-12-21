package desktop.data

import com.prism.music.playback.DjFlow
import com.prism.music.ui.player.BACKDROP_SHOW_MIN
import com.prism.music.ui.theme.IconFill
import com.prism.music.ui.theme.IconPack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The desktop's stand-ins for the phone symbols Settings.kt and Looks.kt need (the phone's files draw with Android or
 * need more of the phone) keep the phone's exact values: read from the phone's own sources, so a change there shows here.
 */
class SettingsStandInsTest {
    private val phone = File("../app/src/main/java/com/prism/music")

    /** The entry names of `enum class [name]` in [file], in order. */
    private fun entriesOf(file: String, name: String): List<String> {
        val text = File(phone, file).readText()
        val start = text.indexOf("enum class $name(")
        assertTrue("$name not found in $file", start >= 0)
        val open = text.indexOf(") {", start) + 3
        var depth = 1
        var i = open
        while (depth > 0) { when (text[i]) { '{' -> depth++; '}' -> depth-- }; i++ }
        val body = text.substring(open, i - 1)
            .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("""//[^\n]*"""), "")
            .substringBefore(';')
        // An entry starts the body or follows a comma; the labels inside (tr(R.string.x)) are lower case.
        return Regex("""(?:^|,)\s*([A-Z][A-Z0-9_]*)\(""").findAll(body).map { it.groupValues[1] }.toList()
    }

    @Test fun iconStylesAreThePhones() {
        assertEquals(entriesOf("ui/theme/PrismIcons.kt", "IconPack"), IconPack.entries.map { it.name })
        assertEquals(entriesOf("ui/theme/PrismIcons.kt", "IconFill"), IconFill.entries.map { it.name })
    }

    @Test fun djFlowIsThePhones() {
        assertEquals(entriesOf("playback/DjSequencer.kt", "DjFlow"), DjFlow.entries.map { it.name })
    }

    @Test fun backdropShowMinIsThePhones() {
        val text = File(phone, "ui/player/Backdrop.kt").readText()
        val v = Regex("""const val BACKDROP_SHOW_MIN = (-?[0-9.]+)f""").find(text)?.groupValues?.get(1)?.toFloat()
        assertEquals(v, BACKDROP_SHOW_MIN)
    }
}
