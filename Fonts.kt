package com.example.mangatranslator

import android.content.Context
import android.graphics.Typeface
import java.io.File

/** Caratteri disponibili per il testo tradotto: quelli del telefono + un file .ttf/.otf scelto da te. */
object Fonts {
    const val KEY_FONT = "font"
    const val CUSTOM = "custom"

    class Font(val id: String, val label: String, val family: String?)

    val all = listOf(
        Font("default", "Predefinito", "sans-serif"),
        Font("condensed", "Condensato", "sans-serif-condensed"),
        Font("medium", "Sans medio", "sans-serif-medium"),
        Font("black", "Sans nero", "sans-serif-black"),
        Font("serif", "Serif", "serif"),
        Font("casual", "Casual (stile fumetto)", "casual"),
        Font("cursive", "Corsivo", "cursive"),
        Font("mono", "Monospazio", "monospace"),
        Font(CUSTOM, "Il mio font (.ttf / .otf)…", null)
    )

    fun customFile(ctx: Context) = File(ctx.filesDir, "custom_font")

    /** Typeface scelto nell'app. Se il font personalizzato non c'è o non è valido, usa quello predefinito. */
    fun typeface(ctx: Context): Typeface {
        val id = ctx.getSharedPreferences(Langs.PREFS, Context.MODE_PRIVATE)
            .getString(KEY_FONT, "default")
        if (id == CUSTOM) {
            val f = customFile(ctx)
            if (f.exists()) {
                val tf = runCatching { Typeface.Builder(f).build() }.getOrNull()
                if (tf != null) return tf
            }
        }
        val family = all.firstOrNull { it.id == id }?.family ?: "sans-serif"
        return Typeface.create(family, Typeface.BOLD)
    }
}
