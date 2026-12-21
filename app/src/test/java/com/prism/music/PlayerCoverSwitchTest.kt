package com.prism.music

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ImageRequest
import coil3.request.ImageResult
import coil3.request.SuccessResult
import com.prism.music.ui.player.PlayerCoverImage
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * C13: at a plain song end, switching to a new song's cover URL must drop the old song's cover immediately on the
 * very first frame that shows the new song's title, instead of leaving the previous cover visible while the new cover loads.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class)
class PlayerCoverSwitchTest {
    @get:Rule val compose = createComposeRule()

    private fun middle(): Int {
        val bmp: Bitmap = compose.onNodeWithTag("cover").captureToImage().asAndroidBitmap()
        return bmp.getPixel(bmp.width / 2, bmp.height / 2)
    }

    @Test fun switchingToNewCoverNeverLeavesOldCoverVisible() {
        val ctx = RuntimeEnvironment.getApplication()
        val red = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.RED) }
        val blue = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.BLUE) }
        val pendingB = CompletableDeferred<Unit>()
        val loader = ImageLoader.Builder(ctx).components {
            add(Interceptor { chain: Interceptor.Chain ->
                when (chain.request.data) {
                    "cover://songA" -> SuccessResult(red.asImage(), chain.request, DataSource.MEMORY) as ImageResult
                    else -> {
                        pendingB.await()
                        SuccessResult(blue.asImage(), chain.request, DataSource.NETWORK) as ImageResult
                    }
                }
            })
        }.build()

        val url = mutableStateOf<String?>("cover://songA")
        compose.setContent {
            val u = url.value
            val req = ImageRequest.Builder(ctx).data(u).size(64).build()
            Column {
                Text(u ?: "")
                Box(Modifier.size(40.dp).background(Color.Black).testTag("cover")) {
                    PlayerCoverImage(u, req, onLoaded = {}, modifier = Modifier.fillMaxSize(), imageLoader = loader)
                }
            }
        }

        compose.waitUntil(5_000) { middle() == android.graphics.Color.RED }

        // Switch to song B while its image request is still suspended: as soon as the new title composes,
        // the old red cover must already be gone.
        url.value = "cover://songB"
        compose.waitForIdle()
        compose.onNodeWithText("cover://songB").assertExists()
        assertEquals("old cover must not linger while new song cover loads", android.graphics.Color.BLACK, middle())

        // Once song B finishes loading, the blue cover appears.
        pendingB.complete(Unit)
        compose.waitUntil(5_000) { middle() == android.graphics.Color.BLUE }
    }
}
