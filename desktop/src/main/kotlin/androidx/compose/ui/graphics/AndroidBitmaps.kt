package androidx.compose.ui.graphics

// Desktop stand-ins for Compose's Android-only bridges between its pictures and Android's Bitmap (the desktop's
// android.graphics.Bitmap), for the shared backgrounds and frost.

/** The picture's pixels as a Bitmap; writing them changes the picture, as on Android. */
fun ImageBitmap.asAndroidBitmap(): android.graphics.Bitmap = android.graphics.Bitmap.over(asSkiaBitmap())

/** The Bitmap as a Compose picture. */
fun android.graphics.Bitmap.asImageBitmap(): ImageBitmap = toImageBitmap()

/** A Skia bitmap as a Compose picture (for the desktop's Bitmap). */
internal fun asComposeImageBitmap(b: org.jetbrains.skia.Bitmap): ImageBitmap = b.asComposeImageBitmap()
