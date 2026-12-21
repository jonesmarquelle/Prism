package com.prism.music

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.prism.music.data.looks.LookGallery
import com.prism.music.ui.screens.settings.COMMUNITY_SEARCH_TAG
import com.prism.music.ui.screens.settings.CommunityLooksScreen
import com.prism.music.ui.screens.settings.Gallery
import com.prism.music.ui.screens.settings.LooksPage
import com.prism.music.ui.screens.settings.SettingsTags
import com.prism.music.ui.screens.settings.communityLooksShown
import com.prism.music.ui.screens.settings.gallery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 1.8.9.5, I239: the community gallery on a screen of its own. The Looks page keeps one row whatever the gallery's size;
 * the screen lists newest first, narrows by a search once it is long, and a tap leads to the preview. The index is a
 * copy kept on the phone (as the app keeps one), so nothing is downloaded.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w360dp-h12000dp-xhdpi")
class CommunityLooksScreenTest : ThemeLooksPageHarness(androidx.compose.ui.test.junit4.v2.createComposeRule()) {
    /** A code that reads as a Look: the repository's own first entry. */
    private val code: String by lazy {
        Regex("\"code\"\\s*:\\s*\"([^\"]+)\"").find(File("../themes/index.json").readText())!!.groupValues[1]
    }

    /** [n] Looks, "Look 01"…: the odd ones by alice, the even ones by bob; the last is the newest. */
    private fun seed(n: Int) {
        val entries = (1..n).joinToString(",") { i ->
            val id = "look-%02d".format(i)
            """{"id":"$id","name":"Look %02d","by":"${if (i % 2 == 1) "alice" else "bob"}","note":"note %02d","code":"$code"}""".format(i, i)
        }
        val dir = File(RuntimeEnvironment.getApplication().filesDir, "looks").apply { mkdirs() }
        File(dir, "gallery.json").writeText("""{"format":1,"looks":[$entries]}""")
    }

    @Before fun forgetTheLastGallery() {
        gallery.value = Gallery.Closed
    }

    @org.junit.After fun forgetThisGallery() {
        gallery.value = Gallery.Closed
    }

    /** Waits longer than the harness's 8 s: a busy PC draws the first Looks slowly. */
    private fun waitFor(what: String, check: () -> Boolean) {
        runCatching { compose.waitUntil(40_000) { check() } }.onFailure { throw AssertionError("Waited in vain for $what: ${listed()}", it) }
        compose.waitForIdle()
    }

    private fun listed() = textsOf(compose.onNodeWithTag(SettingsTags.PAGE_LIST, useUnmergedTree = true).fetchSemanticsNode())

    private fun looksShown() = Regex("Look \\d\\d").findAll(listed().joinToString("\n")).map { it.value }.distinct().toList()

    @Test fun theLooksPageHasOneRowWhateverTheGalleryHolds() {
        seed(30)
        val parsed = LookGallery.parse(File(RuntimeEnvironment.getApplication().filesDir, "looks/gallery.json").readText(), container.settings.lookKinds)
        assertEquals(30, parsed.size)
        gallery.value = Gallery.Shown(parsed)
        show { LooksPage(0.dp, onSearch = {}) }
        assertBudgets()
        val community = groups().first { it.first == "Community" }.second.map { titleOf(it) }
        assertEquals(listOf("Community Looks", "Add your Look"), community)
        assertTrue("no Look of the gallery is drawn on the page: ${looksShown()}", looksShown().isEmpty())
    }

    /**
     * The list is read off the main thread; what it says must be put on screen from the main thread, as in the app. Under
     * the old compose rule it was written on the reading thread, and the screen now and then stayed on its spinner (see
     * [ComposeTestThreadTest]).
     */
    @Test fun theLoadedListIsTakenOnTheMainThread() {
        seed(3)
        val main = Thread.currentThread()
        val wrote = java.util.Collections.synchronizedList(ArrayList<Pair<Thread, Gallery>>())
        val watch = Snapshot.registerGlobalWriteObserver { if (it === gallery) wrote += Thread.currentThread() to Snapshot.withoutReadObservation { gallery.value } }
        try {
            show { CommunityLooksScreen(0.dp) }
            waitFor("the answer") { wrote.any { it.second is Gallery.Shown } }
        } finally {
            watch.dispose()
        }
        assertEquals(emptyList<String>(), wrote.filter { it.first !== main }.map { "${it.second.javaClass.simpleName} on ${it.first.name}" })
    }

    @Test fun theScreenListsNewestFirst() {
        seed(12)
        show { CommunityLooksScreen(0.dp) }
        waitFor("the Looks") { looksShown().isNotEmpty() }
        assertEquals((12 downTo 1).map { "Look %02d".format(it) }, looksShown())
    }

    @Test fun theSearchNarrowsByAuthorNameAndNote() {
        seed(12)
        show { CommunityLooksScreen(0.dp) }
        waitFor("the Looks") { looksShown().size == 12 }
        compose.onNodeWithTag(COMMUNITY_SEARCH_TAG).performTextInput("bob")
        waitFor("the search") { looksShown().size == 6 }
        assertEquals(listOf(12, 10, 8, 6, 4, 2).map { "Look %02d".format(it) }, looksShown())
        // The name and the note count too.
        compose.onNodeWithTag(COMMUNITY_SEARCH_TAG).performTextInput(" look 04")
        waitFor("the search") { looksShown() == listOf("Look 04") }
    }

    @Test fun aShortListHasNoSearchBox() {
        seed(8)
        show { CommunityLooksScreen(0.dp) }
        waitFor("the Looks") { looksShown().size == 8 }
        assertTrue(compose.onAllNodes(hasTestTag(COMMUNITY_SEARCH_TAG)).fetchSemanticsNodes().isEmpty())
    }

    @Test fun aTapShowsThePreviewBeforeApplying() {
        seed(12)
        val before = container.looks.currentId.value
        show { CommunityLooksScreen(0.dp) }
        waitFor("the Looks") { looksShown().size == 12 }
        assertEquals(null, container.looks.pending.value)
        compose.onNodeWithText("Look 12", useUnmergedTree = true).performClick()
        waitFor("the pending Look") { container.looks.pending.value != null }
        assertEquals("Look 12", container.looks.pending.value!!.name)
        // Shown as a preview: nothing is applied yet.
        assertEquals(before, container.looks.currentId.value)
        assertNotNull(container.looks.pending.value)
        // The preview itself is drawn, once (its Save button).
        waitFor("the preview") { compose.onAllNodesWithText(tr(R.string.save)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, compose.onAllNodesWithText(tr(R.string.save)).fetchSemanticsNodes().size)
    }

    @Test fun theWholeListIsNewestFirstAndFiltered() {
        seed(10)
        val all = LookGallery.parse(File(RuntimeEnvironment.getApplication().filesDir, "looks/gallery.json").readText(), container.settings.lookKinds)
        assertEquals((10 downTo 1).map { "Look %02d".format(it) }, communityLooksShown(all, "").map { it.look.name })
        assertEquals(listOf("Look 09", "Look 07", "Look 05", "Look 03", "Look 01"), communityLooksShown(all, "ALICE").map { it.look.name })
        assertEquals(listOf("Look 03"), communityLooksShown(all, "alice 03").map { it.look.name })
        assertFalse(communityLooksShown(all, "nobody").isNotEmpty())
        // A word only the note holds ("note 07": the names say "Look 07") finds it too.
        assertEquals(listOf("Look 07"), communityLooksShown(all, "note 07").map { it.look.name })
    }
}
