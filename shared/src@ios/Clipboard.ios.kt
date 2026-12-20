@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package dev.mote.client

import dev.mote.protocol.ClipContent
import dev.mote.protocol.ClipKind
import dev.mote.protocol.MAX_CLIP_IMAGE_BYTES
import dev.mote.protocol.MAX_CLIP_PIXELS
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.create
import platform.UIKit.UIImage
import platform.UIKit.UIImagePNGRepresentation
import platform.UIKit.UIPasteboard
import platform.posix.memcpy

private const val PNG = "public.png"
private const val JPEG = "public.jpeg"
private const val GIF = "com.compuserve.gif"

private fun NSData.bytes(): ByteArray {
    val size = length.toInt()
    val out = ByteArray(size)
    if (size > 0) out.usePinned { memcpy(it.addressOf(0), bytes, length) }
    return out
}

private fun ByteArray.data(): NSData = usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }

private fun pixels(image: UIImage): Long =
    image.size.useContents { (width * image.scale).toLong() * (height * image.scale).toLong() }

/** The general pasteboard. */
object IosClipboard : LocalClipboard {
    private val board get() = UIPasteboard.generalPasteboard

    override fun read(): ClipContent? {
        board.string?.let { return ClipContent.text(it) }
        for (type in listOf(GIF, JPEG)) {
            val file = board.dataForPasteboardType(type) ?: continue
            if (file.length.toInt() > MAX_CLIP_IMAGE_BYTES) return null
            val image = UIImage.imageWithData(file) ?: continue
            return if (pixels(image) in 1..MAX_CLIP_PIXELS) ClipContent.image(file.bytes()) else null
        }
        val image = board.image ?: return null
        if (pixels(image) !in 1..MAX_CLIP_PIXELS) return null
        return UIImagePNGRepresentation(image)?.let { ClipContent(ClipKind.PNG, it.bytes()) }
    }

    override fun write(label: String, content: ClipContent) {
        val text = content.text
        if (text != null) {
            board.string = text
            return
        }
        val file = content.data.data()
        val image = UIImage.imageWithData(file) ?: return
        if (pixels(image) !in 1..MAX_CLIP_PIXELS) return
        val type = when (content.kind) {
            ClipKind.JPEG -> JPEG
            ClipKind.GIF -> GIF
            else -> PNG
        }
        board.setData(file, forPasteboardType = type)
    }
}
