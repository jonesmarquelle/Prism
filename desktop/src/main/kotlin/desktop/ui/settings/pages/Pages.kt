package desktop.ui.settings.pages

import androidx.compose.runtime.Composable
import desktop.ui.settings.PageContext
import desktop.ui.settings.PageSpec
import desktop.ui.settings.SettingsPage
import desktop.ui.settings.SettingsPageFrame

/** Each page of Settings, by its place in the map. */
fun pageSpec(page: SettingsPage): PageSpec = when (page) {
    SettingsPage.LOOKS -> LooksPage
    SettingsPage.THEME_COLORS -> ThemeColorsPage
    SettingsPage.TEXT_ICONS -> TextIconsPage
    SettingsPage.PLAYER -> PlayerPage
    SettingsPage.LYRICS_SING -> LyricsSingPage
    SettingsPage.HOME_LIBRARY -> HomeLibraryPage
    SettingsPage.SIDEBAR_PLAYER_BAR -> SidebarPlayerBarPage
    SettingsPage.PLAYBACK -> PlaybackPage
    SettingsPage.SOUND_QUALITY -> SoundQualityPage
    SettingsPage.KEYS_MOUSE -> KeysMousePage
    SettingsPage.DOWNLOADS_DATA -> DownloadsDataPage
    SettingsPage.RECOMMENDATIONS_HISTORY -> RecommendationsHistoryPage
    SettingsPage.SPEAKERS_TVS_BROWSER -> SpeakersTvsBrowserPage
    SettingsPage.CAR -> Todo(page)
    SettingsPage.ACCOUNTS_SHARING -> AccountsSharingPage
    SettingsPage.LANGUAGE_REGION -> LanguageRegionPage
    SettingsPage.BACKUP_ABOUT -> BackupAboutPage
}

private class Todo(val page: SettingsPage) : PageSpec {
    override val keys: List<String> = emptyList()
    @Composable override fun Content(ctx: PageContext) = SettingsPageFrame(page, ctx, keys) {}
}
