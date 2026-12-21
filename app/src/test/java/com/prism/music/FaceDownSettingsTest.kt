package com.prism.music

import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** I287 (1.8.9.6): "Stay paused when picked up" and the face-down sensitivity: stored, off / Medium by default, not part of a Look. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
class FaceDownSettingsTest {
    private val names = setOf("face_down_stay_paused", "face_down_sensitivity")

    private fun withStore(block: suspend (SettingsRepository) -> Unit): Unit = runBlocking {
        val r = SettingsRepository(org.robolectric.RuntimeEnvironment.getApplication(), CoroutineScope(SupervisorJob() + Dispatchers.Default))
        r.editNow { it.clear() }
        try { block(r) } finally { r.editNow { it.clear() } }
    }

    private suspend fun SettingsRepository.storedWhen(until: (AppSettings) -> Boolean): AppSettings = withTimeout(5_000) { stored.first(until) }

    @Test fun defaultsAreTodaysBehavior() {
        val b = AppSettings().behavior
        assertFalse(b.faceDownStayPaused)
        assertEquals(1, b.faceDownSensitivity)
    }

    @Test fun storedAndClamped() = withStore { r ->
        r.setFaceDownStayPaused(true)
        r.setFaceDownSensitivity(2)
        val s = r.storedWhen { it.behavior.faceDownStayPaused && it.behavior.faceDownSensitivity == 2 }
        assertTrue(s.behavior.faceDownStayPaused)
        r.setFaceDownSensitivity(9)
        assertEquals(2, r.storedWhen { it.behavior.faceDownSensitivity == 2 }.behavior.faceDownSensitivity)
        r.setFaceDownSensitivity(0)
        assertEquals(0, r.storedWhen { it.behavior.faceDownSensitivity == 0 }.behavior.faceDownSensitivity)
    }

    @Test fun notInALookButInABackup() = withStore { r ->
        assertTrue(r.allKeyNames.containsAll(names))
        assertTrue(r.notLookNames.containsAll(names))
        assertTrue((r.lookKinds.keys intersect names).isEmpty())
    }
}
