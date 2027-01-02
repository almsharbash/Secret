package com.sirr.vault

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

object Lang {
    var english by mutableStateOf(false)
}

fun tr(ar: String, en: String): String = if (Lang.english) en else ar
