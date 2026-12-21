package com.prism.music

import com.prism.music.data.looks.BuiltInLooks
import com.prism.music.data.looks.LookStore
import com.prism.music.data.prefs.Corners
import com.prism.music.data.prefs.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

/** Looks' switching and History, on a real settings store. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
class LookStoreTest {
    @Test
    fun historyNamesEachChangeForWhatItWas(): Unit = runBlocking {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settings = SettingsRepository(app, scope)
        settings.applyLook(emptyMap())
        withTimeout(5_000) { settings.lookValues.first { it.isEmpty() } }
        val looks = LookStore(app, settings, scope)
        val neon = BuiltInLooks.of("neon")!!

        looks.apply(neon)
        withTimeout(5_000) { looks.steps.first { it.firstOrNull()?.label == "Look → Neon" } }

        // Picked again: nothing changes, so the next real change mustn't be taken for the switch.
        looks.apply(neon)
        delay(300)
        settings.setCorners(Corners.ROUND)
        val step = withTimeout(5_000) { looks.steps.first { it.size >= 2 } }.first()
        assertEquals("Corners → Round", step.label)

        // Undo puts Neon's corners back, and leaves no step for itself.
        looks.undo()
        withTimeout(5_000) { settings.lookValues.first { it["corners"] == "s:SHARP" } }
        assertEquals("Look → Neon", looks.steps.value.first().label)

        // Your own mix (Neon with round corners isn't any Look) is kept as "Before Paper" when Paper goes on.
        settings.setCorners(Corners.EXTRA)
        withTimeout(5_000) { settings.lookValues.first { it["corners"] == "s:EXTRA" } }
        val paper = BuiltInLooks.of("paper")!!
        assertEquals(true, looks.changes(paper)?.startsWith("Changes your theme, colors, type, backgrounds and layout"))
        looks.apply(paper)
        val before = looks.mine.value.single { it.id == LookStore.BEFORE_ID }
        assertEquals("Before Paper", before.name)
        assertEquals("s:EXTRA", before.values["corners"])
        assertEquals("s:MONO", before.values["font_choice"])
        // Switching from a Look (Paper) to another keeps nothing new.
        looks.apply(neon)
        assertEquals("Before Paper", looks.mine.value.single { it.id == LookStore.BEFORE_ID }.name)
        looks.delete(LookStore.BEFORE_ID)
    }

    @Test
    fun yourLookCanBeUpdatedWithLaterChanges(): Unit = runBlocking {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settings = SettingsRepository(app, scope)
        settings.applyLook(emptyMap())
        withTimeout(5_000) { settings.lookValues.first { it.isEmpty() } }
        val looks = LookStore(app, settings, scope)

        settings.setCorners(Corners.SHARP)
        withTimeout(5_000) { settings.lookValues.first { it["corners"] == "s:SHARP" } }
        val mine = looks.saveCurrent("Mine")
        withTimeout(5_000) { looks.currentId.first { it == mine.id } }
        withTimeout(5_000) { looks.edited.first { it == null } }

        // Changed (back to how Prism comes, which is Prism's own Look: still a change to yours) after saving: Prism offers to update it.
        settings.setCorners(Corners.ROUND)
        assertEquals(mine.id, withTimeout(5_000) { looks.edited.first { it != null } }!!.id)
        assertEquals(true, looks.edits(mine)?.startsWith("You've changed its"))

        val updated = looks.update(mine)
        assertEquals("s:ROUND", updated.values["corners"])
        assertEquals(mine.created, updated.created)
        assertEquals("Mine", updated.name)
        withTimeout(5_000) { looks.currentId.first { it == mine.id } }
        withTimeout(5_000) { looks.edited.first { it == null } }
        assertEquals(1, looks.mine.value.count { it.id == mine.id })

        // Picking a Look that isn't yours means later changes aren't offered to Mine.
        looks.apply(BuiltInLooks.of("paper")!!)
        settings.setCorners(Corners.EXTRA)
        withTimeout(5_000) { settings.lookValues.first { it["corners"] == "s:EXTRA" } }
        delay(300)
        assertEquals(null, looks.edited.value)
        looks.delete(mine.id)
        looks.delete(LookStore.BEFORE_ID)
    }

    /**
     * 1.8.0: a seasonal Look goes away with its month. On it at the turn, the Look before it comes back (once: a Look
     * picked afterwards stays); your own mix comes back through "Before <Look>"; changed since, your changes stay and only
     * its background goes.
     */
    @Test
    fun theEndOfTheSeasonBringsBackTheLookBefore(): Unit = runBlocking {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        com.prism.music.data.looks.Seasons.clock = java.time.Clock.fixed(java.time.Instant.parse("2026-11-15T12:00:00Z"), java.time.ZoneId.of("UTC"))
        try {
            val settings = SettingsRepository(app, scope)
            settings.applyLook(emptyMap())
            withTimeout(5_000) { settings.lookValues.first { it.isEmpty() } }
            val looks = LookStore(app, settings, scope)
            looks.mine.value.forEach { looks.delete(it.id) }
            val harvest = BuiltInLooks.of("harvest")!!
            val paper = BuiltInLooks.of("paper")!!

            // On Paper, then Harvest in November.
            looks.apply(paper)
            withTimeout(5_000) { looks.currentId.first { it == "paper" } }
            looks.apply(harvest)
            withTimeout(5_000) { looks.currentId.first { it == "harvest" } }
            // Still November: nothing ends.
            assertEquals(false, looks.endSeasons(java.time.LocalDate.of(2026, 11, 30)))
            assertEquals("harvest", looks.currentId.value)
            // December 1st: Paper comes back.
            assertEquals(true, looks.endSeasons(java.time.LocalDate.of(2026, 12, 1)))
            withTimeout(5_000) { looks.currentId.first { it == "paper" } }
            withTimeout(5_000) { looks.steps.first { it.firstOrNull()?.label == "Harvest is over: back to Paper" } }
            // Only once a turn: put back on (by hand) in December, it's left alone the rest of that season.
            looks.apply(harvest)
            withTimeout(5_000) { looks.currentId.first { it == "harvest" } }
            assertEquals(false, looks.endSeasons(java.time.LocalDate.of(2026, 12, 2)))

            // Your own mix (round corners), then Holiday in December: January brings your mix back.
            settings.applyLook(emptyMap())
            settings.setCorners(Corners.EXTRA)
            withTimeout(5_000) { settings.flow.first { it.corners == Corners.EXTRA } }
            val mix = withTimeout(5_000) { settings.lookValues.first { it["corners"] == "s:EXTRA" && it.size == 1 } }
            delay(300)
            looks.apply(BuiltInLooks.of("holiday")!!)
            withTimeout(5_000) { looks.currentId.first { it == "holiday" } }
            assertEquals(true, looks.endSeasons(java.time.LocalDate.of(2027, 1, 1)))
            withTimeout(5_000) { settings.lookValues.first { it == mix } }

            // Changed since: Holiday with sharp corners. At the next turn only its background goes; the colors and the
            // corners are the listener's now.
            looks.apply(BuiltInLooks.of("holiday")!!)
            settings.setCorners(Corners.SHARP)
            withTimeout(5_000) { settings.lookValues.first { it["corners"] == "s:SHARP" } }
            assertEquals(true, looks.endSeasons(java.time.LocalDate.of(2028, 1, 1)))
            val after = withTimeout(5_000) { settings.lookValues.first { !(it["backdrops"] ?: "").contains("HOLIDAY") } }
            assertEquals("s:SHARP", after["corners"])
            assertEquals("s:HOLIDAY", after["spectrum_preset"])
        } finally {
            com.prism.music.data.looks.Seasons.clock = null
            looks@ run { }
        }
    }

    /** #174: Day and night switching away from your own settings keeps them, says so once, and can bring them back. */
    @Test
    fun theScheduleSaysWhereYourSettingsWent(): Unit = runBlocking {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settings = SettingsRepository(app, scope)
        settings.applyLook(emptyMap())
        withTimeout(5_000) { settings.lookValues.first { it.isEmpty() } }
        val looks = LookStore(app, settings, scope)
        looks.dismissKept()
        // Own Looks other tests left in the shared store could match these settings, which then aren't "your own".
        looks.mine.value.forEach { looks.delete(it.id) }

        settings.setCorners(Corners.EXTRA)
        withTimeout(5_000) { settings.lookValues.first { it["corners"] == "s:EXTRA" } }
        // apply() reads the settings as Prism holds them, which can trail the store by a moment.
        withTimeout(5_000) { settings.flow.first { it.corners == Corners.EXTRA } }
        val midnight = BuiltInLooks.of("midnight")!!
        looks.apply(midnight, "Midnight for the night", scheduled = true)
        // 1.8.9.6 (I274): the turn changed only colors and backdrop; the corners stay, so nothing needs a notice. The old
        // settings are still kept as "Before Midnight".
        assertEquals(null, looks.keptBySchedule.value)
        assertEquals("s:EXTRA", settings.lookValuesOf(settings.prefsLatest())["corners"])
        val before = looks.mine.value.single { it.id == LookStore.BEFORE_ID }
        assertEquals("Before Midnight", before.name)
        assertEquals(true, before.note.contains("Day and night"))

        // A switch you make yourself says nothing; the notice brings your settings back.
        looks.bringBackKept()
        assertEquals(null, looks.keptBySchedule.value)
        withTimeout(5_000) { settings.lookValues.first { it["corners"] == "s:EXTRA" } }
        looks.delete(LookStore.BEFORE_ID)
    }

    // ------------------------------------------------ 1.8.9.6 (I274): Day and night keeps what you changed on top

    private suspend fun dayAndNight(): Triple<LookStore, SettingsRepository, com.prism.music.data.looks.Look> {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settings = SettingsRepository(app, scope)
        settings.applyLook(emptyMap())
        withTimeout(5_000) { settings.lookValues.first { it.isEmpty() } }
        val looks = LookStore(app, settings, scope)
        looks.dismissKept()
        looks.mine.value.forEach { looks.delete(it.id) }
        looks.setSchedule(com.prism.music.data.looks.LookSchedule(day = "paper", night = "midnight"))
        // Day is Paper; it goes on as a Look.
        looks.apply(BuiltInLooks.of("paper")!!)
        withTimeout(5_000) { settings.lookValues.first { it["theme_mode"] == "s:LIGHT" } }
        return Triple(looks, settings, BuiltInLooks.of("midnight")!!)
    }

    private suspend fun handMade(settings: SettingsRepository) {
        settings.setPlayerButtons(listOf(com.prism.music.data.prefs.PlayerButton.LYRICS, com.prism.music.data.prefs.PlayerButton.QUEUE))
        settings.setNavTabs(listOf(com.prism.music.data.prefs.NavTab.HOME, com.prism.music.data.prefs.NavTab.SEARCH, com.prism.music.data.prefs.NavTab.LIBRARY))
        settings.setCoverSize(com.prism.music.data.prefs.CoverSize.FULL)
        settings.setHomeHeader(com.prism.music.data.prefs.HomeHeader.NONE)
        withTimeout(5_000) { settings.lookValues.first { it["cover_size"] == "s:FULL" && it["home_header"] == "s:NONE" && it.containsKey("nav_tabs") && it.containsKey("player_buttons") } }
        withTimeout(5_000) { settings.flow.first { it.coverSize == com.prism.music.data.prefs.CoverSize.FULL } }
    }

    @Test
    fun theScheduledTurnKeepsWhatYouChangedAndChangesOnlyColorsAndBackdrop(): Unit = runBlocking {
        val (looks, settings, night) = dayAndNight()
        handMade(settings)
        val tabs = settings.lookValues.value["nav_tabs"]
        val buttons = settings.lookValues.value["player_buttons"]

        looks.apply(night, "Midnight for the night", scheduled = true)
        val now = settings.lookValuesOf(settings.prefsLatest())
        // Hand-made: kept.
        assertEquals("s:FULL", now["cover_size"])
        assertEquals("s:NONE", now["home_header"])
        assertEquals(tabs, now["nav_tabs"])
        assertEquals(buttons, now["player_buttons"])
        // Colors and backdrop: Midnight's.
        assertEquals("s:DARK", now["theme_mode"])
        val midnight = settings.lookAfter(night.values)
        com.prism.music.data.looks.LookColors.names.forEach { k -> assertEquals("color key $k", midnight[k], now[k]) }
        // Nothing is put out of sight, so there's no notice.
        assertEquals(null, looks.keptBySchedule.value)
        looks.delete(LookStore.BEFORE_ID)
    }

    @Test
    fun theScheduledTurnFromAnUnchangedLookAppliesTheNewLookInFull(): Unit = runBlocking {
        val (looks, settings, night) = dayAndNight()
        looks.apply(night, "Midnight for the night", scheduled = true)
        withTimeout(5_000) { settings.lookValues.first { it["theme_mode"] == "s:DARK" } }
        assertEquals(true, looks.isOn(night))
        assertEquals(null, looks.keptBySchedule.value)
    }

    @Test
    fun pickingALookByHandStillReplacesWhatYouChanged(): Unit = runBlocking {
        val (looks, settings, night) = dayAndNight()
        handMade(settings)
        looks.apply(night)
        withTimeout(5_000) { settings.lookValues.first { it["theme_mode"] == "s:DARK" } }
        assertEquals(true, looks.isOn(night))
        assertEquals(null, settings.lookValuesOf(settings.prefsLatest())["cover_size"])
        assertEquals(null, settings.lookValuesOf(settings.prefsLatest())["home_header"])
        looks.delete(LookStore.BEFORE_ID)
    }

    private suspend fun latest(settings: SettingsRepository) = settings.lookValuesOf(settings.prefsLatest())

    /** A turn that changes nothing leaves the settings equal to the "Before" copy; the next turn must still keep the layout. */
    @Test
    fun aTurnThatChangedNothingDoesNotMakeTheNextOneWipeTheLayout(): Unit = runBlocking {
        val (looks, settings, night) = dayAndNight()
        handMade(settings)
        // Day and night switched on while already on the day colors: nothing to change, "Before Paper" holds these settings.
        looks.apply(BuiltInLooks.of("paper")!!, "Paper for the day", scheduled = true)
        looks.apply(night, "Midnight for the night", scheduled = true)
        val now = latest(settings)
        assertEquals("s:FULL", now["cover_size"])
        assertEquals("s:NONE", now["home_header"])
        assertEquals("s:DARK", now["theme_mode"])
        // The one "Before" slot, not one more each turn.
        assertEquals(1, looks.mine.value.count { it.id == LookStore.BEFORE_ID })
        assertEquals(1, looks.mine.value.size)
        looks.delete(LookStore.BEFORE_ID)
    }

    @Test
    fun anUntouchedLayoutWithColorTweaksStillGetsTheFullTurn(): Unit = runBlocking {
        val (looks, settings, night) = dayAndNight()
        settings.editNow { it[androidx.datastore.preferences.core.booleanPreferencesKey("accent_exact")] = true }
        withTimeout(5_000) { settings.lookValues.first { it["accent_exact"] == "b:1" } }
        looks.apply(night, "Midnight for the night", scheduled = true)
        withTimeout(5_000) { settings.lookValues.first { it["theme_mode"] == "s:DARK" } }
        assertEquals(true, looks.isOn(night))
    }

    @Test
    fun undoAfterAPartialTurnPutsEverythingBack(): Unit = runBlocking {
        val (looks, settings, night) = dayAndNight()
        handMade(settings)
        val before = latest(settings)
        looks.apply(night, "Midnight for the night", scheduled = true)
        withTimeout(5_000) { looks.steps.first { it.firstOrNull()?.label == "Midnight for the night" } }
        assertEquals("s:DARK", latest(settings)["theme_mode"])
        looks.undo()
        withTimeout(5_000) { settings.lookValues.first { it == before } }
        assertEquals(before, latest(settings))
        looks.delete(LookStore.BEFORE_ID)
    }

    @Test
    fun aPartialTurnLeavesTheIconsAndTheCustomFontAlone(): Unit = runBlocking {
        val (looks, settings, night) = dayAndNight()
        handMade(settings)
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val icons = looks.currentIcons()
        val odd = night.copy(
            icons = night.icons.copy(weight = "BOLD", likeStar = true),
            values = night.values + (com.prism.music.data.looks.Look.FONT_CHOICE to "s:CUSTOM"),
            font = "deadbeefdeadbeef",
        )
        val fontChoice = latest(settings)[com.prism.music.data.looks.Look.FONT_CHOICE]
        looks.apply(odd, "Midnight for the night", scheduled = true)
        assertEquals("s:DARK", latest(settings)["theme_mode"])
        assertEquals(icons, looks.currentIcons())
        assertEquals(fontChoice, latest(settings)[com.prism.music.data.looks.Look.FONT_CHOICE])
        assertEquals(false, java.io.File(app.filesDir, "fonts/${com.prism.music.ui.theme.AppFonts.FontSlot.APP.fileName}").exists())
        looks.delete(LookStore.BEFORE_ID)
    }

    @Test
    fun aHandPickedIconStyleCountsAsYourLayout(): Unit = runBlocking {
        val (looks, settings, night) = dayAndNight()
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        com.prism.music.ui.theme.IconStyle.save(app, com.prism.music.ui.theme.IconWeight.BOLD, true)
        val nightBold = night.copy(icons = night.icons.copy(weight = "THIN"))
        looks.apply(nightBold, "Midnight for the night", scheduled = true)
        assertEquals("s:DARK", settings.lookValuesOf(settings.prefsLatest())["theme_mode"])
        assertEquals("BOLD", looks.currentIcons().weight)
        looks.delete(LookStore.BEFORE_ID)
    }

    @Test
    fun untouchedIconsStillTakeTheNewLooksIconsInAFullTurn(): Unit = runBlocking {
        val (looks, settings, night) = dayAndNight()
        val nightThin = night.copy(icons = night.icons.copy(weight = "THIN"))
        looks.apply(nightThin, "Midnight for the night", scheduled = true)
        assertEquals("s:DARK", settings.lookValuesOf(settings.prefsLatest())["theme_mode"])
        assertEquals("THIN", looks.currentIcons().weight)
    }
}
