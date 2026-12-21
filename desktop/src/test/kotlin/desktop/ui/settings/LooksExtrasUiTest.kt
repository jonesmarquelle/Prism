package desktop.ui.settings

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.prism.music.R
import com.prism.music.data.looks.BuiltInLooks
import com.prism.music.data.looks.GalleryEntry
import com.prism.music.data.looks.GalleryLook
import com.prism.music.data.looks.LookCode
import com.prism.music.data.looks.LookGallery
import com.prism.music.data.looks.LookSchedule
import com.prism.music.data.looks.LookStore
import com.prism.music.data.looks.SeasonPrompt
import com.prism.music.data.looks.Seasons
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.tr
import desktop.test.TestSettings
import desktop.ui.settings.pages.CommunityGallery
import desktop.ui.settings.pages.CommunityTags
import desktop.ui.settings.pages.HolidayModeQuestion
import desktop.ui.settings.pages.LooksTags
import desktop.ui.settings.pages.communityGallery
import desktop.ui.settings.pages.communityLooksShown
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** B13 and B15 in use: the season's Look and Holiday Mode, Community Looks, and the day/night schedule's next turn. */
class LooksExtrasUiTest {
    @get:Rule val rule = createComposeRule()

    @After fun reset() {
        Seasons.clock = null
        communityGallery.value = CommunityGallery.Loading
    }

    private fun on(date: LocalDate) { Seasons.clock = Clock.fixed(date.atTime(12, 0).toInstant(ZoneOffset.UTC), ZoneId.of("UTC")) }

    private fun lookStore(repo: SettingsRepository) =
        LookStore(android.content.FilePrefsContext(TestSettings.newDir()), repo, CoroutineScope(SupervisorJob() + Dispatchers.Default))

    private fun show(repo: SettingsRepository, looks: LookStore, actions: SettingsActions = SettingsActions()) {
        rule.setContent {
            val s by repo.flow.collectAsState()
            PrismDesktopTheme(settings = s, systemDark = false) { SettingsScreen(repo, SettingsPage.LOOKS, {}, looks, actions) }
        }
        rule.waitForIdle()
    }

    /** A gallery whose index is [index], served by a fake GitHub (nothing leaves the computer). */
    private fun gallery(repo: SettingsRepository, index: String): LookGallery {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(index.toResponseBody("application/json".toMediaType())).build()
        }.build()
        return LookGallery(http, TestSettings.newDir(), { repo.lookKinds })
    }

    private fun entry(id: String, name: String, by: String, look: String = "paper") =
        """{"id":"$id","name":"$name","by":"$by","code":"${LookCode.encode(BuiltInLooks.of(look)!!)}"}"""

    @Test fun theGalleryListsNewestFirstAndFilters() {
        val looks = listOf("a" to "Made-up Dawn", "b" to "Harbor Night", "c" to "Made-up Moss").map { (id, name) ->
            GalleryLook(GalleryEntry(id, name, by = "someone", code = ""), BuiltInLooks.all.first().copy(id = "gallery-$id", name = name))
        }
        assertEquals(listOf("c", "b", "a"), communityLooksShown(looks, "").map { it.entry.id })
        assertEquals(listOf("c", "a"), communityLooksShown(looks, " made-UP ").map { it.entry.id })
        assertEquals(listOf("b"), communityLooksShown(looks, "harbor night").map { it.entry.id })
    }

    @Test fun theRepositorysGalleryReadsOnTheDesktopWithItsFiveNewLooks() {
        // Prism's own themes/index.json, read as the desktop reads GitHub's copy: every Look in it, newest first.
        val repo = TestSettings.fresh()
        val text = java.io.File("../themes/index.json").readText()
        val looks = LookGallery.parse(text, repo.lookKinds)
        val raw = Regex("\"id\"\\s*:").findAll(text).count()
        assertEquals(raw, looks.size)
        // Newest first: the file's last entry leads (the gallery keeps growing, so it isn't named here), and the five
        // Looks added in 1.8.9 stay, in their order.
        val shown = communityLooksShown(looks, "").map { it.look.name }
        assertEquals(looks.last().look.name, shown.first())
        val five = listOf("Midnight+", "Void Pulse", "Accent Glass", "Minimal Vinyl", "Matro")
        assertEquals(five, shown.filter { it in five })
    }

    @Test fun communityLooksOpenAndALookShowsBeforeItsApplied() {
        val repo = TestSettings.fresh()
        val index = """{"format":1,"looks":[${entry("dawn", "Made-up Dawn", "ana")},${entry("moss", "Made-up Moss", "bo", "midnight")}]}"""
        var opened: String? = null
        show(repo, lookStore(repo), SettingsActions(gallery = gallery(repo, index), openLink = { opened = it }))
        rule.onNodeWithTag(CommunityTags.ADD).performScrollTo().performClick()
        assertEquals(LookGallery.ADD_YOURS, opened)
        rule.onNodeWithTag(CommunityTags.OPEN).performScrollTo().performClick()
        rule.onNodeWithTag(CommunityTags.DIALOG).assertIsDisplayed()
        rule.waitUntil(10_000) { rule.onAllNodesWithTag(LooksTags.card("gallery-moss")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag(LooksTags.card("gallery-dawn")).assertIsDisplayed()
        rule.onNodeWithTag(LooksTags.card("gallery-moss")).performClick()
        // The Look is shown first: Use this Look applies it.
        rule.waitUntil(10_000) { rule.onAllNodesWithTag(LooksTags.USE).fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodesWithTag(CommunityTags.DIALOG).assertCountEquals(0)
    }

    @Test fun anUnreadableGallerySaysWhy() {
        val repo = TestSettings.fresh()
        show(repo, lookStore(repo), SettingsActions(gallery = gallery(repo, "not json")))
        rule.onNodeWithTag(CommunityTags.OPEN).performScrollTo().performClick()
        rule.waitUntil(10_000) { rule.onAllNodes(hasText(tr(R.string.couldn_t_load_the_gallery), substring = true)).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun noGalleryNoCommunityRow() {
        val repo = TestSettings.fresh()
        show(repo, lookStore(repo))
        rule.onAllNodesWithTag(CommunityTags.OPEN).assertCountEquals(0)
    }

    @Test fun inDecemberTheHolidayLookHasItsOwnCard() {
        on(LocalDate.of(2026, 12, 12))
        val repo = TestSettings.fresh()
        val looks = lookStore(repo)
        show(repo, looks)
        rule.onNodeWithTag(CommunityTags.SEASON).performScrollTo().assertIsDisplayed()
        rule.onAllNodes(hasText(tr(R.string.for_the_season, BuiltInLooks.of("holiday")!!.name))).assertCountEquals(1)
        // Not again in Prism's grid, and Harvest (November's) not at all.
        rule.onAllNodesWithTag(LooksTags.card("holiday")).assertCountEquals(0)
        rule.onAllNodesWithTag(LooksTags.card("harvest")).assertCountEquals(0)
        rule.onNodeWithTag(CommunityTags.SEASON_USE).performClick()
        rule.waitUntil(15_000) { looks.currentId.value == "holiday" }
    }

    @Test fun outOfSeasonNoSeasonalLooks() {
        on(LocalDate.of(2026, 6, 1))
        val repo = TestSettings.fresh()
        show(repo, lookStore(repo))
        rule.onAllNodesWithTag(CommunityTags.SEASON).assertCountEquals(0)
        rule.onAllNodesWithTag(LooksTags.card("holiday")).assertCountEquals(0)
        rule.onAllNodesWithTag(LooksTags.card("harvest")).assertCountEquals(0)
        rule.onNodeWithTag(LooksTags.card("paper")).performScrollTo().assertIsDisplayed()
    }

    @Test fun holidayModeIsAskedOnceASeason() {
        val day = LocalDate.of(2026, 12, 5)
        val repo = TestSettings.fresh()
        val looks = lookStore(repo)
        val prompts = android.content.FilePrefsContext(TestSettings.newDir())
        rule.setContent {
            val s by repo.flow.collectAsState()
            PrismDesktopTheme(settings = s, systemDark = false) { HolidayModeQuestion(looks, prompts, onboarded = true, today = { day }) }
        }
        rule.waitUntil(10_000) { rule.onAllNodesWithTag(CommunityTags.HOLIDAY).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag(CommunityTags.HOLIDAY_ON).performClick()
        rule.waitUntil(15_000) { looks.currentId.value == "holiday" }
        assertTrue(SeasonPrompt.key(com.prism.music.data.looks.Season.HOLIDAY, day) in SeasonPrompt.asked(prompts))
        // Asked: not again this season.
        assertEquals(null, SeasonPrompt.due(day, SeasonPrompt.asked(prompts), true, null))
    }

    /** On a first start the tour comes first: the question waits until it ends, instead of opening over its card. */
    @Test fun holidayModeWaitsForTheTour() {
        val repo = TestSettings.fresh()
        val looks = lookStore(repo)
        val prompts = android.content.FilePrefsContext(TestSettings.newDir())
        desktop.ui.tour.DesktopCoach.start(listOf(desktop.ui.tour.DesktopCoachStep(anchor = null, caption = "A made-up step")))
        try {
            rule.setContent {
                PrismDesktopTheme(settings = repo.flow.value, systemDark = false) {
                    HolidayModeQuestion(looks, prompts, onboarded = true, today = { LocalDate.of(2026, 12, 5) })
                }
            }
            rule.mainClock.advanceTimeBy(5_000)
            rule.waitForIdle()
            rule.onAllNodesWithTag(CommunityTags.HOLIDAY).assertCountEquals(0)
        } finally {
            desktop.ui.tour.DesktopCoach.skip()
        }
        rule.waitUntil(10_000) { rule.onAllNodesWithTag(CommunityTags.HOLIDAY).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun notBeforeSetUpNorOutOfSeason() {
        val repo = TestSettings.fresh()
        val looks = lookStore(repo)
        val prompts = android.content.FilePrefsContext(TestSettings.newDir())
        rule.setContent {
            PrismDesktopTheme(settings = repo.flow.value, systemDark = false) {
                HolidayModeQuestion(looks, prompts, onboarded = false, today = { LocalDate.of(2026, 12, 5) })
                HolidayModeQuestion(looks, prompts, onboarded = true, today = { LocalDate.of(2026, 6, 5) })
            }
        }
        rule.mainClock.advanceTimeBy(3_000)
        rule.waitForIdle()
        rule.onAllNodesWithTag(CommunityTags.HOLIDAY).assertCountEquals(0)
    }

    @Test fun dayAndNightSaysWhatComesNext() {
        val repo = TestSettings.fresh()
        val looks = lookStore(repo)
        looks.setSchedule(LookSchedule(on = true, day = "paper", night = "midnight", sun = false, dayAt = 7 * 60, nightAt = 20 * 60))
        show(repo, looks)
        val prefix = tr(R.string.next_at, "\u0000", "").substringBefore("\u0000")
        rule.onNodeWithTag(LooksTags.NEXT).performScrollTo()
        assertTrue(rule.onAllNodes(hasText(prefix, substring = true)).fetchSemanticsNodes().isNotEmpty())
    }
}
