package com.sirr.vault

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipFile

/** Lists a ZIP file. The temporary plain copy is deleted unless it is handed over for extraction. */
@Composable
fun ZipViewer(file: File, onClose: () -> Unit, onExtract: (List<String>) -> Unit) {
    val handedOver = remember(file) { booleanArrayOf(false) }
    DisposableEffect(file) { onDispose { if (!handedOver[0]) file.delete() } }
    val entries by produceState<List<Pair<String, Long>>?>(null, file) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                ZipFile(file).use { zip ->
                    zip.entries().asSequence().filter { !it.isDirectory }.map { it.name to it.size }.toList()
                }
            }.getOrDefault(emptyList())
        }
    }
    var chosen by remember { mutableStateOf(setOf<String>()) }
    val context = androidx.compose.ui.platform.LocalContext.current
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(tr("محتويات الملف المضغوط", "ZIP contents")) },
        text = {
            val list = entries
            if (list == null) CircularProgressIndicator()
            else if (list.isEmpty()) Text(tr("فارغ أو لا يمكن قراءته", "Empty or unreadable"))
            else Column {
                TextButton(onClick = { chosen = list.map { it.first }.toSet() }) { Text(tr("تحديد الكل", "Select all")) }
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(list) { (name, size) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(name in chosen, { chosen = if (it) chosen + name else chosen - name })
                            Text(name + if (size >= 0) "  •  " + android.text.format.Formatter.formatShortFileSize(context, size) else "")
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { handedOver[0] = true; onExtract(chosen.toList()) }, enabled = chosen.isNotEmpty()) {
                Text(tr("استخراج إلى الخزنة", "Extract to vault"))
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(tr("إغلاق", "Close")) } }
    )
}
