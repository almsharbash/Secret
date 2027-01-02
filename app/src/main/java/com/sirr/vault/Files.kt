package com.sirr.vault

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.provider.DocumentsContract
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private val pictures = setOf("jpg", "jpeg", "png", "gif", "webp", "heic")
private val media = setOf("mp4", "mkv", "mov", "3gp", "webm", "mp3", "m4a", "wav", "ogg", "opus", "aac")
private fun extension(name: String) = name.substringAfterLast('.', "").lowercase()
private fun mime(name: String) =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension(name)) ?: "application/octet-stream"

/** Folder of each file, kept beside the vault so backups include it. */
private fun folderFile(context: Context) = File(context.filesDir, "private_vault/folders.txt")
private fun readFolders(context: Context): Map<String, String> =
    folderFile(context).takeIf { it.exists() }?.readLines().orEmpty()
        .mapNotNull { line -> line.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()

private fun decrypt(context: Context, store: VaultStore, file: File, key: CharArray): File {
    val dir = File(context.cacheDir, "exports").apply { mkdirs() }
    val out = File(dir, "${UUID.randomUUID()}_${store.displayName(file)}")
    store.exportToFile(file, out, key.copyOf())
    return out
}

@Composable
private fun picture(store: VaultStore, file: File, key: CharArray, size: Int, cache: MutableMap<String, Bitmap>?): Bitmap? {
    val context = LocalContext.current
    val bitmap by produceState(cache?.get(file.name), file.name) {
        value = cache?.get(file.name) ?: decodeLock.withLock {
            withContext(Dispatchers.IO) { thumbnail(context, store, file, key.copyOf(), size) }
        }?.also { cache?.put(file.name, it) }
    }
    return bitmap
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FilesView(
    files: List<File>, store: VaultStore, key: CharArray, grid: Boolean,
    thumbs: MutableMap<String, Bitmap>, onBusy: (Boolean) -> Unit, onPicker: (Boolean) -> Unit,
    onMessage: (String) -> Unit, onChanged: () -> Unit, modifier: Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf(setOf<File>()) }
    var folders by remember { mutableStateOf(readFolders(context)) }
    var folder by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<File?>(null) }
    var reading by remember { mutableStateOf<File?>(null) }
    var source by remember { mutableStateOf<File?>(null) }
    // Note being written: the file it replaces (null for a new one), its title and its text.
    var note by remember { mutableStateOf<Triple<File?, String, String>?>(null) }
    var creating by remember { mutableStateOf(false) }
    var zipped by remember { mutableStateOf<File?>(null) }
    var info by remember { mutableStateOf<File?>(null) }
    var working by remember { mutableStateOf(false) }
    var viewing by remember { mutableStateOf<File?>(null) }
    var playing by remember { mutableStateOf<File?>(null) }
    fun touched() { (context as? MainActivity)?.lastInteraction = System.currentTimeMillis() }
    val names = folders.values.distinct().sorted()
    val shown = files.filter { folder.isEmpty() || folders[it.name] == folder }

    /** Runs slow decryption off the screen thread, with a progress bar. */
    fun background(block: () -> Unit) {
        working = true
        onBusy(true)
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching(block) }
            result.onFailure { onMessage(tr("تعذرت العملية: ${it.message}", "Operation failed: ${it.message}")) }
            working = false
            onBusy(false)
        }
    }

    fun open(file: File) {
        val prefs = context.getSharedPreferences("recent", 0)
        val old = prefs.getString("opened", "").orEmpty().split('\n')
        prefs.edit().putString("opened", (listOf(file.name) + (old - file.name)).take(5).joinToString("\n")).apply()
        if (extension(store.displayName(file)) in pictures) { viewing = file; return }
        val copy = key.copyOf()
        if (extension(store.displayName(file)) in setOf("pdf", "txt", "csv", "md", "log", "json", "xml")) {
            source = file
            background { reading = decrypt(context, store, file, copy) }
            return
        }
        if (extension(store.displayName(file)) == "zip") {
            background { zipped = decrypt(context, store, file, copy) }
            return
        }
        if (extension(store.displayName(file)) in media) {
            background { playing = decrypt(context, store, file, copy) }
            return
        }
        background {
            val out = decrypt(context, store, file, copy)
            val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".provider", out)
            val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime(out.name))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(Intent.createChooser(view, tr("فتح الملف", "Open file")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        onPicker(false)
        if (tree == null) return@rememberLauncherForActivityResult
        val chosen = selected.toList()
        val copy = key.copyOf()
        background {
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            chosen.forEach { file ->
                val plain = decrypt(context, store, file, copy)
                try {
                    val name = store.displayName(file)
                    val target = DocumentsContract.createDocument(context.contentResolver, parent, mime(name), name)!!
                    context.contentResolver.openOutputStream(target)!!.use { out -> plain.inputStream().use { it.copyTo(out) } }
                } finally {
                    plain.delete()
                }
            }
            onMessage(tr("تم إخراج ${chosen.size} ملف", "Exported ${chosen.size} files"))
        }
        selected = emptySet()
    }

    fun share() {
        val chosen = selected.toList()
        val copy = key.copyOf()
        background {
            val uris = ArrayList(chosen.map {
                androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".provider",
                    decrypt(context, store, it, copy))
            })
            val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
                .setType(mime(store.displayName(chosen[0])))
            else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris).setType("*/*")
            send.clipData = android.content.ClipData.newRawUri("", uris[0]).apply {
                uris.drop(1).forEach { addItem(android.content.ClipData.Item(it)) }
            }
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(Intent.createChooser(send, tr("مشاركة", "Share")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        selected = emptySet()
    }

    fun toggleFavorite() {
        val ids = selected.map { it.name }.toSet()
        val current = readFavorites(context)
        val remove = current.containsAll(ids)
        writeFavorites(context, if (remove) current - ids else current + ids)
        onMessage(if (remove) tr("أزيل من المفضلة", "Removed from favorites") else tr("أضيف إلى المفضلة", "Added to favorites"))
        selected = emptySet()
    }

    fun saveFolders(updated: Map<String, String>) {
        folderFile(context).writeText(updated.entries.joinToString("\n") { "${it.key}\t${it.value}" })
        folders = updated
    }
    fun duplicate() {
        val chosen = selected.toList()
        background {
            val updated = folders.toMutableMap()
            var done = 0
            chosen.forEach { file ->
                store.duplicate(file)?.let { copy ->
                    done++
                    updated[file.name]?.let { updated[copy.name] = it }
                }
            }
            saveFolders(updated)
            onMessage(tr("نُسخ $done من ${chosen.size}", "Copied $done of ${chosen.size}"))
            onChanged()
        }
        selected = emptySet()
    }

    fun tap(file: File) {
        if (selected.isEmpty()) open(file) else selected = if (file in selected) selected - file else selected + file
    }

    Column(modifier) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(onClick = { creating = true }) { Text(tr("+ مجلد", "+ Folder")) }
            TextButton(onClick = { note = Triple(null, "", "") }) { Text(tr("+ ملاحظة", "+ Note")) }
            (listOf("") + names).forEach {
                FilterChip(selected = folder == it, onClick = { folder = it; selected = emptySet() },
                    label = {
                        Text(if (it.isEmpty()) tr("كل المجلدات", "All folders") else "📁 $it (${files.count { f -> folders[f.name] == it }})")
                    })
            }
        }
        if (folder.isNotEmpty()) TextButton(onClick = { editing = true }) { Text(tr("تعديل اسم المجلد أو فكّه", "Rename or remove folder")) }
        if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (selected.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton(onClick = { selected = shown.toSet() }) { Text(tr("الكل (${selected.size})", "All (${selected.size})")) }
            TextButton(onClick = { moving = true }) { Text(tr("مجلد", "Folder")) }
            TextButton(onClick = { toggleFavorite() }) { Text(tr("★ مفضلة", "★ Favorite")) }
            TextButton(onClick = { duplicate() }, enabled = !working) { Text(tr("نسخ", "Copy")) }
            TextButton(onClick = { share() }, enabled = !working) { Text(tr("مشاركة", "Share")) }
            if (selected.size == 1) TextButton(onClick = { info = selected.first() }) { Text(tr("معلومات", "Info")) }
            if (selected.size == 1) TextButton(onClick = { renaming = selected.first() }, enabled = !working) { Text(tr("تسمية", "Rename")) }
            TextButton(onClick = { onPicker(true); export.launch(null) }, enabled = !working) { Text(tr("إخراج", "Export")) }
            TextButton(onClick = { deleting = true }, enabled = !working) { Text(tr("حذف", "Delete")) }
            TextButton(onClick = { selected = emptySet() }) { Text(tr("إلغاء", "Cancel")) }
        }
        if (shown.isEmpty()) Text(tr("لا توجد ملفات", "No files"), Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onBackground)
        LazyVerticalGrid(GridCells.Fixed(if (grid) 3 else 1), Modifier.weight(1f)) {
            items(shown, key = { it.name }) { file ->
                val name = store.displayName(file)
                val press = Modifier.combinedClickable(onClick = { tap(file) }, onLongClick = { selected = selected + file })
                if (grid) {
                    Box(Modifier.padding(2.dp).aspectRatio(1f).then(press), contentAlignment = Alignment.Center) {
                        val bitmap = picture(store, file, key, 512, thumbs)
                        if (bitmap != null) Image(bitmap.asImageBitmap(), name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        else Icon(Icons.Default.Image, name)
                        if (extension(name) in media) Icon(Icons.Default.PlayCircle, tr("فيديو", "video"), Modifier.size(40.dp))
                        if (file in selected) Icon(Icons.Default.CheckCircle, tr("محدد", "selected"), Modifier.align(Alignment.TopEnd))
                    }
                } else ListItem(
                    modifier = press,
                    headlineContent = { Text(name) },
                    supportingContent = { Text(Formatter.formatShortFileSize(context, file.length())) },
                    leadingContent = { Icon(if (file in selected) Icons.Default.CheckCircle else Icons.Default.InsertDriveFile, null) }
                )
            }
        }
    }

    viewing?.let { file ->
        Dialog(onDismissRequest = { viewing = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize()) {
                val all = shown.filter { extension(store.displayName(it)) in pictures }
                val pager = rememberPagerState(initialPage = all.indexOf(file).coerceAtLeast(0)) { all.size }
                LaunchedEffect(pager.currentPage) { touched() }
                Column {
                    HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), key = { all[it].name }) { page ->
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            val bitmap = picture(store, all[page], key, 2048, null)
                            if (bitmap != null) Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize())
                            else CircularProgressIndicator()
                        }
                    }
                    Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 56.dp), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { viewing = null }) { Text(tr("إغلاق", "Close")) }
                        Text("${pager.currentPage + 1} / ${all.size}", Modifier.padding(end = 20.dp))
                    }
                }
            }
        }
    }

    playing?.let { plain ->
        Player(plain, onStart = { onBusy(true) }, onClose = { playing = null }) {
            plain.delete()
            touched()
            onBusy(false)
        }
    }

    fun move(target: String) {
        val clean = target.replace('\t', ' ').replace('\n', ' ').trim()
        val updated = folders.toMutableMap()
        selected.forEach { if (clean.isEmpty()) updated.remove(it.name) else updated[it.name] = clean }
        folderFile(context).writeText(updated.entries.joinToString("\n") { "${it.key}\t${it.value}" })
        folders = updated
        if (folder !in updated.values) folder = ""
        selected = emptySet()
        moving = false
    }
    /** Renames the open folder; an empty name removes the folder and keeps its files. */
    fun rename(to: String) {
        val clean = to.replace('\t', ' ').replace('\n', ' ').trim()
        val updated = if (clean.isEmpty()) folders.filterValues { it != folder }
        else folders.mapValues { if (it.value == folder) clean else it.value }
        folderFile(context).writeText(updated.entries.joinToString("\n") { "${it.key}\t${it.value}" })
        folders = updated
        folder = clean
        editing = false
    }
    if (editing) {
        var name by remember { mutableStateOf(folder) }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text(tr("المجلد", "Folder")) },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { rename(name) }, enabled = name.isNotBlank()) { Text(tr("حفظ الاسم", "Save name")) } },
            dismissButton = { TextButton(onClick = { rename("") }) { Text(tr("فك المجلد (تبقى الملفات)", "Remove folder (keep files)")) } }
        )
    }
    if (moving) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { moving = false },
            title = { Text(tr("نقل إلى مجلد", "Move to folder")) },
            text = {
                Column {
                    OutlinedTextField(name, { name = it }, label = { Text(tr("اسم مجلد جديد", "New folder name")) }, singleLine = true)
                    names.forEach { TextButton(onClick = { move(it) }) { Text(it) } }
                    TextButton(onClick = { move("") }) { Text(tr("إخراج من المجلد", "Take out of folder")) }
                }
            },
            confirmButton = { TextButton(onClick = { move(name) }, enabled = name.isNotBlank()) { Text(tr("نقل", "Move")) } }
        )
    }
    note?.let { (old, startTitle, startText) ->
        NoteEditor(startTitle, startText, onCancel = { note = null }) { title, text ->
            note = null
            val copy = key.copyOf()
            val ext = old?.let { extension(store.displayName(it)) } ?: "txt"
            val current = folder
            background {
                val id = store.importFile("$title.$ext", text.byteInputStream(), copy)
                val updated = folders.toMutableMap()
                (if (old == null) current.ifEmpty { null } else updated[old.name])?.let { updated[id] = it }
                saveFolders(updated)
                if (old != null) {
                    val marked = readFavorites(context)
                    if (old.name in marked) writeFavorites(context, marked - old.name + id)
                    store.trash(old) // The previous version stays recoverable.
                }
                onMessage(tr("تم حفظ الملاحظة", "Note saved"))
                onChanged()
            }
        }
    }
    zipped?.let { plain ->
        ZipViewer(plain, onClose = { zipped = null }) { names ->
            zipped = null
            val copy = key.copyOf()
            background {
                try {
                    var done = 0
                    java.util.zip.ZipFile(plain).use { zip ->
                        names.forEach { name ->
                            val entry = zip.getEntry(name)
                            if (entry != null && runCatching {
                                    zip.getInputStream(entry).use { store.importFile(name.substringAfterLast('/'), it, copy.copyOf()) }
                                }.isSuccess) done++
                        }
                    }
                    onMessage(tr("استُخرج $done من ${names.size}", "Extracted $done of ${names.size}"))
                    onChanged()
                } finally {
                    copy.fill('\u0000')
                    plain.delete()
                }
            }
        }
    }
    reading?.let { plain ->
        Reader(plain, { touched() }, onEdit = {
            source?.let { note = Triple(it, store.displayName(it).substringBeforeLast('.'), plain.readText()) }
            plain.delete()
            reading = null
        }) { plain.delete(); reading = null }
    }
    info?.let { file ->
        val name = store.displayName(file)
        val date = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(file.lastModified()))
        AlertDialog(
            onDismissRequest = { info = null },
            title = { Text(tr("معلومات الملف", "File info")) },
            text = {
                Text(tr("الاسم: $name\nالنوع: ${extension(name).uppercase()}\n", "Name: $name\nType: ${extension(name).uppercase()}\n") +
                    tr("الحجم: ${android.text.format.Formatter.formatShortFileSize(context, file.length())}\n", "Size: ${android.text.format.Formatter.formatShortFileSize(context, file.length())}\n") +
                    tr("المجلد: ${folders[file.name] ?: "بدون"}\nالتاريخ: $date", "Folder: ${folders[file.name] ?: "none"}\nDate: $date"))
            },
            confirmButton = { TextButton(onClick = { info = null }) { Text(tr("إغلاق", "Close")) } }
        )
    }
    if (creating) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { creating = false },
            title = { Text(tr("مجلد جديد", "New folder")) },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    val clean = name.replace('\t', ' ').replace('\n', ' ').trim()
                    // A placeholder entry keeps the empty folder, and travels with backups.
                    if (clean !in folders.values) saveFolders(folders + ("dir:" + UUID.randomUUID() to clean))
                    creating = false
                }) { Text(tr("إنشاء", "Create")) }
            },
            dismissButton = { TextButton(onClick = { creating = false }) { Text(tr("إلغاء", "Cancel")) } }
        )
    }
    renaming?.let { file ->
        var name by remember(file) { mutableStateOf(store.displayName(file).substringBeforeLast('.')) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text(tr("إعادة تسمية", "Rename")) },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    val renamed = store.rename(file, name)
                    if (renamed == null) onMessage(tr("تعذرت إعادة التسمية", "Could not rename")) else {
                        val updated = folders.toMutableMap()
                        updated.remove(file.name)?.let { updated[renamed.name] = it }
                        folderFile(context).writeText(updated.entries.joinToString("\n") { "${it.key}\t${it.value}" })
                        folders = updated
                        thumbs.remove(file.name)
                        val marked = readFavorites(context)
                        if (file.name in marked) writeFavorites(context, marked - file.name + renamed.name)
                        selected = emptySet()
                        onChanged()
                    }
                    renaming = null
                }) { Text(tr("حفظ", "Save")) }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text(tr("إلغاء", "Cancel")) } }
        )
    }
    if (deleting) AlertDialog(
        onDismissRequest = { deleting = false },
        title = { Text(tr("نقل ${selected.size} ملف إلى سلة المحذوفات؟", "Move ${selected.size} files to the recycle bin?")) },
        confirmButton = {
            TextButton(onClick = {
                val failed = selected.count { !store.trash(it) }
                selected.forEach { thumbs.remove(it.name) }
                onMessage(if (failed == 0) tr("تم الحذف", "Deleted") else tr("تعذر حذف $failed", "Could not delete $failed"))
                selected = emptySet()
                deleting = false
                onChanged()
            }) { Text(tr("حذف", "Delete")) }
        },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text(tr("إلغاء", "Cancel")) } }
    )
}

/** Plays a temporary decrypted copy inside the vault; the copy is removed on close or lock. */
@Composable
private fun Player(file: File, onStart: () -> Unit, onClose: () -> Unit, onGone: () -> Unit) {
    var video by remember { mutableStateOf<android.widget.VideoView?>(null) }
    var position by remember { mutableFloatStateOf(0f) }
    var length by remember { mutableFloatStateOf(1f) }
    var playing by remember { mutableStateOf(true) }
    DisposableEffect(file) {
        onStart()
        onDispose(onGone)
    }
    LaunchedEffect(video) {
        while (true) {
            video?.let { position = it.currentPosition.toFloat(); length = it.duration.coerceAtLeast(1).toFloat() }
            kotlinx.coroutines.delay(500)
        }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.navigationBarsPadding()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    androidx.compose.ui.viewinterop.AndroidView(factory = { c ->
                        android.widget.VideoView(c).apply {
                            keepScreenOn = true
                            setVideoPath(file.path)
                            setOnPreparedListener { start() }
                            setOnCompletionListener { playing = false }
                            video = this
                        }
                    })
                }
                Slider(position.coerceIn(0f, length), { position = it; video?.seekTo(it.toInt()) }, valueRange = 0f..length)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton(onClick = {
                        video?.let { if (it.isPlaying) it.pause() else it.start() }
                        playing = !playing
                    }) { Text(if (playing) tr("إيقاف مؤقت", "Pause") else tr("تشغيل", "Play")) }
                    TextButton(onClick = onClose) { Text(tr("إغلاق", "Close")) }
                }
            }
        }
    }
}
