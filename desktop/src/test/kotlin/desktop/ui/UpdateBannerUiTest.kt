package desktop.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import desktop.app.DesktopUpdates
import desktop.ui.debug.FakePlayer
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream

/** "Prism 1.9.1 is out" across the top; What's new opens the page, Not now hides it. */
class UpdateBannerUiTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun theBannerOffersTheUpdateAndNotNowHidesIt() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val opened = mutableListOf<String>()
        val net = object : DesktopUpdates.Net {
            override fun latest(etag: String?) = """{"tag_name":"v1.9.1","html_url":"https://github.com/Yigder/Prism/releases/tag/v1.9.1","assets":[]}""" to null
            override fun download(url: String): Pair<InputStream, Long?> = error("not in this test")
        }
        val launcher = object : DesktopUpdates.Launcher {
            override fun install(msi: File) = error("not in this test")
            override fun open(url: String) { opened += url }
        }
        val updates = DesktopUpdates(net, scope, File(tmp.root, "updates"), "1.9.0", launcher).apply { fetch() }
        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(player = FakePlayer.withDemoQueue(), searchSource = SearchSource { SearchSections() }, updates = updates)
            }
        }
        rule.onNode(hasText("Prism 1.9.1 is out")).assertIsDisplayed()
        rule.onNodeWithTag("update_whats_new").performClick()
        assertEquals(listOf("https://github.com/Yigder/Prism/releases/tag/v1.9.1"), opened)
        rule.onNodeWithTag("update_not_now").performClick()
        rule.onNodeWithTag("update_banner").assertDoesNotExist()
        scope.cancel()
    }
}
