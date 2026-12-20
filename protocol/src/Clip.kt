package dev.mote.protocol

public object ClipKind {
    public const val TEXT: Int = 0
    public const val PNG: Int = 1
    public const val JPEG: Int = 2
    public const val GIF: Int = 3
}

private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
private val JPEG_SIGNATURE = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
private val GIF_SIGNATURES = listOf("GIF87a".encodeToByteArray(), "GIF89a".encodeToByteArray())

/** One piece of clipboard content as PROTOCOL.md carries it: [data] is UTF-8 for text, a whole file for an image. */
public class ClipContent(public val kind: Int, public val data: ByteArray) {
    /** The text, or null for an image. */
    public val text: String? get() = if (kind == ClipKind.TEXT) data.decodeToString() else null

    public val isImage: Boolean get() = kind in ClipKind.PNG..ClipKind.GIF

    /** Whether this may be sent and accepted: a known kind within its size limit, well-formed text or an image with its signature. */
    public val isValid: Boolean
        get() = when (kind) {
            ClipKind.TEXT -> data.size <= MAX_CLIP_TEXT_BYTES && wellFormed()
            ClipKind.PNG, ClipKind.JPEG, ClipKind.GIF -> data.size <= MAX_CLIP_IMAGE_BYTES && signed()
            else -> false
        }

    private fun signed(): Boolean = when (kind) {
        ClipKind.PNG -> startsWith(PNG_SIGNATURE)
        ClipKind.JPEG -> startsWith(JPEG_SIGNATURE)
        ClipKind.GIF -> GIF_SIGNATURES.any(::startsWith)
        else -> false
    }

    private fun startsWith(signature: ByteArray): Boolean =
        data.size >= signature.size && signature.indices.all { data[it] == signature[it] }

    private fun wellFormed(): Boolean =
        try {
            val _ = data.decodeToString(throwOnInvalidSequence = true)
            true
        } catch (_: CharacterCodingException) {
            false
        }

    override fun equals(other: Any?): Boolean = other is ClipContent && kind == other.kind && data.contentEquals(other.data)

    override fun hashCode(): Int = kind * 31 + data.contentHashCode()

    override fun toString(): String = "ClipContent(kind=$kind, ${data.size} bytes)"

    public companion object {
        public fun text(text: String): ClipContent = ClipContent(ClipKind.TEXT, text.encodeToByteArray())

        /** An image file as content, by its signature, or null when [file] is not a PNG, JPEG or GIF. Check [isValid] for its size. */
        public fun image(file: ByteArray): ClipContent? =
            (ClipKind.PNG..ClipKind.GIF).map { ClipContent(it, file) }.firstOrNull { it.signed() }
    }
}
