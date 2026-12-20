package dev.mote.protocol

import java.awt.Image
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/** Clipboard content to and from the AWT clipboard, which holds images decoded. */
public object AwtClip {
    /** What [clipboard] holds as content that may be sent, or null. Text wins over an image. */
    public fun read(clipboard: Clipboard): ClipContent? = try {
        when {
            clipboard.isDataFlavorAvailable(DataFlavor.stringFlavor) ->
                (clipboard.getData(DataFlavor.stringFlavor) as? String)?.let(ClipContent::text)
            clipboard.isDataFlavorAvailable(DataFlavor.imageFlavor) -> (clipboard.getData(DataFlavor.imageFlavor) as? Image)?.let(::png)
            else -> null
        }?.takeIf { it.isValid }
    } catch (_: Exception) {
        null
    }

    /** A cheap mark of what [clipboard] holds, to notice a change without encoding an image. */
    public fun mark(clipboard: Clipboard): Any? = try {
        when {
            clipboard.isDataFlavorAvailable(DataFlavor.stringFlavor) -> clipboard.getData(DataFlavor.stringFlavor) as? String
            clipboard.isDataFlavorAvailable(DataFlavor.imageFlavor) ->
                (clipboard.getData(DataFlavor.imageFlavor) as? Image)?.let(::buffered)?.let { image ->
                    val row = IntArray(image.width)
                    var hash = image.width * 31 + image.height
                    for (y in 0 until image.height step maxOf(1, image.height / 64)) {
                        image.getRGB(0, y, image.width, 1, row, 0, image.width)
                        hash = hash * 31 + row.contentHashCode()
                    }
                    hash
                }
            else -> null
        }
    } catch (_: Exception) {
        null
    }

    /** [content] as something the AWT clipboard takes, or null when it is empty or an image that cannot be placed. */
    public fun transferable(content: ClipContent): Transferable? {
        if (content.data.isEmpty()) return null
        content.text?.let { return StringSelection(it) }
        val image = decode(content.data) ?: return null
        return object : Transferable {
            override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(DataFlavor.imageFlavor)

            override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavor == DataFlavor.imageFlavor

            override fun getTransferData(flavor: DataFlavor): Any =
                if (flavor == DataFlavor.imageFlavor) image else throw UnsupportedFlavorException(flavor)
        }
    }

    private fun buffered(image: Image): BufferedImage? {
        if (image is BufferedImage) return image
        val width = image.getWidth(null)
        val height = image.getHeight(null)
        if (width <= 0 || height <= 0 || width.toLong() * height > MAX_CLIP_PIXELS) return null
        val copy = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val graphics = copy.createGraphics()
        graphics.drawImage(image, 0, 0, null)
        graphics.dispose()
        return copy
    }

    private fun png(image: Image): ClipContent? {
        val source = buffered(image) ?: return null
        if (source.width.toLong() * source.height > MAX_CLIP_PIXELS) return null
        val out = ByteArrayOutputStream()
        if (!ImageIO.write(source, "png", out)) return null
        return ClipContent(ClipKind.PNG, out.toByteArray())
    }

    /** The first frame of an image file, or null when it is too large in pixels or unreadable. */
    private fun decode(file: ByteArray): BufferedImage? = try {
        ImageIO.createImageInputStream(ByteArrayInputStream(file)).use { input ->
            val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return null
            try {
                reader.input = input
                if (reader.getWidth(0).toLong() * reader.getHeight(0) > MAX_CLIP_PIXELS) null else reader.read(0)
            } finally {
                reader.dispose()
            }
        }
    } catch (_: Exception) {
        null
    }
}
