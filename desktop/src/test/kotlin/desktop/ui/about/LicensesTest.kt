package desktop.ui.about

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every jar the packaged app ships must have a row on the About page. Gradle's `licenseModules` task writes the resolved
 * runtimeClasspath (group:name per line) to `prism-runtime-modules.txt` on the test classpath; adding a dependency
 * without a [Licenses.libraries] entry (its `modules` rules) fails here, naming the module.
 */
class LicensesTest {
    private fun runtimeModules(): List<String> {
        val text = javaClass.classLoader.getResourceAsStream("prism-runtime-modules.txt")
            ?.use { it.readBytes().decodeToString() }
            ?: error("prism-runtime-modules.txt is missing: the licenseModules task did not run")
        return text.lines().map { it.trim() }.filter { it.isNotEmpty() }
    }

    @Test
    fun everyShippedModuleHasALicenseEntry() {
        val modules = runtimeModules()
        assertTrue("expected the runtime classpath, got ${modules.size} modules", modules.size > 30)
        val unmapped = modules.filter { Licenses.libraryFor(it) == null }
        assertEquals("Modules shipped without a license entry on the About page (add them to Licenses.libraries):", emptyList<String>(), unmapped)
    }

    @Test
    fun aModuleNoEntryCoversIsReported() {
        assertEquals(null, Licenses.libraryFor("com.example.unknown:new-lib"))
        assertEquals("Rhino", Licenses.libraryFor("org.mozilla:rhino-engine")?.name)
        assertEquals("V8 (inside Javet)", Licenses.libraryFor("com.caoccao.javet:javet-v8-windows-x86_64")?.name)
        assertEquals("Javet", Licenses.libraryFor("com.caoccao.javet:javet")?.name)
    }

    @Test
    fun everyLicenseTextExistsAndIsNotEmpty() {
        val all = Licenses.libraries.flatMap { it.texts } + Licenses.PRISM_TEXT
        val missing = all.distinct().filter { name ->
            val text = Licenses.readText(name)
            text == null || text.isBlank()
        }
        assertEquals("License texts missing or empty under resources licenses/:", emptyList<String>(), missing)
    }

    @Test
    fun theJavaRuntimeAndBundledPartsAreListed() {
        val names = Licenses.libraries.map { it.name }
        listOf("Java runtime (OpenJDK)", "Skia (inside Skiko)", "V8 (inside Javet)", "EJS", "Outfit (Prism's typeface)")
            .forEach { assertTrue("$it is not listed", it in names) }
    }

    @Test
    fun theDatabaseLibrariesHaveTheirOwnRows() {
        assertEquals("Room", Licenses.libraryFor("androidx.room:room-runtime-jvm")?.name)
        assertEquals("AndroidX SQLite (with SQLite built in)", Licenses.libraryFor("androidx.sqlite:sqlite-bundled-jvm")?.name)
        assertEquals("DataStore", Licenses.libraryFor("androidx.datastore:datastore-preferences-core-jvm")?.name)
        assertTrue("SQLite (inside AndroidX SQLite)" in Licenses.libraries.map { it.name })
    }

    @Test
    fun reflowJoinsWrappedLinesButKeepsParagraphs() {
        assertEquals("one two\n\nthree", Licenses.reflow("one\n  two\n\nthree\n"))
    }
}
