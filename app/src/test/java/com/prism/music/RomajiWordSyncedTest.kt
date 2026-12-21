package com.prism.music

import com.prism.music.data.ModelStore
import com.prism.music.data.db.RomanizedDao
import com.prism.music.data.db.RomanizedEntity
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.Romanizer
import com.prism.music.data.lyrics.Ttml
import com.prism.music.data.lyrics.roman.Japanese
import com.prism.music.data.lyrics.roman.Script
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.URLDecoder

/**
 * #613 follow-up: romaji under word-synced Apple Music lyrics (TTML from Better Lyrics and Bini), a Japanese song with
 * English in it. Every Japanese line, and Japanese background vocals, get a reading; Google is stubbed (no network).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class RomajiWordSyncedTest {
    private val dao = object : RomanizedDao {
        override suspend fun get(key: String): RomanizedEntity? = null
        override suspend fun put(e: RomanizedEntity) {}
    }
    private val asked = ArrayList<String>()

    /** Google as it answers in 2026-11: a Japanese request's romaji run together on one line, a "|" kept. */
    private val google = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val req = chain.request()
        val q = URLDecoder.decode(Buffer().also { req.body!!.writeTo(it) }.readUtf8().substringAfter("q="), "UTF-8").split("\n")
        asked += q.filter { it != "|" }
        val roman = q.joinToString(" ") { if (it == "|") "|" else "romaji" + it.length }
        val json = """[[[null,null,null,"$roman"]]]"""
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(json.toResponseBody("application/json".toMediaType())).build()
    }).build()

    private fun romanizer(reader: Japanese?) =
        Romanizer(google, dao, ModelStore(RuntimeEnvironment.getApplication(), google), CoroutineScope(Dispatchers.Default), japaneseForTests = reader)

    /** Better Lyrics' Apple TTML: one singer ("v1"), a word per span, the spaces between spans where words part. */
    private val betterLyrics = """<tt xmlns="http://www.w3.org/ns/ttml" xmlns:itunes="http://music.apple.com/lyric-ttml-internal" xmlns:ttm="http://www.w3.org/ns/ttml#metadata" itunes:timing="Word" xml:lang="ja"><head><metadata><ttm:agent type="person" xml:id="v1"/></metadata></head><body dur="3:31.000"><div begin="0:12.000" end="0:30.000" itunes:songPart="Verse"><p begin="0:12.000" end="0:15.000" itunes:key="L1" ttm:agent="v1"><span begin="0:12.000" end="0:12.600">傀儡</span><span begin="0:12.600" end="0:12.900">が</span><span begin="0:12.900" end="0:13.500">哭く</span> <span begin="0:13.600" end="0:14.000">you</span> <span begin="0:14.000" end="0:15.000">feel?</span></p><p begin="0:15.200" end="0:18.000" itunes:key="L2" ttm:agent="v1"><span begin="0:15.200" end="0:15.800">食らい</span><span begin="0:15.800" end="0:16.400">尽くす</span> <span begin="0:16.500" end="0:18.000">清廉</span></p><p begin="0:18.200" end="0:22.000" itunes:key="L3" ttm:agent="v1"><span begin="0:18.200" end="0:19.000">抗い</span><span begin="0:19.000" end="0:19.800">続ける</span> <span begin="0:19.900" end="0:20.300">till</span> <span begin="0:20.300" end="0:20.600">the</span> <span begin="0:20.600" end="0:22.000">end</span></p><p begin="0:22.200" end="0:25.000" itunes:key="L4" ttm:agent="v1"><span begin="0:22.200" end="0:22.800">You</span> <span begin="0:22.800" end="0:23.300">stab</span> <span begin="0:23.300" end="0:23.700">the</span> <span begin="0:23.700" end="0:25.000">truth</span></p><p begin="0:25.200" end="0:29.000" itunes:key="L5" ttm:agent="v1"><span begin="0:25.200" end="0:25.700">なれる</span><span begin="0:25.700" end="0:26.200">なら</span><span begin="0:26.200" end="0:26.700">do</span> <span begin="0:26.700" end="0:27.000">it</span> <span begin="0:27.000" end="0:29.000">all</span><span ttm:role="x-bg"><span begin="0:28.000" end="0:28.500">(そう</span><span begin="0:28.500" end="0:29.000">だ)</span></span></p></div></body></tt>"""

    /** Bini's Apple TTML: syllable spans, a background run, the head's translation block, and the singer as "v2". */
    private val bini = """<?xml version="1.0" encoding="UTF-8"?><tt xmlns="http://www.w3.org/ns/ttml" xmlns:itunes="http://music.apple.com/lyric-ttml-internal" xmlns:ttm="http://www.w3.org/ns/ttml#metadata" itunes:timing="Word" xml:lang="ja"><head><metadata><ttm:agent type="person" xml:id="v2"/><iTunesMetadata xmlns="http://music.apple.com/lyric-ttml-internal"><translations><translation type="replacement" xml:lang="en"><text for="L1">The puppet cries, you feel?</text></translation></translations></iTunesMetadata></metadata></head><body dur="3:31.000"><div begin="0:12.000" end="0:30.000"><p begin="0:12.000" end="0:15.000" itunes:key="L1" ttm:agent="v2"><span begin="0:12.000" end="0:12.300">傀</span><span begin="0:12.300" end="0:12.600">儡</span><span begin="0:12.600" end="0:12.900">が</span><span begin="0:12.900" end="0:13.200">哭</span><span begin="0:13.200" end="0:13.500">く</span> <span begin="0:13.600" end="0:14.000">you</span> <span begin="0:14.000" end="0:15.000">feel?</span><span ttm:role="x-bg"><span begin="0:14.500" end="0:15.000">(泣く)</span></span></p><p begin="0:15.200" end="0:18.000" itunes:key="L2" ttm:agent="v2"><span begin="0:15.200" end="0:15.500">歪</span><span begin="0:15.500" end="0:16.000">だって</span> <span begin="0:16.100" end="0:18.000">奮う</span></p><p begin="0:18.200" end="0:20.000" itunes:key="L3" ttm:agent="v2"><span begin="0:18.200" end="0:18.600">ひと</span><span begin="0:18.600" end="0:19.000">りで</span> <span begin="0:19.100" end="0:20.000">I&apos;m</span></p></div></body></tt>"""

    private fun japanese(text: String?) = text != null && Script.foreignIn(text).any { it == Script.KANA || it == Script.HAN }

    private fun check(ttml: String, reader: Japanese?, id: String) = runBlocking {
        val lines = Ttml.parse(ttml.substringAfter("?>")).filter { !it.isGap }
        assertTrue("parsed: $lines", lines.size >= 3)
        val r = romanizer(reader).romanize(id, lines, emptySet(), network = true, title = "ROAR", artist = "ulma sound junction")
        for ((i, line) in lines.withIndex()) {
            if (!japanese(line.text) && !japanese(line.backgroundLine?.text)) continue
            val roman = r[i]
            assertNotNull("no romaji for \"${line.text}\" ($id): asked $asked", roman)
            assertFalse("kana or kanji left in \"${roman!!.text}\" ($id)", japanese(roman.text))
            assertTrue("a word-synced line keeps its words ($id)", roman.words.isNotEmpty())
            if (japanese(line.backgroundLine?.text)) assertFalse("background not spelled: ${roman.background}", japanese(roman.backgroundLine?.text))
            // English in the line is kept as written.
            Regex("[A-Za-z]{2,}").findAll(line.text).forEach { assertTrue("${it.value} kept in ${roman.text}", it.value in roman.text) }
        }
    }

    @Test fun betterLyricsWithoutTheDictionary() = check(betterLyrics, null, "bl")
    @Test fun betterLyricsWithTheDictionary() = check(betterLyrics, Japanese.bundled(), "bl-ja")
    @Test fun biniWithoutTheDictionary() = check(bini, null, "bini")
    @Test fun biniWithTheDictionary() = check(bini, Japanese.bundled(), "bini-ja")

    /** The same song line-synced (LRC sources), for comparison: it gets the same readings. */
    @Test fun lineSyncedForComparison() = runBlocking {
        val lines = Ttml.parse(betterLyrics).filter { !it.isGap }.map { LyricLine(it.timeMs, it.text, it.endMs) }
        val r = romanizer(null).romanize("lrc", lines, emptySet(), network = true)
        lines.forEachIndexed { i, l -> if (japanese(l.text)) assertNotNull(l.text, r[i]) }
    }

    /** A one-singer song whose only singer is "v2" (or Apple's group voice) isn't drawn on the right. */
    @Test fun aSingleSingerIsNotOnTheRight() {
        assertTrue(Ttml.parse(bini.substringAfter("?>")).none { it.alignEnd })
        assertTrue(Ttml.parse(betterLyrics.replace("ttm:agent=\"v1\"", "ttm:agent=\"v1000\"")).none { it.alignEnd })
    }

    /** A real duet still puts the second voice on the right. */
    @Test fun aDuetKeepsItsSides() {
        val duet = betterLyrics.replace("itunes:key=\"L2\" ttm:agent=\"v1\"", "itunes:key=\"L2\" ttm:agent=\"v2\"")
        val lines = Ttml.parse(duet).filter { !it.isGap }
        assertEquals(listOf(false, true, false, false, false), lines.map { it.alignEnd })
    }
}
