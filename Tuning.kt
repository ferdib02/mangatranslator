package com.example.mangatranslator

/** Regolazioni modificabili dai cursori nella schermata principale. */
object Tuning {
    const val KEY_SETTLE = "settle"      // ms di attesa a schermo fermo prima di tradurre
    const val KEY_SENS = "sens"          // sensibilità allo scorrimento (0-100)
    const val KEY_TEXT = "textScale"     // dimensione del testo in percentuale

    const val DEF_SETTLE = 350
    const val DEF_SENS = 70
    const val DEF_TEXT = 100

    /** Quota di punti dello schermo che devono cambiare perché la traduzione venga tolta. */
    fun threshold(sens: Int) = 0.30f - sens / 100f * 0.25f
}
