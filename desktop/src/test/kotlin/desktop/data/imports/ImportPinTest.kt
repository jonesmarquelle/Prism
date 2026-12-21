package desktop.data.imports

import com.prism.music.data.imports.ImportSource
import desktop.data.backup.AndroidPrefs
import desktop.data.backup.DesktopParts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The desktop's copies of the phone's import code stay the phone's: ImportDao's queries, ImportedIndex (all but how it
 * reads its rows), HistoryImporter's rules and numbers, and the "imports" preferences' names and kinds in backups.
 */
class ImportPinTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "app/src/main/java").isDirectory }
    private fun phone(path: String) = File(root, "app/src/main/java/com/prism/music/$path").readText().replace("\r\n", "\n")
    private fun desktop(path: String) = File(root, "desktop/src/main/kotlin/$path").readText().replace("\r\n", "\n")

    private val query = Regex("""@Query\(\s*(""${'"'}[\s\S]*?""${'"'}|"(?:[^"\\]|\\.)*")\s*\)""")
    private fun queries(text: String) = query.findAll(text).map { m ->
        m.groupValues[1].trim('"').replace(Regex("\\s+"), " ").trim()
    }.toList()

    @Test fun everySharedQueryIsThePhones() {
        val phone = queries(phone("data/db/Imports.kt")).toSet()
        val own = setOf("indexRows", "upgradePlay")
        val text = desktop("com/prism/music/data/db/ImportDao.kt")
        // Each query with the function under it.
        val pairs = Regex("""@Query\(\s*(""${'"'}[\s\S]*?""${'"'}|"(?:[^"\\]|\\.)*")\s*\)\s*(?:suspend\s+)?fun\s+(\w+)""").findAll(text)
            .map { it.groupValues[2] to it.groupValues[1].trim('"').replace(Regex("\\s+"), " ").trim() }.toList()
        assertTrue(pairs.size > 20)
        pairs.filter { it.first !in own }.forEach { (name, q) -> assertTrue("$name isn't the phone's query", q in phone) }
    }

    @Test fun theIndexIsThePhonesButForReadingItsRows() {
        fun body(text: String): String {
            val from = text.indexOf("internal class ImportedIndex")
            val ofStart = text.indexOf("        /**", text.indexOf("fun related("))
            val longList = text.indexOf("    /** A growable list of longs without boxing each. */")
            val ofEnd = text.lastIndexOf("    }\n", longList)
            return text.substring(from, ofStart) + text.substring(ofEnd)
        }
        assertEquals(body(phone("data/imports/ImportedIndex.kt")), body(desktop("com/prism/music/data/imports/ImportedIndex.kt")))
    }

    @Test fun theImportersRulesAreThePhones() {
        val phone = phone("data/imports/HistoryImporter.kt")
        val mine = desktop("com/prism/music/data/imports/HistoryImporter.kt")
        // The numbers, the session's decisions and Prism's own plays' window, line for line.
        val lines = listOf(
            "const val BATCH = 2_000", "const val PAGE = 200", "private const val MAX_TEXT = 300", "private const val MAX_PLAY_MS = 6 * 3_600_000L",
            "const val BEFORE_MS = 3 * 60_000L", "const val AFTER_MS = 15 * 60_000L",
            "if (source != ImportSource.SPOTIFY && source != ImportSource.SPOTIFY_LIVE && source != ImportSource.YOUTUBE_LIVE) {",
            "when (val hit = before.absorb(p, key, upgrades = source == ImportSource.SPOTIFY)) {",
            "return Stats(read, stored, read - dropped - stored, dropped, seeds.size, fresh, upgraded)",
            "durationMs = maxOf(old.durationMs, s.full), atLeastMs = maxOf(old.atLeastMs, s.longest),",
            "val hit = list.indexOfFirst { it in (p.timestamp - BEFORE_MS)..(p.timestamp + AFTER_MS) }",
        )
        lines.forEach { l ->
            assertTrue("phone: $l", l in phone)
            assertTrue("desktop: $l", l in mine)
        }
        // The matching job's pace is the phone's.
        val jobs = phone("data/imports/HistoryImports.kt")
        listOf("const val AT_ONCE = 3", "const val PAUSE_MS = 1_200L", "const val WEEK_MS = 7 * 86_400_000L").forEach { l ->
            assertTrue(l in jobs)
            assertTrue(l in desktop("desktop/data/imports/DesktopImports.kt"))
        }
    }

    @Test fun theImportsPreferencesGoToThePhoneWithItsKinds() {
        val kinds = DesktopParts.PHONE_KINDS.getValue("imports")
        assertEquals("prefs", DesktopParts.PREFS_HOME["imports"])
        // Every key named is one the phone's code uses.
        val phoneCode = phone("data/imports/HistoryImports.kt") + phone("data/imports/ImportReminders.kt")
        listOf("teach", "teach_set", "match_on_mobile", "like_on_account", "kept_likes", "lastfm_unfinished", "remind_months", "count_", "last_import_", "reminded_")
            .forEach { assertTrue(it, "\"$it" in phoneCode) }
        assertEquals(DesktopImports.lastKey(ImportSource.TAKEOUT), "last_import_takeout")
        val out = AndroidPrefs.fromDesktop(
            mapOf("last_import_spotify" to "1748736000000", "teach" to "true", "count_takeout" to "true", "remind_months" to "3", "kept_likes" to "[\"a\",\"b\"]"),
            kinds,
        )
        assertEquals(AndroidPrefs.Kind.LONG, out.getValue("last_import_spotify").kind)
        assertEquals(AndroidPrefs.Kind.BOOLEAN, out.getValue("teach").kind)
        assertEquals(AndroidPrefs.Kind.BOOLEAN, out.getValue("count_takeout").kind)
        assertEquals(AndroidPrefs.Kind.INT, out.getValue("remind_months").kind)
        assertEquals(listOf("a", "b"), out.getValue("kept_likes").set)
    }
}
