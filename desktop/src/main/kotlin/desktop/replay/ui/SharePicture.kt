package desktop.replay.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import org.jetbrains.skia.EncodedImageFormat
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Image
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.io.ByteArrayInputStream
import java.io.File
import javax.imageio.ImageIO

/**
 * Replay's share cards on a computer (the phone hands its picture to Android's share sheet): a card drawn off screen
 * into a PNG ([render]), then saved where the listener picks ([saveAs], Windows' own save dialog) or put on the
 * clipboard ([copy]) to paste anywhere.
 */
object SharePicture {
    /** A share card's size: the phone's 1080 wide, upright (4:5), drawn at [scale] pixels to a dp. */
    const val WIDTH_DP = 540
    const val HEIGHT_DP = 675
    const val SCALE = 2f

    /** [content] drawn [widthDp] × [heightDp] at [scale], as PNG bytes. */
    fun render(widthDp: Int = WIDTH_DP, heightDp: Int = HEIGHT_DP, scale: Float = SCALE, content: @Composable () -> Unit): ByteArray {
        val scene = ImageComposeScene((widthDp * scale).toInt(), (heightDp * scale).toInt(), Density(scale), content = content)
        try {
            val image = scene.render()
            return requireNotNull(image.encodeToData(EncodedImageFormat.PNG)) { "the card couldn't be made a picture" }.bytes
        } finally {
            scene.close()
        }
    }

    /** A file name for [title]: "Prism Replay 2026.png", without characters Windows won't take. */
    fun fileName(title: String): String = title.replace(Regex("""[\\/:*?"<>|]"""), " ").replace(Regex("\\s+"), " ").trim().ifEmpty { "Prism" } + ".png"

    /** Asks where to save [png] (Windows' save dialog, starting in Pictures) and writes it; null when cancelled. */
    fun saveAs(png: ByteArray, title: String, owner: Frame? = null): File? {
        val dialog = FileDialog(owner, title, FileDialog.SAVE)
        dialog.file = fileName(title)
        File(System.getProperty("user.home"), "Pictures").takeIf { it.isDirectory }?.let { dialog.directory = it.path }
        dialog.isVisible = true
        val name = dialog.file ?: return null
        val file = File(dialog.directory, if (name.endsWith(".png", ignoreCase = true)) name else "$name.png")
        file.writeBytes(png)
        return file
    }

    /** Puts [png] on the clipboard as a picture. */
    fun copy(png: ByteArray) {
        val image = ImageIO.read(ByteArrayInputStream(png)) ?: error("not a picture")
        Toolkit.getDefaultToolkit().systemClipboard.setContents(ImageTransfer(image), null)
    }

    private class ImageTransfer(private val image: Image) : Transferable {
        override fun getTransferDataFlavors() = arrayOf(DataFlavor.imageFlavor)
        override fun isDataFlavorSupported(flavor: DataFlavor) = flavor == DataFlavor.imageFlavor
        override fun getTransferData(flavor: DataFlavor): Any = if (flavor == DataFlavor.imageFlavor) image else throw UnsupportedFlavorException(flavor)
    }
}
