package desktop.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import com.prism.music.data.looks.LookStore
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.data.prefs.ThemeMode
import desktop.test.TestSettings
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pictures of a few settings pages, light and dark, for the owner to look at: in build/shots/settings, and copied to the
 * project's proofs folder (C:\Dev\Prism\.claude\desktop\proofs\settings) when that folder's parent is there.
 */
class SettingsShotsTest {
    private val pages = listOf(
        SettingsPage.THEME_COLORS, SettingsPage.LOOKS, SettingsPage.PLAYER,
        SettingsPage.SIDEBAR_PLAYER_BAR, SettingsPage.KEYS_MOUSE, SettingsPage.PLAYBACK,
    )

    private val buildDir = File("build/shots/settings").apply { mkdirs() }
    private val proofsDir: File? = File("C:/Dev/Prism/.claude/desktop").takeIf { it.isDirectory }?.let { File(it, "proofs/settings").apply { mkdirs() } }

    private fun render(name: String, width: Int, height: Int, content: @Composable () -> Unit): File {
        val scene = ImageComposeScene(width = width, height = height, density = Density(1f), content = content)
        try {
            scene.render(0L)
            // Let the settings load and the pages settle.
            repeat(6) { i -> scene.render((i + 1) * 16_000_000L); Thread.sleep(60) }
            val bytes = scene.render(400_000_000L).encodeToData(EncodedImageFormat.PNG)?.bytes ?: error("no PNG for $name")
            val file = File(buildDir, name).apply { writeBytes(bytes) }
            proofsDir?.let { file.copyTo(File(it, name), overwrite = true) }
            return file
        } finally {
            scene.close()
        }
    }

    private fun SettingsRepository.readsBack(ok: (AppSettings) -> Boolean) = runBlocking { withTimeout(5_000) { flow.first(ok) } }

    @Test
    fun picturesOfSettingsPagesLightAndDark() {
        for (dark in listOf(false, true)) {
            val repo = TestSettings.fresh()
            val mode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT
            repo.setThemeMode(mode)
            repo.readsBack { it.themeMode == mode }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val looks = LookStore(android.content.FilePrefsContext(TestSettings.newDir()), repo, scope)
            try {
                for (page in pages) {
                    val name = "${page.key}-${if (dark) "dark" else "light"}.png"
                    val file = render(name, 1200, 800) {
                        val s by repo.flow.collectAsState()
                        PrismDesktopTheme(settings = s, systemDark = dark) {
                            androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.background) {
                                SettingsScreen(repo, page, {}, looks, SettingsActions())
                            }
                        }
                    }
                    assertTrue("$name is empty", file.length() > 10_000)
                }
            } finally {
                scope.cancel()
            }
        }
    }
}
