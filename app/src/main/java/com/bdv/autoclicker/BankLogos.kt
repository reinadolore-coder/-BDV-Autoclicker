package com.bdv.autoclicker

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable

/**
 * Logos dibujados en código (sin imágenes) para identificar cada pestaña:
 *  - Banco de Venezuela: círculo rojo con "BDV" en blanco.
 *  - Mercantil: círculo azul con la media luna naranja/amarilla.
 */
object BankLogos {
    fun bdv(sizePx: Int): Drawable = Logo(sizePx) { c, w ->
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.rgb(215, 25, 32)
        c.drawCircle(w / 2f, w / 2f, w / 2f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = w * 0.06f; p.color = Color.WHITE
        c.drawCircle(w / 2f, w / 2f, w / 2f - p.strokeWidth, p)
        p.style = Paint.Style.FILL
        p.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        p.textAlign = Paint.Align.CENTER
        p.textSize = w * 0.36f
        val y = w / 2f - (p.descent() + p.ascent()) / 2f
        c.drawText("BDV", w / 2f, y, p)
    }

    fun mercantil(sizePx: Int): Drawable = Logo(sizePx) { c, w ->
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.rgb(0, 61, 145)
        c.drawCircle(w / 2f, w / 2f, w / 2f, p)
        // Media luna: círculo naranja tapado por un círculo azul desplazado.
        val r = w * 0.30f
        val cx = w * 0.55f; val cy = w * 0.52f
        p.shader = android.graphics.LinearGradient(cx - r, cy + r, cx + r, cy - r,
            Color.rgb(255, 196, 0), Color.rgb(242, 101, 34), android.graphics.Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r, p)
        p.shader = null
        p.color = Color.rgb(0, 61, 145)
        c.drawCircle(cx - r * 0.42f, cy - r * 0.30f, r * 0.86f, p)
    }

    private class Logo(private val size: Int, private val painter: (Canvas, Float) -> Unit) : Drawable() {
        init { setBounds(0, 0, size, size) }
        override fun draw(canvas: Canvas) {
            val b = RectF(bounds)
            canvas.save()
            canvas.translate(b.left, b.top)
            painter(canvas, minOf(b.width(), b.height()))
            canvas.restore()
        }
        override fun getIntrinsicWidth() = size
        override fun getIntrinsicHeight() = size
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
