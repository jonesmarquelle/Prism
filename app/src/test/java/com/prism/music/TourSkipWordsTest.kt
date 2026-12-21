package com.prism.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.File

/**
 * #539: on a vivo phone in Simplified Chinese, What's new flashed and closed by itself. Many phones in China run a tool
 * that taps any button with 跳过 ("skip") in it as a screen appears, to get past splash ads. The way out of What's new
 * and of the coach (First steps, What's new's Show me) is worded without 跳过, 跳過 or 略過 in Chinese, so such a tool
 * finds nothing to tap. Every other language keeps its own word for Skip.
 */
class TourSkipWordsTest {
    private val res = File("src/main/res")

    private fun strings(folder: String): Map<String, String> {
        val all = File(res, "$folder/strings.xml").readText()
        return Regex("<string name=\"([^\"]+)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL).findAll(all)
            .associate { it.groupValues[1] to it.groupValues[2] }
    }

    private val adSkipWords = listOf("跳过", "跳過", "略過")

    @Test fun theChineseWaysOutOfTheToursHaveNoAdSkipWord() {
        for (folder in listOf("values-zh-rCN", "values-zh-rTW")) {
            val s = strings(folder)
            for (key in listOf("skip_tour", "coach_exit")) {
                val text = s[key]
                assertNotNull("$folder: $key", text)
                assertFalse("$folder: $key is \"$text\"", adSkipWords.any { it in text!! })
            }
        }
    }

    @Test fun everyOtherLanguagesCoachExitIsItsSkip() {
        val folders = res.listFiles().orEmpty().filter { it.isDirectory && it.name.startsWith("values") && File(it, "strings.xml").exists() }
            .map { it.name }.filter { strings(it).containsKey("skip") }
        for (folder in folders - setOf("values-zh-rCN", "values-zh-rTW")) {
            val s = strings(folder)
            assertEquals(folder, s["skip"], s["coach_exit"])
        }
    }
}
