package desktop.offline

import com.prism.music.R
import com.prism.music.data.prefs.AppSettings
import com.prism.music.tr
import kotlin.math.roundToInt

/** Smart Downloads' space for its settings rows: the phone's sizes and wording of them. */
object SmartSpace {
    /** The phone's SMART_DOWNLOAD_SIZES, in GB. */
    val SIZES = listOf(0.25f, 0.5f, 1f, 2f, 3f, 5f, 7.5f, 10f, 15f, 20f, 30f, 50f)

    /** The phone's formatGb. */
    fun format(gb: Float): String = when {
        gb < 1f -> "${(gb * 1024).roundToInt()} MB"
        gb % 1f == 0f -> "${gb.toInt()} GB"
        else -> "$gb GB"
    }

    fun bytesText(bytes: Long): String =
        if (bytes < 1_073_741_824L) "${bytes / 1_048_576} MB" else tr(R.string.t_1f_gb).format(bytes / CacheRoom.GB)

    /** What Smart Downloads' picks and the song cache take now. */
    fun usedText(offline: Offline): String =
        bytesText(offline.downloads.smartBytes() + offline.downloads.cacheItems().sumOf { it.bytes })

    /** About how many songs the space holds, what's used and what this computer has free (behind the ⓘ). */
    fun info(offline: Offline, s: AppSettings): String {
        val songs = (s.offlineGb * CacheRoom.GB / SmartPlan.estimatedSongBytes(210, s.audioQuality)).toLong()
        val free = offline.downloads.folder.let { (it.takeIf { f -> f.exists() } ?: it.parentFile ?: it).usableSpace }
        return tr(R.string.d_offline_space_info, "%,d".format(songs), usedText(offline), bytesText(free))
    }
}
