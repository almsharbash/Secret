package com.sirr.vault

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID

class VaultStore(context: Context) {
    private val root = File(context.filesDir, "private_vault").apply { mkdirs() }
    private val marker = File(root, ".password-check")

    fun hasPassword(): Boolean = marker.isFile && marker.length() > 0L

    fun setPassword(password: CharArray) {
        val temp = File(root, ".password-check-" + UUID.randomUUID().toString() + ".tmp")
        try {
            require(password.size >= 6) { tr("استخدم 6 أحرف أو أرقام على الأقل", "Use at least 6 characters") }
            check(!marker.exists()) { tr("إعداد كلمة المرور موجود بالفعل", "A password is already set") }
            val checkBytes = VaultCrypto.encrypt("SIRR-VAULT-OK".toByteArray(), password)
            try {
                FileOutputStream(temp).use { output ->
                    output.write(checkBytes)
                    output.fd.sync()
                }
            } finally {
                checkBytes.fill(0)
            }
            check(temp.renameTo(marker)) { tr("تعذر حفظ إعداد كلمة المرور", "Could not save the password setup") }
        } finally {
            temp.delete()
            password.fill('\u0000')
        }
    }

    fun verifyPassword(password: CharArray): Boolean {
        return try {
            if (!hasPassword()) {
                false
            } else {
                val plain = VaultCrypto.readEncrypted(marker, password)
                try {
                    plain.contentEquals("SIRR-VAULT-OK".toByteArray())
                } finally {
                    plain.fill(0)
                }
            }
        } catch (_: Exception) {
            false
        } finally {
            password.fill('\u0000')
        }
    }

    /** Streams the selected document directly into encrypted vault storage. */
    fun importFile(displayName: String, input: InputStream, password: CharArray): String {
        val safe = displayName.replace(Regex("[^\\p{L}\\p{N}._-]"), "_").let { if (it.length > 80) it.take(70) + it.takeLast(10) else it }
            .ifBlank { "private_file" }
        val id = UUID.randomUUID().toString() + "_" + safe + ".svault"
        val target = File(root, id)
        val temp = File(root, id + ".tmp")
        try {
            VaultCrypto.saveEncrypted(input, temp, password)
            check(temp.renameTo(target)) { tr("تعذر تثبيت الملف المشفر داخل الخزنة", "Could not store the encrypted file") }
            return id
        } catch (e: Exception) {
            temp.delete()
            target.delete()
            throw e
        } finally {
            password.fill('\u0000')
        }
    }

    fun listFiles(): List<File> = root.listFiles()
        ?.filter { it.isFile && it.name.endsWith(".svault") }
        ?.sortedByDescending { it.lastModified() } ?: emptyList()

    fun remove(file: File): Boolean {
        // Resolve the complete target path so a symlink cannot pass a
        // parent-only check and point outside the private vault directory.
        val canonicalRoot = root.canonicalFile
        val canonicalTarget = file.canonicalFile
        if (canonicalTarget.parentFile != canonicalRoot || !canonicalTarget.isFile) {
            return false
        }
        return canonicalTarget.delete()
    }

    private val trash = File(root, "trash")

    fun trash(file: File): Boolean {
        if (file.canonicalFile.parentFile != root.canonicalFile || !file.isFile) return false
        trash.mkdirs()
        return file.renameTo(File(trash, file.name))
    }

    fun trashed(): List<File> = trash.listFiles()?.filter { it.name.endsWith(".svault") }.orEmpty()

    fun restore(file: File): Boolean {
        val target = File(root, file.name)
        return !target.exists() && file.renameTo(target)
    }

    fun purge(file: File): Boolean =
        file.canonicalFile.parentFile == trash.canonicalFile && file.delete()

    /** Changes the shown name and keeps the extension. Returns the new file, or null on failure. */
    fun rename(file: File, base: String): File? {
        val clean = base.trim().replace(Regex("[^\\p{L}\\p{N}._-]"), "_").take(70)
        if (clean.isEmpty()) return null
        val old = file.name.substringAfter('_').removeSuffix(".svault")
        val ext = if ('.' in old) "." + old.substringAfterLast('.') else ""
        val target = File(root, file.name.substringBefore('_') + "_" + clean + ext + ".svault")
        return if (!target.exists() && file.renameTo(target)) target else null
    }

    /** Independent copy of the encrypted file, named "..._copy". */
    fun duplicate(file: File): File? {
        val old = file.name.substringAfter('_').removeSuffix(".svault")
        val ext = if ('.' in old) "." + old.substringAfterLast('.') else ""
        val target = File(root, UUID.randomUUID().toString() + "_" + old.removeSuffix(ext).take(60) + "_copy" + ext + ".svault")
        val temp = File(root, target.name + ".tmp")
        return try {
            file.copyTo(temp)
            if (temp.renameTo(target)) target else null
        } catch (_: Exception) {
            null
        } finally {
            temp.delete()
        }
    }

    /** Writes authenticated plaintext to a caller-owned temporary export file. */
    fun exportToFile(file: File, target: File, password: CharArray) {
        try {
            require(file.parentFile?.canonicalFile == root.canonicalFile && file.isFile) {
                tr("الملف غير موجود داخل الخزنة", "File is not inside the vault")
            }
            target.parentFile?.mkdirs()
            VaultCrypto.decryptToFile(file, target, password)
        } finally {
            password.fill('\u0000')
        }
    }

    fun displayName(file: File): String =
        file.name.substringAfter('_').removeSuffix(".svault").replace('_', ' ')
}
