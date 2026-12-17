package kz.jarvis.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.ByteArrayOutputStream

/** Bounds decode memory use and returns a JPEG small enough for one Gemini inline image. */
object SchoolImageCompressor {
    const val MAX_BYTES = 6 * 1024 * 1024
    private const val MAX_SIDE = 1600

    fun fromUri(context: Context, uri: Uri): ByteArray {
        val source = context.contentResolver.openInputStream(uri) ?: error("Фото недоступно")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        source.use { BitmapFactory.decodeStream(it, null, bounds) }
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Неверное изображение" }
        var sample = 1
        while (bounds.outWidth / sample > MAX_SIDE * 2 || bounds.outHeight / sample > MAX_SIDE * 2) sample *= 2
        val bitmap = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: error("Не удалось декодировать фото")
        val scaled = if (bitmap.width > MAX_SIDE || bitmap.height > MAX_SIDE) {
            val factor = minOf(MAX_SIDE.toFloat() / bitmap.width, MAX_SIDE.toFloat() / bitmap.height)
            Bitmap.createScaledBitmap(bitmap, (bitmap.width * factor).toInt(), (bitmap.height * factor).toInt(), true)
                .also { if (it !== bitmap) bitmap.recycle() }
        } else bitmap
        try {
            var quality = 84
            var bytes: ByteArray
            do {
                val out = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
                bytes = out.toByteArray()
                quality -= 10
            } while (bytes.size > MAX_BYTES && quality >= 44)
            require(bytes.size <= MAX_BYTES) { "Фото не удалось уменьшить до 6 МБ" }
            return bytes
        } finally {
            scaled.recycle()
        }
    }
}
