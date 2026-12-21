package com.prism.music

import com.prism.music.data.db.PrismDatabase
import org.robolectric.pluginapi.TestEnvironmentLifecyclePlugin

/**
 * Before each Robolectric test: closes the app databases the previous tests opened and left open (an `AppContainer` in a
 * test is never shut down). Left open, Java's finalizer disposed their SQLite connections later, on its own thread, and
 * crashed Robolectric's native SQLite (EXCEPTION_ACCESS_VIOLATION in nativeFinalizeStatement), which ended the whole
 * unit-test run part-way (1.8.8.5, C1). Found by ServiceLoader (`META-INF/services`).
 */
class ClosePreviousDatabases : TestEnvironmentLifecyclePlugin {
    override fun onSetupApplicationState() {
        val open = PrismDatabase.builtInTests ?: return
        val left = synchronized(open) { open.toList().also { open.clear() } }
        for (db in left) runCatching { db.close() }
    }
}
