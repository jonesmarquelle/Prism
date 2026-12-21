package com.prism.music

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ListRows
import com.prism.music.ui.components.SongRowLayout
import com.prism.music.ui.player.QueueRow
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * #488, #559 (1.8.8.5): "Rows in lists" (Settings → Home & Library → Lists): Plain as Prism comes, Lines (a thin line
 * under each song) or Alternating (every second row a shade apart), in song lists and in the queue. Each choice is
 * drawn and looked at in its pixels; the pictures go to build/list-rows/ to be looked at by eye.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h2000dp-xhdpi")
class ListRowsTest {
    @get:Rule val compose = createComposeRule()
    private val c get() = androidx.test.core.app.ApplicationProvider.getApplicationContext<PrismApp>().container
    private val songs = (1..4).map { Song(id = "row0000000$it", title = "Song $it", artists = listOf(ArtistRef("Someone", null)), durationSec = 200) }

    private var rows by androidx.compose.runtime.mutableStateOf(ListRows.PLAIN)
    private var queue by androidx.compose.runtime.mutableStateOf(false)
    private var started = false

    private fun draw(choice: ListRows, inQueue: Boolean) {
        rows = choice; queue = inQueue
        if (!started) { started = true; compose.setContent { Rows() } }
        compose.waitForIdle()
    }

    @Composable
    private fun Rows() {
        val base = AppSettings()
        val s = base.copy(view = base.view.copy(listRows = rows))
        CompositionLocalProvider(LocalContainer provides c) {
            PrismTheme(s, artworkColor = null) {
                CompositionLocalProvider(LocalAppSettings provides s) {
                    Column(Modifier.width(400.dp).testTag("list").then(if (queue) Modifier.background(Color(0xFF202028)) else Modifier.background(androidx.compose.material3.MaterialTheme.colorScheme.surface))) {
                        songs.forEachIndexed { i, song ->
                            Row(Modifier.testTag("row$i")) {
                                if (queue) QueueRow(song, isCurrent = false, onClick = {}, onRemove = {}, position = i)
                                else SongRowLayout(song, position = i)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun row(i: Int): PixelMap = compose.onNodeWithTag("row$i").captureToImage().toPixelMap()

    private fun apart(a: Color, b: Color) = kotlin.math.abs(a.red - b.red) + kotlin.math.abs(a.green - b.green) + kotlin.math.abs(a.blue - b.blue) > 0.03f

    /** A blank spot of the row (right of its short title, at its very top) and its foot under the words, at 70% across. */
    private fun ground(m: PixelMap) = m[(m.width * 0.7f).toInt(), 1]
    private fun foot(m: PixelMap) = m[(m.width * 0.7f).toInt(), m.height - 1]

    private fun save(name: String) {
        val dir = File("build/list-rows").apply { mkdirs() }
        val bmp = compose.onNodeWithTag("list").captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun check(inQueue: Boolean) {
        val where = if (inQueue) "queue" else "list"
        draw(ListRows.PLAIN, inQueue); save("$where-plain")
        val p0 = row(0); val p1 = row(1)
        assertFalse("$where, plain: no line under a row", apart(ground(p0), foot(p0)))
        assertFalse("$where, plain: rows alike", apart(ground(p0), ground(p1)))

        draw(ListRows.LINES, inQueue); save("$where-lines")
        val l0 = row(0); val l1 = row(1)
        assertTrue("$where, lines: a line under the row", apart(ground(l0), foot(l0)))
        assertFalse("$where, lines: rows alike otherwise", apart(ground(l0), ground(l1)))
        // The line starts under the words, not under the cover.
        assertFalse("$where, lines: none under the cover", apart(l0[2, 1], l0[2, l0.height - 1]))

        draw(ListRows.ALTERNATING, inQueue); save("$where-alternating")
        val a0 = row(0); val a1 = row(1); val a2 = row(2)
        assertTrue("$where, alternating: the second row is a shade apart", apart(ground(a0), ground(a1)))
        assertFalse("$where, alternating: the first and third alike", apart(ground(a0), ground(a2)))
        assertFalse("$where, alternating: no line", apart(ground(a0), foot(a0)))
    }

    @Test fun songListsDrawEachChoice() = check(inQueue = false)

    @Test fun theQueueDrawsEachChoice() = check(inQueue = true)

    @Test fun plainAsPrismComes() = assertTrue(AppSettings().view.listRows == ListRows.PLAIN)
}
