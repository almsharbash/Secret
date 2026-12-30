package com.sirr.vault

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// One decryption at a time: each file needs its own key derivation.
private val decodeLock = Mutex()

@Composable
fun ImageGrid(
    files: List<File>,
    store: VaultStore,
    password: CharArray,
    cache: MutableMap<String, Bitmap>,
    onOpen: (File) -> Unit,
    onDelete: (File) -> Unit,
    modifier: Modifier
) {
    val context = LocalContext.current
    LazyVerticalGrid(GridCells.Fixed(3), modifier) {
        items(files, key = { it.name }) { file ->
            val bitmap by produceState(cache[file.name], file.name) {
                if (value == null) value = decodeLock.withLock {
                    withContext(Dispatchers.IO) { thumbnail(context, store, file, password.copyOf()) }
                }?.also { cache[file.name] = it }
            }
            Column(Modifier.padding(2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier.fillMaxWidth().aspectRatio(1f).clickable { onOpen(file) },
                    contentAlignment = Alignment.Center
                ) {
                    val b = bitmap
                    if (b != null) {
                        Image(b.asImageBitmap(), store.displayName(file), Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    } else {
                        Icon(Icons.Default.Image, store.displayName(file))
                    }
                }
                IconButton(onClick = { onDelete(file) }) { Icon(Icons.Default.Delete, "حذف") }
            }
        }
    }
}

/** Decrypts to a private temporary file, decodes a small copy, then deletes the plaintext. */
private fun thumbnail(context: Context, store: VaultStore, file: File, password: CharArray): Bitmap? {
    val temp = File(File(context.cacheDir, "thumbs").apply { mkdirs() }, "${System.nanoTime()}.img")
    return try {
        store.exportToFile(file, temp, password)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(temp.path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 512) sample *= 2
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
