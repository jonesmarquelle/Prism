package desktop.app

import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.NewInstall
import com.prism.music.data.prefs.asItComes

/**
 * Where Prism for Windows comes differently from the phone (owner 2026-12-14, the recommendations taken as they were):
 * the Previous button shows on the player bar. On the phone a swipe on the mini player goes back, so it hides there; a
 * mouse has only the button. Everything else comes as on the phone (floating sidebar, controls fading over the lyrics,
 * the Ambient frost, "Download liked songs automatically" on).
 *
 * It is one of the new install's own defaults ([NewInstall.platformOn]), so the phone's code writes it with the rest: at
 * the first run, in the same change that tells Looks the first run's look, and back on at Reset look and "Reset this
 * page".
 */
object DesktopDefaults {
    const val PREVIOUS = "mini_prev_button"

    /** Before any settings store is made (desktop.data.DesktopSettings.open). */
    fun install() { NewInstall.platformOn = listOf(PREVIOUS) }

    /** How Prism comes on this computer: what Settings' changed dots compare with. */
    fun comes(s: AppSettings): AppSettings = s.asItComes().copy(miniPrevButton = s.asItComes().miniPrevButton || s.behavior.newInstallLook)
}
