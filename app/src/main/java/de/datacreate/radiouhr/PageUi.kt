package de.datacreate.radiouhr

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Gemeinsame Bausteine für alle Wisch-Seiten (Radio, Podcasts, Mediathek, Wetter),
 * damit Kopfzeile, Abschnittstitel und Zeilen überall gleich aussehen.
 */
object PageUi {
    class Header(val view: LinearLayout, val back: TextView, val title: TextView) {
        /** Zurück-Pfeil nur zeigen, wenn es innerhalb der Seite ein „Zurück“ gibt. */
        fun showBack(on: Boolean) {
            val d = view.resources.displayMetrics.density
            back.visibility = if (on) View.VISIBLE else View.GONE
            title.setPadding(if (on) 0 else (10 * d).toInt(), 0, 0, 0)
        }
    }

    private fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()

    fun textButton(c: Context, L: Look, t: String, sp: Float, onClick: () -> Unit) = TextView(c).apply {
        text = t
        textSize = sp
        setTextColor(L.fg)
        gravity = Gravity.CENTER
        setPadding(dp(c, 12), dp(c, 6), dp(c, 12), dp(c, 6))
        setOnClickListener { onClick() }
    }

    /** Kopfzeile: ‹ (optional) · Titel · Aktion rechts (optional). */
    fun header(c: Context, L: Look, text: String, action: String? = null, onAction: () -> Unit = {}, onBack: () -> Unit = {}): Header {
        val head = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(c, 8), dp(c, 8), dp(c, 8), dp(c, 4))
            minimumHeight = dp(c, 50)
        }
        val back = textButton(c, L, "‹", 28f, onBack)
        back.setPadding(dp(c, 12), 0, dp(c, 12), dp(c, 4))
        back.includeFontPadding = false
        head.addView(back)
        val title = TextView(c).apply {
            this.text = text
            textSize = 21f
            setTextColor(L.fg)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        head.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (action != null) head.addView(textButton(c, L, action, 15f, onAction))
        return Header(head, back, title).also { it.showBack(false) }
    }

    /** Abschnittstitel in Akzentfarbe. */
    fun section(c: Context, L: Look, t: String) = TextView(c).apply {
        text = t.uppercase(java.util.Locale.GERMANY)
        textSize = 12f
        letterSpacing = 0.06f
        setTextColor(L.accent)
        setPadding(dp(c, 6), dp(c, 14), 0, dp(c, 6))
    }

    /** Hintergrund einer Listenzeile/Karte. */
    fun cardBg(c: Context, color: Int) = GradientDrawable().apply {
        cornerRadius = dp(c, 12).toFloat()
        setColor(color)
    }

    /** Hinweistext (leere Listen, Erklärungen). */
    fun hint(c: Context, L: Look, t: String) = TextView(c).apply {
        text = t
        textSize = 14f
        setTextColor(L.sub)
        setPadding(dp(c, 6), dp(c, 16), dp(c, 6), dp(c, 16))
    }
}
