package com.prism.music

import com.prism.music.ui.screens.miniLyricsLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The Looks page's lyric preview sang "Everycolor finds its way": the first word came from a string whose trailing
 * space Android trims (1.8.8.5 settings walk). The sung line is the sample sentence, word by word, with its spaces.
 */
@RunWith(RobolectricTestRunner::class)
class LookLyricsSampleTest {
    @Test fun theSungLineKeepsItsSpaces() {
        val line = miniLyricsLine()
        assertEquals(tr(R.string.every_color_finds_its_way), line.text)
        assertEquals(line.text, line.words.joinToString("") { it.text })
        line.words.dropLast(1).forEach { assertTrue("\"${it.text}\" ends without a space", it.text.endsWith(" ")) }
    }
}
