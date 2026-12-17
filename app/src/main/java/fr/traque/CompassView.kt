package fr.traque

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View

/** Flèche qui pointe vers la cible, avec la distance en dessous. */
class CompassView(ctx: Context, private val pal: Palette) : View(ctx) {
    /** Angle de la flèche en degrés (0 = droit devant), null si inconnu. */
    var angle: Float? = null
        set(v) { field = v; invalidate() }
    var label: String = ""
        set(v) { if (field != v) { field = v; invalidate() } }
    var color: Int = pal.red

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arrow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val path = Path()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val d = resources.displayMetrics.density
        bg.color = Color.argb(215, Color.red(pal.bar), Color.green(pal.bar), Color.blue(pal.bar))
        c.drawRoundRect(0f, 0f, w, h, 18 * d, 18 * d, bg)

        val cx = w / 2
        val cy = (h - 22 * d) / 2 + 4 * d
        val r = minOf(w, h - 22 * d) / 2 - 8 * d
        text.textSize = 13 * d
        val a = angle
        if (a == null) {
            text.textSize = 28 * d
            c.drawText("?", cx, cy + 10 * d, text)
        } else {
            c.save()
            c.rotate(a, cx, cy)
            path.reset()
            path.moveTo(cx, cy - r)
            path.lineTo(cx + r * 0.55f, cy + r * 0.75f)
            path.lineTo(cx, cy + r * 0.4f)
            path.lineTo(cx - r * 0.55f, cy + r * 0.75f)
            path.close()
            arrow.color = color
            c.drawPath(path, arrow)
            arrow.color = Color.WHITE
            arrow.style = Paint.Style.STROKE
            arrow.strokeWidth = 2 * d
            c.drawPath(path, arrow)
            arrow.style = Paint.Style.FILL
            c.restore()
        }
        text.textSize = 12.5f * d
        c.drawText(label, cx, h - 8 * d, text)
    }
}
