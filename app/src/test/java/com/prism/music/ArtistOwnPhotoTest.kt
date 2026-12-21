package com.prism.music

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.navigation.compose.rememberNavController
import com.prism.music.data.model.ArtistPage
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.Navigator
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.screens.ArtistTopBar
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * #615: "Use your own photo" on an artist's page did nothing. The photo picker was set up inside the ⋯ menu, which
 * closes as the gallery opens, so the photo coming back had nowhere to go. Here the photo comes back only after the
 * menu has closed, as it does on a phone.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi", application = android.app.Application::class)
class ArtistOwnPhotoTest {
    @get:Rule val compose = createComposeRule()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val container by made
    private val page = ArtistPage("UCphoto615", "Test Artist", null, null, null, emptyList(), null, null)

    /** Holds what was launched; the test hands the answer back later. */
    private val launched = ArrayList<Int>()
    private val registry = object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            launched += requestCode
        }
    }
    private val owner = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }

    @After fun tidy() {
        if (made.isInitialized()) container.covers.reset(container.covers.artistKey(page.id))
        made.closeAfterTest()
    }

    @Test fun thePhotoArrivesAfterTheMenuHasClosed() {
        compose.setContent {
            val nav = Navigator(rememberNavController(), openPlayer = {})
            CompositionLocalProvider(LocalContainer provides container, LocalNavigator provides nav, LocalActivityResultRegistryOwner provides owner) {
                PrismTheme(AppSettings(), artworkColor = null) {
                    ArtistTopBar(page, { 0f }, hasMix = false, favorite = false, onMix = {}, onShare = {}, onSignature = {}, onFavorite = {}, onColor = {})
                }
            }
        }
        compose.onNodeWithContentDescription(tr(R.string.more)).performClick()
        compose.onNodeWithText(tr(R.string.use_your_own_photo)).performClick()
        compose.waitForIdle()
        assertEquals("the gallery was opened once", 1, launched.size)
        compose.onNodeWithText(tr(R.string.use_your_own_photo)).assertDoesNotExist()

        // The listener picks a photo; it comes back with the menu long gone.
        val photo = File(RuntimeEnvironment.getApplication().cacheDir, "pick615.png").apply {
            outputStream().use { Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF3366CC.toInt()) }.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        compose.runOnIdle { registry.dispatchResult(launched.single(), Uri.fromFile(photo)) }
        val key = container.covers.artistKey(page.id)
        compose.waitUntil(10_000) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            container.covers.custom(key) != null
        }
        assertTrue("the artist's photo is the one picked", container.covers.custom(key)!!.startsWith("file:"))
    }
}
