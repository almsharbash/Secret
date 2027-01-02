package com.sirr.vault

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.io.File

private val icons = listOf(
    Icons.Default.Folder to Color(0xFFFFC233), Icons.Default.Image to Color(0xFF35C9E8),
    Icons.Default.Movie to Color(0xFF8B6CFF), Icons.Default.MusicNote to Color(0xFFFF5C93),
    Icons.Default.Description to Color(0xFF4D9DFF), Icons.Default.FolderZip to Color(0xFFFFB020),
    Icons.Default.Android to Color(0xFF6DD45A)
)

/** Dashboard: totals and one card per category, all computed from the vault files. */
@Composable
fun HomeCards(files: List<File>, store: VaultStore, onOpen: (Int) -> Unit, onFile: (String) -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val extensions = files.map { store.displayName(it).substringAfterLast('.', "").lowercase() }
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            Modifier.fillMaxWidth()
                .background(Brush.linearGradient(listOf(Color(0xFF0B2A5B), Color(0xFF1565D8))), RoundedCornerShape(20.dp))
                .padding(18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Shield, null, Modifier.size(56.dp), tint = Color.White)
            Spacer(Modifier.width(14.dp))
            Column {
                Text(tr("خزنتك الآمنة", "Your secure vault"), style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold, color = Color.White)
                Text(tr("${files.size} ملف • ${Formatter.formatShortFileSize(context, files.sumOf { it.length() })}", "${files.size} files • ${Formatter.formatShortFileSize(context, files.sumOf { it.length() })}"),
                    color = Color(0xFFBFE0FF))
            }
        }
        (0 until CATEGORIES.size).chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { i ->
                    val count = if (i == 0) files.size else extensions.count { it in CATEGORIES[i].second }
                    Card(onClick = { onOpen(i) }, modifier = Modifier.weight(1f)) {
                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(icons[i].first, null, Modifier.size(34.dp), tint = icons[i].second)
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(CATEGORIES[i].first, fontWeight = FontWeight.Bold)
                                val size = files.indices.filter { i == 0 || extensions[it] in CATEGORIES[i].second }
                                    .sumOf { files[it].length() }
                                Text(tr("$count ملف • ${Formatter.formatShortFileSize(context, size)}", "$count files • ${Formatter.formatShortFileSize(context, size)}"),
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        val opened = context.getSharedPreferences("recent", 0).getString("opened", "").orEmpty().split('\n')
        val byId = files.associateBy { it.name }
        val favorites = readFavorites(context)
        listOf(tr("★ المفضلة", "★ Favorites") to files.filter { it.name in favorites }, tr("المضافة حديثاً", "Recently added") to files.take(5), tr("فُتحت مؤخراً", "Recently opened") to opened.mapNotNull { byId[it] }).forEach { (title, list) ->
            if (list.isNotEmpty()) Text(title, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
            list.forEach { file ->
                val name = store.displayName(file)
                ListItem(
                    headlineContent = { Text(name, maxLines = 1) },
                    supportingContent = { Text(Formatter.formatShortFileSize(context, file.length())) },
                    leadingContent = { Icon(Icons.Default.Description, null) },
                    modifier = Modifier.clickable { onFile(name) }
                )
            }
        }
    }
}

@Composable
fun BottomBar(onHome: () -> Unit, onSettings: () -> Unit, onHide: () -> Unit, onExit: () -> Unit) {
    val items: List<Triple<String, ImageVector, () -> Unit>> = listOf(
        Triple(tr("الرئيسية", "Home"), Icons.Default.Home, onHome),
        Triple(tr("الأمان", "Security"), Icons.Default.Settings, onSettings),
        Triple(tr("إخفاء الخزنة", "Hide vault"), Icons.Default.VisibilityOff, onHide),
        Triple(tr("خروج", "Sign out"), Icons.Default.Lock, onExit)
    )
    Row(Modifier.fillMaxWidth()) {
        items.forEach { (label, icon, action) ->
            TextButton(onClick = action, modifier = Modifier.weight(1f)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(icon, null)
                    Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            }
        }
    }
}
