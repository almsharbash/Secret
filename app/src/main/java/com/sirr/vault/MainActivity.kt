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
        setContent { SirrApp(store) }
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

internal val CATEGORIES = listOf(
    "الكل" to emptySet<String>(),
    "الصور" to setOf("jpg", "jpeg", "png", "gif", "webp", "heic"),
    "الفيديو" to setOf("mp4", "mkv", "mov", "3gp", "webm"),
    "الصوت" to setOf("mp3", "m4a", "wav", "ogg", "opus", "aac"),
    "المستندات" to setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv"),
    "المضغوطة" to setOf("zip", "rar", "7z", "tar", "gz"),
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

    // Lock after two minutes without a touch.
    LaunchedEffect(sessionPassword) {
        while (sessionPassword != null) {
            kotlinx.coroutines.delay(5_000)
            val idle = System.currentTimeMillis() - maxOf(lastTouch, (context as MainActivity).lastInteraction)
            if (idle > 120_000 && !busy && !pickerOpen) lock()
        }
    }

    // Lock whenever the vault leaves the screen, except while the system file picker is open.
    DisposableEffect(context) {
        val lifecycle = (context as ComponentActivity).lifecycle
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && !pickerOpen) lock()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    fun importUris(uris: List<Uri>) {
        val key = sessionPassword?.copyOf()
        if (uris.isNotEmpty() && key != null) {
            busy = true
            scope.launch {
                val done = withContext(Dispatchers.IO) {
                    uris.count { uri ->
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
                message = "تم استيراد $done من ${uris.size}"
                busy = false
                refresh++
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        pickerOpen = false
        importUris(uris)
    }
    LaunchedEffect(sessionPassword) {
        val activity = context as MainActivity
        val shared = sharedUris(context, activity.intent)
        if (sessionPassword != null && shared.isNotEmpty()) {
            activity.setIntent(Intent())
            importUris(shared)
        }
    }

    if (settings) sessionPassword?.let { key ->
        SettingsDialog(keys, key, { recoveryCode = it; settings = false }) { settings = false }
    }
    if (recoveryCode.isNotEmpty()) AlertDialog(
        onDismissRequest = {},
        title = { Text("رمز الاسترداد") },
        text = { Text("اكتبه على ورقة واحفظها، فلن يظهر مرة أخرى:\n\n$recoveryCode") },
        confirmButton = { TextButton(onClick = { recoveryCode = "" }) { Text("حفظته") } }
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
                        TextButton(onClick = { browsing = false; query = "" }) { Text("‹ رجوع") }
                        Text(CATEGORIES[tab].first, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground)
                        TextButton(onClick = { sort = (sort + 1) % 6 }) {
                            Text("الفرز: " + listOf("الأحدث", "الأقدم", "الاسم ↑", "الاسم ↓", "الأكبر", "الأصغر")[sort])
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
                    if (!inList) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TrashButton(store) { refresh++ }
                        TextButton(onClick = startMerge, enabled = !busy) { Text("استعادة نسخة احتياطية") }
                    }
                    OutlinedTextField(query, { query = it }, placeholder = { Text("البحث في الملفات…") },
                        leadingIcon = { Icon(Icons.Default.Search, null) },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = { pickerOpen = true; picker.launch(arrayOf("*/*")) },
                            enabled = !busy, modifier = Modifier.weight(1f)) {
                            Text(if (busy) "جارٍ التشفير…" else "+ إضافة ملف")
                        }
                        FilledTonalButton(onClick = startBackup, enabled = !busy, modifier = Modifier.weight(1f)) {
                            Text("نسخ احتياطي")
                        }
                    }
                    TextButton(onClick = {
                        context.packageManager.setComponentEnabledSetting(launcherComponent,
                            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP)
                        setShareTarget(context, true)
                        message = "تمت استعادة أيقونة «الأدوات»"
                    }) { Text("استعادة أيقونة التطبيق") }
                    BottomBar(
                        onHome = { browsing = false; query = ""; tab = 0 },
                        onSettings = { settings = true },
                        onHide = {
                            // Without a widget there would be no way back into the vault.
                            val widgets = AppWidgetManager.getInstance(context)
                                .getAppWidgetIds(SecretWidgetProvider.component(context))
                            if (widgets.isEmpty()) {
                                message = "أضف أداة «مساحة شفافة» إلى الشاشة الرئيسية أولاً"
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
        supportingContent = { Text("${name.substringAfterLast('.', "ملف").uppercase()} • ${android.text.format.Formatter.formatShortFileSize(androidx.compose.ui.platform.LocalContext.current, file.length())}") },
        leadingContent = { Icon(Icons.Default.InsertDriveFile, null) },
        trailingContent = {
            Row {
                IconButton(onClick = onExport) { Icon(Icons.Default.Visibility, "فتح") }
                IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, "حذف") }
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
