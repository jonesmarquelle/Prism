package desktop.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import java.util.Properties
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The update line against odd answers, a file changed by hand, two threads at once, and Prism quitting mid-download. */
class UpdatesSafetyTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun stop() = scope.cancel()

    private val installer = "made-up installer bytes".toByteArray()
    private val sha = MessageDigest.getInstance("SHA-256").digest(installer).joinToString("") { "%02x".format(it) }
    private val dir get() = File(tmp.root, "updates")

    private fun release(tag: String = "v1.9.1", page: String = "https://github.com/Yigder/Prism/releases/tag/v1.9.1",
                        url: String = "https://github.com/Yigder/Prism/releases/download/v1.9.1/Prism-1.9.1.msi", digest: String = "sha256:$sha") = """
        {"tag_name":"$tag","prerelease":false,"draft":false,"html_url":"$page",
         "assets":[{"name":"Prism-1.9.1.msi","browser_download_url":"$url","digest":"$digest"}]}
    """.trimIndent()

    private class Net(var body: String?, val stream: () -> InputStream) : DesktopUpdates.Net {
        override fun latest(etag: String?): Pair<String, String?>? = body?.let { it to null }
        override fun download(url: String): Pair<InputStream, Long?> = stream() to null
    }

    private class Launcher : DesktopUpdates.Launcher {
        val installed = java.util.Collections.synchronizedList(mutableListOf<File>())
        val opened = java.util.Collections.synchronizedList(mutableListOf<String>())
        override fun install(msi: File) { installed += msi }
        override fun open(url: String) { opened += url }
    }

    private fun updates(net: Net, launcher: Launcher = Launcher(), s: CoroutineScope = scope) = DesktopUpdates(net, s, dir, "1.9.0", launcher)

    @Test
    fun versionsThatCouldMakeAPathAreRefused() {
        for (tag in listOf("v1.9.1/../../evil", "v1.9.1\\\\..\\\\x", "v1.9.1-a/b", "v1..9", "v1.9.1-", "vX", "v1.9.1-ok:x")) {
            assertNull(tag, DesktopUpdates.parse(release(tag = tag)))
        }
        assertEquals("1.9.1-rc.1", DesktopUpdates.parse(release(tag = "v1.9.1-rc.1"))?.version)
        assertNull(DesktopUpdates.installerFile(dir, "../1.9.1"))
        assertEquals(File(dir, "Prism-1.9.1.msi").absoluteFile, DesktopUpdates.installerFile(dir, "1.9.1")?.absoluteFile)
    }

    @Test
    fun onlyPrismsOwnReleaseLinksAreKept() {
        val bad = listOf(
            "http://github.com/Yigder/Prism/releases/download/v1.9.1/Prism-1.9.1.msi",
            "https://github.com.evil.example/Yigder/Prism/releases/download/v1.9.1/Prism-1.9.1.msi",
            "https://user@github.com/Yigder/Prism/releases/download/v1.9.1/Prism-1.9.1.msi",
            "https://github.com:8443/Yigder/Prism/releases/download/v1.9.1/Prism-1.9.1.msi",
            "https://github.com/Yigder/Prism/releases/download/v1.9.1/../../../Other/x/releases/download/a/b.msi",
            "https://github.com/Yigder/Prism/releases/download/v1.9.1/%2e%2e/Prism-1.9.1.msi",
            "https://github.com/Yigder/Prism/releases/download/v1.9.1%2F..%2F/Prism-1.9.1.msi",
            "https://github.com/Yigder/Prism/releases/download/v1.9.1/Prism-1.9.1.msi?x=1",
            "https://github.com/Yigder/Prism/releases/download/v1.9.1/Prism-1.9.1.exe",
            "https://github.com/yigder/prism/releases/download/v1.9.1/Prism-1.9.1.msi",
            "file:///C:/Windows/evil.msi",
        )
        for (url in bad) assertFalse(url, DesktopUpdates.parse(release(url = url))!!.canInstall)
        assertTrue(DesktopUpdates.parse(release())!!.canInstall)
        // A page that isn't one of Prism's release pages: its latest release page instead.
        assertEquals(DesktopUpdates.LATEST_PAGE, DesktopUpdates.parse(release(page = "https://github.com/Yigder/Prism/releases/../../evil"))!!.page)
        assertEquals(DesktopUpdates.LATEST_PAGE, DesktopUpdates.parse(release(page = "file:///C:/Windows/notepad.exe"))!!.page)
    }

    @Test
    fun aChecksumIsSixtyFourHexDigitsKeptLowercase() {
        assertFalse(DesktopUpdates.parse(release(digest = "sha256:" + "z".repeat(64)))!!.canInstall)
        assertFalse(DesktopUpdates.parse(release(digest = "sha256:" + sha.dropLast(1)))!!.canInstall)
        assertEquals(sha, DesktopUpdates.parse(release(digest = "sha256:" + sha.uppercase()))!!.sha256)
    }

    @Test
    fun anUppercaseChecksumStillInstalls() {
        val launcher = Launcher()
        val u = updates(Net(release(digest = "sha256:" + sha.uppercase())) { installer.inputStream() }, launcher).apply { fetch() }
        val done = CountDownLatch(1)
        u.install(u.available.value!!) { done.countDown() }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        assertEquals(1, launcher.installed.size)
    }

    /** A file changed by hand (or by something else) never opens a file:// link or downloads from elsewhere. */
    @Test
    fun aTamperedStateFileIsCheckedLikeGitHubsAnswer() {
        dir.mkdirs()
        Properties().apply {
            setProperty("latest_version", "1.9.1")
            setProperty("latest_page", "file:///C:/Windows/System32/calc.exe")
            setProperty("latest_installer", "https://evil.example/Prism-1.9.1.msi")
            setProperty("latest_sha256", sha)
            setProperty("checked_at", System.currentTimeMillis().toString())
        }.let { p -> File(dir, "updates.properties").outputStream().use { p.store(it, null) } }
        val launcher = Launcher()
        val u = updates(Net(null) { installer.inputStream() }, launcher)
        val offer = u.available.value!!
        assertEquals(DesktopUpdates.LATEST_PAGE, offer.page)
        assertFalse(offer.canInstall)
        u.openPage(offer)
        assertEquals(listOf(DesktopUpdates.LATEST_PAGE), launcher.opened)

        // A version that would make a path: nothing offered at all.
        Properties().apply {
            setProperty("latest_version", "1.9.1/../../x")
            setProperty("latest_page", "https://github.com/Yigder/Prism/releases/latest")
        }.let { p -> File(dir, "updates.properties").outputStream().use { p.store(it, null) } }
        assertNull(updates(Net(null) { installer.inputStream() }).available.value)
    }

    /** #10: the page and the check writing the state at once never lose the file. */
    @Test
    fun twoWritersAtOnceKeepTheStateFile() {
        val u = updates(Net(release()) { installer.inputStream() }).apply { fetch() }
        val problems = java.util.Collections.synchronizedList(mutableListOf<Throwable>())
        val threads = (0 until 4).map { t ->
            Thread {
                repeat(150) { i ->
                    runCatching { if (t % 2 == 0) u.checkEnabled = i % 2 == 0 else u.fetch() }.onFailure { problems += it }
                }
            }
        }
        threads.forEach { it.start() }; threads.forEach { it.join() }
        assertTrue("$problems", problems.isEmpty())
        val kept = Properties().apply { File(dir, "updates.properties").inputStream().use { load(it) } }
        assertEquals("1.9.1", kept.getProperty("latest_version"))
        assertTrue("no temporary files left: ${dir.list()?.toList()}", dir.listFiles()!!.none { it.name.endsWith(".tmp") })
    }

    /** #11: Prism quitting mid-download (its background work stopped) never opens Windows Installer. */
    @Test
    fun quittingMidDownloadNeverOpensTheInstaller() {
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val stream = object : InputStream() {
            var sent = false
            override fun read(): Int = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (sent) return -1
                reading.countDown()
                release.await(10, TimeUnit.SECONDS)
                sent = true
                installer.copyInto(b, off)
                return installer.size
            }
        }
        val own = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val launcher = Launcher()
        val u = updates(Net(release()) { stream }, launcher, own).apply { fetch() }
        var handedOver = false
        u.install(u.available.value!!) { handedOver = true }
        assertTrue(reading.await(10, TimeUnit.SECONDS))
        own.cancel()
        release.countDown()
        Thread.sleep(500)
        assertTrue("Windows Installer was opened after quitting", launcher.installed.isEmpty())
        assertFalse(handedOver)
    }
}
