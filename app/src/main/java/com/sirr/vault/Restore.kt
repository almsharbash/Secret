package com.sirr.vault

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.text.input.PasswordVisualTransformation
import java.io.File
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun unzip(input: java.io.InputStream, into: File) {
    ZipInputStream(input.buffered()).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            require(isVaultFile(entry.name))
            File(into, entry.name).outputStream().use { zip.copyTo(it) }
        }
    }
}

/** The data key of a backup, opened with its password or its recovery code. */
private fun backupKey(dir: File, secret: String): CharArray {
    fun open(name: String, value: String): CharArray? = runCatching {
        val bytes = VaultCrypto.readEncrypted(File(dir, name), value.toCharArray())
        String(bytes, Charsets.UTF_8).toCharArray().also { bytes.fill(0) }
    }.getOrNull()
    open("key.pw", secret)?.let { return it }
    open("key.rc", secret.uppercase().filter { it.isLetterOrDigit() })?.let { return it }
    // Backups from the first versions have no key files: the password is the key.
    VaultCrypto.readEncrypted(File(dir, ".password-check"), secret.toCharArray())
    check(!File(dir, "key.pw").exists())
    return secret.toCharArray()
}

/** Adds the backup's files to this vault. Existing files are never replaced. */
private fun merge(context: Context, uri: Uri, secret: String, key: CharArray, step: (String) -> Unit): String {
    val root = File(context.filesDir, "private_vault")
    val work = File(context.cacheDir, "merge").apply { deleteRecursively(); mkdirs() }
    try {
        unzip(context.contentResolver.openInputStream(uri)!!, work)
        val old = backupKey(work, secret)
        val sealed = File(work, "data.enc")
        if (sealed.exists()) {
            val inner = File(work, "inner.tmp")
            VaultCrypto.decryptToFile(sealed, inner, old.copyOf())
            unzip(inner.inputStream(), work)
        }
        var added = 0
        var skipped = 0
        val failed = mutableListOf<String>()
        work.listFiles().orEmpty().filter { it.name.endsWith(".svault") }.let { found -> found.forEachIndexed { index, file ->
            step(tr("استعادة ${index + 1} من ${found.size}", "Restoring ${index + 1} of ${found.size}"))
            val target = File(root, file.name)
            if (target.exists()) { skipped++; return@forEachIndexed }
            val temp = File(root, file.name + ".tmp")
            try {
                if (old.contentEquals(key)) file.copyTo(temp, overwrite = true)
                else {
                    // Another vault's file: re-encrypt it with this vault's key.
                    val plain = File(work, "plain-$added.tmp")
                    VaultCrypto.decryptToFile(file, plain, old.copyOf())
                    val copy = key.copyOf()
                    plain.inputStream().use { VaultCrypto.saveEncrypted(it, temp, copy) }
                    copy.fill('\u0000')
                    plain.delete()
                }
                check(temp.renameTo(target))
                added++
            } catch (_: Exception) {
                failed += file.name.substringAfter('_').removeSuffix(".svault")
            } finally {
                temp.delete()
            }
        } }
        val folders = File(work, "folders.txt")
        if (folders.exists()) {
            val mine = File(root, "folders.txt")
            val lines = (if (mine.exists()) mine.readLines() else emptyList()) + folders.readLines()
            mine.writeText(lines.distinctBy { it.substringBefore('\t') }.joinToString("\n"))
        }
        val favorites = File(work, "favorites.txt")
        if (favorites.exists()) writeFavorites(context, readFavorites(context) + favorites.readLines().filter { it.isNotEmpty() })
        old.fill('\u0000')
        val report = tr("استُعيد: $added • موجود مسبقاً (لم يُستبدل): $skipped • تعذر: ${failed.size}",
            "Restored: $added • Already present (kept): $skipped • Failed: ${failed.size}")
        return if (failed.isEmpty()) report else report + "\n" + failed.joinToString("\n")
    } finally {
        work.deleteRecursively()
    }
}

/** Returns an action that picks a backup, asks for its password, then merges it. */
@Composable
fun rememberMerge(
    context: Context, key: () -> CharArray?, onPicker: (Boolean) -> Unit, onBusy: (Boolean) -> Unit,
    onResult: (String) -> Unit, onChanged: () -> Unit
): () -> Unit {
    val scope = rememberCoroutineScope()
    var chosen by remember { mutableStateOf<Uri?>(null) }
    var secret by remember { mutableStateOf("") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        onPicker(false)
        if (uri != null) {
            onBusy(true)
            chosen = uri
        }
    }
    chosen?.let { uri ->
        fun cancel() { chosen = null; secret = ""; onBusy(false) }
        AlertDialog(
            onDismissRequest = { cancel() },
            title = { Text(tr("استعادة الملفات", "Restore files")) },
            text = {
                Column {
                    Text(tr("أدخل كلمة سر النسخة أو رمز استردادها. ملفاتك الحالية لن تُمسح.", "Enter the backup password or its recovery code. Your current files will not be erased."))
                    OutlinedTextField(secret, { secret = it }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation())
                }
            },
            confirmButton = {
                TextButton(enabled = secret.isNotBlank(), onClick = {
                    val typed = secret
                    val copy = key()?.copyOf()
                    chosen = null
                    secret = ""
                    if (copy == null) onBusy(false) else scope.launch {
                        onResult(tr("جارٍ الاستعادة، لا تغادر التطبيق…", "Restoring, do not leave the app…"))
                        val result = withContext(Dispatchers.IO) { runCatching { merge(context, uri, typed, copy, onResult) } }
                        copy.fill('\u0000')
                        onBusy(false)
                        onChanged()
                        onResult(result.fold({ it }, { tr("فشلت: تأكد من الملف وكلمة السر", "Failed: check the file and the password") }))
                    }
                }) { Text(tr("استعادة", "Restore")) }
            },
            dismissButton = { TextButton(onClick = { cancel() }) { Text(tr("إلغاء", "Cancel")) } }
        )
    }
    return {
        onPicker(true)
        pick.launch(arrayOf("*/*"))
    }
}
