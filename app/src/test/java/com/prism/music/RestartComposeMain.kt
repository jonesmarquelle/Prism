package com.prism.music

import androidx.compose.ui.platform.AndroidUiDispatcher
import org.robolectric.pluginapi.TestEnvironmentLifecyclePlugin
import kotlin.coroutines.ContinuationInterceptor

/**
 * Before each Robolectric test: runs what the previous test left waiting on Compose's main dispatcher, so the dispatcher
 * works again.
 *
 * The dispatcher posts one message to the main thread for all the work given to it, and posts again only after that
 * message has run. A test that ended with work waiting on it (a state written at its very end) left the message in the
 * queue Robolectric empties between tests: from then on the dispatcher took work and never ran it, for the rest of the
 * run. Compose's snapshot manager lives on it, so a state the test thread wrote never reached the screen, and tests that
 * waited for that timed out (PortraitLockTest in full runs, 1.8.8 and 1.8.8.5 C1; ComposeMainAfterTeardownTest).
 *
 * Here, on the main thread, the dispatcher's own callback is run as the lost message would have run it: the waiting work
 * runs (the snapshot manager's turn among it) and the dispatcher marks itself free. Reads the dispatcher's own fields
 * (Compose UI 1.12); if they are renamed, this does nothing and the tests run as before.
 */
class RestartComposeMain : TestEnvironmentLifecyclePlugin {
    override fun onSetupApplicationState() {
        runCatching {
            val made = field("Main\$delegate").get(null) as Lazy<*>
            // Not made yet in this run: nothing can be waiting (and it isn't made here).
            if (!made.isInitialized()) return
            val dispatcher = (made.value as kotlin.coroutines.CoroutineContext)[ContinuationInterceptor] ?: return
            if (field("scheduledTrampolineDispatch").getBoolean(dispatcher)) (field("dispatchCallback").get(dispatcher) as Runnable).run()
        }
    }

    private fun field(name: String) = AndroidUiDispatcher::class.java.getDeclaredField(name).apply { isAccessible = true }
}
