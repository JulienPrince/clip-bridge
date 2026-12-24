package dev.clipbridge.testpad

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import kotlin.random.Random

/** Fabrique des images de bruit et les propose comme le ferait une galerie. */
class PadImages : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = when (uri.lastPathSegment) { "png" -> "image/png"; "jpg" -> "image/jpeg"; else -> "image/webp" }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(file(context!!, uri.lastPathSegment!!), ParcelFileDescriptor.MODE_READ_ONLY)
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<out String>?) = 0

    companion object {
        const val AUTHORITY = "dev.clipbridge.testpad.images"
        fun uri(format: String): Uri = Uri.parse("content://$AUTHORITY/$format")
        private fun file(context: Context, format: String) = File(context.cacheDir, "essai." + if (format in setOf("png", "jpg", "webp")) format else "png")

        fun create(context: Context, format: String, side: Int): ByteArray {
            val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            val pixels = IntArray(side * side) { Random.nextInt() or (0xff shl 24) }
            bitmap.setPixels(pixels, 0, side, 0, 0, side, side)
            val kind = when (format) { "jpg" -> Bitmap.CompressFormat.JPEG; "webp" -> Bitmap.CompressFormat.WEBP_LOSSY; else -> Bitmap.CompressFormat.PNG }
            val target = file(context, format)
            target.outputStream().use { bitmap.compress(kind, 90, it) }
            return target.readBytes()
        }
    }
}
