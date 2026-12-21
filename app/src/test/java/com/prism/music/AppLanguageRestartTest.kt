package com.prism.music

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * I205 (#739 #740 #747 #748, Galaxy Fold6, Android 17): Prism flashed and restarted after a language change, when opened
 * from the notification, and again on every Back. [PrismApp.onConfigurationChanged] restarted Prism (exit and relaunch to
 * the front) whenever the configuration's first language tag differed from the one Prism started in, so a configuration
 * carrying the phone's language while a language is picked for Prism, or the same language written another way, read as
 * a change every time. A configuration change restarts Prism only when its language really changed, and only once.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AppLanguageRestartTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val locales get() = context.getSystemService(LocaleManager::class.java)

    private fun config(tags: String) = Configuration().apply { setLocales(LocaleList.forLanguageTags(tags)) }

    @Before fun clean() {
        if (Build.VERSION.SDK_INT >= 33) locales.applicationLocales = LocaleList.getEmptyLocaleList()
        context.getSharedPreferences("language", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After fun reset() { if (Build.VERSION.SDK_INT >= 33) locales.applicationLocales = LocaleList.getEmptyLocaleList() }

    @Test fun phonesLanguageInTheConfigurationWhileALanguageIsPickedIsNoChange() {
        // The reporter's phone: Simplified Chinese; Prism set to Traditional (their logs switch from 播放正常吗 to 播放正常嗎).
        locales.applicationLocales = LocaleList.forLanguageTags("zh-TW")
        assertEquals("zh-TW", AppLanguage.shown(context))
        assertFalse(AppLanguage.changed(context, "zh-TW", config("zh-CN")))
        assertFalse(AppLanguage.changed(context, "zh-TW", config("zh-Hans-CN,zh-TW")))
        assertFalse(AppLanguage.changed(context, "zh-TW", config("en-US")))
    }

    @Test fun theSameLanguageWrittenAnotherWayIsNoChange() {
        locales.applicationLocales = LocaleList.forLanguageTags("zh-TW")
        assertFalse(AppLanguage.changed(context, "zh-Hant-TW", config("zh-TW")))
        // Following the phone: the configuration's language, in whatever form it comes.
        locales.applicationLocales = LocaleList.getEmptyLocaleList()
        assertFalse(AppLanguage.changed(context, "zh-TW", config("zh-Hant-TW")))
        assertFalse(AppLanguage.changed(context, "pt_BR", config("pt-BR")))
        assertFalse(AppLanguage.changed(context, "b+pt+BR", config("pt-BR")))
        assertFalse(AppLanguage.changed(context, "en-US", config("en-GB")))
        assertFalse(AppLanguage.changed(context, "he", config("iw-IL")))
    }

    @Test fun tagForms() {
        for ((a, b) in listOf("pt-BR" to "pt_BR", "pt-BR" to "b+pt+BR", "pt-BR" to "pt-rBR", "pt-BR" to "pt", "zh-TW" to "zh-Hant",
            "zh-HK" to "zh-TW", "zh-CN" to "zh-Hans-CN", "zh-CN" to "zh", "zh-SG" to "zh-CN", "in" to "id", "tl" to "fil", "es-419" to "es-ES"))
            assertTrue("$a ~ $b", AppLanguage.same(a, b))
        for ((a, b) in listOf("pt-BR" to "pt-PT", "zh-CN" to "zh-TW", "zh-Hans-TW" to "zh-Hant-TW", "en" to "ja", "en" to ""))
            assertFalse("$a vs $b", AppLanguage.same(a, b))
    }

    @Test fun aChangeOfThePickedLanguageRestartsOnce() {
        locales.applicationLocales = LocaleList.forLanguageTags("zh-TW")
        var restarts = 0
        var clock = 1_000_000L
        var was = AppLanguage.shown(context)
        // Fold, unfold, the notification, Back: the phone's language and other forms come and go, nothing restarts.
        for (tags in listOf("zh-CN", "zh-Hant-TW", "zh-Hans-CN,zh-TW", "zh-TW"))
            was = AppLanguage.afterChange(context, was, config(tags), restart = { restarts++ }, clock = { clock })
        assertEquals(0, restarts)
        // Changed to Japanese in the phone's Settings → Apps → Prism → Language: one restart.
        locales.applicationLocales = LocaleList.forLanguageTags("ja")
        was = AppLanguage.afterChange(context, was, config("ja"), restart = { restarts++ }, clock = { clock })
        assertEquals(1, restarts)
        assertTrue(AppLanguage.same("ja", was))
        // The configuration changes that follow it don't restart it again.
        for (tags in listOf("ja", "zh-CN", "ja-JP"))
            was = AppLanguage.afterChange(context, was, config(tags), restart = { restarts++ }, clock = { clock })
        assertEquals(1, restarts)
        assertTrue(AppLanguage.takeRestartNote(context)!!.endsWith("zh-TW → ja"))
        assertEquals(null, AppLanguage.takeRestartNote(context))
    }

    @Test fun aRestartedPrismThatStillSeesTheOldLanguageDoesntRestartAgain() {
        // Following the phone, which changed to Japanese: one restart. If the restarted Prism starts from the old language
        // again (Android hasn't caught up), the same change doesn't restart it a second time within the minute.
        var restarts = 0
        val clock = 5_000_000L
        AppLanguage.afterChange(context, "en-US", config("ja-JP"), restart = { restarts++ }, clock = { clock })
        AppLanguage.afterChange(context, "en-US", config("ja-JP"), restart = { restarts++ }, clock = { clock + 2_000 })
        assertEquals(1, restarts)
        // Later on a real change to it is a change again.
        AppLanguage.afterChange(context, "en-US", config("ja-JP"), restart = { restarts++ }, clock = { clock + 120_000 })
        assertEquals(2, restarts)
    }

    @Test fun phoneLanguageChangeWhileFollowingThePhoneRestarts() {
        assertTrue(AppLanguage.changed(context, "en-US", config("fr-FR")))
        assertTrue(AppLanguage.changed(context, "zh-CN", config("zh-TW")))
        assertTrue(AppLanguage.changed(context, "pt-BR", config("pt-PT")))
        // Before Prism has read its language, nothing is a change.
        assertFalse(AppLanguage.changed(context, "", config("fr-FR")))
    }

    // Second read (Neon high, 1.8.9.5): the Language page's own pick, and a configuration with no language.
    @Test fun pickingTheSameLanguageWrittenAnotherWayIsNoRestart() {
        assertTrue(AppLanguage.alreadyPicked("id", "in"))
        assertTrue(AppLanguage.alreadyPicked("zh-TW", "zh-Hant-TW"))
        assertTrue(AppLanguage.alreadyPicked("en", "en-US"))
        assertTrue(AppLanguage.alreadyPicked(AppLanguage.PHONE, AppLanguage.PHONE))
        assertFalse(AppLanguage.alreadyPicked("ja", "en-US"))
        assertFalse(AppLanguage.alreadyPicked("en", AppLanguage.PHONE))
        assertFalse(AppLanguage.alreadyPicked(AppLanguage.PHONE, "en"))
    }

    @Test fun aConfigurationWithNoLanguageNeverThrows() {
        val empty = Configuration().apply { setLocales(LocaleList.getEmptyLocaleList()) }
        assertFalse("no language is no change", AppLanguage.changed(context, "en-US", empty))
        var restarts = 0
        AppLanguage.afterChange(context, "en-US", empty, restart = { restarts++ }, clock = { 0L })
        assertEquals(0, restarts)
    }

    @Test @Config(sdk = [32]) fun belowAndroid13APickedLanguageIgnoresThePhones() {
        context.getSharedPreferences("language", Context.MODE_PRIVATE).edit().putString("tag", "zh-TW").commit()
        assertFalse(AppLanguage.changed(context, "zh-CN", config("fr-FR")))
        context.getSharedPreferences("language", Context.MODE_PRIVATE).edit().clear().commit()
        assertTrue(AppLanguage.changed(context, "zh-CN", config("fr-FR")))
        assertFalse(AppLanguage.changed(context, "zh-CN", config("zh-Hans-CN")))
    }
}
