package com.prism.music

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * The language Prism speaks (1.7.9): the phone's, or one picked in Settings → Language. On Android 13+ that's Android's
 * own per-app language (so it also shows in the phone's Settings → Apps → Prism → Language); older phones keep the pick
 * here and every Prism context is made in it ([wrap]). Either way Prism restarts on a change, so text read once (a
 * menu's labels, the car's folders) is never left in the old language.
 */
object AppLanguage {
    /** Follow the phone. */
    const val PHONE = ""

    /**
     * The languages Prism has (each one's values-xx folder; TranslationsTest checks the two agree), English first.
     * Translated by Claude; corrections are welcome as pull requests on that language's strings.xml.
     */
    val available: List<String> = listOf(
        "en", "es", "pt-BR", "pt-PT", "fr", "de", "it", "nl", "sv", "pl", "cs", "ro", "hu", "el", "ru", "uk", "tr",
        "ar", "fa", "he", "hi", "bn", "ur", "id", "ms", "vi", "th", "fil", "ja", "ko", "zh-CN", "zh-TW",
    )

    private fun prefs(c: Context) = c.getSharedPreferences("language", Context.MODE_PRIVATE)

    /** The picked language's tag ("es", "pt-BR"), or [PHONE]. */
    fun picked(c: Context): String =
        if (Build.VERSION.SDK_INT >= 33) {
            // Second read (I205): a phone maker's LocaleManager that throws reads as "follow the phone", never a crash.
            runCatching { c.getSystemService(android.app.LocaleManager::class.java)?.applicationLocales?.toLanguageTags() }.getOrNull().orEmpty()
        } else prefs(c).getString("tag", PHONE).orEmpty()

    /** Switches to [tag] ([PHONE] to follow the phone) and restarts Prism in it. */
    fun pick(c: Context, tag: String) {
        if (alreadyPicked(tag, picked(c))) return
        // A pick by hand is a real change: the loop guard of [afterChange] starts over.
        prefs(c).edit().remove("restart_for").remove("restart_at").commit()
        if (Build.VERSION.SDK_INT >= 33) {
            c.getSystemService(android.app.LocaleManager::class.java)?.applicationLocales = LocaleList.forLanguageTags(tag)
        } else prefs(c).edit().putString("tag", tag).commit()
        restart(c)
    }

    /** Whether [tag] is already the picked language [now] (the same language written another way counts: no restart). */
    internal fun alreadyPicked(tag: String, now: String): Boolean =
        tag == now || (tag != PHONE && now != PHONE && same(tag, first(now)))

    /** A configuration's first language tag, or "" when it has none. */
    private fun firstTag(conf: Configuration): String = if (conf.locales.isEmpty) "" else conf.locales[0].toLanguageTag()

    /** Prism started again in the language it's in now (text read once, like menus' labels, is read again). */
    fun restart(c: Context) {
        val launch = c.packageManager.getLaunchIntentForPackage(c.packageName) ?: return
        c.startActivity(Intent.makeRestartActivityTask(launch.component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Runtime.getRuntime().exit(0)
    }

    /**
     * The language Prism's text is in: on Android 13+ the language picked for Prism (Android's own record of it, set here
     * or in the phone's Settings → Apps → Prism → Language), else the configuration's; below 13 the phone's (a language
     * picked in Prism is applied by [wrap], not here).
     */
    fun shown(c: Context): String =
        if (Build.VERSION.SDK_INT >= 33) first(picked(c)).ifEmpty { firstTag(c.resources.configuration) }
        else firstTag(android.content.res.Resources.getSystem().configuration)

    /**
     * Whether a configuration change brings another language than [was] (Prism's language changed outside Prism:
     * the phone's Settings → Apps → Prism → Language, or the phone's own language while Prism follows it). Below
     * Android 13 a language picked in Prism isn't affected by the phone's.
     *
     * I205 (#740, Galaxy Fold6, Android 17): while a language is picked for Prism, the configuration Android passes on a
     * screen switch, a start from the notification or Back to the home screen can carry the phone's language, or the same
     * language written another way ("zh-Hant-TW" for "zh-TW"). Read as a change, each one restarted Prism, and the restart
     * brought it to the front again: a loop. So a picked language is read from Android's record of it, never from the
     * configuration, and two tags only differ when Prism would show other text for them ([same]).
     */
    fun changed(c: Context, was: String, now: Configuration): Boolean {
        if (was.isEmpty()) return false
        val picked = picked(c)
        if (Build.VERSION.SDK_INT < 33 && picked != PHONE) return false
        val tag = (if (Build.VERSION.SDK_INT >= 33) first(picked) else "").ifEmpty { firstTag(now) }
        // A configuration with no language says nothing about a change.
        return tag.isNotEmpty() && !same(was, tag)
    }

    /**
     * After a configuration change, from [PrismApp]: Prism restarts in the new language when it really changed (once: if
     * it just restarted for this same language, it doesn't again), and gives back the language to watch from now on.
     */
    fun afterChange(
        c: Context, was: String, now: Configuration,
        restart: (Context) -> Unit = ::restart, clock: () -> Long = System::currentTimeMillis,
    ): String {
        if (!changed(c, was, now)) return was
        val to = (if (Build.VERSION.SDK_INT >= 33) first(picked(c)) else "").ifEmpty { firstTag(now) }
        val p = prefs(c)
        val at = clock()
        val again = p.getString("restart_for", null) == key(to) && at - p.getLong("restart_at", 0L) in 0 until RESTART_GUARD_MS
        if (!again) {
            p.edit().putString("restart_for", key(to)).putLong("restart_at", at).putString("restart_note", "$was → $to").commit()
            restart(c)
        }
        return to
    }

    /** A second restart for the same language this soon after one is a loop, not a change. */
    private const val RESTART_GUARD_MS = 60_000L

    /**
     * The last restart for a language change ("12-05 21:08:47: zh-TW → ja"), once, for the diagnostics log: Android
     * reports no exit reason for a restart Prism makes itself, so nothing else would show it.
     */
    fun takeRestartNote(c: Context): String? {
        val p = prefs(c)
        val note = p.getString("restart_note", null) ?: return null
        p.edit().remove("restart_note").apply()
        val at = java.text.SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(java.util.Date(p.getLong("restart_at", 0L)))
        return "$at: $note"
    }

    /** Whether Prism shows the same text for both tags, however each is written ("pt-BR", "pt_BR", "b+pt+BR", "pt-rBR"). */
    fun same(a: String, b: String): Boolean = key(a) == key(b)

    /**
     * The language a tag means for Prism's text: the language alone, except Chinese by its script (Simplified or
     * Traditional) and Portuguese by Brazil or Portugal, as Prism's values folders are split.
     */
    internal fun key(tag: String): String {
        val t = tag.trim().let { if (it.startsWith("b+")) it.drop(2).replace('+', '-') else it }.replace('_', '-')
            .replace(Regex("^([A-Za-z]{2,3})-r([A-Za-z]{2})$"), "$1-$2")
        if (t.isEmpty()) return ""
        val l = Locale.forLanguageTag(t)
        val lang = when (val x = l.language.lowercase(Locale.ROOT)) { "iw" -> "he"; "in" -> "id"; "ji" -> "yi"; "tl" -> "fil"; else -> x }
        val region = l.country.uppercase(Locale.ROOT)
        return when (lang) {
            "zh" -> "zh-" + when {
                l.script.isNotEmpty() -> l.script.lowercase(Locale.ROOT).replaceFirstChar { it.uppercaseChar() }
                region in setOf("TW", "HK", "MO") -> "Hant"
                else -> "Hans"
            }
            "pt" -> if (region.isEmpty() || region == "BR") "pt-BR" else "pt-PT"
            else -> lang
        }
    }

    /** The first of a list of tags ("zh-TW,en" → "zh-TW"). */
    private fun first(tags: String): String = tags.substringBefore(',').trim()

    /** [base] in the picked language (below Android 13; above it, Android has already done this). */
    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return base
        val tag = prefs(base).getString("tag", PHONE).orEmpty().ifEmpty { return base }
        val locale = Locale.forLanguageTag(tag)
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration).apply { setLocale(locale); setLayoutDirection(locale) }
        return base.createConfigurationContext(config)
    }

    /** A language's name in itself ("Español", "日本語"), for the picker. */
    fun nativeName(tag: String): String {
        // Chinese by its script, as phones list it (简体中文 / 繁體中文), not by country.
        val l = Locale.forLanguageTag(when (tag) { "zh-CN" -> "zh-Hans"; "zh-TW" -> "zh-Hant"; else -> tag })
        return l.getDisplayName(l).replaceFirstChar { if (it.isLowerCase()) it.titlecase(l) else it.toString() }
    }
}
