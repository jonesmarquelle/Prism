package desktop.ui.settings.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.prism.music.R
import com.prism.music.data.prefs.AppSettings
import com.prism.music.tr
import com.prism.music.ui.screens.settings.PickListRow
import desktop.ui.settings.Group
import desktop.ui.settings.PageContext
import desktop.ui.settings.PageSpec
import desktop.ui.settings.SettingsPage
import desktop.ui.settings.SettingsPageFrame

/** A country's name in the computer's language. */
private fun countryName(code: String): String =
    java.util.Locale("", code).displayCountry.takeIf { it.isNotBlank() && it != code } ?: code

/**
 * Settings → Language & region: the content country, as on the phone. Prism's language follows Windows' for now (the
 * phone's language list picks Android's per-app language).
 */
object LanguageRegionPage : PageSpec {
    override val keys = listOf("content_country")

    override fun value(s: AppSettings): String = s.contentCountry.takeIf { it.isNotBlank() }?.let { countryName(it) } ?: tr(R.string.automatic_plain)

    @Composable
    override fun Content(ctx: PageContext) {
        val country = ctx.s.contentCountry
        val here = java.util.Locale.getDefault().country
        val automatic = tr(R.string.automatic_3, if (here.isBlank()) tr(R.string.united_states) else countryName(here))
        val countries = remember { listOf("", "US") + java.util.Locale.getISOCountries().filter { it != "US" }.sortedBy { countryName(it) } }
        val label: (String) -> String = { code ->
            when (code) { "" -> tr(R.string.automatic_plain); "US" -> tr(R.string.united_states); else -> countryName(code) }
        }
        SettingsPageFrame(SettingsPage.LANGUAGE_REGION, ctx, keys) {
            Group(null) {
                PickListRow(
                    tr(R.string.content_country), countries, if (country in countries) country else "",
                    label = label, value = if (country.isBlank()) automatic else label(country),
                    info = tr(R.string.home_charts_and_search_follow_this),
                    changed = country.isNotBlank(), searchable = true,
                    onPick = { ctx.prefs.setContentCountry(it) },
                )
            }
        }
    }
}
