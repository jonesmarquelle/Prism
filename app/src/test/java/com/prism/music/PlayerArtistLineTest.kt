package com.prism.music

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.player.PlayerMarquee
import com.prism.music.ui.player.playerArtistStyle
import com.prism.music.ui.player.playerTitleStyle
import com.prism.music.ui.theme.PrismTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 1.8.9 A16 check: the player's artist line must show its descenders ("Wegz" read "Weqz"). The title and artist share a
 * fixed-height row; a title taller than the room counted for it used to leave the artist line less height than its text,
 * and Text cut the last line's bottom off.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi", application = android.app.Application::class)
class PlayerArtistLineTest {
    @get:Rule val compose = createComposeRule()

    @Test fun artistLineKeepsItsFullHeightWhenTheRowIsTight() {
        var artistLayout: TextLayoutResult? = null
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                val title = playerTitleStyle(MaterialTheme.typography, AppSettings())
                val artist = playerArtistStyle(MaterialTheme.typography, AppSettings())
                // 40 dp: less than the two lines need, as when the title comes out taller than counted.
                Row(Modifier.width(300.dp).height(40.dp)) {
                    Column(Modifier.weight(1f)) {
                        PlayerMarquee("البخت", title, Color.White, false)
                        PlayerMarquee(AnnotatedString("Wegz gypsy"), artist, Color.White.copy(alpha = 0.6f), false, Modifier.testTag("artist"))
                    }
                }
            }
        }
        compose.waitForIdle()
        val h = compose.onNodeWithTag("artist").getUnclippedBoundsInRoot().height
        assertTrue("artist line is as tall as its text (got $h)", h >= 21.dp)
    }
}
