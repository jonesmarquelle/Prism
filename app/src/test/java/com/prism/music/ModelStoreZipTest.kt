package com.prism.music

import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.ModelStore
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** PR #811 (CodeQL java/zipslip): a downloaded model's zip only ever writes inside the model's own folder. */
@RunWith(RobolectricTestRunner::class)
class ModelStoreZipTest {
    @Test
    fun entriesStayInsideTheModelsFolder() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = ModelStore(context, OkHttpClient())
        val m = ModelStore.Model.JAPANESE
        val zip = File(context.cacheDir, "crafted.zip")
        ZipOutputStream(zip.outputStream()).use { z ->
            for ((name, text) in listOf("dict/a.dat" to "a", "../escaped.dat" to "x", "..\\win.dat" to "w", ".." to "dots", "b.dat" to "b")) {
                z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry()
            }
        }
        store.install(m, zip)
        val dir = store.dir(m)
        assertEquals("a", File(dir, "a.dat").readText())
        assertEquals("b", File(dir, "b.dat").readText())
        assertFalse(File(dir.parentFile, "escaped.dat").exists())
        assertFalse(File(dir.parentFile, "win.dat").exists())
        assertTrue(dir.walkTopDown().filter { it.isFile }.all { it.canonicalPath.startsWith(dir.canonicalPath + File.separator) })
    }
}
