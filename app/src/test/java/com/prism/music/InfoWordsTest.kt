package com.prism.music

import com.prism.music.ui.screens.settings.infoWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 1.8.8.5 settings walk: the Player page's ⓘ texts ran two sentences together ("lyrics over it Like a lyric video"). */
class InfoWordsTest {
    @Test fun eachPartEndsAsASentence() {
        assertEquals(
            "The cover fills the screen, lyrics over it. Like a lyric video. Tap the screen.",
            infoWords("The cover fills the screen, lyrics over it", "Like a lyric video. Tap the screen."),
        )
    }

    @Test fun punctuationAlreadyThereStays() {
        assertEquals("Is it on? Yes.", infoWords("Is it on?", "Yes."))
        assertEquals("One: two", infoWords("One:", "two"))
    }

    @Test fun chineseAndJapaneseGetTheirOwnStop() {
        assertEquals("封面铺满屏幕。像歌词视频", infoWords("封面铺满屏幕", "像歌词视频"))
    }

    @Test fun blanksAreLeftOut() {
        assertEquals("Only this", infoWords(null, " ", "Only this"))
        assertNull(infoWords(null, ""))
    }
}
