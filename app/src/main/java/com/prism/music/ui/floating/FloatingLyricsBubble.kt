package com.prism.music.ui.floating

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import com.prism.music.R
import com.prism.music.tr
import kotlin.math.hypot

/**
 * The floating lyrics' bubble (L2): a plain View in an overlay window, no Compose. The sung line, the next one dimmer
 * under it, and a Close that shows on a long press for a few seconds. Drag moves it ([onMoved], each step in px, then
 * [onMovedEnd] as the finger lifts); a double tap opens Prism ([onOpen]). TalkBack gets both as actions.
 */
@SuppressLint("ViewConstructor")
internal class FloatingLyricsBubble(
    context: Context,
    private val onMoved: (dx: Int, dy: Int) -> Unit,
    private val onMovedEnd: () -> Unit,
    private val onOpen: () -> Unit,
    private val onClose: () -> Unit,
    textScale: Float = 1f,
) : LinearLayout(context) {
    /** What it says now. */
    var shown: FloatingLyricsRules.Shown? = null
        private set

    private val density = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    private val lineView = TextView(context).apply {
        setTextColor(Color.WHITE)
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        maxWidth = dp(260)
        // The bubble speaks for them (one description, below): the texts aren't read a second time.
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val nextView = TextView(context).apply {
        setTextColor(Color.WHITE)
        alpha = 0.55f
        textSize = 13f
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        maxWidth = dp(260)
        isVisible = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val closeView = TextView(context).apply {
        text = tr(R.string.close)
        setTextColor(Color.WHITE)
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(0x33FFFFFF) }
        setPadding(dp(14), dp(6), dp(14), dp(6))
        // At least 48 dp to touch.
        minHeight = dp(48)
        minWidth = dp(48)
        isVisible = false
        // Its action is on the bubble (TalkBack's Close), so it isn't a second stop.
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setOnClickListener { onClose() }
    }

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false

    private val hideClose = Runnable { closeView.isVisible = false }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onDoubleTap(e: MotionEvent): Boolean { onOpen(); return true }
        override fun onLongPress(e: MotionEvent) { if (!dragging) showClose() }
    })

    init {
        orientation = VERTICAL
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(0xE6161618.toInt()) }
        setPadding(dp(14), dp(10), dp(14), dp(10))
        setTextScale(textScale)
        // WRAP_CONTENT, not the vertical layout's default MATCH_PARENT: a wrap-content LinearLayout takes its width from its
        // other children only, so the bold line was squeezed to the dimmer next line's width at its one-line height
        // ("Line 10" showed as "Line").
        addView(lineView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(nextView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
        addView(closeView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        ViewCompat.addAccessibilityAction(this, tr(R.string.floating_lyrics_open)) { _, _ -> onOpen(); true }
        ViewCompat.addAccessibilityAction(this, tr(R.string.close)) { _, _ -> onClose(); true }
    }

    fun show(s: FloatingLyricsRules.Shown) {
        if (s == shown) return
        shown = s
        lineView.text = s.line
        nextView.text = s.next.orEmpty()
        nextView.isVisible = s.next != null
        // The break mark "♪" isn't spoken: a break with nothing to come is silent.
        contentDescription = listOfNotNull(s.line.takeIf { it != FloatingLyricsRules.BREAK }, s.next).joinToString("\n").ifBlank { null }
    }

    /** Scales the bubble's lyric text (I317, #830); 1f = 100%, today's exact size. */
    internal fun setTextScale(scale: Float) {
        val s = scale.coerceIn(0.8f, 1.6f)
        lineView.textSize = BASE_LINE_SP * s
        nextView.textSize = BASE_NEXT_SP * s
        val maxW = dp((BASE_MAX_WIDTH_DP * s.coerceAtLeast(1f)).toInt())
        lineView.maxWidth = maxW
        nextView.maxWidth = maxW
    }

    internal val lineTextSizePx: Float get() = lineView.textSize
    internal val nextTextSizePx: Float get() = nextView.textSize

    /** Close shows for a few seconds: the long press's answer. */
    internal fun showClose() {
        closeView.isVisible = true
        removeCallbacks(hideClose)
        postDelayed(hideClose, CLOSE_SHOWN_MS)
    }

    internal val closeShown: Boolean get() = closeView.isVisible

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        gestures.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; lastX = e.rawX; lastY = e.rawY; dragging = false }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && hypot(e.rawX - downX, e.rawY - downY) > slop) dragging = true
                if (dragging) {
                    val dx = (e.rawX - lastX).toInt()
                    val dy = (e.rawY - lastY).toInt()
                    if (dx != 0 || dy != 0) { onMoved(dx, dy); lastX += dx; lastY += dy }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) { dragging = false; onMovedEnd() }
        }
        return true
    }

    /**
     * Whether the window has attached this view at least once: right after `addView` it hasn't yet (Android attaches on the
     * first frame), so only "attached before, not any more" means the window is gone.
     */
    internal var attachedBefore = false

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attachedBefore = true
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(hideClose)
        super.onDetachedFromWindow()
    }

    internal companion object {
        const val CLOSE_SHOWN_MS = 4_000L
        const val BASE_LINE_SP = 15f
        const val BASE_NEXT_SP = 13f
        const val BASE_MAX_WIDTH_DP = 260
    }
}
