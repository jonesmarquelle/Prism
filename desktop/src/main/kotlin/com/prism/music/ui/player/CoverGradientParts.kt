package com.prism.music.ui.player

import androidx.compose.ui.graphics.skiaPaint

/**
 * Desktop stand-in for Android's `Canvas.drawRect(left, top, right, bottom, paint)` as the shared CoverGradient.kt calls
 * it on `nativeCanvas` (Skia's canvas on the desktop): [paint]'s shader filled over the rectangle, dithered as on the
 * phone so a long, dark gradient shows no bands. Visible to the shared file without an import (same package).
 */
internal fun org.jetbrains.skia.Canvas.drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: android.graphics.Paint) {
    val p = androidx.compose.ui.graphics.Paint().apply { shader = paint.shader }.skiaPaint
    p.isDither = (paint.flags and android.graphics.Paint.DITHER_FLAG) != 0
    drawRect(org.jetbrains.skia.Rect.makeLTRB(left, top, right, bottom), p)
}
