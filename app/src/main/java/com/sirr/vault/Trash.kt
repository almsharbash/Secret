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

    TextButton(onClick = { files = store.trashed(); open = true }) { Text(tr("🗑 سلة المحذوفات", "🗑 Recycle bin")) }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(tr("سلة المحذوفات (${files.size})", "Recycle bin (${files.size})")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (files.isEmpty()) Text(tr("السلة فارغة", "The bin is empty"))
                files.forEach { file ->
                    Text(store.displayName(file))
                    Row {
                        TextButton(onClick = { store.restore(file); reload() }) { Text(tr("استعادة", "Restore")) }
                        TextButton(onClick = { doomed = listOf(file) }) { Text(tr("حذف نهائي", "Delete forever")) }
                    }
                }
                if (files.isNotEmpty()) Row {
                    TextButton(onClick = { files.forEach { store.restore(it) }; reload() }) { Text(tr("استعادة الكل", "Restore all")) }
                    TextButton(onClick = { doomed = files }) { Text(tr("إفراغ السلة", "Empty bin")) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text(tr("إغلاق", "Close")) } }
    )
    if (doomed.isNotEmpty()) AlertDialog(
        onDismissRequest = { doomed = emptyList() },
        title = { Text(tr("حذف ${doomed.size} ملف نهائياً؟ لا يمكن التراجع.", "Permanently delete ${doomed.size} files? This cannot be undone.")) },
        confirmButton = {
            TextButton(onClick = { doomed.forEach { store.purge(it) }; doomed = emptyList(); reload() }) { Text(tr("حذف", "Delete")) }
        },
        dismissButton = { TextButton(onClick = { doomed = emptyList() }) { Text(tr("إلغاء", "Cancel")) } }
    )
}
