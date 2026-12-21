package desktop.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** The update line: GitHub's latest release, checked and offered the phone's way; nothing is ever run from a test. */
class UpdatesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun stop() = scope.cancel()

    private val installer = "made-up installer bytes".toByteArray()
    private val sha = MessageDigest.getInstance("SHA-256").digest(installer).joinToString("") { "%02x".format(it) }

    private fun release(version: String = "1.9.1", digest: String? = "sha256:$sha", prerelease: Boolean = false) = """
        {"tag_name":"v$version","prerelease":$prerelease,"draft":false,
         "html_url":"https://github.com/Yigder/Prism/releases/tag/v$version",
         "assets":[{"name":"Prism.apk","browser_download_url":"https://github.com/Yigder/Prism/releases/download/v$version/Prism.apk"},
                   {"name":"Prism-$version.msi","browser_download_url":"https://github.com/Yigder/Prism/releases/download/v$version/Prism-$version.msi"
                    ${digest?.let { ",\"digest\":\"$it\"" } ?: ""}}]}
    """.trimIndent()

    private inner class FakeNet(var body: String?, var bytes: ByteArray = installer) : DesktopUpdates.Net {
        var asked = 0
        var etagSent: String? = null
        override fun latest(etag: String?): Pair<String, String?>? { asked++; etagSent = etag; return body?.let { it to "\"e1\"" } }
        override fun download(url: String): Pair<InputStream, Long?> = bytes.inputStream() to bytes.size.toLong()
    }

    private class FakeLauncher : DesktopUpdates.Launcher {
        val installed = mutableListOf<File>()
        val opened = mutableListOf<String>()
        override fun install(msi: File) { installed += msi }
        override fun open(url: String) { opened += url }
    }

    private fun updates(net: FakeNet, launcher: FakeLauncher = FakeLauncher(), current: String = "1.9.0", dir: File = File(tmp.root, "updates")) =
        DesktopUpdates(net, scope, dir, current, launcher)

    @Test
    fun aNewerReleaseIsOfferedWithItsInstallerAndChecksum() {
        val u = updates(FakeNet(release()))
        u.fetch()
        val offer = u.available.value!!
        assertEquals("1.9.1", offer.version)
        assertTrue(offer.canInstall)
        assertEquals(sha, offer.sha256)
    }

    @Test
    fun theSameOrOlderVersionAPreReleaseAndForeignLinksAreNotOffered() {
        assertNull(updates(FakeNet(release("1.9.0"))).apply { fetch() }.available.value)
        assertNull(updates(FakeNet(release("1.8.9"))).apply { fetch() }.available.value)
        assertNull(DesktopUpdates.parse(release(prerelease = true)))
        val foreign = release().replace("https://github.com/Yigder/Prism/releases/download/", "https://example.com/")
        assertFalse(DesktopUpdates.parse(foreign)!!.canInstall)
        assertTrue(DesktopUpdates.isNewer("1.9.0.5", "1.9.0"))
        assertFalse(DesktopUpdates.isNewer("1.9.0", "1.9.0.0"))
    }

    @Test
    fun notNowLastsUntilANewerVersionAndSurvivesARestart() {
        val net = FakeNet(release())
        updates(net).apply { fetch(); dismiss() }
        // A new start with the same answer: still put off.
        assertNull(updates(net).apply { fetch() }.available.value)
        net.body = release("1.9.2")
        assertEquals("1.9.2", updates(net).apply { fetch() }.available.value?.version)
    }

    @Test
    fun aRepeatCheckSendsTheLastEtagAndNotModifiedKeepsTheOffer() {
        val net = FakeNet(release())
        val u = updates(net).apply { fetch() }
        net.body = null
        u.fetch()
        assertEquals("\"e1\"", net.etagSent)
        assertEquals("1.9.1", u.available.value?.version)
    }

    @Test
    fun theCheckCanBeTurnedOff() {
        val u = updates(FakeNet(release())).apply { fetch() }
        u.checkEnabled = false
        assertNull(u.available.value)
        assertFalse(updates(FakeNet(release())).checkEnabled)
    }

    @Test
    fun updateDownloadsChecksAndOpensTheInstaller() {
        val launcher = FakeLauncher()
        val u = updates(FakeNet(release()), launcher).apply { fetch() }
        var handedOver = false
        u.install(u.available.value!!) { handedOver = true }
        runBlocking { withTimeout(10_000) { u.progress.first { it == DesktopUpdateProgress.Installing } } }
        runBlocking { withTimeout(10_000) { while (!handedOver) kotlinx.coroutines.delay(10) } }
        assertEquals(1, launcher.installed.size)
        assertTrue(launcher.installed[0].readBytes().contentEquals(installer))
    }

    @Test
    fun aFileThatIsntTheOneGitHubListsIsNeverOpened() {
        val launcher = FakeLauncher()
        val dir = File(tmp.root, "updates")
        val u = updates(FakeNet(release(), "tampered bytes".toByteArray()), launcher, dir = dir).apply { fetch() }
        u.install(u.available.value!!)
        val p = runBlocking { withTimeout(10_000) { u.progress.first { it is DesktopUpdateProgress.Failed } } }
        assertEquals("The update didn't download", (p as DesktopUpdateProgress.Failed).message)
        assertTrue(launcher.installed.isEmpty())
        assertTrue("nothing left behind", dir.listFiles()!!.none { it.name.endsWith(".msi") || it.name.endsWith(".part") })
    }

    @Test
    fun aReleaseWithoutAChecksumOpensItsPageInstead() {
        val launcher = FakeLauncher()
        val u = updates(FakeNet(release(digest = null)), launcher).apply { fetch() }
        u.install(u.available.value!!)
        assertTrue(launcher.installed.isEmpty())
        assertEquals(listOf("https://github.com/Yigder/Prism/releases/tag/v1.9.1"), launcher.opened)
    }

    @Test
    fun anInstallerLeftFromAnEarlierUpdateIsCleanedUp() {
        val dir = File(tmp.root, "updates").apply { mkdirs() }
        File(dir, "Prism-1.9.0.msi").writeText("old")
        File(dir, "Prism-1.9.1.msi").writeText("next")
        updates(FakeNet(null), dir = dir)
        assertFalse(File(dir, "Prism-1.9.0.msi").exists())
        assertTrue(File(dir, "Prism-1.9.1.msi").exists())
    }
}
