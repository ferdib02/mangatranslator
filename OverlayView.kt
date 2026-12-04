package com.example.mangatranslator

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View
import kotlin.math.max

/** Un balloon tradotto: dove sta, cosa dice e di che colore è lo sfondo originale. */
data class Balloon(val rect: Rect, val text: String, val bg: Int)

/** Disegna le traduzioni sopra i balloon. Non intercetta i tocchi (la finestra è NOT_TOUCHABLE). */
class OverlayView(
    context: Context,
    private val items: List<Balloon>,
    private val face: Typeface,
    private val textScale: Float
) : View(context) {

    private val density = resources.displayMetrics.density
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = face }

    private fun luminance(c: Int) = 0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)

    private fun layout(text: String, w: Int): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, tp, w)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .build()

    /** Cerca il testo più grande (fino a maxSize, non sotto minSize) che entra nel riquadro. */
    private fun fit(text: String, box: RectF, margin: Float, maxSize: Float, minSize: Float): StaticLayout? {
        val w = max(1, (box.width() - 2 * margin).toInt())
        var size = maxSize
        while (size >= minSize) {
            tp.textSize = size
            val l = layout(text, w)
            if (l.height <= box.height() - margin) return l
            size -= density
        }
        return null
    }

    /** Allarga il riquadro attorno al suo centro, restando dentro lo schermo. */
    private fun grow(r: RectF, s: Float): RectF {
        val hw = r.width() * s / 2
        val hh = r.height() * s / 2
        val out = RectF(r.centerX() - hw, r.centerY() - hh, r.centerX() + hw, r.centerY() + hh)
        if (out.left < 0) out.offset(-out.left, 0f)
        if (out.right > width) out.offset(width - out.right, 0f)
        if (out.top < 0) out.offset(0f, -out.top)
        if (out.bottom > height) out.offset(0f, height - out.bottom)
        return out
    }

    override fun onDraw(canvas: Canvas) {
        val margin = 4 * density
        val maxSize = 28f * density * textScale
        val comfy = 12f * density * textScale      // sotto questa misura provo prima ad allargare il riquadro
        val minSize = 8f * density * textScale

        for (b in items) {
            val base = RectF(b.rect).apply { inset(-margin, -margin) }
            var box = base
            var l: StaticLayout? = null
            // L'italiano è più lungo dell'inglese: se non entra, allargo un po' il riquadro
            for (s in floatArrayOf(1f, 1.12f, 1.25f)) {
                box = grow(base, s)
                l = fit(b.text, box, margin, maxSize, comfy)
                if (l != null) break
            }
            if (l == null) {
                box = grow(base, 1.4f)
                l = fit(b.text, box, margin, maxSize, minSize)
                    ?: layout(b.text, max(1, (box.width() - 2 * margin).toInt()))
            }
            val text = l!!

            bgPaint.color = b.bg
            tp.color = if (luminance(b.bg) > 140f) Color.BLACK else Color.WHITE
            canvas.drawRoundRect(box, 14 * density, 14 * density, bgPaint)
            canvas.save()
            canvas.translate(box.left + margin, box.top + max(0f, (box.height() - text.height) / 2f))
            text.draw(canvas)
            canvas.restore()
        }
    }
}
