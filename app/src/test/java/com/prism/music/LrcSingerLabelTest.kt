package com.prism.music

import com.prism.music.data.lyrics.Lrc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #555: Apple Music's lyrics, saved into a file as LRC, start each line with the singer ("v1:", "v2:"). That label is
 * who sings, not words: it never shows, and the second voice sits on the other side, as it does in TTML. Made-up lyrics.
 */
class LrcSingerLabelTest {
    @Test fun singerLabelsAreReadAndNotShown() {
        val lines = Lrc.parse(
            """
            [00:01.00]v1: Walking down the road
            [00:03.50]v2: I was walking too
            [00:06.00]v1:Side by side
            """.trimIndent()
        ).filter { !it.isGap }
        assertEquals(listOf("Walking down the road", "I was walking too", "Side by side"), lines.map { it.text })
        assertEquals(listOf(false, true, false), lines.map { it.alignEnd })
    }

    @Test fun aWordTimedLineLosesItsLabelToo() {
        val lines = Lrc.parse("[00:01.00]<00:01.00>v1: Hi\n[00:02.00]<00:02.00>v2: Hello <00:02.50>there").filter { !it.isGap }
        val line = lines[1]
        assertEquals("Hello there", line.text)
        assertTrue(line.alignEnd)
        assertEquals(listOf("Hello ", "there"), line.words.map { it.text })
    }

    @Test fun aSingleVoiceFileIsNeverDrawnAsADuet() {
        val onlyV2 = Lrc.parse("[00:01.00]v2: Solo line one\n[00:03.00]v2: Solo line two").filter { !it.isGap }
        assertEquals(listOf("Solo line one", "Solo line two"), onlyV2.map { it.text })
        assertFalse(onlyV2.any { it.alignEnd })

        val onlyGroup = Lrc.parse("[00:01.00]v1000: Everybody now\n[00:03.00]v1000: Sing along").filter { !it.isGap }
        assertEquals(listOf("Everybody now", "Sing along"), onlyGroup.map { it.text })
        assertFalse(onlyGroup.any { it.alignEnd })
    }

    @Test fun twoVoicesWithoutV1UseTheFirstVoiceAsMain() {
        val lines = Lrc.parse("[00:01.00]v2: First singer\n[00:03.00]v3: Second singer").filter { !it.isGap }
        assertEquals(listOf(false, true), lines.map { it.alignEnd })

        val withGroup = Lrc.parse("[00:01.00]v1: Lead\n[00:03.00]v1000: Everyone").filter { !it.isGap }
        assertEquals(listOf(false, true), withGroup.map { it.alignEnd })
    }

    @Test fun anUnlabelledLineKeepsTheVoiceBeforeIt() {
        val lines = Lrc.parse(
            """
            [00:01.00]v2: First line
            [00:03.00]Still the second voice
            [00:05.00]v1: Back to the first
            """.trimIndent()
        ).filter { !it.isGap }
        assertEquals(listOf(true, true, false), lines.map { it.alignEnd })
    }

    @Test fun plainLrcIsUntouched() {
        val lines = Lrc.parse("[00:01.00]v8 engine roars\n[00:03.00]Value: one").filter { !it.isGap }
        assertEquals(listOf("v8 engine roars", "Value: one"), lines.map { it.text })
        assertFalse(lines.any { it.alignEnd })
    }
}
