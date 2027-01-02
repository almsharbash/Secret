package com.sirr.vault

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** Full-screen editor for a text note. Nothing is written until "save". */
@Composable
fun NoteEditor(startTitle: String, startText: String, onCancel: () -> Unit, onSave: (String, String) -> Unit) {
    var title by remember { mutableStateOf(startTitle) }
    var text by remember { mutableStateOf(startText) }
    Dialog(onDismissRequest = {}, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().imePadding().padding(12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = onCancel) { Text(tr("إلغاء", "Cancel")) }
                    Button(enabled = title.isNotBlank(), onClick = { onSave(title.trim(), text) }) {
                        Text(tr("حفظ", "Save"))
                    }
                }
                OutlinedTextField(title, { title = it }, label = { Text(tr("العنوان", "Title")) },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(text, { text = it }, label = { Text(tr("النص", "Text")) },
                    modifier = Modifier.fillMaxWidth().weight(1f).padding(bottom = 48.dp))
            }
        }
    }
}
