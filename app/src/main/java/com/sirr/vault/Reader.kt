package com.sirr.vault

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** In-app reader for PDF and text. The temporary plain copy is deleted on close. */
@Composable
fun Reader(file: File, onTouch: () -> Unit, onEdit: () -> Unit, onClose: () -> Unit) {
    DisposableEffect(file) { onDispose { file.delete() } }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(8.dp)) {
                Row {
                    TextButton(onClick = onClose) { Text(tr("إغلاق", "Close")) }
                    if (!file.name.endsWith(".pdf", true) && file.length() <= 200_000)
                        TextButton(onClick = onEdit) { Text(tr("تعديل", "Edit")) }
                }
                if (file.name.endsWith(".pdf", true)) PdfPages(file, onTouch) else TextPages(file, onTouch)
            }
        }
    }
}

@Composable
private fun ColumnScope.PdfPages(file: File, onTouch: () -> Unit) {
    val renderer = remember(file) {
        runCatching { PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)) }.getOrNull()
    }
    if (renderer == null) {
        Text(tr("تعذر فتح ملف PDF (قد يكون تالفاً أو محمياً بكلمة مرور)", "Could not open the PDF (damaged or password protected)"))
        return
    }
    val closed = remember(renderer) { booleanArrayOf(false) }
    DisposableEffect(renderer) {
        onDispose { synchronized(renderer) { closed[0] = true; renderer.close() } }
    }
    val count = remember(renderer) { renderer.pageCount }
    var page by remember { mutableIntStateOf(0) }
    var zoom by remember(page) { mutableFloatStateOf(1f) }
    var move by remember(page) { mutableStateOf(Offset.Zero) }
    val bitmap by produceState<Bitmap?>(null, page) {
        value = null
        value = withContext(Dispatchers.IO) {
            synchronized(renderer) {
                if (closed[0]) null else runCatching {
                    renderer.openPage(page).use {
                        val width = 1600
                        val height = (width.toLong() * it.height / it.width).toInt().coerceIn(1, 4000)
                        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        result.eraseColor(android.graphics.Color.WHITE)
                        it.render(result, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        result
                    }
                }.getOrNull()
            }
        }
    }
    val gestures = rememberTransformableState { scale, pan, _ ->
        zoom = (zoom * scale).coerceIn(1f, 5f)
        move = if (zoom == 1f) Offset.Zero else move + pan
        onTouch()
    }
    Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().transformable(gestures), Alignment.Center) {
        val shown = bitmap
        if (shown == null) CircularProgressIndicator()
        else Image(shown.asImageBitmap(), null, Modifier.fillMaxSize().graphicsLayer(
            scaleX = zoom, scaleY = zoom, translationX = move.x, translationY = move.y))
    }
    Row(Modifier.fillMaxWidth().padding(bottom = 56.dp), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
        TextButton(onClick = { page--; onTouch() }, enabled = page > 0) { Text(tr("السابق", "Previous")) }
        Text("${page + 1} / $count")
        TextButton(onClick = { page++; onTouch() }, enabled = page < count - 1) { Text(tr("التالي", "Next")) }
    }
}

@Composable
private fun ColumnScope.TextPages(file: File, onTouch: () -> Unit) {
    val lines by produceState(emptyList<String>(), file) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val buffer = CharArray(500_000)
                var length = 0
                file.reader().use {
                    while (length < buffer.size) {
                        val read = it.read(buffer, length, buffer.size - length)
                        if (read < 0) break
                        length += read
                    }
                }
                String(buffer, 0, length).lines().flatMap { if (it.isEmpty()) listOf("") else it.chunked(2000) }
            }.getOrDefault(listOf(tr("تعذرت قراءة الملف", "Could not read the file")))
        }
    }
    var search by remember { mutableStateOf("") }
    OutlinedTextField(search, { search = it; onTouch() }, placeholder = { Text(tr("بحث في النص", "Search in text")) },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    val shown = if (search.isEmpty()) lines else lines.filter { it.contains(search, true) }
    val state = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(state.firstVisibleItemIndex) { onTouch() }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = state) { items(shown) { Text(it) } }
}
