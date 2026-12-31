package com.sirr.vault

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.FileOutputStream
import java.nio.CharBuffer
import java.security.SecureRandom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Files are encrypted with a data key. The password and the recovery code each keep
 * their own encrypted copy of it, so changing the password never rewrites files.
 * In a vault made by an older version the data key is the original password.
 */
class KeyVault(context: Context, private val store: VaultStore) {
    private val root = File(context.filesDir, "private_vault")
    private val byPassword = File(root, "key.pw")
    private val byCode = File(root, "key.rc")

    fun unlock(password: CharArray): CharArray? {
        if (byPassword.exists()) return open(byPassword, password)
        if (!store.verifyPassword(password.copyOf())) return null
        save(byPassword, password, password)
        return password.copyOf()
    }

    fun create(password: CharArray): CharArray {
        val random = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val key = android.util.Base64.encodeToString(random, android.util.Base64.NO_WRAP).toCharArray()
        save(byPassword, key, password)
        store.setPassword(key.copyOf())
        return key
    }

    fun setPassword(key: CharArray, password: CharArray) = save(byPassword, key, password)

    /** Replaces any earlier recovery code. */
    fun newRecoveryCode(key: CharArray): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val random = SecureRandom()
        val code = String(CharArray(16) { alphabet[random.nextInt(alphabet.length)] })
        save(byCode, key, code.toCharArray())
        return code.chunked(4).joinToString("-")
    }

    fun recover(code: String): CharArray? =
        if (byCode.exists()) open(byCode, code.uppercase().filter { it.isLetterOrDigit() }.toCharArray()) else null

    private fun open(file: File, secret: CharArray): CharArray? = try {
        val bytes = VaultCrypto.readEncrypted(file, secret.copyOf())
        val chars = Charsets.UTF_8.decode(java.nio.ByteBuffer.wrap(bytes))
        CharArray(chars.remaining()).also { chars.get(it); bytes.fill(0) }
    } catch (_: Exception) {
        null
    }

    private fun save(file: File, key: CharArray, secret: CharArray) {
        val buffer = Charsets.UTF_8.encode(CharBuffer.wrap(key))
        val bytes = ByteArray(buffer.remaining()).also { buffer.get(it) }
        val temp = File(root, file.name + ".tmp")
        try {
            FileOutputStream(temp).use {
                it.write(VaultCrypto.encrypt(bytes, secret.copyOf()))
                it.fd.sync()
            }
            check(temp.renameTo(file)) { "تعذر حفظ المفتاح" }
        } finally {
            bytes.fill(0)
            temp.delete()
        }
    }
}

/** Seconds still to wait, then a growing delay after five wrong attempts. */
private fun waitSeconds(c: Context) =
    (c.getSharedPreferences("guard", 0).getLong("until", 0) - System.currentTimeMillis()) / 1000

private fun attempt(c: Context, success: Boolean) {
    val guard = c.getSharedPreferences("guard", 0)
    if (success) return guard.edit().clear().apply()
    val fails = guard.getInt("fails", 0) + 1
    val until = if (fails >= 5) System.currentTimeMillis() + 30_000L * (fails - 4) else 0L
    guard.edit().putInt("fails", fails).putLong("until", until).apply()
}

@Composable
private fun Secret(value: String, label: String, onChange: (String) -> Unit) = OutlinedTextField(
    value, onChange, label = { Text(label) }, singleLine = true,
    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth()
)

/** Login, first-time setup and "forgot password". */
@Composable
fun AuthScreen(context: Context, store: VaultStore, keys: KeyVault, onUnlocked: (CharArray) -> Unit) {
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var forgot by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val isNew = !store.hasPassword()

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Icon(Icons.Default.Lock, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
        Text(
            if (isNew) "أنشئ كلمة سر الخزنة" else if (forgot) "استعادة الدخول" else "مرحباً بعودتك",
            style = MaterialTheme.typography.headlineSmall
        )
        if (forgot) OutlinedTextField(code, { code = it }, label = { Text("رمز الاسترداد") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        Secret(password, if (forgot) "كلمة السر الجديدة" else "كلمة السر") { password = it }
        if (isNew || forgot) Secret(confirm, "تأكيد كلمة السر") { confirm = it }
        Button(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = click@{
            val wait = waitSeconds(context)
            if (wait > 0) { message = "انتظر $wait ثانية"; return@click }
            if ((isNew || forgot) && (password.length < 8 || password != confirm)) {
                message = "8 خانات على الأقل، ويجب تطابق الحقلين"
                return@click
            }
            busy = true
            scope.launch {
                val chars = password.toCharArray()
                val result = withContext(Dispatchers.Default) {
                    runCatching {
                        when {
                            isNew -> keys.create(chars)
                            forgot -> keys.recover(code)?.also { keys.setPassword(it, chars) }
                            else -> keys.unlock(chars)
                        }?.also { unpackBackup(context, it) }
                    }
                }
                chars.fill('\u0000')
                busy = false
                password = ""
                confirm = ""
                val key = result.getOrNull()
                if (result.isFailure) message = "حدث خطأ، حاول مجدداً"
                else {
                    attempt(context, key != null)
                    if (key != null) onUnlocked(key) else message = "البيانات غير صحيحة"
                }
            }
        }) { Text(if (busy) "لحظة…" else if (isNew) "إنشاء الخزنة" else if (forgot) "تعيين ودخول" else "دخول") }
        if (!isNew) TextButton(onClick = { forgot = !forgot; message = "" }) {
            Text(if (forgot) "رجوع" else "نسيت كلمة السر؟")
        }
        if (isNew) RestoreButton(context) { message = it }
        Text(message, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
fun SettingsDialog(keys: KeyVault, key: CharArray, onNewCode: (String) -> Unit, onClose: () -> Unit) {
    var old by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("الأمان") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Secret(old, "كلمة السر الحالية") { old = it }
                Secret(new, "كلمة السر الجديدة") { new = it }
                TextButton(onClick = { onNewCode(keys.newRecoveryCode(key)) }) { Text("رمز استرداد جديد") }
                Text(message)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                message = if (new.length < 8) "8 خانات على الأقل"
                else if (keys.unlock(old.toCharArray()) == null) "كلمة السر الحالية غير صحيحة"
                else { keys.setPassword(key, new.toCharArray()); old = ""; new = ""; "تم تغيير كلمة السر" }
            }) { Text("تغيير") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("إغلاق") } }
    )
}
