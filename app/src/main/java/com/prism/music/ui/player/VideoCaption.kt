package com.prism.music.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.LyricsTranslator
import com.prism.music.data.prefs.LyricsAlign
import com.prism.music.data.prefs.RomanizeMode
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.withLyricsFont

/** The caption strip's test tag; present only while a line is being sung over a playing music video. */
const val TAG_VIDEO_CAPTION = "videoCaption"

/** How far the caption rises while the video's buttons or the full-screen controls show, so it never lies under them. */
internal val CAPTION_LIFT: Dp = 56.dp

/** The caption's bottom padding: [CAPTION_LIFT] above the foot while [controlsShown], the foot's own edge room else. */
internal fun captionBottom(controlsShown: Boolean): Dp = (if (controlsShown) CAPTION_LIFT else 0.dp) + 12.dp

/**
 * 1.8.9.5 (L1, I193: "like the TV app"): the line being sung as a caption along the bottom of a playing music video, in
 * the listener's lyric look on the TV's soft dark scrim (`ui/tv/TvLyricsScreen.kt` `overVideo`), sung word by word where
 * the song has word timing, with its translation under it when translation is on. It rises while [controlsShown] and a
 * tap on it opens the lyrics ([onOpenLyrics]). Nothing at all with "Lyrics on music videos" off, and nothing for songs
 * with no timed lyrics or between lines (the picture is left alone).
 */
@Composable
fun VideoCaption(state: LyricsState, isPlaying: Boolean, controlsShown: Boolean, onOpenLyrics: () -> Unit, modifier: Modifier = Modifier) {
    val settings = LocalAppSettings.current
    if (!settings.lyrics.onVideos || state.song.isEpisode) return
    val roman = rememberRomanized(state)
    val instead = romanizeMode(state.song.id) == RomanizeMode.INSTEAD
    val look = rememberLyricsLook(settings, com.prism.music.data.PlaylistCovers.artOf(state.song))
    val lines = remember(state.lines, roman, instead, look.uppercase) {
        (if (instead && roman != null) state.lines.mapIndexed { i, l -> roman.getOrNull(i) ?: l } else state.lines).map(look::shown)
    }
    if (lines.none { it.timeMs >= 0 }) return
    val clock = rememberLyricClock(isPlaying, CALM_LYRIC_MS)
    val translation = if (settings.lyrics.translate) rememberLyricTranslation(state) else null
    VideoCaptionBody(lines, translation, clock, look, controlsShown, onOpenLyrics, modifier)
}

/** The caption itself, from the [lines] (timed) and the playhead [clock]: drawn apart so a test can hold both. */
@Composable
internal fun VideoCaptionBody(
    lines: List<LyricLine>,
    translation: LyricsTranslator.Translation?,
    clock: State<Long>,
    look: LyricsLook,
    controlsShown: Boolean,
    onOpenLyrics: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val settings = LocalAppSettings.current
    val index by remember(lines) { derivedStateOf { captionIndexAt(lines, clock.value) } }
    val bottom by animateDpAsState(captionBottom(controlsShown), tween(220), label = "captionLift")
    val centred = settings.lyrics.align == LyricsAlign.CENTER
    val base = MaterialTheme.typography.titleLarge
        .copy(
            fontWeight = FontWeight.SemiBold, textDirection = TextDirection.Content,
            textAlign = if (centred) TextAlign.Center else TextAlign.Start,
        ).withLyricsFont()
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
        AnimatedContent(
            index,
            transitionSpec = { fadeIn(tween(260, easing = FastOutSlowInEasing)) togetherWith fadeOut(tween(200)) using SizeTransform(clip = false) },
            contentAlignment = Alignment.BottomCenter,
            label = "videoCaption",
        ) { i ->
            val line = lines.getOrNull(i)
            if (line != null && !line.isGap) {
                val extra = translatedLine(translation, i, line.text)
                val shown = displayedLyricLine(line, null, false, extra, settings.lyrics.translateOnly)
                Column(
                    Modifier.fillMaxWidth()
                        // The TV's soft scrim: dark at the foot, fading to nothing above the words.
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.62f))))
                        // Only the words open the lyrics: the strip under them (over the video's buttons) stays theirs.
                        .padding(bottom = bottom)
                        .clickable(onClick = onOpenLyrics)
                        .padding(start = 16.dp, end = 16.dp, top = 28.dp)
                        .semantics { testTag = TAG_VIDEO_CAPTION },
                ) {
                    if (shown.line.isWordSynced || !look.plainWhenLineTimed) {
                        SungLine(shown.line, clock, base.copy(shadow = look.shadow), look, null, Modifier.fillMaxWidth(), maxLines = CAPTION_ROWS, strip = true)
                    } else {
                        Text(shown.line.text, style = base, color = Color.White, maxLines = CAPTION_ROWS, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
                    }
                    if (extra != null && !shown.showsTranslationOnly) Text(
                        extra, style = base.copy(fontSize = base.fontSize * 0.72f, fontWeight = FontWeight.Normal),
                        color = Color.White.copy(alpha = 0.75f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp).semantics { testTag = "$TAG_VIDEO_CAPTION/translation" },
                    )
                }
            } else Box(Modifier.fillMaxWidth())
        }
    }
}

private const val CAPTION_ROWS = 2

/** The line being sung at [ms]: the last one that has begun (-1 before the first). */
internal fun captionIndexAt(lines: List<LyricLine>, ms: Long): Int {
    var idx = -1
    for (i in lines.indices) if (lines[i].timeMs in 0..ms) idx = i else if (lines[i].timeMs > ms) break
    return idx
}
