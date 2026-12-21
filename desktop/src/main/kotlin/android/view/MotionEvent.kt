package android.view

// Desktop stand-in: the shared song scan's touch rule (MixTempo.touched) names Android's touch actions; the desktop has
// no touches to report, so only the constants are here.
object MotionEvent {
    const val ACTION_DOWN = 0
    const val ACTION_UP = 1
    const val ACTION_CANCEL = 3
}
