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
            check(temp.renameTo(file)) { tr("تعذر حفظ المفتاح", "Could not save the key") }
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
            if (isNew) tr("أنشئ كلمة سر الخزنة", "Create your vault password") else if (forgot) tr("استعادة الدخول", "Recover access") else tr("مرحباً بعودتك", "Welcome back"),
            style = MaterialTheme.typography.headlineSmall
        )
        if (forgot) OutlinedTextField(code, { code = it }, label = { Text(tr("رمز الاسترداد", "Recovery code")) },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        Secret(password, if (forgot) tr("كلمة السر الجديدة", "New password") else tr("كلمة السر", "Password")) { password = it }
        if (isNew || forgot) Secret(confirm, tr("تأكيد كلمة السر", "Confirm password")) { confirm = it }
        Button(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = click@{
            val wait = waitSeconds(context)
            if (wait > 0) { message = tr("انتظر $wait ثانية", "Wait $wait seconds"); return@click }
            if ((isNew || forgot) && (password.length < 8 || password != confirm)) {
                message = tr("8 خانات على الأقل، ويجب تطابق الحقلين", "At least 8 characters, and both fields must match")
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
                if (result.isFailure) message = tr("حدث خطأ، حاول مجدداً", "Something went wrong, try again")
                else {
                    attempt(context, key != null)
                    if (key != null) onUnlocked(key) else message = tr("البيانات غير صحيحة", "Incorrect details")
                }
            }
        }) { Text(if (busy) tr("لحظة…", "One moment…") else if (isNew) tr("إنشاء الخزنة", "Create vault") else if (forgot) tr("تعيين ودخول", "Set and sign in") else tr("دخول", "Sign in")) }
        if (!isNew) TextButton(onClick = { forgot = !forgot; message = "" }) {
            Text(if (forgot) tr("رجوع", "Back") else tr("نسيت كلمة السر؟", "Forgot password?"))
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
        title = { Text(tr("الأمان", "Security")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Secret(old, tr("كلمة السر الحالية", "Current password")) { old = it }
                Secret(new, tr("كلمة السر الجديدة", "New password")) { new = it }
                TextButton(onClick = { onNewCode(keys.newRecoveryCode(key)) }) { Text(tr("رمز استرداد جديد", "New recovery code")) }
                Text(message)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                message = if (new.length < 8) tr("8 خانات على الأقل", "At least 8 characters")
                else if (keys.unlock(old.toCharArray()) == null) tr("كلمة السر الحالية غير صحيحة", "Current password is incorrect")
                else { keys.setPassword(key, new.toCharArray()); old = ""; new = ""; tr("تم تغيير كلمة السر", "Password changed") }
            }) { Text(tr("تغيير", "Change")) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(tr("إغلاق", "Close")) } }
    )
}
