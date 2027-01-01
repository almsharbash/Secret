package com.sirr.vault

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.File
import kotlinx.coroutines.sync.Mutex

// One decryption at a time: each file needs its own key derivation.
internal val decodeLock = Mutex()

/** Decrypts to a private temporary file, decodes a small copy, then deletes the plaintext. */
internal fun thumbnail(context: Context, store: VaultStore, file: File, password: CharArray, size: Int): Bitmap? {
    val temp = File(File(context.cacheDir, "thumbs").apply { mkdirs() }, "${System.nanoTime()}.img")
    return try {
        val video = store.displayName(file).substringAfterLast('.', "").lowercase() in setOf("mp4", "mkv", "mov", "3gp", "webm")
        // A large video would take too long to decrypt just for its preview.
        if (video && file.length() > 60_000_000L) return null
        store.exportToFile(file, temp, password)
        if (video) {
            val retriever = android.media.MediaMetadataRetriever()
            return try {
                retriever.setDataSource(temp.path)
                retriever.frameAtTime?.let { frame ->
                    val scale = size.toFloat() / maxOf(frame.width, frame.height, size)
                    Bitmap.createScaledBitmap(frame, (frame.width * scale).toInt().coerceAtLeast(1),
                        (frame.height * scale).toInt().coerceAtLeast(1), true)
                }
            } finally {
                retriever.release()
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(temp.path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > size) sample *= 2
        val bitmap = BitmapFactory.decodeFile(temp.path, BitmapFactory.Options().apply { inSampleSize = sample })
        val degrees = when (ExifInterface(temp.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
            3 -> 180f
            6 -> 90f
            8 -> 270f
            else -> 0f
        }
        if (bitmap == null || degrees == 0f) bitmap
        else Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(degrees) }, true)
    } catch (_: Exception) {
        null
    } finally {
        temp.delete()
    }
}
