package desktop.ui.about

import com.prism.music.R
import com.prism.music.tr

/**
 * The About page's words, resolved from `desktop_strings.xml` and the phone's `strings.xml`.
 */
object AboutStrings {
    val ABOUT: String get() = tr(R.string.about_3)
    val ABOUT_PRISM: String get() = tr(R.string.d_about_prism)
    const val APP_NAME = "Prism"
    val VERSION: String get() = tr(R.string.d_about_version)
    val VERSION_PREVIEW: String get() = tr(R.string.d_about_version_preview)
    val FREE_SOFTWARE: String get() = tr(R.string.d_about_free_software)
    val SOURCE_CODE: String get() = tr(R.string.d_about_source_code)
    val GPL_3: String get() = tr(R.string.d_about_gpl_3)
    val PRISMS_LICENSE: String get() = tr(R.string.d_about_prisms_license)
    val BUILT_WITH: String get() = tr(R.string.d_about_built_with)
    val TAP_ONE: String get() = tr(R.string.d_about_click_one)
    val PROJECT_PAGE: String get() = tr(R.string.d_about_project_page)
}
