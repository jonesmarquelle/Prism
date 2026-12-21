package desktop.ui.settings.pages

import androidx.compose.runtime.Composable
import com.prism.music.R
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.Preload
import com.prism.music.tr
import com.prism.music.ui.screens.settings.ChoiceRow
import com.prism.music.ui.screens.settings.LinkRow
import com.prism.music.ui.screens.settings.SliderRow
import com.prism.music.ui.screens.settings.SwitchRow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt
import desktop.ui.settings.Group
import desktop.ui.settings.PageContext
import desktop.ui.settings.PageSpec
import desktop.ui.settings.SettingsPage
import desktop.ui.settings.SettingsPageFrame

/**
 * Settings → Downloads & data for a computer: Load ahead, and (desktop/offline) liked songs downloading by themselves
 * and Smart Downloads with its space. Files on
 * this computer wait for B25 (D); mobile data and Data saver have no meaning here (C).
 */
object DownloadsDataPage : PageSpec {
    override val keys = listOf("preload", "download_likes", "smart_downloads", "offline_gb", "own_lossy_files")

    override fun value(s: AppSettings): String = s.preload.label

    @Composable
    override fun Content(ctx: PageContext) {
        val s = ctx.s
        SettingsPageFrame(SettingsPage.DOWNLOADS_DATA, ctx, keys) {
            Group(null) {
                ChoiceRow(
                    tr(R.string.load_ahead), Preload.entries, s.preload, { it.label },
                    info = if (s.preload == Preload.START) tr(R.string.now_the_next_song_s_start) else tr(R.string.now_whole_songs_so_they_play),
                    changed = s.preload != ctx.d.preload,
                ) { ctx.prefs.setPreload(it) }
            }
            val offline = desktop.offline.LocalOffline.current
            // The phone's "Download liked songs automatically": on as on the phone. A sync downloads only likes this
            // computer didn't have, never the whole list at once; turning it on downloads the likes so far.
            if (offline != null) Group(tr(R.string.downloads)) {
                SwitchRow(
                    tr(R.string.download_liked_songs_automatically), s.downloadLikes,
                    info = tr(R.string.including_likes_from_other_devices), changed = s.downloadLikes != ctx.d.downloadLikes,
                ) {
                    ctx.prefs.setDownloadLikes(it)
                    if (it) offline.likesSwitchedOn()
                }
            }
            // desktop/offline (B25): your own song files in place of the stream.
            if (offline != null) Group(tr(R.string.local_files)) {
                SwitchRow(
                    tr(R.string.use_your_own_song_files), s.sound.ownLossyFiles, info = tr(R.string.d_offline_own_files_info),
                    changed = s.sound.ownLossyFiles != ctx.d.sound.ownLossyFiles,
                ) { ctx.prefs.setOwnLossyFiles(it) }
            }
            // desktop/offline (B23): Smart Downloads and its one space (the phone's "Downloaded for you").
            if (offline != null) Group(tr(R.string.dd_downloaded_for_you)) {
                SwitchRow(tr(R.string.smart_downloads), s.smartDownloads, info = tr(R.string.d_offline_smart_info), changed = s.smartDownloads != ctx.d.smartDownloads) {
                    ctx.prefs.setSmartDownloads(it)
                    offline.smartChanged(it)
                }
                val sizes = desktop.offline.SmartSpace.SIZES
                fun size(i: Float) = sizes[i.roundToInt().coerceIn(0, sizes.lastIndex)]
                SliderRow(
                    tr(R.string.space_to_use), sizes.indexOfFirst { it >= s.offlineGb }.let { if (it < 0) sizes.lastIndex else it }.toFloat(),
                    0f..sizes.lastIndex.toFloat(), { desktop.offline.SmartSpace.format(size(it)) }, steps = sizes.size - 2,
                    info = desktop.offline.SmartSpace.info(offline, s), changed = s.offlineGb != ctx.d.offlineGb,
                ) {
                    ctx.prefs.setOfflineGb(size(it))
                    offline.spaceChanged()
                }
                var confirm by remember { mutableStateOf(false) }
                LinkRow(tr(R.string.clear_smart_downloads), value = desktop.offline.SmartSpace.usedText(offline), info = tr(R.string.your_own_downloads_stay)) { confirm = true }
                if (confirm) AlertDialog(
                    onDismissRequest = { confirm = false },
                    title = { Text(tr(R.string.clear_smart_downloads)) },
                    text = { Text(tr(R.string.dd_clear_smart_what) + " " + tr(R.string.your_own_downloads_stay)) },
                    confirmButton = { TextButton(onClick = { confirm = false; offline.downloads.clearSmart() }) { Text(tr(R.string.clear)) } },
                    dismissButton = { TextButton(onClick = { confirm = false }) { Text(tr(R.string.cancel)) } },
                )
            }
        }
    }
}
