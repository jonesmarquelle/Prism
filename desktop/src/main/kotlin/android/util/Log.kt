package android.util

/** Desktop stand-in: Android's Log to stderr (spike only). */
object Log {
    var quiet = false
    private fun p(l: String, t: String, m: String?, e: Throwable? = null): Int {
        if (!quiet) System.err.println("$l/$t: $m" + (e?.let { " ($it)" } ?: ""))
        return 0
    }
    @JvmStatic fun d(t: String, m: String?) = p("D", t, m)
    @JvmStatic fun i(t: String, m: String?) = p("I", t, m)
    @JvmStatic fun w(t: String, m: String?) = p("W", t, m)
    @JvmStatic fun w(t: String, m: String?, e: Throwable?) = p("W", t, m, e)
    @JvmStatic fun e(t: String, m: String?) = p("E", t, m)
    @JvmStatic fun e(t: String, m: String?, e: Throwable?) = p("E", t, m, e)
    @JvmStatic fun v(t: String, m: String?) = p("V", t, m)
}
