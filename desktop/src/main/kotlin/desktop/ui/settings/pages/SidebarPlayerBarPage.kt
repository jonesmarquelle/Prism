package desktop.ui.settings.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.prism.music.R
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.CardSize
import com.prism.music.data.prefs.MiniPlayerStyle
import com.prism.music.data.prefs.MiniProgress
import com.prism.music.data.prefs.NavBarFill
import com.prism.music.data.prefs.NavBarSize
import com.prism.music.data.prefs.NavBarStyle
import com.prism.music.data.prefs.NavBarTint
import com.prism.music.data.prefs.NavLabels
import com.prism.music.data.prefs.NavTab
import com.prism.music.data.prefs.ScrubberColor
import com.prism.music.data.prefs.TabTint
import com.prism.music.data.prefs.TitleSize
import com.prism.music.data.prefs.UiDensity
import com.prism.music.tr
import com.prism.music.ui.screens.ShowOption
import com.prism.music.ui.screens.settings.ChoiceRow
import com.prism.music.ui.screens.settings.PickListRow
import com.prism.music.ui.screens.settings.PickRow
import com.prism.music.ui.screens.settings.ShowChipsRow
import com.prism.music.ui.screens.settings.SliderRow
import com.prism.music.ui.screens.settings.SwitchRow
import desktop.ui.settings.DesktopWords
import desktop.ui.settings.Group
import desktop.ui.settings.OrderRow
import desktop.ui.settings.PageContext
import desktop.ui.settings.PageSpec
import desktop.ui.settings.SettingsPage
import desktop.ui.settings.SettingsPageFrame
import desktop.ui.settings.SheetOfRows
import desktop.ui.settings.TextRow
import desktop.ui.settings.percent

private fun progressColorName(c: ScrubberColor) = if (c == ScrubberColor.WHITE) tr(R.string.plain) else c.label

/**
 * Settings → Sidebar & player bar: the phone's Tabs & mini player for a window. The tab bar is the sidebar (its style,
 * labels, size, fill and tint; its items, their names and the page Prism opens on), the mini player is the player bar,
 * and Pages keeps its three rows. Same stored keys as the phone; the status bar and tablet rows are phone-only.
 */
object SidebarPlayerBarPage : PageSpec {
    override val keys = listOf(
        "nav_style", "nav_labels", "nav_bar_size", "nav_bar_fill", "nav_bar_tint", "tab_icon_tint", "tab_line_hidden",
        "nav_tabs", "tab_names", "start_tab",
        "mini_player_style", "mini_large_cover", "mini_player_joined", "mini_prev_button", "mini_play_button", "mini_skip_buttons",
        "mini_progress", "mini_progress_color", "mini_cover_color", "mini_fill_strength",
        "ui_density", "title_size", "card_size",
    )

    override fun value(s: AppSettings): String = listOf(s.navStyle.label, s.miniPlayerStyle.label).joinToString(" · ")

    @Composable
    override fun Content(ctx: PageContext) {
        val s = ctx.s
        val d = ctx.d
        val prefs = ctx.prefs
        // As the sidebar names them (the phone's Search tab is Explore here).
        val name: (NavTab) -> String = { desktop.ui.chrome.tabName(s, it) }
        SettingsPageFrame(SettingsPage.SIDEBAR_PLAYER_BAR, ctx, keys) {
            Group(DesktopWords.SIDEBAR) {
                ChoiceRow(DesktopWords.SIDEBAR_STYLE, NavBarStyle.entries, s.navStyle, { it.label }, changed = s.navStyle != d.navStyle) { prefs.setNavStyle(it) }
                if (s.navStyle != NavBarStyle.MINIMAL) PickListRow(
                    DesktopWords.SIDEBAR_LABELS, NavLabels.entries, s.navLabels, { it.label }, info = tr(R.string.never_shows_only_the_icons_words),
                    changed = s.navLabels != d.navLabels,
                ) { prefs.setNavLabels(it) }
                ChoiceRow(DesktopWords.SIDEBAR_SIZE, NavBarSize.entries, s.navBarSize, { it.label }, changed = s.navBarSize != d.navBarSize) { prefs.setNavBarSize(it) }
                ChoiceRow(
                    DesktopWords.SIDEBAR_FILL, NavBarFill.entries, s.navBarFill, { it.label }, info = tr(R.string.see_through_lets_the_page_show),
                    changed = s.navBarFill != d.navBarFill,
                ) { prefs.setNavBarFill(it) }
                ChoiceRow(
                    DesktopWords.SIDEBAR_TINT, NavBarTint.entries, s.view.navBarTint, { it.label }, info = tr(R.string.nav_bar_tint_info),
                    changed = s.view.navBarTint != d.view.navBarTint,
                ) { prefs.setNavBarTint(it) }
                ChoiceRow(DesktopWords.SIDEBAR_ICON_COLOR, TabTint.entries, s.shapes.tabTint, { it.label }, changed = s.shapes.tabTint != d.shapes.tabTint) { prefs.setTabTint(it) }
                SwitchRow(
                    DesktopWords.SIDEBAR_MARK_HIDDEN, s.shapes.tabLineHidden, changed = s.shapes.tabLineHidden != d.shapes.tabLineHidden,
                ) { prefs.setTabLineHidden(it) }
            }
            Group(tr(R.string.tabs), info = tr(R.string.d_override_sidebar_items_info, NavTab.MAX)) {
                OrderRow(DesktopWords.SIDEBAR_ITEMS, NavTab.entries, s.navTabs, name, changed = s.navTabs != d.navTabs, min = 1) { next ->
                    prefs.setNavTabs(next.take(NavTab.MAX))
                    if (s.startTab !in next && next.isNotEmpty()) prefs.setStartTab(next.first())
                }
                var naming by remember { mutableStateOf(false) }
                PickRow(
                    DesktopWords.ITEM_NAMES, s.navTabs.joinToString(" · ") { name(it) }, changed = s.tabNames != d.tabNames,
                ) { naming = true }
                if (naming) SheetOfRows(DesktopWords.ITEM_NAMES, { naming = false }) {
                    s.navTabs.forEach { t ->
                        TextRow(desktop.ui.chrome.desktopTabLabel(t), s.tabNames[t].orEmpty(), desktop.ui.chrome.desktopTabLabel(t), changed = !s.tabNames[t].isNullOrBlank()) { prefs.setTabName(t, it) }
                    }
                }
                val start = if (s.startTab in s.navTabs) s.startTab else s.navTabs.firstOrNull() ?: NavTab.HOME
                ChoiceRow(
                    tr(R.string.open_prism_on), s.navTabs.ifEmpty { listOf(NavTab.HOME) }, start, name,
                    info = tr(R.string.from_prism_s_next_start), changed = start != d.startTab,
                ) { prefs.setStartTab(it) }
            }
            Group(DesktopWords.PLAYER_BAR) {
                ChoiceRow(DesktopWords.PLAYER_BAR_STYLE, MiniPlayerStyle.entries, s.miniPlayerStyle, { it.label }, changed = s.miniPlayerStyle != d.miniPlayerStyle) { prefs.setMiniPlayerStyle(it) }
                if (s.miniPlayerStyle == MiniPlayerStyle.CARD) SwitchRow(
                    DesktopWords.PLAYER_BAR_COVER, s.view.miniLargeCover, changed = s.view.miniLargeCover != d.view.miniLargeCover,
                ) { prefs.setMiniLargeCover(it) }
                SwitchRow(DesktopWords.JOINED, s.miniPlayerJoined, changed = s.miniPlayerJoined != d.miniPlayerJoined) { prefs.setMiniPlayerJoined(it) }
                ShowChipsRow(
                    DesktopWords.PLAYER_BAR_BUTTONS,
                    listOf(
                        ShowOption(tr(R.string.widget_previous), s.miniPrevButton) { prefs.setMiniPrevButton(it) },
                        ShowOption(tr(R.string.play_pause), s.view.miniPlayButton) { prefs.setMiniPlayButton(it) },
                        ShowOption(tr(R.string.widget_next), s.miniSkipButtons) { prefs.setMiniSkipButtons(it) },
                    ),
                    changed = s.miniPrevButton != d.miniPrevButton || s.view.miniPlayButton != d.view.miniPlayButton || s.miniSkipButtons != d.miniSkipButtons,
                )
                ChoiceRow(DesktopWords.PLAYER_BAR_PROGRESS, MiniProgress.entries, s.miniProgress, { it.label }, changed = s.miniProgress != d.miniProgress) { prefs.setMiniProgress(it) }
                if (s.miniProgress != MiniProgress.NONE) ChoiceRow(
                    DesktopWords.PLAYER_BAR_PROGRESS_COLOR, ScrubberColor.entries, s.view.miniProgressColor, ::progressColorName,
                    changed = s.view.miniProgressColor != d.view.miniProgressColor,
                ) { prefs.setMiniProgressColor(it) }
                SwitchRow(
                    tr(R.string.tint_with_the_cover_color), s.view.miniCoverColor, info = tr(R.string.tint_with_the_cover_color_info),
                    changed = s.view.miniCoverColor != d.view.miniCoverColor,
                ) { prefs.setMiniCoverColor(it) }
                if (s.miniProgress == MiniProgress.FILL || s.view.miniCoverColor) SliderRow(
                    tr(R.string.fill_strength), s.view.miniFillStrength, 0.1f..0.9f, ::percent, changed = s.view.miniFillStrength != d.view.miniFillStrength,
                ) { prefs.setMiniFillStrength(it) }
            }
            Group(tr(R.string.pages)) {
                ChoiceRow(tr(R.string.spacing), UiDensity.entries, s.uiDensity, { it.label }, changed = s.uiDensity != d.uiDensity) { prefs.setUiDensity(it) }
                ChoiceRow(tr(R.string.page_titles), TitleSize.entries, s.titleSize, { it.label }, changed = s.titleSize != d.titleSize) { prefs.setTitleSize(it) }
                ChoiceRow(tr(R.string.album_playlist_cards), CardSize.entries, s.cardSize, { it.label }, changed = s.cardSize != d.cardSize) { prefs.setCardSize(it) }
            }
        }
    }
}
