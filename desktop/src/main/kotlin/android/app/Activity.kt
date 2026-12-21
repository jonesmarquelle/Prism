package android.app

/** Desktop stand-in for Android's Activity: there is none on the desktop (a view's context is never one). */
open class Activity : android.content.Context() {
    val window: android.view.Window? get() = null
}
