package com.prism.music.sync

/**
 * Where the app's stores say "something of the listener's changed here" (a playlist, a best part, a cover, a tag), so
 * the platform's [SyncRunner] scans about 5 s later ([SyncRunner.changed]). Stores call [changed] after a write; the
 * platform sets [listener] when its runner starts. Cheap when nothing listens, and nothing runs while no device is paired.
 */
object SyncSignal {
    @Volatile var listener: (() -> Unit)? = null

    fun changed() {
        runCatching { listener?.invoke() }
    }
}
