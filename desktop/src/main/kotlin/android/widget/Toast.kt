package android.widget

/**
 * Desktop stand-in for Android's Toast, for the shared lyrics page's few notes ("translation unavailable right now").
 * The desktop has no toasts yet: the note goes to the log. A desktop snackbar is a follow-up.
 */
class Toast private constructor(private val text: CharSequence) {
    fun show() { System.err.println("Prism: $text") }

    companion object {
        const val LENGTH_SHORT = 0
        const val LENGTH_LONG = 1
        @Suppress("UNUSED_PARAMETER")
        @JvmStatic fun makeText(context: android.content.Context, text: CharSequence, duration: Int): Toast = Toast(text)
    }
}
