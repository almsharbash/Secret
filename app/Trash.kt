package com.sirr.vault

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import java.io.File

/** Recycle bin: deleted files stay encrypted until removed for good. */
@Composable
fun TrashButton(store: VaultStore, onChanged: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    var files by remember { mutableStateOf(emptyList<File>()) }
    var doomed by remember { mutableStateOf(emptyList<File>()) }
    fun reload() { files = store.trashed(); onChanged() }

    TextButton(onClick = { files = store.trashed(); open = true }) { Text("🗑 سلة المحذوفات") }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("سلة المحذوفات (${files.size})") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (files.isEmpty()) Text("السلة فارغة")
                files.forEach { file ->
                    Text(store.displayName(file))
                    Row {
                        TextButton(onClick = { store.restore(file); reload() }) { Text("استعادة") }
                        TextButton(onClick = { doomed = listOf(file) }) { Text("حذف نهائي") }
                    }
                }
                if (files.isNotEmpty()) Row {
                    TextButton(onClick = { files.forEach { store.restore(it) }; reload() }) { Text("استعادة الكل") }
                    TextButton(onClick = { doomed = files }) { Text("إفراغ السلة") }
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text("إغلاق") } }
    )
    if (doomed.isNotEmpty()) AlertDialog(
        onDismissRequest = { doomed = emptyList() },
        title = { Text("حذف ${doomed.size} ملف نهائياً؟ لا يمكن التراجع.") },
        confirmButton = {
            TextButton(onClick = { doomed.forEach { store.purge(it) }; doomed = emptyList(); reload() }) { Text("حذف") }
        },
        dismissButton = { TextButton(onClick = { doomed = emptyList() }) { Text("إلغاء") } }
    )
}
