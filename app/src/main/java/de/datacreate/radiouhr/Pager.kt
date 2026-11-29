package de.datacreate.radiouhr

import android.animation.ValueAnimator
import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout

/**
 * Echte Wisch-Seiten: jede Seite ist ein eigener Bereich, nebeneinander angeordnet.
 * Beim Ziehen bewegen sich die Nachbarseiten mit (wie bei einem Fotoalbum), am Ende rastet die Seite ein.
 * Seiten im Kreis: nach der letzten kommt wieder die erste.
 */
class Pager(ctx: Context) : FrameLayout(ctx) {
    private val ids = ArrayList<String>()
    private val pages = HashMap<String, FrameLayout>()
    private var index = 0
    private var offset = 0f
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var dragging = false
    private var vt: VelocityTracker? = null
    private var anim: ValueAnimator? = null
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop * 1.5f

    /** Wischen erlaubt? (z. B. nicht im Nachtmodus oder während Wecker/Video) */
    var swipeEnabled = true
    /** Liefert true, wenn an dieser Stelle (Bildschirmkoordinaten) ein Regler/eine Leiste das Ziehen braucht. */
    var blocks: (Float, Float, Int) -> Boolean = { _, _, _ -> false }
    /** Neue Seite ist eingerastet. */
    var onPage: (String) -> Unit = {}
    /** Seite wird gleich sichtbar (zum Aufbauen beim Ziehen). */
    var onNeed: (String) -> Unit = {}

    val current: String get() = ids.getOrNull(index) ?: "uhr"

    fun container(id: String): FrameLayout = pages.getOrPut(id) {
        FrameLayout(context).also { addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)) }
    }

    fun hasPage(id: String) = pages.containsKey(id)

    /** Reihenfolge der aktiven Seiten. */
    fun setPages(list: List<String>) {
        val cur = current
        ids.clear()
        ids.addAll(list)
        for (id in list) container(id)
        for ((id, v) in pages) if (id !in list) v.visibility = View.INVISIBLE
        index = ids.indexOf(cur).coerceAtLeast(0)
        offset = 0f
        place()
    }

    /** Zur Seite wechseln; animiert, wenn sie schon da ist. */
    fun show(id: String, animate: Boolean) {
        val target = ids.indexOf(id)
        if (target < 0) return
        anim?.cancel()
        if (!animate || width == 0 || target == index) {
            index = target
            offset = 0f
            place()
            onPage(current)
            return
        }
        val n = ids.size
        var d = target - index
        if (n >= 3) { if (d > n / 2) d -= n; if (d < -n / 2) d += n }
        settle(d)
    }

    private fun rel(i: Int): Int {
        val n = ids.size
        var r = i - index
        if (n >= 3) { r = ((r % n) + n) % n; if (r > n / 2) r -= n }
        return r
    }

    /** Seiten positionieren; nur die aktuelle und ihre Nachbarn sind sichtbar. */
    private fun place() {
        val w = width.toFloat().takeIf { it > 0 } ?: resources.displayMetrics.widthPixels.toFloat()
        val n = ids.size
        for ((i, id) in ids.withIndex()) {
            val v = pages[id] ?: continue
            var r = rel(i)
            // bei nur zwei Seiten liegt die andere auf der Seite, in die gezogen wird
            if (n == 2 && r != 0) r = if (offset > 0) -1 else 1
            val x = r * w + offset
            val near = r == 0 || (r == 1 && offset < 0) || (r == -1 && offset > 0)
            if (near && r != 0) onNeed(id)
            v.translationX = x
            v.visibility = if (near || Math.abs(x) < w) View.VISIBLE else View.INVISIBLE
        }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        place()
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!swipeEnabled || ids.size < 2) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.rawX; downY = ev.rawY; lastX = ev.rawX
                dragging = false
                if (anim?.isRunning == true) { anim?.cancel(); dragging = true; startDrag(ev); return true }
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.rawX - downX
                val dy = ev.rawY - downY
                if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.3f &&
                    !blocks(downX, downY, if (dx < 0) 1 else -1)) {
                    dragging = true
                    startDrag(ev)
                    return true
                }
            }
        }
        return false
    }

    private fun startDrag(ev: MotionEvent) {
        parent?.requestDisallowInterceptTouchEvent(true)
        vt?.recycle()
        vt = VelocityTracker.obtain()
        vt?.addMovement(ev)
        lastX = ev.rawX
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!dragging) {
            // Berührung auf freier Fläche (nichts Anklickbares darunter): selbst auf Wischen achten
            if (!swipeEnabled || ids.size < 2) return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = ev.rawX; downY = ev.rawY; lastX = ev.rawX; return true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.3f) { dragging = true; startDrag(ev) }
                    else return true
                }
                else -> return true
            }
        }
        vt?.addMovement(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                offset += ev.rawX - lastX
                lastX = ev.rawX
                val w = width.toFloat()
                if (ids.size == 2) offset = offset.coerceIn(-w, w)
                place()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                vt?.computeCurrentVelocity(1000)
                val v = vt?.xVelocity ?: 0f
                vt?.recycle(); vt = null
                val w = width.toFloat()
                val d = when {
                    ev.actionMasked == MotionEvent.ACTION_CANCEL -> 0
                    offset < -w * 0.3f || (v < -900 && offset < 0) -> 1
                    offset > w * 0.3f || (v > 900 && offset > 0) -> -1
                    else -> 0
                }
                settle(d)
            }
        }
        return true
    }

    /** Zur Nachbarseite (d = +1/-1) oder zurück (0) gleiten. */
    private fun settle(d: Int) {
        val w = width.toFloat()
        val start = offset
        // Zielposition: die neue Seite liegt bei 0, d. h. der Versatz wandert um -d*w
        val end = -d * w
        anim?.cancel()
        anim = ValueAnimator.ofFloat(start, end).apply {
            duration = (180 + 120 * Math.abs(end - start) / w.coerceAtLeast(1f)).toLong().coerceAtMost(320)
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { offset = it.animatedValue as Float; place() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(a: android.animation.Animator) {
                    if (cancelled) return
                    val n = ids.size
                    if (d != 0 && n > 0) index = ((index + d) % n + n) % n
                    offset = 0f
                    place()
                    if (d != 0) onPage(current)
                }
            })
            start()
        }
    }
}
