package android.os

/** Desktop stand-in for Android's SystemClock: both clocks count from the JVM's start (the shared code only compares them). */
object SystemClock {
    private val t0 = System.nanoTime()
    @JvmStatic fun elapsedRealtime(): Long = (System.nanoTime() - t0) / 1_000_000
    @JvmStatic fun uptimeMillis(): Long = (System.nanoTime() - t0) / 1_000_000
}
