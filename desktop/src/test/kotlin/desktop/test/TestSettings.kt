package desktop.test

import com.prism.music.data.prefs.SettingsRepository
import desktop.data.DesktopPaths
import desktop.data.DesktopSettings
import java.io.File
import java.nio.file.Files

/** Settings for a test: Prism's defaults, in a folder of their own under the test data folder (never the real one). */
object TestSettings {
    fun fresh(): SettingsRepository = DesktopSettings.open(newDir())

    /** A new, empty folder for one test's settings. */
    fun newDir(): File = Files.createTempDirectory(DesktopPaths.dataDir.toPath(), "settings-").toFile()
}
