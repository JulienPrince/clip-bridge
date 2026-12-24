package dev.clipbridge.app

import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

enum class ImageFormat(val code: Byte, val mime: String, val extension: String) {
    PNG(1, "image/png", "png"), JPEG(2, "image/jpeg", "jpg");

    companion object {
        fun of(code: Byte) = entries.firstOrNull { it.code == code }

        /** D'après les premiers octets, jamais d'après le type annoncé. */
        fun sniff(data: ByteArray) = when {
            data.size > 8 && data.copyOf(4).contentEquals(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47)) -> PNG
            data.size > 3 && data.copyOf(3).contentEquals(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())) -> JPEG
            else -> null
        }
    }
}

object Images {
    class TooLarge : IOException()
    private const val MAX_PIXELS = 100_000_000L
    private const val MAX_SOURCE = 4 * Wire.MAX_IMAGE

    /** Lit une image copiée ou partagée. Les formats autres que PNG et JPEG sont convertis. À appeler hors du fil principal. */
    fun load(context: Context, uri: Uri): Pair<ByteArray, ImageFormat> {
        // Jamais un fichier de clip-bridge lui-même ni un chemin direct.
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority == authority(context)) throw IOException("adresse refusée")
        val data = context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > MAX_SOURCE) throw TooLarge()
            }
            out.toByteArray()
        } ?: throw IOException("image illisible")
        val format = ImageFormat.sniff(data)
        val (bytes, kind) = if (format != null) data to format else convert(data)
        if (bytes.size > Wire.MAX_IMAGE) throw TooLarge()
        return bytes to kind
    }

    private fun convert(data: ByteArray): Pair<ByteArray, ImageFormat> {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(data))) { decoder, info, _ ->
            if (info.size.width.toLong() * info.size.height > MAX_PIXELS) throw TooLarge()
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val format = if (bitmap.hasAlpha()) ImageFormat.PNG else ImageFormat.JPEG
        val out = ByteArrayOutputStream()
        bitmap.compress(if (format == ImageFormat.PNG) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 95, out)
        bitmap.recycle()
        return out.toByteArray() to format
    }

    /** Enregistre l'image reçue dans le dossier privé de l'appli et prépare le presse-papiers. Null si elle est invalide. */
    fun receive(context: Context, image: Message.Image): ClipData? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(image.data, 0, image.data.size, bounds)
        if (ImageFormat.sniff(image.data) != image.format || bounds.outMimeType != image.format.mime) return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth.toLong() * bounds.outHeight > MAX_PIXELS) return null
        val folder = File(context.filesDir, "images").apply { mkdirs() }
        // Un nom différent à chaque fois : les applis gardent l'ancienne image en mémoire si l'adresse ne change pas.
        val file = File(folder, "clip-bridge-${System.currentTimeMillis()}.${image.format.extension}")
        file.writeBytes(image.data)
        val uri = FileProvider.getUriForFile(context, authority(context), file)
        return ClipData.newUri(context.contentResolver, ClipReader.LABEL, uri)
    }

    /** Efface les images reçues, sauf celle qui est dans le presse-papiers. */
    fun clean(context: Context, keep: Uri?) {
        File(context.filesDir, "images").listFiles()?.filter { it.name != keep?.lastPathSegment }?.forEach { it.delete() }
    }

    private fun authority(context: Context) = context.packageName + ".images"
}
