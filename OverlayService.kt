package com.example.mangatranslator

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognizer
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlin.math.abs

/**
 * Modalità automatica: il pulsante attiva/disattiva la traduzione continua.
 * - Quando lo schermo cambia (scorri, giri pagina) la traduzione vecchia sparisce subito.
 * - Appena lo schermo resta fermo ~0,35 s, legge e traduce i balloon e mostra la nuova traduzione.
 * - La traduzione è "trasparente ai tocchi": puoi scorrere e toccare Mihon normalmente.
 */
class OverlayService : Service() {

    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val ACTION_STOP = "stop"
        const val ACTION_RELOAD = "reload"
        @Volatile var running = false
        var onStateChanged: (() -> Unit)? = null
        private const val CHANNEL = "manga"
        private const val SETTLE_MS = 350L   // quanto deve restare fermo lo schermo prima di tradurre
        private const val IGNORE_MS = 400L   // ignora i frame causati dalla comparsa della nostra traduzione
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager

    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var lastImage: Image? = null      // ultimo frame dello schermo, tenuto aperto
    private var width = 0
    private var height = 0

    private var button: TextView? = null
    private var buttonLp: WindowManager.LayoutParams? = null
    private var closeView: TextView? = null
    private var closeLp: WindowManager.LayoutParams? = null
    private var resultView: OverlayView? = null

    private var auto = false
    private var busy = false
    private var modelReady = false
    private var gen = 0                        // si incrementa a ogni cambio di schermo
    private var ignoreUntil = 0L
    private var refSig: IntArray? = null     // impronta della pagina tradotta, per capire se è cambiata davvero
    private val cache = HashMap<String, String>()
    private var face: Typeface? = null        // carattere della traduzione (si ricarica al cambio)
    private var settleMs = Tuning.DEF_SETTLE.toLong()
    private var scrollThreshold = Tuning.threshold(Tuning.DEF_SENS)
    private var textScale = 1f
    private var engine = "google"
    private var geminiKey = ""
    private var geminiModel = Ai.geminiModels[0].api
    private var aiKey = ""
    private var aiModel = Ai.models[0].api
    private var glossary = ""
    private val pageCache = HashMap<String, List<String>>()   // traduzioni AI già fatte, per pagina
    private val history = ArrayDeque<String>()                // ultimi dialoghi, per dare contesto all'AI
    private var lastAiToast = 0L

    private lateinit var recognizer: TextRecognizer
    private lateinit var translator: Translator
    @Volatile private var curSrc = ""
    @Volatile private var curDst = ""
    private val settleRunnable = Runnable { translateNow() }
    private val io = Executors.newFixedThreadPool(4)

    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_RELOAD) {
            if (projection != null) {
                loadSettings()
                loadLanguages()
                face = null
                removeResult()
                gen++
                handler.removeCallbacks(settleRunnable)
                if (auto) handler.postDelayed(settleRunnable, 300)
            }
            return START_NOT_STICKY
        }
        val data = intent?.getParcelableExtra<Intent>(EXTRA_DATA)
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(1, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        if (projection != null) return START_NOT_STICKY

        wm = getSystemService(WindowManager::class.java)
        val mpm = getSystemService(MediaProjectionManager::class.java)
        projection = mpm.getMediaProjection(intent.getIntExtra(EXTRA_CODE, 0), data)
        projectionCallback = object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }
        projection!!.registerCallback(projectionCallback!!, handler)

        loadSettings()
        loadLanguages()
        ensureDisplay()
        addButton()
        auto = true                       // parte subito; il pulsante tondo mette in pausa / riprende
        updateButton()
        handler.postDelayed(settleRunnable, 800)
        running = true
        onStateChanged?.invoke()
        return START_NOT_STICKY
    }

    /** Legge i valori dei cursori impostati nell'app. */
    private fun loadSettings() {
        val p = getSharedPreferences(Langs.PREFS, MODE_PRIVATE)
        settleMs = p.getInt(Tuning.KEY_SETTLE, Tuning.DEF_SETTLE).toLong()
        scrollThreshold = Tuning.threshold(p.getInt(Tuning.KEY_SENS, Tuning.DEF_SENS))
        textScale = p.getInt(Tuning.KEY_TEXT, Tuning.DEF_TEXT) / 100f
        engine = p.getString(Ai.KEY_ENGINE, "google") ?: "google"
        geminiKey = p.getString(Ai.KEY_GEMINI, "")!!.trim()
        geminiModel = Ai.geminiModelId(p)
        aiKey = p.getString(Ai.KEY_API, "")!!.trim()
        aiModel = Ai.models.firstOrNull { it.id == p.getString(Ai.KEY_MODEL, "fast") }?.api ?: Ai.models[0].api
        glossary = p.getString(Ai.KEY_GLOSSARY, "")!!.trim()
        pageCache.clear()
    }

    /** Legge le lingue scelte nell'app. Restituisce true se sono cambiate. */
    private fun loadLanguages(): Boolean {
        val p = getSharedPreferences(Langs.PREFS, MODE_PRIVATE)
        val src = p.getString(Langs.KEY_SRC, "en")!!
        val dst = p.getString(Langs.KEY_DST, "it")!!
        if (src == curSrc && dst == curDst) return false
        if (curSrc.isNotEmpty()) {
            recognizer.close()
            translator.close()
        }
        curSrc = src
        curDst = dst
        recognizer = Langs.recognizer(src)
        translator = Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(Langs.mlCode(src))
                .setTargetLanguage(Langs.mlCode(dst))
                .build()
        )
        cache.clear()
        pageCache.clear()
        history.clear()
        modelReady = false
        // modello offline di riserva: si scarica una volta sola
        translator.downloadModelIfNeeded().addOnSuccessListener { modelReady = true }
        return true
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Manga Translator", NotificationManager.IMPORTANCE_LOW)
        )
        val stop = PendingIntent.getService(
            this, 0,
            Intent(this, OverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Manga Translator attivo")
            .addAction(Notification.Action.Builder(null, "Ferma", stop).build())
            .setOngoing(true)
            .build()
    }

    /** Crea (o ridimensiona se lo schermo ruota) il display virtuale che cattura lo schermo. */
    private fun ensureDisplay() {
        val b = wm.currentWindowMetrics.bounds
        if (virtualDisplay != null && b.width() == width && b.height() == height) return
        width = b.width()
        height = b.height()
        lastImage?.close()
        lastImage = null
        imageReader?.close()
        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3).also {
            it.setOnImageAvailableListener({ r -> onFrame(r) }, handler)
        }
        val dpi = resources.configuration.densityDpi
        if (virtualDisplay == null) {
            virtualDisplay = projection!!.createVirtualDisplay(
                "manga", width, height, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader!!.surface, null, handler
            )
        } else {
            virtualDisplay!!.resize(width, height, dpi)
            virtualDisplay!!.surface = imageReader!!.surface
        }
    }

    /** Arriva un nuovo frame = lo schermo è cambiato (se è fermo non arrivano frame). */
    private fun onFrame(reader: ImageReader) {
        val img = reader.acquireLatestImage() ?: return
        lastImage?.close()
        lastImage = img
        if (!auto || SystemClock.uptimeMillis() < ignoreUntil) return
        if (resultView != null) {
            // Traduzione visibile: la tolgo solo se la pagina è cambiata davvero (scroll, nuova pagina).
            // Un tocco, il menu di Mihon o un'animazione non la cancellano.
            val ref = refSig ?: return
            if (!changedALot(ref, signature(img))) return
        }
        onScreenChanged()
    }

    private fun onScreenChanged() {
        refSig = null
        gen++
        removeResult()
        handler.removeCallbacks(settleRunnable)
        handler.postDelayed(settleRunnable, settleMs)
    }

    private fun addButton() {
        val d = resources.displayMetrics.density
        val size = (40 * d).toInt()
        val lp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 0; y = (200 * d).toInt() }

        val tv = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
        }
        var startX = 0; var startY = 0; var touchX = 0f; var touchY = 0f; var moved = false
        tv.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = lp.x; startY = lp.y; touchX = e.rawX; touchY = e.rawY; moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - touchX).toInt()
                    val dy = (e.rawY - touchY).toInt()
                    if (!moved && (abs(dx) > 10 || abs(dy) > 10)) moved = true
                    if (moved) {
                        lp.x = startX + dx
                        lp.y = startY + dy
                        // la X compare solo quando porti il cerchio verso il basso, e sparisce se risali
                        if (lp.y + lp.height / 2f > height * 0.65f) showCloseTarget() else hideCloseTarget()
                        val hot = isOverClose(lp)
                        setCloseHot(hot)
                        if (hot) {                 // calamita: il cerchio si aggancia alla X
                            closeLp?.let {
                                lp.x = it.x + it.width / 2 - lp.width / 2
                                lp.y = it.y + it.height / 2 - lp.height / 2
                            }
                        }
                        wm.updateViewLayout(v, lp)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val close = moved && e.action == MotionEvent.ACTION_UP && isOverClose(lp)
                    hideCloseTarget()
                    if (close) stopSelf()          // rilasciato sulla X: chiude tutto
                    else if (!moved && e.action == MotionEvent.ACTION_UP) toggleAuto()
                    true
                }
                else -> false
            }
        }
        wm.addView(tv, lp)
        button = tv
        buttonLp = lp
        updateButton()
    }

    /** Cerchio con la X che compare in basso mentre trascini il pulsante. */
    private fun showCloseTarget() {
        if (closeView != null) return
        val d = resources.displayMetrics.density
        val size = (44 * d).toInt()
        val sw = width      // dimensioni dello schermo (dentro apply 'width' sarebbe quello della finestra)
        val sh = height
        val lp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (sw - size) / 2                       // centro orizzontale
            y = (sh * 0.94f).toInt() - size / 2       // altezza del tuo pulsante verde (94% dello schermo)
        }
        val tv = TextView(this).apply {
            text = "✕"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xCC333333.toInt())
            }
        }
        wm.addView(tv, lp)
        closeView = tv
        closeLp = lp
    }

    private fun hideCloseTarget() {
        closeView?.let { runCatching { wm.removeView(it) } }
        closeView = null
        closeLp = null
    }

    private fun isOverClose(lp: WindowManager.LayoutParams): Boolean {
        val c = closeLp ?: return false
        val dx = (lp.x + lp.width / 2f) - (c.x + c.width / 2f)
        val dy = (lp.y + lp.height / 2f) - (c.y + c.height / 2f)
        val r = c.width * 0.9f
        return dx * dx + dy * dy < r * r
    }

    /** La X diventa rossa e più grande quando il pulsante è sopra. */
    private fun setCloseHot(hot: Boolean) {
        val v = closeView ?: return
        (v.background as? GradientDrawable)?.setColor(if (hot) 0xEEE53935.toInt() else 0xCC333333.toInt())
        v.scaleX = if (hot) 1.3f else 1f
        v.scaleY = if (hot) 1.3f else 1f
    }

    private fun updateButton() {
        button?.text = if (auto) "ON" else "IT"
        (button?.background as? GradientDrawable)
            ?.setColor(if (auto) 0xCC43A047.toInt() else 0xCC1E88E5.toInt())
    }

    private fun toggleAuto() {
        auto = !auto
        updateButton()
        gen++
        handler.removeCallbacks(settleRunnable)
        if (auto) {
            handler.postDelayed(settleRunnable, settleMs)
        } else {
            removeResult()
        }
    }

    private fun buttonRect(): Rect {
        val lp = buttonLp ?: return Rect()
        val pad = 24
        return Rect(lp.x - pad, lp.y - pad, lp.x + lp.width + pad, lp.y + lp.height + pad)
    }

    /** Lo schermo è fermo: leggi e traduci l'ultimo frame. */
    private fun translateNow() {
        if (!auto) return
        if (busy) { handler.postDelayed(settleRunnable, 400); return }
        ensureDisplay()
        val img = lastImage
        if (img == null) { handler.postDelayed(settleRunnable, 500); return }
        val bmp = try { toBitmap(img) } catch (e: Exception) { return }
        busy = true
        process(bmp, gen)
    }

    private fun toBitmap(img: Image): Bitmap {
        val plane = img.planes[0]
        plane.buffer.rewind()
        val rowPadding = plane.rowStride - plane.pixelStride * img.width
        val full = Bitmap.createBitmap(
            img.width + rowPadding / plane.pixelStride, img.height, Bitmap.Config.ARGB_8888
        )
        full.copyPixelsFromBuffer(plane.buffer)
        return Bitmap.createBitmap(full, 0, 0, img.width, img.height)
    }

    /** Impronta leggera dello schermo: luminosità di una griglia di punti, esclusi barra in alto e in basso (menu di Mihon). */
    private fun signature(img: Image): IntArray {
        val plane = img.planes[0]
        val buf = plane.buffer
        val cols = 24
        val rows = 32
        val y0 = (img.height * 0.12f).toInt()
        val y1 = (img.height * 0.80f).toInt()
        val sig = IntArray(cols * rows)
        for (r in 0 until rows) {
            val y = y0 + (y1 - y0) * r / rows
            for (c in 0 until cols) {
                val x = img.width * c / cols + 2
                val o = y * plane.rowStride + x * plane.pixelStride
                val R = buf.get(o).toInt() and 0xFF
                val G = buf.get(o + 1).toInt() and 0xFF
                val B = buf.get(o + 2).toInt() and 0xFF
                sig[r * cols + c] = (R * 30 + G * 59 + B * 11) / 100
            }
        }
        return sig
    }

    /** Vero se più del 12% dei punti è cambiato in modo evidente. */
    private fun changedALot(a: IntArray, b: IntArray): Boolean {
        var diff = 0
        for (i in a.indices) if (abs(a[i] - b[i]) > 40) diff++
        return diff > a.size * scrollThreshold
    }

    private fun process(bmp: Bitmap, myGen: Int) {
        recognizer.process(InputImage.fromBitmap(bmp, 0))
            .addOnSuccessListener { text ->
                if (myGen != gen) { busy = false; return@addOnSuccessListener }
                val btn = buttonRect()
                val groups = groupBlocks(text.textBlocks.filter {
                    val r = it.boundingBox
                    r != null && !Rect.intersects(r, btn)
                })
                if (groups.isEmpty()) { busy = false; return@addOnSuccessListener }
                if (aiReady()) {
                    processAi(bmp, groups, myGen)      // traduzione di tutta la pagina in un colpo
                    return@addOnSuccessListener
                }

                val results = ArrayList<Balloon>()
                var pending = groups.size
                if (cache.size > 500) cache.clear()
                for ((rect, raw) in groups) {
                    val src = clean(raw)
                    val letters = src.count { it.isLetter() }
                    if (letters < 2 || letters * 2 < src.length) {   // scarta rumore ed effetti sonori
                        if (--pending == 0) finish(results, myGen)
                        continue
                    }
                    val bg = sampleBg(bmp, rect)      // colore dello sfondo del balloon
                    val cached = cache[src]
                    if (cached != null) {
                        results.add(Balloon(rect, cached, bg))
                        if (--pending == 0) finish(results, myGen)
                        continue
                    }
                    io.execute {
                        val online = googleTranslate(src)
                        handler.post {
                            if (online != null) {
                                cache[src] = online
                                results.add(Balloon(rect, online, bg))
                                if (--pending == 0) finish(results, myGen)
                            } else {
                                // senza internet: ripiega sul traduttore offline
                                translator.translate(src).addOnCompleteListener { t ->
                                    if (t.isSuccessful) {
                                        cache[src] = t.result
                                        results.add(Balloon(rect, t.result, bg))
                                    }
                                    if (--pending == 0) finish(results, myGen)
                                }
                            }
                        }
                    }
                }
            }
            .addOnFailureListener { busy = false }
    }

    /** Unisce i blocchi vicini: un balloon spezzato dall'OCR torna a essere una frase sola. */
    private fun groupBlocks(blocks: List<Text.TextBlock>): List<Pair<Rect, String>> {
        val sorted = blocks.sortedWith(compareBy({ it.boundingBox!!.top }, { it.boundingBox!!.left }))
        val gap = (10 * resources.displayMetrics.density).toInt()
        val rects = sorted.map { Rect(it.boundingBox!!) }
        val parent = IntArray(sorted.size) { it }
        fun find(x: Int): Int {
            var a = x
            while (parent[a] != a) { parent[a] = parent[parent[a]]; a = parent[a] }
            return a
        }
        for (i in sorted.indices) {
            val inflated = Rect(rects[i]).apply { inset(-gap, -gap) }
            for (j in i + 1 until sorted.size) {
                if (Rect.intersects(inflated, rects[j])) parent[find(j)] = find(i)
            }
        }
        val groups = LinkedHashMap<Int, MutableList<Int>>()
        for (i in sorted.indices) groups.getOrPut(find(i)) { mutableListOf() }.add(i)
        return groups.values.map { idx ->
            val r = Rect(rects[idx[0]])
            idx.forEach { r.union(rects[it]) }
            r to idx.joinToString(if (Langs.noSpaces(curSrc)) "" else " ") { sorted[it].text }
        }
    }

    /** Traduzione di Google Translate (gratuita, come l'app Traduttore): molto migliore di quella offline. */
    private fun googleTranslate(q: String): String? = try {
        val url = URL(
            "https://translate.googleapis.com/translate_a/single?client=gtx&sl=" + Langs.google(curSrc) +
                "&tl=" + Langs.google(curDst) + "&dt=t&q=" +
                URLEncoder.encode(q, "UTF-8")
        )
        val c = url.openConnection() as HttpURLConnection
        c.connectTimeout = 4000
        c.readTimeout = 6000
        c.setRequestProperty("User-Agent", "Mozilla/5.0")
        val body = c.inputStream.bufferedReader().use { it.readText() }
        val arr = JSONArray(body).getJSONArray(0)
        val sb = StringBuilder()
        for (i in 0 until arr.length()) sb.append(arr.getJSONArray(i).optString(0))
        sb.toString().trim().ifEmpty { null }
    } catch (e: Exception) {
        null
    }

    /** Colore dello sfondo: mediana dei pixel appena fuori dal testo (dentro il balloon). */
    private fun sampleBg(bmp: Bitmap, r: Rect): Int {
        val rs = ArrayList<Int>()
        val gs = ArrayList<Int>()
        val bs = ArrayList<Int>()
        fun add(x: Int, y: Int) {
            if (x in 0 until bmp.width && y in 0 until bmp.height) {
                val c = bmp.getPixel(x, y)
                rs.add(Color.red(c)); gs.add(Color.green(c)); bs.add(Color.blue(c))
            }
        }
        val off = 8
        val steps = 14
        for (i in 0..steps) {
            val x = r.left + r.width() * i / steps
            val y = r.top + r.height() * i / steps
            add(x, r.top - off); add(x, r.bottom + off)
            add(r.left - off, y); add(r.right + off, y)
        }
        if (rs.isEmpty()) return Color.WHITE
        rs.sort(); gs.sort(); bs.sort()
        return Color.rgb(rs[rs.size / 2], gs[gs.size / 2], bs[bs.size / 2])
    }

    // ---------------------------------------------------------------- traduzione con AI

    /** Traduce tutti i balloon della pagina insieme, così il discorso resta coerente. */
    private fun processAi(bmp: Bitmap, groups: List<Pair<Rect, String>>, myGen: Int) {
        val bucket = (100 * resources.displayMetrics.density).toInt().coerceAtLeast(1)
        val rtl = curSrc == "ja"                                   // manga giapponese: si legge da destra
        val entries = groups
            .map { (r, raw) -> Triple(r, clean(raw), sampleBg(bmp, r)) }
            .filter {
                val letters = it.second.count { c -> c.isLetter() }
                letters >= 2 && letters * 2 >= it.second.length
            }
            .sortedWith(compareBy({ it.first.top / bucket }, { if (rtl) -it.first.left else it.first.left }))
        if (entries.isEmpty()) { busy = false; return }

        val texts = entries.map { it.second }
        val key = texts.joinToString("\u0001")
        pageCache[key]?.let { done ->
            finish(entries.mapIndexed { i, e -> Balloon(e.first, done[i], e.third) }, myGen)
            return
        }
        val context = history.toList()
        io.execute {
            val ai = aiTranslate(texts, context)
            // se l'AI non risponde, ripiega su Google Translate balloon per balloon
            val out: List<String?> = ai ?: texts.map { googleTranslate(it) }
            handler.post {
                if (ai != null) {
                    if (pageCache.size > 30) pageCache.clear()
                    pageCache[key] = ai
                    for (i in texts.indices) history.addLast("${texts[i]} => ${ai[i]}")
                    while (history.size > 12) history.removeFirst()
                }
                val balloons = entries.mapIndexedNotNull { i, e ->
                    out[i]?.let { Balloon(e.first, it, e.third) }
                }
                finish(balloons, myGen)
            }
        }
    }

    private fun aiReady() =
        (engine == "ai" && aiKey.isNotEmpty()) || (engine == "gemini" && geminiKey.isNotEmpty())

    /** Una sola richiesta all'AI scelta con tutti i balloon della pagina. Restituisce null se qualcosa va storto. */
    private fun aiTranslate(texts: List<String>, context: List<String>): List<String>? {
        try {
            val srcName = Locale(curSrc).getDisplayLanguage(Locale.ENGLISH)
            val dstName = Locale(curDst).getDisplayLanguage(Locale.ENGLISH)
            val system = buildString {
                append("You are a professional manga, manhwa and comic translator. ")
                append("Translate speech balloons from $srcName to $dstName.\n")
                append("You receive a JSON array with all the text balloons of ONE page, in reading order. ")
                append("The text comes from OCR and may contain small mistakes: fix obvious ones using the context. ")
                append("Translate so that the dialogue reads naturally and coherently as a conversation, ")
                append("keeping each character's tone, register and emotion. Keep sound effects and exclamations short. ")
                append("If an item is not real text (noise, page number, watermark), return it unchanged. ")
                append("Return exactly one translation per input item, in the same order. ")
                append("Reply with ONLY a JSON array of strings, with no explanations and no code fences.")
                if (glossary.isNotEmpty()) append("\n\nGlossary (always use these translations):\n$glossary")
                if (context.isNotEmpty()) {
                    append("\n\nPrevious dialogue, for context only (do not translate it again):\n")
                    append(context.joinToString("\n") { "- $it" })
                }
            }
            val answer = (if (engine == "gemini") callGemini(system, texts) else callClaude(system, texts))
                ?: return null
            val arr = JSONArray(answer.substring(answer.indexOf('['), answer.lastIndexOf(']') + 1))
            if (arr.length() != texts.size) return null
            return List(texts.size) { arr.getString(it) }
        } catch (e: Exception) {
            return null
        }
    }

    private fun callClaude(system: String, texts: List<String>): String? {
        val body = JSONObject()
            .put("model", aiModel)
            .put("max_tokens", 2048)
            .put("system", system)
            .put(
                "messages",
                JSONArray().put(JSONObject().put("role", "user").put("content", JSONArray(texts).toString()))
            )
        val c = URL("https://api.anthropic.com/v1/messages").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 8000
        c.readTimeout = 25000
        c.setRequestProperty("content-type", "application/json")
        c.setRequestProperty("x-api-key", aiKey)
        c.setRequestProperty("anthropic-version", "2023-06-01")
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = c.responseCode
        if (code != 200) { aiError(code); return null }
        val resp = c.inputStream.bufferedReader().use { it.readText() }
        return JSONObject(resp).getJSONArray("content").getJSONObject(0).getString("text")
    }

    private fun callGemini(system: String, texts: List<String>): String? {
        val part = { t: String -> JSONArray().put(JSONObject().put("text", t)) }
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", part(system)))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", part(JSONArray(texts).toString()))))
            .put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0.3)
                    .put("maxOutputTokens", 8192)
                    .put("responseMimeType", "application/json")
            )
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$geminiModel:generateContent"
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 8000
        c.readTimeout = 30000
        c.setRequestProperty("content-type", "application/json")
        c.setRequestProperty("x-goog-api-key", geminiKey)
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = c.responseCode
        if (code != 200) { aiError(code); return null }
        val resp = c.inputStream.bufferedReader().use { it.readText() }
        return JSONObject(resp).getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
    }

    private fun aiError(code: Int) {
        val msg = when (code) {
            401, 403 -> "Chiave API non valida"
            400 -> "Richiesta rifiutata (400): controlla chiave, credito e modello"
            404 -> "Modello non disponibile: cambialo nelle impostazioni"
            429 -> "Troppe richieste all'AI"
            500, 503, 529 -> "AI momentaneamente sovraccarica"
            else -> "Errore AI ($code)"
        }
        handler.post {
            val now = SystemClock.uptimeMillis()
            if (now - lastAiToast > 20000) {          // un avviso ogni 20 secondi al massimo
                lastAiToast = now
                toast("$msg: uso Google Translate")
            }
        }
    }

    private fun finish(items: List<Balloon>, myGen: Int) {
        busy = false
        if (myGen != gen || !auto || items.isEmpty()) return
        showResult(items)
    }

    /** Unisce le righe e, per le lingue latine, trasforma il TUTTO MAIUSCOLO in frasi normali. */
    private fun clean(s: String): String {
        val cjk = Langs.noSpaces(curSrc)
        var t = s.replace("-\n", "").replace("\n", if (cjk) "" else " ")
            .replace(Regex("\\s+"), " ").trim()
        if (cjk) t = t.replace(" ", "") else t = t.replace("|", "I")
        val letters = t.filter { it.isLetter() }
        if (letters.length > 2 && letters.all { it.isUpperCase() }) {
            t = t.lowercase()
            if (curSrc == "en") t = t.replace(Regex("\\bi\\b"), "I")
            t = t.replace(Regex("(^|[.!?…]\\s+)(\\p{Ll})")) { it.groupValues[1] + it.groupValues[2].uppercase() }
        }
        return t
    }

    private fun showResult(items: List<Balloon>) {
        removeResult()
        val view = OverlayView(this, items, face ?: Fonts.typeface(this).also { face = it }, textScale)
        val lp = WindowManager.LayoutParams(
            width, height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or   // i tocchi passano a Mihon
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        val t = SystemClock.uptimeMillis() + IGNORE_MS
        ignoreUntil = t
        refSig = null
        // dopo la comparsa della traduzione, memorizza com'è la pagina: sarà il riferimento
        handler.postAtTime({ lastImage?.let { refSig = signature(it) } }, t)
        wm.addView(view, lp)
        resultView = view
    }

    private fun removeResult() {
        resultView?.let { runCatching { wm.removeView(it) } }
        resultView = null
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        removeResult()
        hideCloseTarget()
        button?.let { runCatching { wm.removeView(it) } }
        lastImage?.close()
        virtualDisplay?.release()
        imageReader?.close()
        projectionCallback?.let { projection?.unregisterCallback(it) }
        projection?.stop()
        io.shutdownNow()
        running = false
        onStateChanged?.invoke()
        if (::recognizer.isInitialized) recognizer.close()
        if (::translator.isInitialized) translator.close()
        super.onDestroy()
    }
}
