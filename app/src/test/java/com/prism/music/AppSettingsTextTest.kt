package com.prism.music

import com.prism.music.data.prefs.AppSettings
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings written to a log or a crash report never carry the sign-in cookie or who is signed in (1.8.9.6 hardening). */
class AppSettingsTextTest {
    @Test
    fun theTextHidesTheSignInAndKeepsEverythingElse() {
        val s = AppSettings(
            cookie = "SAPISID=very-secret-cookie; SID=abc",
            visitorData = "visitor-secret",
            dataSyncId = "sync-secret",
            accountName = "Some Name",
            accountEmail = "someone@example.com",
            accountAvatar = "https://example.com/me.png",
            pureBlack = true,
        )
        val text = s.toString()
        for (secret in listOf("very-secret-cookie", "visitor-secret", "sync-secret", "Some Name", "someone@example.com", "example.com/me.png")) {
            assertFalse("the text shows $secret: $text", secret in text)
        }
        assertTrue(text, "cookie=<hidden>" in text)
        assertTrue(text, "pureBlack=true" in text)
        assertTrue(text, text.startsWith("AppSettings("))
        // Not signed in: the empty values show as empty, so the text still says nobody is signed in.
        assertTrue(AppSettings().toString().contains("cookie=,"))
    }
}
