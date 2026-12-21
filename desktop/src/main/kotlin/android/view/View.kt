package android.view

/**
 * Desktop stand-in for the parts of Android's View the shared drawing touches: the frame rate the lyrics ask for while
 * they move (the desktop draws at the screen's own rate anyway), a post to the next frame, and the view's context.
 */
open class View(val context: android.content.Context = android.content.Context()) {
    /** Read and set back by the lyric clock; it changes nothing on the desktop. */
    var requestedFrameRate: Float = 0f
    fun post(action: Runnable): Boolean { action.run(); return true }
}
