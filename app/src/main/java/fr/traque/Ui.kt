package fr.traque

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/** Couleurs de l'appli, en clair ou en sombre selon le réglage du téléphone. */
class Palette(val dark: Boolean) {
    val bg = Color.parseColor(if (dark) "#121212" else "#F5F5F5")
    val surface = Color.parseColor(if (dark) "#1E1E1E" else "#FFFFFF")
    val text = Color.parseColor(if (dark) "#EEEEEE" else "#212121")
    val sub = Color.parseColor(if (dark) "#9E9E9E" else "#757575")
    val bar = Color.parseColor(if (dark) "#1C2529" else "#37474F")
    val chip = Color.parseColor(if (dark) "#2E2E2E" else "#E3E3E3")
    val red = Color.parseColor(if (dark) "#E53935" else "#C62828")
    val redDark = Color.parseColor(if (dark) "#B71C1C" else "#8E0000")
    val orange = Color.parseColor(if (dark) "#FB8C00" else "#EF6C00")
    val blue = Color.parseColor(if (dark) "#1E88E5" else "#1565C0")
    val grey = Color.parseColor(if (dark) "#616161" else "#9E9E9E")
    val slate = Color.parseColor(if (dark) "#455A64" else "#37474F")

    companion object {
        fun of(ctx: Context) = Palette(
            (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        )

        private val HUNTER_COLORS = listOf(
            "#1565C0", "#2E7D32", "#6A1B9A", "#00838F", "#283593", "#6D4C41", "#AD1457", "#827717",
        ).map { Color.parseColor(it) }
        private val TARGET_COLORS = listOf("#C62828", "#E65100", "#AD1457", "#BF360C").map { Color.parseColor(it) }

        /** Une couleur stable par chasseur. */
        fun hunterColor(id: String) = HUNTER_COLORS[abs(id.hashCode()) % HUNTER_COLORS.size]
        fun targetColor(id: String) = TARGET_COLORS[abs(id.hashCode()) % TARGET_COLORS.size]

        val EMOJIS = listOf("🦊", "🐺", "🐻", "🐯", "🦁", "🐸", "🐵", "🐼", "🐨", "🐙", "🦉", "🐗", "🐰", "🦄", "🐲", "👻")
    }
}

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

/** Fond arrondi avec effet au toucher. */
fun Context.rounded(color: Int, radiusDp: Int = 14) = RippleDrawable(
    ColorStateList.valueOf(Color.argb(60, 255, 255, 255)),
    GradientDrawable().apply { setColor(color); cornerRadius = dp(radiusDp).toFloat() },
    null,
)

fun Context.card(pal: Palette) = GradientDrawable().apply {
    setColor(pal.surface)
    cornerRadius = dp(18).toFloat()
}

fun Context.bigButton(text: String, color: Int, onClick: () -> Unit) = Button(this).apply {
    this.text = text
    isAllCaps = false
    textSize = 16f
    setTypeface(typeface, Typeface.BOLD)
    setTextColor(Color.WHITE)
    background = rounded(color)
    stateListAnimator = null
    setOnClickListener { onClick() }
    layoutParams = LinearLayout.LayoutParams(-1, dp(58)).apply { topMargin = dp(10) }
}

fun Context.smallButton(text: String, color: Int, onClick: () -> Unit) = Button(this).apply {
    this.text = text
    isAllCaps = false
    textSize = 12.5f
    minWidth = 0
    minimumWidth = 0
    minHeight = 0
    minimumHeight = 0
    setPadding(dp(2), 0, dp(2), 0)
    setTextColor(Color.WHITE)
    background = rounded(color, 12)
    stateListAnimator = null
    setOnClickListener { onClick() }
    layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
}

fun Context.hRow(vararg views: android.view.View) = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    isBaselineAligned = false
    setPadding(dp(5), 0, dp(5), 0)
    views.forEach { addView(it) }
}

fun Context.textView(text: String, size: Float, color: Int, bold: Boolean = false, center: Boolean = false) =
    TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        if (center) gravity = Gravity.CENTER
    }
