package android.content.pm

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

/**
 * Desktop stand-in for the part of Android's PackageManager the shared support asks read (ui/support/SupportAsks.kt):
 * when Prism was installed. On a computer that is when Prism Desktop first ran with this data folder: kept in
 * [dataDir]`\first_run` once asked (the older of now and the folder's own creation time, so a folder made by an earlier
 * build counts from then).
 */
class PackageManager(private val dataDir: File, private val now: () -> Long = System::currentTimeMillis) {
    @Suppress("UNUSED_PARAMETER")
    fun getPackageInfo(packageName: String, flags: Int): PackageInfo = PackageInfo(firstRun())

    @Synchronized
    private fun firstRun(): Long {
        val f = File(dataDir, FIRST_RUN)
        f.takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull()?.let { return it }
        val made = runCatching { Files.readAttributes(dataDir.toPath(), BasicFileAttributes::class.java).creationTime().toMillis() }.getOrNull()
        val at = listOfNotNull(now(), made?.takeIf { it > 0 }).min()
        runCatching { dataDir.mkdirs(); f.writeText(at.toString()) }
        return at
    }

    companion object { const val FIRST_RUN = "first_run" }
}

/** What [PackageManager.getPackageInfo] tells: only when Prism was installed. */
class PackageInfo(@JvmField val firstInstallTime: Long)
