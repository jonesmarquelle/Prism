package com.prism.music

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A test that ends with work waiting on Compose's main dispatcher (a state written at its very end, say): Robolectric
 * empties the main thread's queue between tests, and the dispatcher, still marked "scheduled", never ran again in that
 * run. Compose's snapshot manager lives on it, so from then on a state the test thread wrote never reached the screen:
 * PortraitLockTest's waits timed out in full runs (1.8.8, 1.8.8.5 C1). [RestartComposeMain] runs what was left before
 * the next test. The two tests run in this order.
 */
@RunWith(RobolectricTestRunner::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
@Config(sdk = [34], application = android.app.Application::class)
class ComposeMainAfterTeardownTest {
    /** After the first test has closed its screen (outside the Compose rule): work given to the dispatcher, not run. */
    @get:Rule(order = 0) val leaveWorkWaiting = object : TestWatcher() {
        @OptIn(DelicateCoroutinesApi::class)
        override fun finished(description: Description) {
            if (description.methodName.startsWith("a_")) GlobalScope.launch(AndroidUiDispatcher.Main) { }
        }
    }

    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

    private fun stateWriteReachesTheScreen() {
        val written = mutableIntStateOf(0)
        var shown = -1
        compose.setContent {
            val now = written.intValue
            SideEffect { shown = now }
        }
        compose.waitForIdle()
        written.intValue = 1
        // As PortraitLockTest waits: the main thread's queue run, then a look.
        compose.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); shown == 1 }
    }

    @Test fun a_aTestEndsWithWorkWaitingOnComposesMainThread() = stateWriteReachesTheScreen()

    @Test fun b_theNextTestsStateWritesStillReachTheScreen() = stateWriteReachesTheScreen()
}
