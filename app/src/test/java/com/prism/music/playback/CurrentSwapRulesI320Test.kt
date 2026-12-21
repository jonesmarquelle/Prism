package com.prism.music.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** I320 (#588): the rules for swapping a music video that is already playing for its studio song. */
class CurrentSwapRulesI320Test {
    private fun ok(
        applies: Boolean = true, together: Boolean = false, mixing: Boolean = false, pos: Long = 0,
        online: Boolean = true, videoOffline: Boolean = false, songOffline: Boolean = false,
    ) = CurrentSwap.allowed(applies, together, mixing, pos, online, videoOffline, songOffline)

    @Test fun theMatcherVersionStaysSoLearnedPairsAreKept() = org.junit.Assert.assertEquals(1, com.prism.music.data.meta.PlaysAs.MATCHER)
    @Test fun swapsAFreshVideo() = assertTrue(ok())
    @Test fun notWhenTheSettingDoesNotApply() = assertFalse(ok(applies = false))
    @Test fun notForAGuestOrAFollowingTv() = assertFalse(ok(together = true))
    @Test fun notDuringABlend() = assertFalse(ok(mixing = true))
    @Test fun notAfterFiveSeconds() { assertTrue(ok(pos = 4_999)); assertFalse(ok(pos = 5_000)) }
    @Test fun notOfflineWithoutTheSong() { assertFalse(ok(online = false)); assertTrue(ok(online = false, songOffline = true)) }
    @Test fun aVideoPlayingFromItsFileStaysUnlessItsSongIsThereToo() {
        assertFalse(ok(videoOffline = true))
        assertFalse(ok(videoOffline = true, online = false))
        assertTrue(ok(videoOffline = true, songOffline = true))
    }
}
