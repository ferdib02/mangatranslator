package com.example.mangatranslator

import android.content.SharedPreferences

/** Impostazioni dei motori di traduzione con AI: Claude (Anthropic) e Gemini (Google). */
object Ai {
    // "google" = Google Translate (gratis), "ai" = Claude, "gemini" = Gemini
    const val KEY_ENGINE = "engine"

    // Claude
    const val KEY_API = "apikey"
    const val KEY_MODEL = "aimodel"

    // Gemini
    const val KEY_GEMINI = "geminikey"
    const val KEY_GEMINI_MODEL = "geminimodel"
    const val KEY_GEMINI_CUSTOM = "geminicustom"   // nome modello scritto a mano (avanzato)

    // Comune
    const val KEY_GLOSSARY = "glossary"

    class Model(val id: String, val label: String, val api: String)

    val models = listOf(
        Model("fast", "Veloce ed economico (Haiku 4.5)", "claude-haiku-4-5-20251001"),
        Model("quality", "Più accurato (Sonnet 5.5)", "claude-sonnet-5-5")
    )

    // I nomi dei modelli Gemini cambiano spesso: per questo c'è anche il campo "modello personalizzato".
    val geminiModels = listOf(
        Model("fast", "Veloce (3.1 Flash-Lite)", "gemini-3.1-flash-lite"),
        Model("quality", "Più recente (Flash, alias aggiornato da Google)", "gemini-flash-latest")
    )

    fun geminiModelId(p: SharedPreferences): String {
        val custom = p.getString(KEY_GEMINI_CUSTOM, "")!!.trim()
        if (custom.isNotEmpty()) return custom
        return geminiModels.firstOrNull { it.id == p.getString(KEY_GEMINI_MODEL, "fast") }?.api
            ?: geminiModels[0].api
    }
}
