package com.prism.music

import com.prism.music.playback.VIDEO_WAIT_MAX_MS
import com.prism.music.playback.VideoWatch
import com.prism.music.playback.videoWatchVerdict
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 1.8.8.5 night hunt (C27, I70): with music videos on and the phone locked, every song went back to its sound about 20 s
 * in, with a ~1 s gap and "The music video didn't load": the watchdog wanted a picture that nothing could show. With
 * the screen off or no video view, a playing video is left alone; a video whose loading never ends still gives up.
 */
class VideoUnseenTest {
    @Test fun aPlayingVideoNobodyCanSeeIsLeftAlone() {
        assertEquals(VideoWatch.UNSEEN, videoWatchVerdict(hasPicture = false, buffering = false, waitedMs = 20_000, canShow = false))
        assertEquals(VideoWatch.UNSEEN, videoWatchVerdict(hasPicture = false, buffering = false, waitedMs = 10 * VIDEO_WAIT_MAX_MS, canShow = false))
    }

    @Test fun loadingThatNeverEndsStillGivesUp() {
        assertEquals(VideoWatch.WAIT, videoWatchVerdict(hasPicture = false, buffering = true, waitedMs = 20_000, canShow = false))
        assertEquals(VideoWatch.GIVE_UP, videoWatchVerdict(hasPicture = false, buffering = true, waitedMs = VIDEO_WAIT_MAX_MS, canShow = false))
    }

    @Test fun onScreenNothingChanges() {
        assertEquals(VideoWatch.GIVE_UP, videoWatchVerdict(hasPicture = false, buffering = false, waitedMs = 20_000, canShow = true))
        assertEquals(VideoWatch.FINE, videoWatchVerdict(hasPicture = true, buffering = false, waitedMs = 20_000, canShow = false))
    }
}
