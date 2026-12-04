package com.example.mangatranslator

import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/** Lingue disponibili. `ocr` = si può leggere dal manga (serve un riconoscitore di testo per quella scrittura). */
object Langs {
    const val PREFS = "manga_prefs"
    const val KEY_SRC = "src"
    const val KEY_DST = "dst"

    class Lang(val code: String, val label: String, val ocr: Boolean)

    val all = listOf(
        Lang("en", "Inglese", true),
        Lang("ja", "Giapponese", true),
        Lang("ko", "Coreano", true),
        Lang("zh", "Cinese", true),
        Lang("es", "Spagnolo", true),
        Lang("fr", "Francese", true),
        Lang("de", "Tedesco", true),
        Lang("pt", "Portoghese", true),
        Lang("it", "Italiano", true),
        Lang("tr", "Turco", true),
        Lang("pl", "Polacco", true),
        Lang("id", "Indonesiano", true),
        Lang("vi", "Vietnamita", true),
        Lang("ru", "Russo", false),
        Lang("ar", "Arabo", false)
    )

    fun google(code: String) = if (code == "zh") "zh-CN" else code

    fun mlCode(code: String): String = TranslateLanguage.fromLanguageTag(code) ?: code

    /** Giapponese e cinese non usano spazi tra le parole. */
    fun noSpaces(code: String) = code == "ja" || code == "zh"

    fun recognizer(code: String): TextRecognizer = when (code) {
        "ja" -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
        "ko" -> TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
        "zh" -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        else -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }
}
