package desktop.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** B43: which playlist of a live station's master plays (made-up links in YouTube's shape). */
class LiveHlsTest {
    private val base = "https://manifest.example/api/manifest/hls_variant/id/abc/file/index.m3u8"
    private val youtube = """
        #EXTM3U
        #EXT-X-INDEPENDENT-SEGMENTS
        #EXT-X-MEDIA:URI="https://manifest.example/hls_playlist/itag/233/index.m3u8",TYPE=AUDIO,GROUP-ID="233",NAME="Default",DEFAULT=YES,AUTOSELECT=YES
        #EXT-X-MEDIA:URI="https://manifest.example/hls_playlist/itag/234/index.m3u8",TYPE=AUDIO,GROUP-ID="234",NAME="Default",DEFAULT=YES,AUTOSELECT=YES
        #EXT-X-STREAM-INF:BANDWIDTH=546239,CODECS="avc1.4D4015,mp4a.40.5",RESOLUTION=426x240,AUDIO="233",CLOSED-CAPTIONS=NONE
        https://manifest.example/hls_playlist/itag/229/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=630239,CODECS="avc1.4D4015,mp4a.40.2",RESOLUTION=426x240,AUDIO="234",CLOSED-CAPTIONS=NONE
        https://manifest.example/hls_playlist/itag/229b/index.m3u8
    """.trimIndent()

    @Test fun theAacLcRenditionOverHeAac() =
        assertEquals("https://manifest.example/hls_playlist/itag/234/index.m3u8", LiveHls.soundPlaylist(youtube, base))

    @Test fun anySoundRenditionWhenNoneIsLc() {
        val heOnly = youtube.lines().filterNot { "234" in it || "229b" in it }.joinToString("\n")
        assertEquals("https://manifest.example/hls_playlist/itag/233/index.m3u8", LiveHls.soundPlaylist(heOnly, base))
    }

    @Test fun theSmallestLcVariantWhenSoundComesWithThePicture() {
        val muxed = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=290288,CODECS="avc1.42C00B,mp4a.40.5"
            v144.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=1209862,CODECS="avc1.4D401E,mp4a.40.2"
            v360.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=630239,CODECS="avc1.4D4015,mp4a.40.2"
            v240.m3u8
        """.trimIndent()
        assertEquals("https://manifest.example/api/manifest/hls_variant/id/abc/file/v240.m3u8", LiveHls.soundPlaylist(muxed, base))
    }

    @Test fun aMediaPlaylistPlaysAsItIs() =
        assertNull(LiveHls.soundPlaylist("#EXTM3U\n#EXT-X-TARGETDURATION:5\n#EXTINF:5.0,\nseg1.ts\n", base))
}
