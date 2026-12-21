package desktop.signin

import desktop.test.TestSettings
import com.prism.music.data.prefs.SettingsRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Made-up values only (no real account anywhere): what a phone's sign-in keys look like. */
internal object FakeSignIn {
    const val COOKIE = "SAPISID=test-sapisid; __Secure-3PAPISID=test-3p; SID=test-sid"
    val plain = mapOf(
        "cookie" to COOKIE,
        "visitor_data" to "CgtUZXN0VmlzaXRvcg%3D%3D",
        "data_sync_id" to "1234567890||",
        "auth_user" to "1",
        "account_name" to "Test Listener",
        "account_email" to "listener@example.com",
        "account_avatar" to "https://yt3.ggpht.com/test-avatar",
    )
    /** As the phone sends and backs them up (BackupValue's tags). */
    val tagged = plain.mapValues { (k, v) -> if (k == "auth_user") "i:$v" else "s:$v" }
}

class SignInStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var dir: File
    private lateinit var settings: SettingsRepository

    @Before fun setUp() {
        assumeTrue("DPAPI is Windows only", System.getProperty("os.name").startsWith("Windows"))
        dir = tmp.newFolder("data")
        settings = TestSettings.fresh()
    }

    private fun store(s: SettingsRepository = settings) = SignInStore(s, dir)

    @Test fun savesAndLoadsBack() {
        val r = store().signInFrom(FakeSignIn.plain)
        assertEquals(SignInResult.Done(Account("Test Listener", "listener@example.com", "https://yt3.ggpht.com/test-avatar")), r)

        // A fresh start: the kept sign-in goes into the settings the shared InnerTube code reads.
        val fresh = TestSettings.fresh()
        val again = store(fresh)
        assertTrue(again.load())
        assertEquals(FakeSignIn.COOKIE, fresh.current.cookie)
        assertEquals("CgtUZXN0VmlzaXRvcg%3D%3D", fresh.current.visitorData)
        assertEquals("1234567890||", fresh.current.dataSyncId)
        assertEquals(1, fresh.current.authUser)
        assertTrue(fresh.current.isLoggedIn)
        assertEquals("Test Listener", again.account.value?.name)
        assertEquals("listener@example.com", again.account.value?.email)
    }

    @Test fun theFileHoldsNoPlainText() {
        val s = store()
        s.signInFrom(FakeSignIn.plain)
        val bytes = s.file.readBytes()
        val text = String(bytes, Charsets.ISO_8859_1)
        for (secret in listOf("SAPISID", "test-sapisid", "test-sid", "listener@example.com", "Test Listener", "1234567890")) {
            assertFalse("\"$secret\" is readable in the file", text.contains(secret))
            assertFalse("\"$secret\" is readable as UTF-16", String(bytes, Charsets.UTF_16LE).contains(secret))
        }
        assertTrue(text.startsWith("PRSI"))
        assertFalse(File(dir, SignInStore.FILE + ".tmp").exists())
    }

    @Test fun corruptAndForeignFilesAreRefused() {
        val s = store()
        s.signInFrom(FakeSignIn.plain)
        val good = s.file.readBytes()

        fun refused(bytes: ByteArray, what: String) {
            s.file.writeBytes(bytes)
            val fresh = TestSettings.fresh()
            val st = store(fresh)
            assertFalse("$what was taken", st.load())
            assertNull(what, st.account.value)
            assertEquals(what, "", fresh.current.cookie)
        }
        refused(ByteArray(0), "an empty file")
        refused(ByteArray(300) { (it * 37).toByte() }, "random bytes")
        refused(good.copyOf(good.size - 7), "a cut-off file")
        refused(good.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 0x55).toByte() }, "an altered file")
        refused("XXXX".toByteArray() + good.copyOfRange(4, good.size), "another file's header")
        // Sealed by this user, but for another purpose (another Prism file): DPAPI's entropy doesn't match.
        refused("PRSI".toByteArray() + byteArrayOf(1) + Dpapi("connect-pairings").protect("{\"cookie\":\"SAPISID=x\"}".toByteArray()), "a blob sealed for another file")
        // Opens, but isn't a sign-in.
        refused("PRSI".toByteArray() + byteArrayOf(1) + Dpapi("sign-in").protect("{\"cookie\":\"\"}".toByteArray()), "a sign-in without a cookie")
        refused("PRSI".toByteArray() + byteArrayOf(1) + Dpapi("sign-in").protect("not json".toByteArray()), "not JSON")
    }

    @Test fun signOutLeavesNothingBehind() {
        val s = store()
        s.signInFrom(FakeSignIn.plain)
        assertTrue(s.file.exists())
        assertTrue(s.signOut())
        assertFalse(s.file.exists())
        assertFalse(File(dir, SignInStore.FILE + ".tmp").exists())
        assertEquals(emptyList<String>(), dir.list()!!.toList())
        assertNull(s.account.value)
        assertEquals("", settings.current.cookie)
        assertEquals("", settings.current.visitorData)
        assertEquals("", settings.current.dataSyncId)
        assertEquals(0, settings.current.authUser)
        assertFalse(settings.current.isLoggedIn)
        assertFalse(store(TestSettings.fresh()).load())
    }

    @Test fun checksWhatComesInAsThePhonesTvDoes() {
        val s = store()
        assertEquals(SignInResult.Refused(SignInStrings.NO_SIGN_IN), s.signInFrom(FakeSignIn.plain - "cookie"))
        assertEquals(SignInResult.Refused(SignInStrings.NO_SIGN_IN), s.signInFrom(FakeSignIn.plain + ("cookie" to "  ")))
        // Not a YouTube session.
        assertEquals(SignInResult.Refused(SignInStrings.NO_SIGN_IN), s.signInFrom(FakeSignIn.plain + ("cookie" to "PREF=f6=40000000")))
        // A line break would end up in a request header.
        assertEquals(SignInResult.Refused(SignInStrings.NO_SIGN_IN), s.signInFrom(FakeSignIn.plain + ("cookie" to "SAPISID=a\r\nX-Evil: 1")))
        assertEquals(SignInResult.Refused(SignInStrings.NO_SIGN_IN), s.signInFrom(FakeSignIn.plain + ("cookie" to "SAPISID=" + "a".repeat(SignIn.MAX_COOKIE))))
        assertFalse(s.file.exists())
        assertNull(s.account.value)

        // Only the sign-in keys are read; the rest of a phone's settings never comes along.
        val r = s.signInFrom(FakeSignIn.plain + ("discord_token" to "x") + ("lastfm_session" to "y") + ("account_avatar" to "http://plain.example/a.png") + ("auth_user" to "seven"))
        assertTrue(r is SignInResult.Done)
        val kept = String(Dpapi("sign-in").unprotect(s.file.readBytes().copyOfRange(5, s.file.readBytes().size))!!)
        assertFalse(kept.contains("discord") || kept.contains("lastfm"))
        assertEquals("", s.account.value?.avatar) // only https pictures
        assertEquals(0, settings.current.authUser)
    }

    @Test fun untagsThePhonesValues() {
        assertEquals(FakeSignIn.plain, SignIn.untag(FakeSignIn.tagged))
        assertEquals(mapOf("a" to "x:y", "n" to "3"), SignIn.untag(mapOf("a" to "s:x:y", "n" to "l:3", "b" to "b:true", "c" to "plain", "d" to "i:nope")))
        val s = store()
        assertTrue(s.signInFromTagged(FakeSignIn.tagged) is SignInResult.Done)
        assertEquals(1, settings.current.authUser)
    }

    @Test fun fillsInWhatThePhoneDidNotSend() = runBlocking {
        val s = store()
        s.signInFrom(mapOf("cookie" to FakeSignIn.COOKIE))
        var asked = 0
        s.fillIn(
            sessionInfo = { cookie -> asked++; assertEquals(FakeSignIn.COOKIE, cookie); "visitor-from-page" to "sync-from-page" },
            accountInfo = { Account("Filled Name", "filled@example.com", "https://yt3.ggpht.com/filled") },
        )
        assertEquals(1, asked)
        assertEquals("visitor-from-page", settings.current.visitorData)
        assertEquals("sync-from-page", settings.current.dataSyncId)
        assertEquals("Filled Name", s.account.value?.name)
        // Kept: a fresh start has it.
        val fresh = TestSettings.fresh()
        store(fresh).load()
        assertEquals("visitor-from-page", fresh.current.visitorData)

        // A complete sign-in asks nothing; a failing lookup changes nothing.
        s.signInFrom(FakeSignIn.plain)
        s.fillIn(sessionInfo = { error("not asked") }, accountInfo = { error("not asked") })
        assertEquals("Test Listener", s.account.value?.name)
        s.signInFrom(mapOf("cookie" to FakeSignIn.COOKIE))
        s.fillIn(sessionInfo = { throw java.io.IOException("offline") }, accountInfo = { throw java.io.IOException("offline") })
        assertEquals("", settings.current.visitorData)
        assertTrue(settings.current.isLoggedIn)
    }

    @Test fun refusesWhatARequestHeaderCannotCarry() {
        val s = store()
        fun refused(cookie: String) = assertEquals(cookie, SignInResult.Refused(SignInStrings.NO_SIGN_IN), s.signInFrom(FakeSignIn.plain + ("cookie" to cookie)))
        refused("SAPISID=caf\u00e9")
        refused("SAPISID=a\u0001b")
        refused("SAPISID=a\u007fb")
        refused("SAPISID=a\u2028b")
        // "SAPISID" somewhere isn't a session: it takes a real pair with a value.
        refused("XSAPISID=abc; PREF=f6=4")
        refused("PREF=SAPISID")
        refused("SAPISID=; SID=x")
        refused("SAPISID")
        assertFalse(s.file.exists())

        // The newer session cookie alone will do, and a tab is fine; whatever is taken, OkHttp takes as a header.
        for (ok in listOf("__Secure-3PAPISID=test-3p", "SID=x;\tSAPISID=test")) {
            assertTrue(ok, s.signInFrom(FakeSignIn.plain + ("cookie" to ok)) is SignInResult.Done)
            okhttp3.Headers.Builder().add("Cookie", settings.current.cookie)
        }

        // A visitor id or data sync id a header can't carry is dropped; the sign-in still goes through.
        val r = s.signInFrom(FakeSignIn.plain + ("visitor_data" to "Cg\u00e9") + ("data_sync_id" to "12\u0001||"))
        assertTrue(r is SignInResult.Done)
        assertEquals("", settings.current.visitorData)
        assertEquals("", settings.current.dataSyncId)
        assertEquals(FakeSignIn.COOKIE, settings.current.cookie)
        okhttp3.Headers.Builder().add("X-Goog-Visitor-Id", "CgtUZXN0VmlzaXRvcg%3D%3D")
    }

    @Test fun keepsAPictureOnlyFromGooglesImageServers() {
        val s = store()
        fun avatar(url: String): String {
            assertTrue(s.signInFrom(FakeSignIn.plain + ("account_avatar" to url)) is SignInResult.Done)
            return s.account.value!!.avatar
        }
        for (good in listOf("https://yt3.ggpht.com/test-avatar", "https://lh3.googleusercontent.com/a/test=s120", "https://i.ytimg.com/vi/test/hq.jpg")) {
            assertEquals(good, avatar(good))
        }
        for (bad in listOf(
            "https://evil.example/a.png", "https://yt3.ggpht.com.evil.example/a", "https://notggpht.com/a",
            "http://yt3.ggpht.com/a", "https://user@yt3.ggpht.com/a", "https://yt3.ggpht.com:8443/a",
            "https://192.168.1.1/a", "file:///C:/Windows/win.ini", "https://yt3.ggpht.com/a b",
        )) assertEquals(bad, "", avatar(bad))
        // Kept files are checked again when they're read back.
        assertTrue(SignIn.googleImage("https://YT3.GGPHT.COM/x"))
    }

    @Test fun tellsAccountsApart() {
        val a = SignIn.from(FakeSignIn.plain)!!
        assertTrue(SignIn.sameAccount(a, a.copy(accountName = "Renamed", authUser = 2)))
        assertTrue(SignIn.sameAccount(a, a.copy(accountEmail = "LISTENER@example.com")))
        assertFalse(SignIn.sameAccount(a, a.copy(accountEmail = "other@example.com")))
        assertFalse("another channel of the account", SignIn.sameAccount(a, a.copy(dataSyncId = "999||")))
        assertTrue(SignIn.sameAccount(a.copy(accountEmail = ""), a.copy(accountEmail = "")))
        // Nothing to go on counts as another account.
        assertFalse(SignIn.sameAccount(a.copy(accountEmail = "", dataSyncId = ""), a.copy(accountEmail = "", dataSyncId = "")))
    }

    @Test fun theCookieNeverShowsInToString() {
        val s = SignIn.from(FakeSignIn.plain)!!
        assertFalse(s.toString().contains("SAPISID"))
        assertFalse(s.toString().contains("test-sid"))
    }
}
