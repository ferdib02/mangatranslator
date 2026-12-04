package com.example.mangatranslator

import android.Manifest
import android.content.Intent
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.widget.EditText
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import java.util.Locale

class MainActivity : ComponentActivity() {

    private lateinit var status: TextView
    private lateinit var toggle: Button
    private lateinit var srcSpinner: Spinner
    private lateinit var dstSpinner: Spinner
    private lateinit var fontSpinner: Spinner
    private lateinit var preview: TextView
    private lateinit var aiBox: LinearLayout
    private lateinit var geminiBox: LinearLayout
    private lateinit var glossaryBox: LinearLayout
    private val resetters = mutableListOf<() -> Unit>()

    private val srcList = Langs.all.filter { it.ocr }
    private val dstList = Langs.all
    private val prefs by lazy { getSharedPreferences(Langs.PREFS, MODE_PRIVATE) }
    private var dark = false

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            val data = r.data
            if (r.resultCode == RESULT_OK && data != null) {
                val i = Intent(this, OverlayService::class.java)
                    .putExtra(OverlayService.EXTRA_CODE, r.resultCode)
                    .putExtra(OverlayService.EXTRA_DATA, data)
                startForegroundService(i)
                Toast.makeText(this, "Attivo! Apri la tua app di lettura.", Toast.LENGTH_LONG).show()
                moveTaskToBack(true)
            }
        }

    private val fontPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) { syncFont(); return@registerForActivityResult }
            val dest = Fonts.customFile(this)
            val ok = runCatching {
                contentResolver.openInputStream(uri)!!.use { i -> dest.outputStream().use { o -> i.copyTo(o) } }
                checkNotNull(Typeface.Builder(dest).build())      // verifica che sia un font valido
            }.isSuccess
            if (ok) {
                saveFont(Fonts.CUSTOM)
            } else {
                dest.delete()
                Toast.makeText(this, "Questo file non è un font valido", Toast.LENGTH_LONG).show()
                syncFont()
            }
        }

    private val notifLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { requestProjection() }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun label(t: String) = TextView(this).apply {
        text = t
        textSize = 14f
        setTextColor(if (dark) Color.LTGRAY else Color.DKGRAY)
        setPadding(0, dp(24), 0, dp(4))
    }

    private fun spinner(list: List<Langs.Lang>) = Spinner(this).apply {
        adapter = ArrayAdapter(
            this@MainActivity, android.R.layout.simple_spinner_item, list.map { it.label }
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
    }

    /** Tema salvato; se non è mai stato scelto, segue quello del telefono. */
    private fun isDark(): Boolean {
        if (prefs.contains("dark")) return prefs.getBoolean("dark", false)
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return night == Configuration.UI_MODE_NIGHT_YES
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        dark = isDark()
        setTheme(
            if (dark) android.R.style.Theme_DeviceDefault_NoActionBar
            else android.R.style.Theme_DeviceDefault_Light_NoActionBar
        )
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(40), dp(24), dp(24))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            text = "Manga Translator"
            textSize = 26f
            setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(Switch(this).apply {
            text = "Tema scuro  "
            isChecked = dark
            setTextColor(if (dark) Color.WHITE else Color.BLACK)
            // interruttore verde: ben visibile sia nel tema scuro sia in quello chiaro
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = ColorStateList(
                states,
                intArrayOf(0xFF43A047.toInt(), if (dark) 0xFFE0E0E0.toInt() else 0xFF757575.toInt())
            )
            trackTintList = ColorStateList(
                states,
                intArrayOf(0x8043A047.toInt(), if (dark) 0xFF616161.toInt() else 0xFFBDBDBD.toInt())
            )
            setOnCheckedChangeListener { _, on ->
                prefs.edit().putBoolean("dark", on).apply()
                recreate()                                  // riapplica il tema
            }
        })
        root.addView(header)
        status = TextView(this).apply {
            textSize = 16f
            setPadding(0, dp(8), 0, dp(16))
        }
        root.addView(status)
        toggle = Button(this).apply {
            isAllCaps = false
            textSize = 18f
            minHeight = dp(56)
            setOnClickListener { onToggle() }
        }
        root.addView(toggle, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        root.addView(label("Lingua del manga (da tradurre)"))
        srcSpinner = spinner(srcList)
        root.addView(srcSpinner)

        root.addView(label("Traduci in"))
        dstSpinner = spinner(dstList)
        root.addView(dstSpinner)

        root.addView(label("Carattere della traduzione"))
        fontSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity, android.R.layout.simple_spinner_item, Fonts.all.map { it.label }
            ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        }
        root.addView(fontSpinner)
        preview = TextView(this).apply {
            text = "Anteprima: questo è il testo tradotto!"
            textSize = 18f
            setTextColor(Color.BLACK)
            setBackgroundColor(Color.WHITE)
            gravity = android.view.Gravity.CENTER
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        root.addView(preview, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) })

        // ---- Motore di traduzione
        root.addView(label("Motore di traduzione"))
        val engineSpinner = spinnerOf(listOf("Google Translate (gratis)", "AI Claude (a pagamento)", "AI Gemini (piano gratuito con limiti)"))
        root.addView(engineSpinner)

        glossaryBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        aiBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        aiBox.addView(label("Chiave API Anthropic"))
        val keyField = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine()
            hint = "sk-ant-..."
            setText(prefs.getString(Ai.KEY_API, ""))
            onChange { prefs.edit().putString(Ai.KEY_API, it.trim()).apply() }
            setOnFocusChangeListener { _, has -> if (!has) notifyService() }
        }
        aiBox.addView(keyField)
        aiBox.addView(Button(this).apply {
            text = "Verifica chiave"
            isAllCaps = false
            setOnClickListener { verifyKey() }
        })
        aiBox.addView(label("Modello"))
        val modelSpinner = spinnerOf(Ai.models.map { it.label })
        aiBox.addView(modelSpinner)
        glossaryBox.addView(label("Glossario: nomi e termini, uno per riga (facoltativo)"))
        glossaryBox.addView(EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            hint = "Sung Jin-woo = Sung Jinwoo\nHunter = Cacciatore"
            setText(prefs.getString(Ai.KEY_GLOSSARY, ""))
            onChange { prefs.edit().putString(Ai.KEY_GLOSSARY, it).apply() }
            setOnFocusChangeListener { _, has -> if (!has) notifyService() }
        })
        aiBox.addView(TextView(this).apply {
            text = "La chiave si crea su console.anthropic.com e richiede credito API: " +
                "l'abbonamento a Claude.ai non lo include. L'AI riceve solo il testo letto dai balloon, " +
                "non le immagini. Se non risponde, l'app usa Google Translate."
            textSize = 12f
            setTextColor(if (dark) 0xFF9E9E9E.toInt() else Color.GRAY)
            setPadding(0, dp(8), 0, 0)
        })
        root.addView(aiBox)

        // ---- Gemini
        geminiBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        geminiBox.addView(label("Chiave API Gemini"))
        geminiBox.addView(EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine()
            hint = "AIza..."
            setText(prefs.getString(Ai.KEY_GEMINI, ""))
            onChange { prefs.edit().putString(Ai.KEY_GEMINI, it.trim()).apply() }
            setOnFocusChangeListener { _, has -> if (!has) notifyService() }
        })
        geminiBox.addView(Button(this).apply {
            text = "Verifica chiave"
            isAllCaps = false
            setOnClickListener { verifyGeminiKey() }
        })
        geminiBox.addView(label("Modello"))
        val geminiModelSpinner = spinnerOf(Ai.geminiModels.map { it.label })
        geminiModelSpinner.setSelection(
            Ai.geminiModels.indexOfFirst { it.id == prefs.getString(Ai.KEY_GEMINI_MODEL, "fast") }.coerceAtLeast(0)
        )
        geminiModelSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val new = Ai.geminiModels[pos].id
                if (new == prefs.getString(Ai.KEY_GEMINI_MODEL, "fast")) return
                prefs.edit().putString(Ai.KEY_GEMINI_MODEL, new).apply()
                notifyService()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        geminiBox.addView(geminiModelSpinner)
        geminiBox.addView(label("Nome modello personalizzato (avanzato, facoltativo)"))
        geminiBox.addView(EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine()
            hint = "es. gemini-3.1-flash-lite"
            setText(prefs.getString(Ai.KEY_GEMINI_CUSTOM, ""))
            onChange { prefs.edit().putString(Ai.KEY_GEMINI_CUSTOM, it.trim()).apply() }
            setOnFocusChangeListener { _, has -> if (!has) notifyService() }
        })
        geminiBox.addView(TextView(this).apply {
            text = "La chiave gratuita si crea su aistudio.google.com/apikey, senza carta di credito. " +
                "Il piano gratuito ha limiti di richieste e Google può usare i testi inviati per migliorare i suoi prodotti. " +
                "Se i limiti finiscono o il modello non risponde, l'app usa Google Translate. " +
                "I nomi dei modelli cambiano spesso: se compare 'modello non disponibile', scrivi qui quello attuale."
            textSize = 12f
            setTextColor(if (dark) 0xFF9E9E9E.toInt() else Color.GRAY)
            setPadding(0, dp(8), 0, 0)
        })
        root.addView(geminiBox)
        root.addView(glossaryBox)

        val engines = listOf("google", "ai", "gemini")
        engineSpinner.setSelection(engines.indexOf(prefs.getString(Ai.KEY_ENGINE, "google")).coerceAtLeast(0))
        modelSpinner.setSelection(Ai.models.indexOfFirst { it.id == prefs.getString(Ai.KEY_MODEL, "fast") }.coerceAtLeast(0))
        showBoxes(prefs.getString(Ai.KEY_ENGINE, "google") ?: "google")
        engineSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val new = engines[pos]
                showBoxes(new)
                if (new == prefs.getString(Ai.KEY_ENGINE, "google")) return
                prefs.edit().putString(Ai.KEY_ENGINE, new).apply()
                notifyService()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        modelSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val new = Ai.models[pos].id
                if (new == prefs.getString(Ai.KEY_MODEL, "fast")) return
                prefs.edit().putString(Ai.KEY_MODEL, new).apply()
                notifyService()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        root.addView(label("Regolazioni"))
        addSlider(
            root, "Ritardo prima di tradurre", Tuning.KEY_SETTLE, 150, 1000, 50, Tuning.DEF_SETTLE,
            { String.format(Locale.getDefault(), "%.2f s", it / 1000f) },
            "Quanto deve restare ferma la pagina prima di tradurla. Basso = più rapido, ma può partire mentre scorri."
        )
        addSlider(
            root, "Sensibilità allo scorrimento", Tuning.KEY_SENS, 0, 100, 5, Tuning.DEF_SENS,
            { "$it%" },
            "Alta: la traduzione sparisce anche con piccoli spostamenti. Bassa: ignora tocchi e micro-movimenti."
        )
        addSlider(
            root, "Dimensione del testo", Tuning.KEY_TEXT, 60, 160, 5, Tuning.DEF_TEXT,
            { "$it%" },
            "Ingrandisce o riduce il testo tradotto dentro i balloon."
        )
        root.addView(Button(this).apply {
            text = "Ripristina predefiniti"
            isAllCaps = false
            setOnClickListener { resetters.forEach { it() }; notifyService() }
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(16) })

        root.addView(TextView(this).apply {
            text = "Dopo l'attivazione apri l'app o il sito che usi per leggere i manga. " +
                "Sopra lo schermo compare un pulsante tondo: toccalo per mettere in pausa " +
                "o riprendere la traduzione, oppure trascinalo in basso sulla ✕ per chiudere. " +
                "La traduzione usa internet; senza connessione ripiega sul traduttore offline."
            textSize = 13f
            setTextColor(if (dark) 0xFF9E9E9E.toInt() else Color.GRAY)
            setPadding(0, dp(32), 0, 0)
        })
        setContentView(ScrollView(this).apply { addView(root) })

        syncSpinners()
        syncFont()
        updatePreview()
        fontSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val f = Fonts.all[pos]
                if (f.id == prefs.getString(Fonts.KEY_FONT, "default")) return
                if (f.id == Fonts.CUSTOM) fontPicker.launch(arrayOf("*/*")) else saveFont(f.id)
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        srcSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val new = srcList[pos].code
                val oldSrc = prefs.getString(Langs.KEY_SRC, "en")!!
                val dst = prefs.getString(Langs.KEY_DST, "it")!!
                if (new == oldSrc) return
                save(new, if (new == dst) oldSrc else dst)   // se coincidono, scambia
                syncSpinners()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        dstSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val new = dstList[pos].code
                val src = prefs.getString(Langs.KEY_SRC, "en")!!
                val oldDst = prefs.getString(Langs.KEY_DST, "it")!!
                if (new == oldDst) return
                val newSrc = if (new == src) {
                    if (srcList.any { it.code == oldDst }) oldDst else srcList.first { it.code != new }.code
                } else src
                save(newSrc, new)
                syncSpinners()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        OverlayService.onStateChanged = { runOnUiThread { refresh() } }
    }

    override fun onPause() {
        OverlayService.onStateChanged = null
        super.onPause()
    }

    private fun refresh() {
        val on = OverlayService.running
        status.text = if (on) "● Attivo" else "● Spento"
        status.setTextColor(
            if (on) (if (dark) Color.rgb(0x66, 0xBB, 0x6A) else Color.rgb(0x2E, 0x7D, 0x32)) else Color.GRAY
        )
        toggle.text = if (on) "Disattiva" else "Attiva"
    }

    private fun syncSpinners() {
        val src = prefs.getString(Langs.KEY_SRC, "en")!!
        val dst = prefs.getString(Langs.KEY_DST, "it")!!
        srcSpinner.setSelection(srcList.indexOfFirst { it.code == src }.coerceAtLeast(0))
        dstSpinner.setSelection(dstList.indexOfFirst { it.code == dst }.coerceAtLeast(0))
    }

    private fun spinnerOf(labels: List<String>) = Spinner(this).apply {
        adapter = ArrayAdapter(
            this@MainActivity, android.R.layout.simple_spinner_item, labels
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
    }

    private fun EditText.onChange(f: (String) -> Unit) {
        addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { f(s?.toString() ?: "") }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
    }

    /** Prova la chiave con una richiesta minima e mostra l'esito. */
    private fun verifyKey() {
        val key = prefs.getString(Ai.KEY_API, "")!!.trim()
        if (key.isEmpty()) {
            Toast.makeText(this, "Inserisci prima la chiave", Toast.LENGTH_SHORT).show()
            return
        }
        val model = Ai.models.firstOrNull { it.id == prefs.getString(Ai.KEY_MODEL, "fast") }?.api ?: Ai.models[0].api
        Toast.makeText(this, "Verifico la chiave…", Toast.LENGTH_SHORT).show()
        Thread {
            val msg = try {
                val body = JSONObject()
                    .put("model", model)
                    .put("max_tokens", 8)
                    .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "Say OK")))
                val c = URL("https://api.anthropic.com/v1/messages").openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.doOutput = true
                c.connectTimeout = 8000
                c.readTimeout = 15000
                c.setRequestProperty("content-type", "application/json")
                c.setRequestProperty("x-api-key", key)
                c.setRequestProperty("anthropic-version", "2023-06-01")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
                when (val code = c.responseCode) {
                    200 -> "Chiave valida ✓"
                    401, 403 -> "Chiave non valida"
                    400 -> "Chiave ok ma richiesta rifiutata: controlla il credito API"
                    429 -> "Troppe richieste, riprova tra poco"
                    else -> "Errore $code"
                }
            } catch (e: Exception) {
                "Nessuna connessione"
            }
            runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
        }.start()
    }

    private fun showBoxes(engine: String) {
        aiBox.visibility = if (engine == "ai") View.VISIBLE else View.GONE
        geminiBox.visibility = if (engine == "gemini") View.VISIBLE else View.GONE
        glossaryBox.visibility = if (engine == "google") View.GONE else View.VISIBLE
    }

    /** Prova la chiave Gemini con una richiesta minima e mostra l'esito. */
    private fun verifyGeminiKey() {
        val key = prefs.getString(Ai.KEY_GEMINI, "")!!.trim()
        if (key.isEmpty()) {
            Toast.makeText(this, "Inserisci prima la chiave", Toast.LENGTH_SHORT).show()
            return
        }
        val model = Ai.geminiModelId(prefs)
        Toast.makeText(this, "Verifico la chiave…", Toast.LENGTH_SHORT).show()
        Thread {
            val msg = try {
                val body = JSONObject()
                    .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", "Say OK")))))
                    .put("generationConfig", JSONObject().put("maxOutputTokens", 16))
                val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
                val c = URL(url).openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.doOutput = true
                c.connectTimeout = 8000
                c.readTimeout = 20000
                c.setRequestProperty("content-type", "application/json")
                c.setRequestProperty("x-goog-api-key", key)
                c.outputStream.use { it.write(body.toString().toByteArray()) }
                when (val code = c.responseCode) {
                    200 -> "Chiave valida ✓ (modello: $model)"
                    400, 403 -> "Chiave non valida o non abilitata"
                    404 -> "Modello non trovato: cambialo o scrivi quello attuale"
                    429 -> "Limite del piano gratuito raggiunto: riprova più tardi"
                    else -> "Errore $code"
                }
            } catch (e: Exception) {
                "Nessuna connessione"
            }
            runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
        }.start()
    }

    private fun notifyService() {
        if (OverlayService.running) {
            startService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_RELOAD))
        }
    }

    /** Cursore con etichetta del valore e breve spiegazione. Il valore si salva e si applica al rilascio. */
    private fun addSlider(
        root: LinearLayout, title: String, key: String, lo: Int, hi: Int, step: Int, def: Int,
        fmt: (Int) -> String, hint: String
    ) {
        val green = ColorStateList.valueOf(0xFF43A047.toInt())
        val label = TextView(this).apply {
            textSize = 15f
            setPadding(0, dp(20), 0, 0)
        }
        val bar = SeekBar(this).apply {
            max = (hi - lo) / step
            progress = (prefs.getInt(key, def) - lo) / step
            progressTintList = green
            thumbTintList = green
        }
        fun value() = lo + bar.progress * step
        label.text = "$title: ${fmt(value())}"
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                label.text = "$title: ${fmt(value())}"
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {
                prefs.edit().putInt(key, value()).apply()
                notifyService()
            }
        })
        resetters.add {
            prefs.edit().remove(key).apply()
            bar.progress = (def - lo) / step
        }
        root.addView(label)
        root.addView(bar)
        root.addView(TextView(this).apply {
            text = hint
            textSize = 12f
            setTextColor(if (dark) 0xFF9E9E9E.toInt() else Color.GRAY)
        })
    }

    private fun syncFont() {
        val id = prefs.getString(Fonts.KEY_FONT, "default")
        fontSpinner.setSelection(Fonts.all.indexOfFirst { it.id == id }.coerceAtLeast(0))
    }

    private fun updatePreview() {
        preview.typeface = Fonts.typeface(this)
    }

    private fun saveFont(id: String) {
        prefs.edit().putString(Fonts.KEY_FONT, id).apply()
        syncFont()
        updatePreview()
        if (OverlayService.running) {
            startService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_RELOAD))
        }
    }

    private fun save(src: String, dst: String) {
        prefs.edit().putString(Langs.KEY_SRC, src).putString(Langs.KEY_DST, dst).apply()
        if (OverlayService.running) {
            startService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_RELOAD))
        }
    }

    private fun onToggle() {
        if (OverlayService.running) {
            startService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_STOP))
            toggle.postDelayed({ refresh() }, 400)
        } else {
            begin()
        }
    }

    private fun begin() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Abilita 'Mostra sopra altre app' e torna qui", Toast.LENGTH_LONG).show()
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            requestProjection()
        }
    }

    private fun requestProjection() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        projectionLauncher.launch(mpm.createScreenCaptureIntent())
    }
}
