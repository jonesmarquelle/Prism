package android.os

// Desktop stand-in for android.os.Process as the phone's shared song scan uses it (playback/MixTempo.kt, VideoSync.kt for
// desktop/picture, BackgroundBudget.kt): Android's background priority is Java's lowest thread priority here, so a scan's decoding
// always gives way to the sound and the window.
object Process {
    const val THREAD_PRIORITY_DEFAULT = 0
    const val THREAD_PRIORITY_BACKGROUND = 10
    const val THREAD_PRIORITY_LOWEST = 19

    /** The calling thread (Android's thread ids are only ever passed back to [getThreadPriority] here). */
    @JvmStatic fun myTid(): Int = Thread.currentThread().id.toInt()
    @JvmStatic fun myPid(): Int = ProcessHandle.current().pid().toInt()

    /** The calling thread's priority in Android's terms (0 normal, 10 background, 19 lowest). */
    @JvmStatic fun getThreadPriority(tid: Int): Int = when (Thread.currentThread().priority) {
        Thread.MIN_PRIORITY -> THREAD_PRIORITY_BACKGROUND
        in Thread.MIN_PRIORITY + 1 until Thread.NORM_PRIORITY -> THREAD_PRIORITY_BACKGROUND / 2
        else -> THREAD_PRIORITY_DEFAULT
    }

    /** Sets the calling thread's priority: background (or lower) is Java's lowest, anything else normal. */
    @JvmStatic fun setThreadPriority(priority: Int) {
        Thread.currentThread().priority = if (priority >= THREAD_PRIORITY_BACKGROUND) Thread.MIN_PRIORITY else Thread.NORM_PRIORITY
    }

    /** Processor time this process has used, in ms (BackgroundBudget's gauge). */
    @JvmStatic fun getElapsedCpuTime(): Long =
        (java.lang.management.ManagementFactory.getOperatingSystemMXBean() as? com.sun.management.OperatingSystemMXBean)
            ?.processCpuTime?.div(1_000_000) ?: 0L
}
