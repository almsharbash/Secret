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
        store.exportToFile(file, temp, password)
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
