package com.sirr.vault

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import java.io.File
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun isVaultFile(name: String) =
    !name.contains('/') && (name.endsWith(".svault") || name in setOf(".password-check", "key.pw", "key.rc", "folders.txt", "favorites.txt", "data.enc"))

private val keyFiles = setOf(".password-check", "key.pw", "key.rc")

private fun zipFiles(out: java.io.OutputStream, files: List<File>, progress: (Int) -> Unit = {}) {
    ZipOutputStream(out.buffered()).use { zip ->
        zip.setLevel(Deflater.NO_COMPRESSION)
        files.forEachIndexed { index, file ->
            progress(index + 1)
            zip.putNextEntry(ZipEntry(file.name))
            file.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
    }
}

/** Everything except the key files goes into one encrypted entry, so no file name is readable. */
private fun backup(context: Context, uri: Uri, key: CharArray, step: (String) -> Unit) {
    val (keys, rest) = File(context.filesDir, "private_vault").listFiles().orEmpty()
        .filter { isVaultFile(it.name) }.partition { it.name in keyFiles }
    val plain = File(context.cacheDir, "backup-inner.tmp")
    val sealed = File(context.cacheDir, "data.enc")
    try {
        zipFiles(plain.outputStream(), rest) { step(tr("تجميع الملفات $it من ${rest.size}", "Collecting file $it of ${rest.size}")) }
        step(tr("جارٍ التشفير…", "Encrypting…"))
        plain.inputStream().use { VaultCrypto.saveEncrypted(it, sealed, key) }
        step(tr("جارٍ حفظ النسخة…", "Saving the backup…"))
        zipFiles(context.contentResolver.openOutputStream(uri)!!, keys + sealed)
    } finally {
        plain.delete()
        sealed.delete()
        key.fill('\u0000')
    }
}

/** Opens a restored backup once the password or recovery code has produced the key. */
fun unpackBackup(context: Context, key: CharArray) {
    val root = File(context.filesDir, "private_vault")
    val sealed = File(root, "data.enc")
    if (!sealed.exists()) return
    val plain = File(context.cacheDir, "unpack-${System.nanoTime()}.tmp")
    try {
        VaultCrypto.decryptToFile(sealed, plain, key.copyOf())
        ZipInputStream(plain.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                require(isVaultFile(entry.name) && entry.name !in keyFiles)
                File(root, entry.name).outputStream().use { zip.copyTo(it) }
            }
        }
        sealed.delete()
    } finally {
        plain.delete()
    }
}

/** Only into an empty vault, and nothing is kept unless the whole archive is read. */
private fun restore(context: Context, uri: Uri) {
    val root = File(context.filesDir, "private_vault")
    check(!File(root, ".password-check").exists())
    val staging = File(context.filesDir, "restore_tmp").apply { deleteRecursively(); mkdirs() }
    try {
        ZipInputStream(context.contentResolver.openInputStream(uri)!!.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                require(isVaultFile(entry.name))
                File(staging, entry.name).outputStream().use { zip.copyTo(it) }
            }
        }
        require(File(staging, ".password-check").exists())
        root.deleteRecursively()
        check(staging.renameTo(root))
    } finally {
        staging.deleteRecursively()
    }
}

/** Returns an action that asks where to save the backup (Drive, memory card...). */
@Composable
fun rememberBackup(context: Context, key: () -> CharArray?, onPicker: (Boolean) -> Unit, onResult: (String) -> Unit): () -> Unit {
    val scope = rememberCoroutineScope()
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        onPicker(false)
        val copy = key()?.copyOf()
        if (uri != null && copy != null) scope.launch {
            onResult(tr("جارٍ إنشاء النسخة، لا تغلق التطبيق…", "Creating backup, keep the app open…"))
            val ok = withContext(Dispatchers.IO) { runCatching { backup(context, uri, copy, onResult) }.isSuccess }
            if (ok) context.getSharedPreferences("backup", 0).edit().putLong("last", System.currentTimeMillis()).apply()
            onResult(if (ok) tr("تم إنشاء النسخة. تأكد من اكتمال رفعها", "Backup created. Make sure it finished uploading") else tr("فشل النسخ الاحتياطي", "Backup failed"))
        }
    }
    return {
        onPicker(true)
        create.launch("tools-backup-${java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())}.zip")
    }
}

@Composable
fun RestoreButton(context: Context, onResult: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            val ok = withContext(Dispatchers.IO) { runCatching { restore(context, uri) }.isSuccess }
            busy = false
            onResult(if (ok) tr("تمت الاستعادة، أدخل كلمة سر النسخة", "Restored, enter the backup password") else tr("ملف النسخة غير صالح", "Invalid backup file"))
        }
    }
    OutlinedButton(enabled = !busy, onClick = { open.launch(arrayOf("*/*")) }) {
        Text(if (busy) tr("جارٍ الاستعادة…", "Restoring…") else tr("استعادة من نسخة احتياطية", "Restore from a backup"))
    }
}

/** When the last backup was made from this phone. */
fun lastBackupText(context: Context): String {
    val last = context.getSharedPreferences("backup", 0).getLong("last", 0)
    if (last == 0L) return tr("⚠ لم تُنشأ نسخة احتياطية بعد", "⚠ No backup created yet")
    val days = (System.currentTimeMillis() - last) / 86_400_000L
    val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(last))
    return (if (days >= 7) tr("⚠ مضى $days يوماً، ", "⚠ $days days have passed, ") else "") + tr("آخر نسخة: $date", "Last backup: $date")
}
