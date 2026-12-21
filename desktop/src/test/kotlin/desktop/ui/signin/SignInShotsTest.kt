package desktop.ui.signin

import desktop.test.TestSettings
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import desktop.signin.FakeSignIn
import desktop.signin.SignInController
import desktop.signin.SignInStore
import desktop.signin.connect.PairingStore
import desktop.ui.PrismDesktopShell
import desktop.ui.debug.FakePlayer
import desktop.ui.state.DesktopNavigator
import desktop.ui.state.Route
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress

/** The sign-in page, signed out (QR, code, link) and signed in, as PNGs under `desktop/build/shots/` for a look. */
class SignInShotsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun shot(name: String, controller: SignInController, dark: Boolean): File {
        val scene = ImageComposeScene(width = 1200, height = 760, density = Density(1f)) {
            PrismDesktopTheme(darkTheme = dark) {
                PrismDesktopShell(
                    player = FakePlayer.withDemoQueue(), searchSource = SearchSource { SearchSections() },
                    navigator = DesktopNavigator(Route.SignIn), darkTheme = dark, signIn = controller,
                )
            }
        }
        return try {
            scene.render(0L)
            scene.render(16_000_000L)
            val image = scene.render(32_000_000L)
            File("build/shots").apply { mkdirs() }.resolve(name).apply { writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes) }
        } finally {
            scene.close()
        }
    }

    @Test fun rendersTheSignInPage() {
        assumeTrue("DPAPI is Windows only", System.getProperty("os.name").startsWith("Windows"))
        val dir = tmp.newFolder("data")
        val controller = SignInController(
            SignInStore(TestSettings.fresh(), dir), PairingStore(dir),
            bind = InetAddress.getLoopbackAddress(), port = 0, address = { "192.168.1.20" }, name = "Prism on TEST-PC",
        )
        try {
            assertTrue(shot("signin-light.png", controller, dark = false).length() > 10_000)
            assertTrue(shot("signin-dark.png", controller, dark = true).length() > 10_000)
            controller.store.signInFrom(FakeSignIn.plain)
            assertTrue(shot("signin-account.png", controller, dark = false).length() > 10_000)
        } finally {
            controller.closePhone()
        }
    }
}
