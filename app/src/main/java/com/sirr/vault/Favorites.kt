package com.sirr.vault

import android.content.Context
import java.io.File

/** Favorites live beside the vault so that backups include them. */
private fun favoritesFile(context: Context) = File(context.filesDir, "private_vault/favorites.txt")

internal fun readFavorites(context: Context): Set<String> {
    val file = favoritesFile(context)
    if (file.exists()) return file.readLines().filter { it.isNotEmpty() }.toSet()
    // Carry over favorites saved by the previous version.
    val old = context.getSharedPreferences("favorites", 0).getStringSet("ids", null).orEmpty().toSet()
    if (old.isNotEmpty()) writeFavorites(context, old)
    return old
}

internal fun writeFavorites(context: Context, ids: Set<String>) {
    favoritesFile(context).writeText(ids.joinToString("\n"))
}
