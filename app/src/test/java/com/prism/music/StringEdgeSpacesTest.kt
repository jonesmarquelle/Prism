package com.prism.music

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 1.8.9 (settings walk): Android drops a string's leading and trailing spaces when it builds the app, unless the text is
 * in double quotes. Prism glues many short pieces together (" · loading more…", "Rewind · ", " (it stops when storage
 * runs low)"), so an unquoted edge space vanished and words ran into each other ("phone(it stops"). Every string or
 * plural item, in every language, whose text starts or ends with a space keeps it in quotes.
 */
class StringEdgeSpacesTest {
    private val res = File("src/main/res")
    private val entry = Regex("""<(string|item)\b[^>]*>([^<]*)</\1>""")

    @Test fun anEdgeSpaceIsAlwaysQuoted() {
        val files = res.listFiles { f -> f.isDirectory && f.name.startsWith("values") }!!
            .flatMap { dir -> listOf(File(dir, "strings.xml"), File(dir, "plurals.xml")).filter { it.exists() } }
        assertTrue("found the language files", files.size >= 31)
        val bad = files.flatMap { f ->
            entry.findAll(f.readText()).map { it.groupValues[2] }
                .filter { it.isNotBlank() && (it.first().isWhitespace() || it.last().isWhitespace()) && !(it.length > 1 && it.startsWith('"') && it.endsWith('"')) }
                .map { "${f.parentFile.name}: [$it]" }.toList()
        }
        assertTrue("Edge spaces Android would drop (put the text in double quotes):\n" + bad.joinToString("\n"), bad.isEmpty())
    }
}
