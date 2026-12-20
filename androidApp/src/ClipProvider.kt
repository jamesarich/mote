package dev.mote.client

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import dev.mote.protocol.ClipContent
import dev.mote.protocol.ClipKind
import dev.mote.protocol.MAX_CLIP_IMAGE_BYTES
import dev.mote.protocol.MAX_CLIP_PIXELS
import java.io.ByteArrayOutputStream
import java.io.File

private const val AUTHORITY = "dev.mote.client.clip"

/** Serves the image a host put on the clipboard to whichever app pastes it. Android's clipboard holds images by reference. */
class ClipProvider : ContentProvider() {
    private fun file(uri: Uri): File? =
        uri.lastPathSegment?.let { File(folder(context ?: return null), it) }?.takeIf { it.isFile }

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String? = when (uri.lastPathSegment?.substringAfterLast('.')) {
        "png" -> "image/png"
        "jpg" -> "image/jpeg"
        "gif" -> "image/gif"
        else -> null
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? =
        file(uri)?.let { ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val file = file(uri) ?: return null
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns).apply {
            addRow(columns.map { if (it == OpenableColumns.DISPLAY_NAME) file.name else if (it == OpenableColumns.SIZE) file.length() else null })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        private fun folder(context: Context) = File(context.cacheDir, "clip")

        /** Keeps [image] as the one clipboard file and returns the address a pasting app reads it from. */
        fun keep(context: Context, image: ClipContent): Uri {
            val folder = folder(context)
            folder.mkdirs()
            folder.listFiles()?.forEach { it.delete() }
            val extension = when (image.kind) {
                ClipKind.JPEG -> "jpg"
                ClipKind.GIF -> "gif"
                else -> "png"
            }
            val name = "${System.currentTimeMillis()}.$extension"
            File(folder, name).writeBytes(image.data)
            return Uri.Builder().scheme("content").authority(AUTHORITY).appendPath(name).build()
        }
    }
}

private fun pixels(file: ByteArray): Long {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(file, 0, file.size, bounds)
    return if (bounds.outWidth <= 0 || bounds.outHeight <= 0) 0 else bounds.outWidth.toLong() * bounds.outHeight
}

/** This device's clipboard as content: its text, else its image, read from the app that holds it. */
class AndroidClipboard(private val context: Context) : LocalClipboard {
    private val clips = context.getSystemService(ClipboardManager::class.java)

    override fun read(): ClipContent? = try {
        val item = clips.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
        item?.text?.let { ClipContent.text(it.toString()) } ?: item?.uri?.let(::image)
    } catch (_: Exception) {
        null
    }

    private fun image(uri: Uri): ClipContent? {
        if (context.contentResolver.getType(uri)?.startsWith("image/") != true) return null
        val file = context.contentResolver.openInputStream(uri)?.use { it.readNBytes(MAX_CLIP_IMAGE_BYTES + 1) } ?: return null
        if (file.size > MAX_CLIP_IMAGE_BYTES || pixels(file) !in 1..MAX_CLIP_PIXELS) return null
        ClipContent.image(file)?.let { return it }
        val bitmap = BitmapFactory.decodeByteArray(file, 0, file.size) ?: return null
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        return ClipContent(ClipKind.PNG, out.toByteArray())
    }

    override fun write(label: String, content: ClipContent) {
        val text = content.text
        val clip = when {
            text != null -> ClipData.newPlainText(label, text)
            pixels(content.data) in 1..MAX_CLIP_PIXELS -> ClipData.newUri(context.contentResolver, label, ClipProvider.keep(context, content))
            else -> return
        }
        clips.setPrimaryClip(clip)
    }
}
