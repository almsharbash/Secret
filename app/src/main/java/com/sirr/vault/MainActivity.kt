package com.sirr.vault

import android.content.Intent
import android.content.Context
import android.content.ComponentName
import android.content.pm.PackageManager
import android.appwidget.AppWidgetManager
import android.view.WindowManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class MainActivity : ComponentActivity() {
    var lastInteraction = 0L

    override fun onUserInteraction() {
        super.onUserInteraction()
        lastInteraction = System.currentTimeMillis()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // No screenshots and no vault preview in Recents.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        cleanupOldExports(this)
        val launcher = ComponentName(packageName, "com.sirr.vault.LauncherAlias")
        setShareTarget(this, packageManager.getComponentEnabledSetting(launcher) !=
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED)
        val store = VaultStore(this)
        Lang.english = getSharedPreferences("lang", 0).getBoolean("english", false)
        setContent {
            CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides
                if (Lang.english) androidx.compose.ui.unit.LayoutDirection.Ltr
                else androidx.compose.ui.unit.LayoutDirection.Rtl) { SirrApp(store) }
        }
    }
}

private fun setShareTarget(context: Context, on: Boolean) {
    context.packageManager.setComponentEnabledSetting(
        ComponentName(context.packageName, "com.sirr.vault.ShareAlias"),
        if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
        PackageManager.DONT_KILL_APP
    )
}

/** Files another app sent with its Share button. Only content URIs from outside this app. */
@Suppress("DEPRECATION")
private fun sharedUris(context: Context, intent: Intent): List<Uri> = when (intent.action) {
    Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
    Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
    else -> emptyList()
}.filter { it.scheme == "content" && it.authority != context.packageName + ".provider" }

internal val CATEGORIES get() = listOf(
    tr("الكل", "All") to emptySet<String>(),
    tr("الصور", "Images") to setOf("jpg", "jpeg", "png", "gif", "webp", "heic"),
    tr("الفيديو", "Video") to setOf("mp4", "mkv", "mov", "3gp", "webm"),
    tr("الصوت", "Audio") to setOf("mp3", "m4a", "wav", "ogg", "opus", "aac"),
    tr("المستندات", "Documents") to setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv"),
    tr("المضغوطة", "Archives") to setOf("zip", "rar", "7z", "tar", "gz"),
    "APK" to setOf("apk")
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SirrApp(store: VaultStore) {
    var password by remember { mutableStateOf("") }
    var sessionPassword by remember { mutableStateOf<CharArray?>(null) }
    var message by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val launcherComponent = remember(context) {
        ComponentName(context.packageName, "com.sirr.vault.LauncherAlias")
    }
    var tab by remember { mutableIntStateOf(0) }
    var browsing by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var sort by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val guard = remember { context.getSharedPreferences("guard", Context.MODE_PRIVATE) }
    val thumbs = remember { mutableMapOf<String, android.graphics.Bitmap>() }
    // Remove plaintext left behind if the process died while drawing a thumbnail.
    remember { File(context.cacheDir, "thumbs").deleteRecursively() }
    var pickerOpen by remember { mutableStateOf(false) }
    var originals by remember { mutableStateOf(emptyList<Uri>()) }
    var screenLock by remember { mutableStateOf(guard.getBoolean("screenLock", false)) }
    val keys = remember { KeyVault(context, store) }
    var recoveryCode by remember { mutableStateOf("") }
    var settings by remember { mutableStateOf(false) }
    var lastTouch by remember { mutableLongStateOf(System.currentTimeMillis()) }

    fun lock() {
        sessionPassword?.fill('\u0000')
        sessionPassword = null
        password = ""
        thumbs.clear()
        browsing = false
        query = ""
        recoveryCode = ""
        settings = false
    }

    // The session stays open until "خروج". While signed in the app shows in Recents (screen stays blank there).
    LaunchedEffect(sessionPassword == null) {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        manager.appTasks.forEach { it.setExcludeFromRecents(sessionPassword == null) }
    }

    // Optional: sign out when the screen turns off.
    DisposableEffect(context) {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (guard.getBoolean("screenLock", false)) lock()
            }
        }
        context.registerReceiver(receiver, android.content.IntentFilter(Intent.ACTION_SCREEN_OFF))
        onDispose { context.unregisterReceiver(receiver) }
    }

    fun importUris(uris: List<Uri>, offerDelete: Boolean = false) {
        val key = sessionPassword?.copyOf()
        if (uris.isNotEmpty() && key != null) {
            busy = true
            scope.launch {
                val imported = withContext(Dispatchers.IO) {
                    uris.filter { uri ->
                        runCatching {
                            val name = context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                                val i = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                                if (i >= 0 && c.moveToFirst()) c.getString(i) else null
                            } ?: "private_file"
                            context.contentResolver.openInputStream(uri)!!.use {
                                store.importFile(name, it, key.copyOf())
                            }
                        }.isSuccess
                    }
                }
                key.fill('\u0000')
                val done = imported.size
                if (offerDelete) originals = imported
                message = tr("تم استيراد $done من ${uris.size}", "Imported $done of ${uris.size}")
                busy = false
                refresh++
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        pickerOpen = false
        importUris(uris, offerDelete = true)
    }
    LaunchedEffect(sessionPassword) {
        val activity = context as MainActivity
        val shared = sharedUris(context, activity.intent)
        if (sessionPassword != null && shared.isNotEmpty()) {
            activity.setIntent(Intent())
            importUris(shared)
        }
    }

    if (originals.isNotEmpty() && sessionPassword != null) AlertDialog(
        onDismissRequest = { originals = emptyList() },
        title = { Text(tr("حذف الأصل؟", "Delete the originals?")) },
        text = { Text(tr("أضيف ${originals.size} ملف إلى الخزنة. هل تحذف النسخ الأصلية من الهاتف؟ الحذف نهائي.",
            "${originals.size} files were added to the vault. Delete the originals from the phone? This is permanent.")) },
        confirmButton = {
            TextButton(onClick = {
                val chosen = originals
                originals = emptyList()
                scope.launch {
                    val deleted = withContext(Dispatchers.IO) {
                        chosen.count { uri ->
                            runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri) }
                                .getOrDefault(false)
                        }
                    }
                    message = tr("حُذف $deleted من ${chosen.size} من الأصول", "Deleted $deleted of ${chosen.size} originals")
                }
            }) { Text(tr("حذف الأصل", "Delete")) }
        },
        dismissButton = { TextButton(onClick = { originals = emptyList() }) { Text(tr("إبقاء", "Keep")) } }
    )
    if (settings) sessionPassword?.let { key ->
        SettingsDialog(keys, key, { recoveryCode = it; settings = false }) { settings = false }
    }
    if (recoveryCode.isNotEmpty()) AlertDialog(
        onDismissRequest = {},
        title = { Text(tr("رمز الاسترداد", "Recovery code")) },
        text = { Text(tr("اكتبه على ورقة واحفظها، فلن يظهر مرة أخرى:\n\n$recoveryCode", "Write it on paper and keep it, it will not be shown again:\n\n$recoveryCode")) },
        confirmButton = { TextButton(onClick = { recoveryCode = "" }) { Text(tr("حفظته", "I saved it")) } }
    )
    val startBackup = rememberBackup(context, { sessionPassword }, { pickerOpen = it }) { message = it }
    val startMerge = rememberMerge(context, { sessionPassword }, { pickerOpen = it }, { busy = it },
        { message = it }, { refresh++ })
    MaterialTheme(colorScheme = darkColorScheme(
        primary = androidx.compose.ui.graphics.Color(0xFF4D9DFF),
        background = androidx.compose.ui.graphics.Color(0xFF071426),
        surface = androidx.compose.ui.graphics.Color(0xFF10243D)
    )) {
        Scaffold(topBar = {
            Column(
                Modifier.fillMaxWidth().statusBarsPadding().padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                TextButton(onClick = {
                    Lang.english = !Lang.english
                    context.getSharedPreferences("lang", 0).edit().putBoolean("english", Lang.english).apply()
                }) { Text(if (Lang.english) "العربية" else "English") }
                Text("Yasser-ALhussen", style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.primary)
                Text("kalimat2026go@gmail.com", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onBackground)
                Text("daraa.sh.s-2027@", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onBackground)
            }
        }) { padding ->
            Column(
                Modifier.fillMaxSize().padding(padding).padding(horizontal = 14.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (sessionPassword == null) {
                    AuthScreen(context, store, keys) { key ->
                        sessionPassword = key
                        message = ""
                        lastTouch = System.currentTimeMillis()
                        if (!File(context.filesDir, "private_vault/key.rc").exists()) {
                            recoveryCode = keys.newRecoveryCode(key)
                        }
                    }
                } else {
                    val all = remember(refresh) { store.listFiles() }
                    val extensions = CATEGORIES[tab].second
                    val files = all.filter {
                        val n = store.displayName(it)
                        n.contains(query, true) &&
                            (extensions.isEmpty() || n.substringAfterLast('.', "").lowercase() in extensions)
                    }.let { list ->
                        when (sort) {
                            1 -> list.reversed()
                            2 -> list.sortedBy { store.displayName(it).lowercase() }
                            3 -> list.sortedByDescending { store.displayName(it).lowercase() }
                            4 -> list.sortedByDescending { it.length() }
                            5 -> list.sortedBy { it.length() }
                            else -> list
                        }
                    }
                    val inList = browsing || query.isNotEmpty()
                    androidx.activity.compose.BackHandler(inList) { browsing = false; query = "" }
                    if (inList) Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { browsing = false; query = "" }) { Text(tr("‹ رجوع", "‹ Back")) }
                        Text(CATEGORIES[tab].first, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground)
                        TextButton(onClick = { sort = (sort + 1) % 6 }) {
                            Text(tr("الفرز: ", "Sort: ") + listOf(tr("الأحدث", "Newest"), tr("الأقدم", "Oldest"), tr("الاسم ↑", "Name ↑"), tr("الاسم ↓", "Name ↓"), tr("الأكبر", "Largest"), tr("الأصغر", "Smallest"))[sort])
                        }
                    }
                    if (!inList) {
                        HomeCards(all, store, { tab = it; browsing = true }, { tab = 0; query = it }, Modifier.weight(1f))
                    } else {
                        FilesView(files, store, sessionPassword!!, tab == 1 || tab == 2, thumbs, { busy = it }, { pickerOpen = it },
                            { message = it }, { refresh++ }, Modifier.weight(1f))
                    }
                    if (!inList) Text(lastBackupText(context), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onBackground)
                    if (!inList) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("قفل عند إطفاء الشاشة", "Lock when screen turns off"), Modifier.weight(1f),
                            color = MaterialTheme.colorScheme.onBackground)
                        Switch(screenLock, { screenLock = it; guard.edit().putBoolean("screenLock", it).apply() })
                    }
                    if (!inList) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TrashButton(store) { refresh++ }
                        TextButton(onClick = startMerge, enabled = !busy) { Text(tr("استعادة نسخة احتياطية", "Restore backup")) }
                    }
                    OutlinedTextField(query, { query = it }, placeholder = { Text(tr("البحث في الملفات…", "Search files…")) },
                        leadingIcon = { Icon(Icons.Default.Search, null) },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = { pickerOpen = true; picker.launch(arrayOf("*/*")) },
                            enabled = !busy, modifier = Modifier.weight(1f)) {
                            Text(if (busy) tr("جارٍ التشفير…", "Encrypting…") else tr("+ إضافة ملف", "+ Add file"))
                        }
                        FilledTonalButton(onClick = startBackup, enabled = !busy, modifier = Modifier.weight(1f)) {
                            Text(tr("نسخ احتياطي", "Back up"))
                        }
                    }
                    TextButton(onClick = {
                        context.packageManager.setComponentEnabledSetting(launcherComponent,
                            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP)
                        setShareTarget(context, true)
                        message = tr("تمت استعادة أيقونة «الأدوات»", "The app icon was restored")
                    }) { Text(tr("استعادة أيقونة التطبيق", "Restore app icon")) }
                    BottomBar(
                        onHome = { browsing = false; query = ""; tab = 0 },
                        onSettings = { settings = true },
                        onHide = {
                            // Without a widget there would be no way back into the vault.
                            val widgets = AppWidgetManager.getInstance(context)
                                .getAppWidgetIds(SecretWidgetProvider.component(context))
                            if (widgets.isEmpty()) {
                                message = tr("أضف أداة «مساحة شفافة» إلى الشاشة الرئيسية أولاً", "Add the transparent widget to your home screen first")
                            } else {
                                lock()
                                setShareTarget(context, false)
                                File(context.cacheDir, "exports").listFiles()?.forEach { it.delete() }
                                context.packageManager.setComponentEnabledSetting(launcherComponent,
                                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
                                (context as ComponentActivity).finishAndRemoveTask()
                            }
                        },
                        onExit = { lock() }
                    )
                }
                if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun VaultFileRow(file: File, name: String, onDelete: () -> Unit, onExport: () -> Unit) {
    ListItem(
        headlineContent = { Text(name) },
        supportingContent = { Text(tr("${name.substringAfterLast('.', "ملف").uppercase()} • ${android.text.format.Formatter.formatShortFileSize(androidx.compose.ui.platform.LocalContext.current, file.length())}", "${name.substringAfterLast('.', "file").uppercase()} • ${android.text.format.Formatter.formatShortFileSize(androidx.compose.ui.platform.LocalContext.current, file.length())}")) },
        leadingContent = { Icon(Icons.Default.InsertDriveFile, null) },
        trailingContent = {
            Row {
                IconButton(onClick = onExport) { Icon(Icons.Default.Visibility, tr("فتح", "Open")) }
                IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, tr("حذف", "Delete")) }
            }
        }
    )
    HorizontalDivider()
}


/**
 * Plaintext exports are temporary files needed by external viewer apps.
 * Keep recent files available, and remove stale exports after 24 hours.
 */
private fun cleanupOldExports(context: Context) {
    val exportDir = File(context.cacheDir, "exports")
    if (!exportDir.isDirectory) return

    val cutoff = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
    exportDir.listFiles()?.forEach { cached ->
        val abandonedDecryptStaging = cached.isFile &&
            cached.name.startsWith(".") &&
            cached.name.contains(".decrypt-") &&
            cached.name.endsWith(".tmp")

        // Staging files are never shared with other apps. If the process was
        // interrupted during decryption, remove the leftover plaintext on startup.
        if (abandonedDecryptStaging || (cached.isFile && cached.lastModified() < cutoff)) {
            cached.delete()
        }
    }
}
