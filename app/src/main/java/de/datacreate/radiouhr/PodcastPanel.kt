package de.datacreate.radiouhr

import android.app.Activity
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.provider.DocumentsContract
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Schnittstelle zur Hauptseite (Player, Hintergrund-Threads, Bilder). */
interface PodcastHost {
    fun skin(): Skin
    /** Laufendes Radio; idle = auch gestoppten Sender liefern (nicht im Podcast-Modus). */
    fun radioNow(idle: Boolean = false): RadioNow?
    fun radioStop()
    fun radioPlay()
    val activity: Activity
    val prefs: SharedPreferences
    fun io(r: () -> Unit)
    fun ui(r: () -> Unit)
    fun bitmap(url: String): Bitmap?
    fun play(pod: Podcast.Pod, ep: Podcast.Ep)
    fun toggle()
    fun seekBy(ms: Long)
    fun seekTo(ms: Long)
    fun position(): Long
    fun duration(): Long
    fun isPlaying(): Boolean
    fun current(): Pair<Podcast.Pod, Podcast.Ep>?
    fun speed(): Float
    fun setSpeed(f: Float)
    fun accent(): Int
    /** Bild aus der Mediathek (content://), höchstens max Pixel breit/hoch. */
    fun localBitmap(uri: android.net.Uri, max: Int): Bitmap?
    fun playVideo(uri: android.net.Uri, title: String)
    /** Warteschlange für „nächste Datei automatisch“ (Mediathek). */
    fun setQueue(q: List<Podcast.Ep>)
    fun openSettings(tab: Int)
}

/** Vollbild-Bereich für Podcasts: Abos, Suche, Folgen, Player. */
class PodcastPanel(private val h: PodcastHost, private val media: Boolean = false) {
    private val a = h.activity
    private val d = a.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()

    private var root: LinearLayout? = null
    private lateinit var title: TextView
    private lateinit var list: LinearLayout
    private lateinit var scroll: ScrollView
    private var pbar: PlayerBar? = null
    private var backBtn: TextView? = null

    private fun updateBack() {
        val top = if (media) viewer == null && (screen != "media" || mediaTop()) else screen == "home" && !editSubs
        backBtn?.visibility = if (top) View.GONE else View.VISIBLE
        title.setPadding(if (top) dp(10) else 0, 0, 0, 0)
    }
    private var land = false
    private var screen = "home"
    private var curPod: Podcast.Pod? = null
    private var lastQuery = ""
    private val dateFmt = SimpleDateFormat("d. MMM yyyy", Locale.GERMANY)

    val visible get() = root != null
    var onClose: (() -> Unit)? = null
    fun rootView(): View? = root

    private var L = Look(h.skin())
    private val card get() = L.card
    private val sub get() = L.sub
    private val fg get() = L.fg

    // ------------------------------------------------------------ Öffnen / Schließen

    private var keepState = false
    private var lastEps: Pair<Podcast.Pod, List<Podcast.Ep>>? = null
    private val statusViews = HashMap<String, TextView>()
    private val statusEps = HashMap<String, Podcast.Ep>()

    /** Nach dem Drehen neu aufbauen und die aktuelle Seite behalten. */
    fun relayout(frame: FrameLayout) {
        hide(keep = true)
        parked = null
        keepState = true
        show(frame)
    }

    /** Beim Wegwischen behaltene Ansicht – Zurückwischen baut nichts neu auf (schont langsame Geräte). */
    private var parked: View? = null
    private var parkedKey = ""

    private fun viewKey() = "" + a.resources.configuration.orientation + "|" + h.skin().id + "|" + a.resources.configuration.screenWidthDp

    fun show(frame: FrameLayout) {
        if (root != null) return
        val pv = parked
        if (pv != null && parkedKey == viewKey() && !(media && mediaStale())) {
            parked = null
            (pv.parent as? ViewGroup)?.removeView(pv)
            frame.addView(pv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            root = pv as LinearLayout
            pv.translationX = 0f
            pv.alpha = 1f
            pv.requestFocus()
            refresh()
            updateBack()
            return
        }
        parked = null
        land = a.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        L = Look(h.skin())
        val r = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = BgDrawable(L.k.bg, L.k, d)
            isClickable = true
        }
        // Kopf
        val head = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(4))
        }
        backBtn = btn("‹", 28f) { back() }
        head.addView(backBtn)
        title = TextView(a).apply {
            textSize = 21f
            setTextColor(fg)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        head.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // Zurück-Pfeil nur zeigen, wenn es ein „Zurück“ innerhalb der Seite gibt
        title.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(x: CharSequence?, st: Int, c: Int, af: Int) {}
            override fun onTextChanged(x: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(x: android.text.Editable?) { title.post { updateBack() } }
        })
        if (!media) head.addView(btn("Suchen", 15f) { showSearch() })
        r.addView(head)

        scroll = ScrollView(a)
        list = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(26))
        }
        scroll.addView(list)
        val body = LinearLayout(a).apply { orientation = if (land) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL }

        // Player unten (gemeinsame Leiste)
        val pb = PlayerBar(h, land)
        pbar = pb
        val bar = pb.view
        if (land) {
            // links 1/3 Steuerung, rechts 2/3 Liste
            bar.gravity = Gravity.CENTER
            body.addView(bar, LinearLayout.LayoutParams(PlayerBar.sideWidth(a), ViewGroup.LayoutParams.MATCH_PARENT))
            body.addView(scroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        } else {
            body.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            body.addView(bar)
        }
        r.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        frame.addView(r, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        r.isFocusableInTouchMode = true
        r.requestFocus()
        r.setOnKeyListener { _, code, e ->
            if (code == KeyEvent.KEYCODE_BACK && e.action == KeyEvent.ACTION_UP) { back(); true } else false
        }
        root = r
        val c = h.current()
        if (media) {
            keepState = false
            showMediaFolder()
        } else if (keepState) {
            keepState = false
            when (screen) {
                "episodes" -> curPod?.let { showEpisodes(it) } ?: showHome()
                "search" -> showSearch()
                "results" -> search(lastQuery)
                else -> showHome()
            }
        } else {
            if (c != null && screen == "home" && Podcast.isSub(h.prefs, c.first.feed)) homeSel = c.first.feed
            showHome()
        }
        refresh()
        updateBack()
    }

    fun hide(keep: Boolean = false) {
        closeViewer()
        val r = root
        r?.let { (it.parent as? ViewGroup)?.removeView(it) }
        root = null
        if (keep && r != null) { parked = r; parkedKey = viewKey() } else { parked = null; statusViews.clear() }
        if (!keep) {
            screen = "home"
            onClose?.invoke()
        }
    }

    fun back() {
        if (viewer != null) { closeViewer(); return }
        if (media) {
            if (folders.size > 1) { folders.removeAt(folders.size - 1); showMediaFolder() }
            else if (folders.size == 1 && Media.trees(h.prefs).size > 1) { folders.clear(); mediaTree = ""; showMediaFolder() }
            return
        }
        when (screen) {
            "home" -> if (editSubs) { editSubs = false; homeCache = null; showHome() }
            "results" -> showSearch()
            "episodes" -> if (epBack == "results") search(lastQuery) else showHome()
            else -> showHome()
        }
    }

    // ------------------------------------------------------------ Bausteine

    private fun btn(t: String, sp: Float, onClick: () -> Unit) = TextView(a).apply {
        text = t
        textSize = sp
        setTextColor(fg)
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(6), dp(12), dp(6))
        setOnClickListener { onClick() }
    }

    private fun msg(t: String) {
        list.addView(TextView(a).apply {
            text = t
            textSize = 14f
            setTextColor(sub)
            setPadding(dp(6), dp(16), dp(6), dp(16))
        })
    }

    private fun art(iv: ImageView, url: String) {
        iv.setImageDrawable(GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(L.chip) })
        if (url.isEmpty()) return
        iv.tag = url
        h.io {
            val b = if (url.startsWith("content:")) h.localBitmap(android.net.Uri.parse(url), 300) else h.bitmap(url)
            h.ui { if (b != null && iv.tag == url) iv.setImageBitmap(b) }
        }
    }

    private fun row(artUrl: String, t1: String, t2: String, dim: Boolean = false, onClick: () -> Unit, onLong: (() -> Unit)? = null, into: LinearLayout? = null): LinearLayout {
        val r = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(card) }
            setOnClickListener { onClick() }
            if (onLong != null) setOnLongClickListener { onLong(); true }
        }
        if (artUrl.isNotEmpty()) {
            val iv = ImageView(a).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(L.chip) }
            }
            art(iv, artUrl)
            r.addView(iv, LinearLayout.LayoutParams(dp(54), dp(54)).apply { rightMargin = dp(12) })
        }
        val tt = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        tt.addView(TextView(a).apply {
            text = t1
            textSize = 15f
            setTextColor(if (dim) sub else fg)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        if (t2.isNotEmpty()) tt.addView(TextView(a).apply {
            tag = "t2"
            text = t2
            textSize = 12f
            setTextColor(sub)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        r.addView(tt, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        (into ?: list).addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, dp(4), 0, dp(4))
        })
        return r
    }

    // ------------------------------------------------------------ Seiten

    /** Auswahl der Kachel oben: "all", "dl" oder Feed-Adresse eines Abos. */
    private var homeSel = "all"
    private var editSubs = false
    private var homeCache: List<Pair<Podcast.Pod, Podcast.Ep>>? = null
    private var homeCacheKey = ""

    private class Tile(val label: String, val art: String, val symbol: String, val selected: Boolean,
                       val onClick: () -> Unit)

    /** Kachelraster im Stil der Mediathek (Bild, Name unten), Auswahl mit Rahmen in Akzentfarbe. */
    private fun tileGrid(tiles: List<Tile>) {
        val cols = if (land) 5 else 3
        var r: LinearLayout? = null
        val dm = a.resources.displayMetrics
        val avail = (if (land) dm.widthPixels - PlayerBar.sideWidth(a) else dm.widthPixels) - dp(28)
        val side = avail / cols - dp(8)
        tiles.forEachIndexed { i, t ->
            if (i % cols == 0) {
                r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
                list.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, side).apply { setMargins(0, dp(4), 0, dp(4)) })
            }
            val f = FrameLayout(a).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(if (t.art.isEmpty()) (if (t.selected) h.accent() else L.chip) else tileColor(t.label))
                    if (t.selected) setStroke(dp(3), h.accent())
                }
                clipToOutline = true
                setPadding(if (t.selected) dp(3) else 0, if (t.selected) dp(3) else 0, if (t.selected) dp(3) else 0, if (t.selected) dp(3) else 0)
                setOnClickListener { t.onClick() }
            }
            if (t.art.isNotEmpty()) {
                val iv = ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
                f.addView(iv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                art(iv, t.art)
                f.addView(TextView(a).apply {
                    text = t.label
                    textSize = 11f
                    setTextColor(Color.WHITE)
                    setSingleLine(true)
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(6), dp(3), dp(6), dp(4))
                    setBackgroundColor(Color.argb(160, 0, 0, 0))
                }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
            } else {
                f.addView(LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    addView(TextView(a).apply {
                        text = t.symbol
                        textSize = 26f
                        gravity = Gravity.CENTER
                        setTextColor(if (t.selected) L.onAccent else fg)
                    })
                    addView(TextView(a).apply {
                        text = t.label
                        textSize = 12f
                        gravity = Gravity.CENTER
                        maxLines = 2
                        setTextColor(if (t.selected) L.onAccent else fg)
                    })
                }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
            r!!.addView(f, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { setMargins(dp(4), 0, dp(4), 0) })
        }
        val rest = (cols - tiles.size % cols) % cols
        repeat(rest) { r?.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f).apply { setMargins(dp(4), 0, dp(4), 0) }) }
    }

    private var stripX = 0

    /** Kacheln in einer Reihe zum seitlich Ziehen. */
    private fun tileStrip(tiles: List<Tile>) {
        val side = dp(if (land) 96 else 92)
        val hs = android.widget.HorizontalScrollView(a).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        hs.addView(row)
        val saveList = list
        list = LinearLayout(a)            // tileGrid baut in „list“ – hier umgeleitet
        for (t in tiles) {
            val one = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            list = one
            tileGridOne(t, side)
            row.addView(one, LinearLayout.LayoutParams(side, side).apply { setMargins(dp(4), 0, dp(4), 0) })
        }
        list = saveList
        list.addView(hs, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, side + dp(8)).apply { topMargin = dp(4) })
        // Position merken: beim Antippen springt die Leiste nicht an den Anfang
        hs.post { hs.scrollTo(stripX, 0) }
        hs.viewTreeObserver.addOnScrollChangedListener { stripX = hs.scrollX }
    }

    /** Eine einzelne Kachel (gleiche Optik wie im Raster) in „list“. */
    private fun tileGridOne(t: Tile, side: Int) {
        val f = FrameLayout(a).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(if (t.art.isEmpty()) (if (t.selected) h.accent() else L.chip) else tileColor(t.label))
                if (t.selected) setStroke(dp(3), h.accent())
            }
            clipToOutline = true
            val p = if (t.selected) dp(3) else 0
            setPadding(p, p, p, p)
            setOnClickListener { t.onClick() }
        }
        if (t.art.isNotEmpty()) {
            val iv = ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            f.addView(iv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            art(iv, t.art)
            f.addView(TextView(a).apply {
                text = t.label
                textSize = 11f
                setTextColor(Color.WHITE)
                setSingleLine(true)
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(6), dp(3), dp(6), dp(4))
                setBackgroundColor(Color.argb(160, 0, 0, 0))
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        } else {
            f.addView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                addView(TextView(a).apply {
                    text = t.symbol
                    textSize = 24f
                    gravity = Gravity.CENTER
                    setTextColor(if (t.selected) L.onAccent else fg)
                })
                addView(TextView(a).apply {
                    text = t.label
                    textSize = 11f
                    gravity = Gravity.CENTER
                    maxLines = 2
                    setTextColor(if (t.selected) L.onAccent else fg)
                })
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        list.addView(f, LinearLayout.LayoutParams(side, side))
    }

    fun showHome() {
        screen = "home"
        title.text = "Podcasts"
        list.removeAllViews()
        statusViews.clear()
        val subs = Podcast.subs(h.prefs)
        if (subs.isEmpty()) {
            msg("Noch keine Podcasts abonniert.\nOben auf „Suchen“ tippen, z. B. nach „Tagesschau“, „Deutschlandfunk“ oder einem Thema.")
            val dls = Podcast.downloads(a, h.prefs)
            if (dls.isNotEmpty()) { list.addView(head("HERUNTERGELADEN")); fillEpisodes(dls, list, true) { showHome() } }
            return
        }
        if (editSubs) { showEditSubs(subs); return }
        if (homeSel != "all" && homeSel != "dl" && subs.none { it.feed == homeSel }) homeSel = "all"
        val tiles = ArrayList<Tile>()
        tiles.add(Tile("Alle", "", "≡", homeSel == "all") { homeSel = "all"; epFilter = ""; showHome() })
        for (p in subs) tiles.add(Tile(p.title, p.art, "🎙", homeSel == p.feed) {
            homeSel = p.feed; epFilter = ""; showHome()
        })
        tiles.add(Tile("Geladen", "", "⬇", homeSel == "dl") { homeSel = "dl"; epFilter = ""; showHome() })
        tiles.add(Tile("Abos bearbeiten", "", "✎", false) { editSubs = true; showHome(); updateBack() })
        tileStrip(tiles)
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        when (homeSel) {
            "dl" -> {
                list.addView(head("HERUNTERGELADEN"))
                list.addView(box)
                val dls = Podcast.downloads(a, h.prefs)
                if (dls.isEmpty()) msgIn(box, "Noch nichts heruntergeladen. In der Folgenliste auf ⬇ tippen – oder in den Einstellungen „Neue Folgen jetzt herunterladen“.")
                else fillEpisodes(dls, box, true) { showHome() }
            }
            "all" -> {
                list.addView(head("NEUESTE FOLGEN"))
                list.addView(box)
                val key = subs.joinToString("|") { it.feed }
                val c = homeCache
                if (c != null && homeCacheKey == key) fillEpisodes(c, box, true) { showHome() } else msgIn(box, "Folgen werden geladen …")
                h.io {
                    // aus den gespeicherten Feeds zusammenstellen (schnell), dann einmal frisch holen
                    fun collect(): List<Pair<Podcast.Pod, Podcast.Ep>> {
                        val out = ArrayList<Pair<Podcast.Pod, Podcast.Ep>>()
                        for (sp in subs) {
                            val f = Podcast.cachedFeed(a, sp.feed) ?: continue
                            val pod = if (f.first.art.isEmpty()) sp else f.first
                            for (e in f.second.take(15)) out.add(pod to e)
                        }
                        return out.sortedByDescending { it.second.date }.take(60)
                    }
                    var l = collect()
                    if (c == null || homeCacheKey != key || l.map { it.second.url } != c.map { it.second.url }) post(l, key, box)
                    var changed = false
                    for (sp in subs) {
                        if (Podcast.cachedFeed(a, sp.feed) == null) try { Podcast.feed(a, sp.feed, force = true); changed = true } catch (_: Exception) { }
                    }
                    if (changed) { l = collect(); post(l, key, box) }
                }
            }
            else -> {
                val pod = subs.first { it.feed == homeSel }
                curPod = pod
                list.addView(box)
                val cached = Podcast.cachedFeed(a, pod.feed)
                if (cached != null) showAboEpisodes(pod, cached, box) else msgIn(box, "Folgen werden geladen …")
                h.io {
                    val res = try { Podcast.feed(a, pod.feed, force = true) } catch (e: Exception) {
                        if (cached == null) h.ui { if (screen == "home" && homeSel == pod.feed) { box.removeAllViews(); msgIn(box, "Feed nicht erreichbar: ${e.message}") } }
                        null
                    }
                    if (res != null && (cached == null || res.second.map { it.url } != cached.second.map { it.url }))
                        h.ui { if (screen == "home" && homeSel == pod.feed) showAboEpisodes(pod, res, box) }
                }
            }
        }
    }

    private fun post(l: List<Pair<Podcast.Pod, Podcast.Ep>>, key: String, box: LinearLayout) {
        homeCache = l
        homeCacheKey = key
        h.ui { if (screen == "home" && homeSel == "all") fillEpisodes(l, box, true) { showHome() } }
    }

    private fun showAboEpisodes(sp: Podcast.Pod, f: Pair<Podcast.Pod, List<Podcast.Ep>>, box: LinearLayout) {
        val pod = if (f.first.art.isEmpty()) sp else f.first
        val all = f.second
        box.removeAllViews()
        val inner = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        if (all.size > 6) {
            val et = EditText(a).apply {
                hint = "🔍  In ${all.size} Folgen suchen …"
                setText(epFilter)
                setSingleLine(true)
                textSize = 15f
                setTextColor(fg)
                setHintTextColor(sub)
                imeOptions = EditorInfo.IME_ACTION_DONE
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(x: CharSequence?, st: Int, c: Int, af: Int) {}
                    override fun onTextChanged(x: CharSequence?, st: Int, b: Int, c: Int) {}
                    override fun afterTextChanged(x: android.text.Editable?) {
                        val q = x?.toString()?.trim() ?: ""
                        if (q == epFilter) return
                        epFilter = q
                        fillEpisodes(all.map { pod to it }, inner, false) { showHome() }
                    }
                })
            }
            box.addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(4), dp(6), dp(4), 0)
            })
        }
        box.addView(inner)
        fillEpisodes(all.map { pod to it }, inner, false) { showHome() }
    }

    /** Abos per Ziehen am Griff ≡ sortieren, mit ✕ entfernen. */
    private fun showEditSubs(subs: MutableList<Podcast.Pod>) {
        list.addView(head("AM GRIFF ≡ ZIEHEN ZUM SORTIEREN · ✕ ENTFERNT DAS ABO"))
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        list.addView(box)
        val rows = ArrayList<View>()
        subs.forEachIndexed { i, p ->
            val rw = row(p.art, p.title, p.author, onClick = {}, into = box)
            rows.add(rw)
            rw.addView(TextView(a).apply {
                text = "✕"
                textSize = 18f
                gravity = Gravity.CENTER
                setTextColor(fg)
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(L.chip) }
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { leftMargin = dp(6) }
                setOnClickListener {
                    android.app.AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
                        .setMessage("Abo „${p.title}“ entfernen?")
                        .setPositiveButton("Entfernen") { _, _ ->
                            Podcast.saveSubs(h.prefs, Podcast.subs(h.prefs).filter { it.feed != p.feed })
                            if (homeSel == p.feed) homeSel = "all"
                            homeCache = null
                            showHome()
                        }
                        .setNegativeButton("Abbrechen", null)
                        .showFit()
                }
            })
            // Griff vorne
            val grip = TextView(a).apply {
                text = "≡"
                textSize = 24f
                gravity = Gravity.CENTER
                setTextColor(sub)
                tag = "noswipe"
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(48))
            }
            rw.addView(grip, 0)
            var startY = 0f
            var from = 0
            var target = 0
            grip.setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        scroll.requestDisallowInterceptTouchEvent(true)
                        startY = ev.rawY
                        from = rows.indexOf(rw)
                        target = from
                        rw.alpha = 0.85f
                        rw.elevation = dp(8).toFloat()
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        val dy = ev.rawY - startY
                        rw.translationY = dy
                        val step = rw.height + dp(8)
                        target = (from + Math.round(dy / step)).coerceIn(0, rows.size - 1)
                        for ((k, v) in rows.withIndex()) {
                            if (v === rw) continue
                            val t = when {
                                target > from && k in (from + 1)..target -> -step.toFloat()
                                target < from && k in target until from -> step.toFloat()
                                else -> 0f
                            }
                            if (v.translationY != t) v.animate().translationY(t).setDuration(120).start()
                        }
                    }
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                        scroll.requestDisallowInterceptTouchEvent(false)
                        for (v in rows) { v.animate().cancel(); v.translationY = 0f }
                        rw.alpha = 1f
                        rw.elevation = 0f
                        if (target != from) {
                            val l = Podcast.subs(h.prefs)
                            if (from < l.size) { l.add(target.coerceAtMost(l.size - 1), l.removeAt(from)); Podcast.saveSubs(h.prefs, l) }
                            val y = scroll.scrollY
                            showHome()
                            scroll.post { scroll.scrollTo(0, y) }
                        }
                    }
                }
                true
            }
        }
        list.addView(btn("Fertig", 17f) { editSubs = false; homeCache = null; showHome() }.apply {
            setTextColor(L.onAccent)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = GradientDrawable().apply { cornerRadius = dp(22).toFloat(); setColor(h.accent()) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(4), dp(12), dp(4), dp(6))
        })
    }

    private fun msgIn(box: LinearLayout, t: String) {
        box.addView(TextView(a).apply {
            text = t
            textSize = 14f
            setTextColor(sub)
            setPadding(dp(6), dp(16), dp(6), dp(16))
        })
    }

    fun showSearch() {
        screen = "search"
        title.text = "Podcast suchen"
        list.removeAllViews()
        val et = EditText(a).apply {
            hint = "Name, Thema oder RSS-Adresse"
            setText(lastQuery)
            setSingleLine(true)
            setTextColor(fg)
            setHintTextColor(sub)
            imeOptions = EditorInfo.IME_ACTION_SEARCH
        }
        val go = {
            val q = et.text.toString().trim()
            if (q.isNotEmpty()) {
                (a.getSystemService(Activity.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(et.windowToken, 0)
                search(q)
            }
        }
        et.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEARCH) { go(); true } else false }
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        r.addView(et, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(btn("Los", 16f) { go() })
        list.addView(r)
        msg("Gesucht wird nach Podcasts und nach einzelnen Folgen – z. B. „Toskana“ findet auch Folgen anderer Podcasts, die so heißen.\n\nStatt eines Namens kannst du auch die RSS-Adresse eines Podcasts einfügen.")
        et.requestFocus()
    }

    private fun search(q: String) {
        lastQuery = q
        screen = "results"
        title.text = "„$q“"
        list.removeAllViews()
        scroll.scrollTo(0, 0)
        msg("Suche …")
        h.io {
            val pods: List<Podcast.Pod>
            val eps = ArrayList<Pair<Podcast.Pod, Podcast.Ep>>()
            try {
                if (q.startsWith("http")) {
                    pods = listOfNotNull(Podcast.feed(a, q, true)?.first)
                } else {
                    pods = Podcast.search(q)
                    // zuerst passende Folgen aus den eigenen Abos (alle Folgen des Feeds)
                    val low = q.lowercase(Locale.GERMANY)
                    for (sp in Podcast.subs(h.prefs)) {
                        val f = Podcast.cachedFeed(a, sp.feed) ?: continue
                        val pod = if (f.first.art.isEmpty()) sp else f.first
                        for (e in f.second) if (e.title.lowercase(Locale.GERMANY).contains(low)) eps.add(pod to e)
                    }
                    val more = try { Podcast.searchEpisodes(q) } catch (_: Exception) { emptyList() }
                    for (x in more) if (eps.none { it.second.url == x.second.url }) eps.add(x)
                }
            } catch (e: Exception) {
                h.ui { if (screen == "results") { list.removeAllViews(); msg("Suche nicht möglich: ${e.message}") } }
                return@io
            }
            h.ui {
                if (screen != "results" || lastQuery != q) return@ui
                list.removeAllViews()
                if (pods.isEmpty() && eps.isEmpty()) msg("Nichts gefunden.")
                if (pods.isNotEmpty()) list.addView(head("PODCASTS"))
                for (p in pods.take(if (eps.isEmpty()) 40 else 12)) {
                    val subbed = Podcast.isSub(h.prefs, p.feed)
                    val rw = row(p.art, p.title, p.author, onClick = { showEpisodes(p) })
                    rw.addView(TextView(a).apply {
                        text = if (subbed) "✓" else "＋ Abo"
                        textSize = 14f
                        setTextColor(if (subbed) h.accent() else fg)
                        setPadding(dp(10), dp(8), dp(4), dp(8))
                        setOnClickListener {
                            val now = Podcast.toggleSub(h.prefs, p)
                            text = if (now) "✓" else "＋ Abo"
                            setTextColor(if (now) h.accent() else fg)
                            Toast.makeText(a, if (now) "Abonniert" else "Abo entfernt", Toast.LENGTH_SHORT).show()
                        }
                    })
                }
                if (eps.isNotEmpty()) list.addView(head("FOLGEN  (tippen = abspielen · lange drücken = ganzer Podcast)"))
                val cur = h.current()
                for ((p, e) in eps) {
                    val info = StringBuilder(p.title)
                    if (e.date > 0) info.append(" · ").append(dateFmt.format(Date(e.date)))
                    if (e.durationSec > 0) info.append(" · ").append(Podcast.fmtTime(e.durationSec * 1000))
                    if (cur?.second?.url == e.url) info.append(" · ▶ läuft")
                    row(p.art, e.title, info.toString(), onClick = {
                        h.play(p, e)
                        refresh()
                        Toast.makeText(a, "„${e.title}“", Toast.LENGTH_SHORT).show()
                    }, onLong = { showEpisodes(p) })
                }
            }
        }
    }

    private fun head(t: String) = TextView(a).apply {
        text = t
        textSize = 12f
        setTextColor(h.accent())
        setPadding(dp(6), dp(12), 0, dp(4))
    }

    private var epBack = "home"
    private var epFilter = ""

    fun showEpisodes(pod: Podcast.Pod) {
        if (screen != "episodes") epBack = screen
        if (curPod?.feed != pod.feed) epFilter = ""
        screen = "episodes"
        curPod = pod
        title.text = pod.title
        list.removeAllViews()
        scroll.scrollTo(0, 0)
        val cached = Podcast.cachedFeed(a, pod.feed)
        if (cached != null) renderEpisodes(cached.first, cached.second) else msg("Folgen werden geladen …")
        h.io {
            val res = try { Podcast.feed(a, pod.feed, force = true) } catch (e: Exception) {
                h.ui { if (cached == null && curPod == pod) { list.removeAllViews(); msg("Feed nicht erreichbar: ${e.message}") } }
                null
            }
            if (res != null) h.ui { if (screen == "episodes" && curPod == pod) renderEpisodes(res.first, res.second) }
        }
    }

    private fun startDownload(pod: Podcast.Pod, e: Podcast.Ep) {
        Toast.makeText(a, "Download gestartet", Toast.LENGTH_SHORT).show()
        Podcast.download(a, h.prefs, pod, e) { ok ->
            h.ui {
                Toast.makeText(a, if (ok) "„${e.title}“ heruntergeladen" else "Download fehlgeschlagen", Toast.LENGTH_SHORT).show()
                updateStatus()
            }
        }
    }

    private fun updateStatus() {
        for ((url, tv) in statusViews) {
            val pr = Podcast.progress[url]
            val ep = statusEps[url]
            when {
                pr != null -> { tv.text = "$pr %"; tv.setTextColor(h.accent()) }
                ep != null && Podcast.isDownloaded(a, ep) -> { tv.text = "✓"; tv.setTextColor(h.accent()) }
                else -> { tv.text = "⬇"; tv.setTextColor(fg) }
            }
        }
    }

    private fun renderEpisodes(p0: Podcast.Pod, eps: List<Podcast.Ep>) {
        lastEps = p0 to eps
        statusViews.clear()
        val pod = if (p0.art.isEmpty() && curPod != null) Podcast.Pod(p0.feed, p0.title, p0.author, curPod!!.art) else p0
        val y = scroll.scrollY
        list.removeAllViews()
        // Kopf mit Abo-Knopf
        val subbed = Podcast.isSub(h.prefs, pod.feed)
        val hd = row(pod.art, pod.title, pod.author, onClick = {})
        hd.addView(TextView(a).apply {
            text = if (subbed) "✓ Abonniert" else "＋ Abonnieren"
            textSize = 14f
            setTextColor(if (subbed) h.accent() else L.onAccent)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(if (subbed) L.chip else h.accent())
            }
            setOnClickListener { Podcast.toggleSub(h.prefs, pod); renderEpisodes(p0, eps) }
        })
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        if (eps.size > 6) {
            val et = EditText(a).apply {
                hint = "🔍  In ${eps.size} Folgen suchen …"
                setText(epFilter)
                setSingleLine(true)
                textSize = 15f
                setTextColor(fg)
                setHintTextColor(sub)
                imeOptions = EditorInfo.IME_ACTION_DONE
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(x: CharSequence?, st: Int, c: Int, af: Int) {}
                    override fun onTextChanged(x: CharSequence?, st: Int, b: Int, c: Int) {}
                    override fun afterTextChanged(x: android.text.Editable?) {
                        val f = x?.toString()?.trim() ?: ""
                        if (f == epFilter) return
                        epFilter = f
                        fillEpisodes(eps.map { pod to it }, box, false) { renderEpisodes(p0, eps) }
                    }
                })
            }
            list.addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(4), dp(6), dp(4), 0)
            })
        }
        list.addView(box)
        fillEpisodes(eps.map { pod to it }, box, false) { renderEpisodes(p0, eps) }
        if (eps.isEmpty()) msg("Keine Folgen gefunden.")
        else msg("⬇ = herunterladen (zum Hören ohne Internet) · lange drücken = gehört / Download löschen")
        scroll.post { scroll.scrollTo(0, y) }
    }

    /** Folgenliste mit Download-Stand rechts. showPod = Podcast-Name und Bild mit anzeigen. */
    private fun fillEpisodes(all: List<Pair<Podcast.Pod, Podcast.Ep>>, box: LinearLayout, showPod: Boolean, again: () -> Unit) {
        box.removeAllViews()
        val low = epFilter.lowercase(Locale.GERMANY)
        val eps = if (low.isEmpty()) all else all.filter { it.second.title.lowercase(Locale.GERMANY).contains(low) }
        if (eps.isEmpty() && all.isNotEmpty()) msgIn(box, "Keine Folge mit „$epFilter“.")
        val cur = h.current()
        for ((pod, e) in eps) {
            val pos = Podcast.pos(h.prefs, e)
            val done = Podcast.done(h.prefs, e)
            val playing = cur?.second?.url == e.url
            val parts = ArrayList<String>()
            if (showPod) parts.add(pod.title)
            if (e.date > 0) parts.add(dateFmt.format(Date(e.date)))
            if (e.durationSec > 0) parts.add(Podcast.fmtTime(e.durationSec * 1000))
            when {
                playing -> parts.add("▶ läuft")
                done -> parts.add("✓ gehört")
                pos > 0 && e.durationSec > 0 -> parts.add("noch " + Podcast.fmtTime(e.durationSec * 1000 - pos))
                pos > 0 -> parts.add("angefangen")
            }
            val rw = row(if (showPod) e.art.ifEmpty { pod.art } else "", e.title, parts.joinToString(" · "), dim = done && !playing, into = box, onClick = {
                h.play(pod, e)
                val y = scroll.scrollY
                fillEpisodes(all, box, showPod, again)
                scroll.post { scroll.scrollTo(0, y) }
            }, onLong = {
                val dl = Podcast.isDownloaded(a, e)
                val items = arrayOf(if (done) "Als ungehört markieren" else "Als gehört markieren",
                    if (dl) "Download löschen" else "Herunterladen")
                android.app.AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle(e.title)
                    .setItems(items) { _, w ->
                        if (w == 0) Podcast.setDone(h.prefs, e, !done)
                        else if (dl) Podcast.deleteDownload(a, h.prefs, e)
                        else startDownload(pod, e)
                        val y = scroll.scrollY
                        fillEpisodes(all, box, showPod, again)
                        scroll.post { scroll.scrollTo(0, y) }
                    }
                    .showFit()
            })
            val st = TextView(a).apply {
                textSize = 14f
                gravity = Gravity.CENTER
                minWidth = dp(52)
                setPadding(dp(8), dp(10), dp(4), dp(10))
                setOnClickListener {
                    when {
                        Podcast.progress.containsKey(e.url) -> {}
                        Podcast.isDownloaded(a, e) -> Toast.makeText(a, "Heruntergeladen (${Podcast.sizeMb(a, e)}) – lange drücken zum Löschen", Toast.LENGTH_SHORT).show()
                        else -> { startDownload(pod, e); updateStatus() }
                    }
                }
            }
            statusViews[e.url] = st
            statusEps[e.url] = e
            rw.addView(st)
        }
        updateStatus()
    }

    // ------------------------------------------------------------ Mediathek

    /** Ordnerpfad: (docId, Name); erstes Element = gewählter Hauptordner. */
    private val folders = ArrayList<Pair<String, String>>()
    private var mediaTree = ""
    private val coverCache = java.util.concurrent.ConcurrentHashMap<String, android.net.Uri>()
    private var viewer: View? = null

    private var treesKey = ""

    /** Wurden in den Einstellungen andere Mediathek-Ordner gewählt? */
    fun mediaStale() = media && Media.trees(h.prefs).joinToString("\n") != treesKey

    /** Ganz oben in der Mediathek (kein Zurück möglich)? */
    private fun mediaTop() = folders.isEmpty() || (folders.size == 1 && Media.trees(h.prefs).size <= 1)

    private fun showMediaFolder() {
        screen = "media"
        list.removeAllViews()
        val trees = Media.trees(h.prefs)
        treesKey = trees.joinToString("\n")
        if (trees.isEmpty()) {
            title.text = "Mediathek"
            msg("Noch kein Ordner gewählt.\n\nIn den Einstellungen unter „Mediathek“ Ordner hinzufügen, z. B. „Hörspiele“ oder „Musik“ – gern mehrere. Darin können MP3s, Videos, Bilder und PDFs liegen.")
            list.addView(btn("Ordner wählen …", 17f) { h.openSettings(9) }.apply {
                setTextColor(L.onAccent)
                background = GradientDrawable().apply { cornerRadius = dp(22).toFloat(); setColor(h.accent()) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(8)
            })
            return
        }
        if (mediaTree.isNotEmpty() && mediaTree !in trees) { mediaTree = ""; folders.clear() }
        if (folders.isEmpty()) {
            if (trees.size == 1) {
                mediaTree = trees[0]
                val rid = try { Media.rootId(mediaTree) } catch (_: Exception) { "" }
                folders.add(rid to "Mediathek")
            } else {
                // mehrere Ordner: jeder als eigene Kachel
                title.text = "Mediathek"
                val roots = trees.mapNotNull { t ->
                    try {
                        val rid = Media.rootId(t)
                        Media.Item(DocumentsContract.buildDocumentUriUsingTree(android.net.Uri.parse(t), rid), rid, Media.shortName(t),
                            true, DocumentsContract.Document.MIME_TYPE_DIR, 0L) to t
                    } catch (_: Exception) { null }
                }
                val big = h.prefs.getBoolean("mediaBig", true)
                if (big) tiles(roots.map { it.first }) { d -> roots.first { it.first === d }.second }
                else for ((d, t) in roots) row("", "📁  " + d.name, Media.label(t), onClick = { open(d, t) }).minimumHeight = dp(56)
                return
            }
        }
        val tree = mediaTree
        val (docId, name) = folders.last()
        title.text = if (folders.size == 1) (if (trees.size > 1) Media.shortName(tree) else "Mediathek") else name
        scroll.scrollTo(0, 0)
        val cached = Media.cached(a, tree, docId)
        if (cached != null) renderMedia(cached) else msg("Lade …")
        h.io {
            val items = try { Media.list(a, tree, docId) } catch (e: Exception) {
                if (cached == null) h.ui {
                    if (screen != "media") return@ui
                    list.removeAllViews()
                    msg("Ordner nicht lesbar – bitte in den Einstellungen neu wählen.\n(${e.message})")
                }
                return@io
            }
            if (cached != null && Media.sig(cached) == Media.sig(items)) return@io
            h.ui {
                if (screen == "media" && mediaTree == tree && folders.lastOrNull()?.first == docId) {
                    val y = scroll.scrollY
                    renderMedia(items)
                    scroll.post { scroll.scrollTo(0, y) }
                }
            }
        }
    }

    private fun renderMedia(items: List<Media.Item>) {
        list.removeAllViews()
        val dirs = items.filter { it.dir }
        val cover = Media.cover(items)
        val files = items.filter { !it.dir && it !== cover }
        if (items.isEmpty()) msg("Dieser Ordner ist leer.")
        val big = h.prefs.getBoolean("mediaBig", true)
        if (dirs.isNotEmpty()) {
            if (big) tiles(dirs) else for (d in dirs) {
                val rw = row("", "📁  " + d.name, "", onClick = { open(d, mediaTree) })
                rw.minimumHeight = dp(56)
            }
        }
        val audio = files.filter { it.kind == "audio" }
        mediaArt = cover?.uri?.toString() ?: ""
        val pod = Podcast.Pod("media:" + folders.last().first, folders.last().second, "Mediathek", mediaArt)
        val eps = audio.map { epOf(it) }
        val cur = h.current()
        val pending = ArrayList<Pair<Media.Item, () -> Unit>>()
        for (f in files) {
            val icon = when (f.kind) { "audio" -> "♪"; "video" -> "🎬"; "image" -> "🖼"; else -> "📄" }
            val timed = f.kind == "audio" || f.kind == "video"
            var state = ""
            if (f.kind == "audio") {
                val ep = epOf(f)
                val pos = Podcast.pos(h.prefs, ep)
                state = when {
                    cur?.second?.url == ep.url -> "▶ läuft"
                    Podcast.done(h.prefs, ep) -> "✓ gehört"
                    pos > 0 -> "bei " + Podcast.fmtTime(pos)
                    else -> ""
                }
            }
            val known = durMs[f.docId]
            fun label(ms: Long?): String = listOf(
                if (ms == null) "…" else if (ms > 0) Podcast.fmtTime(ms) else "",
                state
            ).filter { it.isNotEmpty() }.joinToString(" · ")
            val info = when {
                timed -> label(known)
                f.kind == "image" -> ""
                else -> Media.sizeLabel(f.size)
            }
            val rw = row("", f.title, info, onClick = {
                when (f.kind) {
                    "audio" -> {
                        val i = audio.indexOf(f)
                        h.setQueue(eps.drop(i + 1))
                        h.play(pod, eps[i])
                        renderMedia(items)
                        refresh()
                    }
                    "video" -> h.playVideo(f.uri, f.title)
                    "image" -> showImage(f)
                    else -> openDoc(f)
                }
            }, onLong = if (f.kind == "audio") ({
                val ep = epOf(f)
                Podcast.setDone(h.prefs, ep, !Podcast.done(h.prefs, ep))
                renderMedia(items)
            }) else null)
            rw.addView(TextView(a).apply {
                text = icon
                textSize = 20f
                setTextColor(fg)
                gravity = Gravity.CENTER
                setPadding(dp(10), 0, dp(4), 0)
            }, 0)
            if (timed && known == null) {
                val tv = rw.findViewWithTag<TextView>("t2")
                if (tv != null) pending.add(f to { tv.text = label(durMs[f.docId]) })
            }
        }
        if (pending.isNotEmpty()) {
            val folder = folders.lastOrNull()?.first
            h.io {
                for ((f, upd) in pending) {
                    if (screen != "media" || folders.lastOrNull()?.first != folder) return@io
                    durMs[f.docId] = try { Media.duration(a, f) } catch (_: Throwable) { 0L }
                    h.ui { if (root != null) upd() }
                }
            }
        }
    }

    private val durMs = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private var mediaArt = ""

    private fun epOf(f: Media.Item) = Podcast.Ep(f.docId, f.title, 0L, f.uri.toString(), (durMs[f.docId] ?: 0L) / 1000, mediaArt)

    private fun open(d: Media.Item, tree: String) {
        if (folders.isEmpty()) mediaTree = tree
        folders.add(d.docId to d.name)
        showMediaFolder()
    }

    /** Große Bild-Kacheln für Unterordner (für Kinder gut zu treffen). */
    private fun tiles(dirs: List<Media.Item>, treeOf: (Media.Item) -> String = { mediaTree }) {
        val cols = if (land) 4 else 2
        val tileH = dp(if (land) 150 else 170)
        var r: LinearLayout? = null
        dirs.forEachIndexed { i, d ->
            if (i % cols == 0) {
                r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
                list.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, tileH).apply { setMargins(0, dp(4), 0, dp(4)) })
            }
            val t = FrameLayout(a).apply {
                background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(tileColor(d.name)) }
                clipToOutline = true
                setOnClickListener { open(d, treeOf(d)) }
            }
            val iv = ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            val ph = TextView(a).apply {
                text = d.name.trim().take(1).uppercase(Locale.GERMANY)
                textSize = 48f
                setTextColor(Color.argb(150, 255, 255, 255))
                gravity = Gravity.CENTER
            }
            t.addView(ph, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            t.addView(iv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            t.addView(TextView(a).apply {
                text = d.name
                textSize = 16f
                setTextColor(Color.WHITE)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(10), dp(6), dp(10), dp(8))
                setBackgroundColor(Color.argb(150, 0, 0, 0))
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
            r!!.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { setMargins(dp(4), 0, dp(4), 0) })
            loadCover(d, iv, treeOf(d))
        }
        val rest = (cols - dirs.size % cols) % cols
        repeat(rest) { r?.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f).apply { setMargins(dp(4), 0, dp(4), 0) }) }
    }

    private fun tileColor(name: String): Int {
        val c = intArrayOf(col("#E4572E"), col("#29A3A3"), col("#F3A712"), col("#6A4C93"), col("#4CAF50"), col("#1E88E5"), col("#D81B60"), col("#8D6E63"))
        return c[Math.abs(name.hashCode()) % c.size]
    }

    private fun loadCover(d: Media.Item, iv: ImageView, tree: String) {
        iv.tag = d.docId
        h.io {
            val u = coverCache[tree + d.docId] ?: run {
                val c = try { Media.cover(Media.listFast(a, tree, d.docId))?.uri } catch (_: Exception) { null }
                (c ?: android.net.Uri.EMPTY).also { coverCache[tree + d.docId] = it }
            }
            val b = if (u == android.net.Uri.EMPTY) null else h.localBitmap(u, 400)
            if (b != null) h.ui { if (iv.tag == d.docId) iv.setImageBitmap(b) }
        }
    }

    private fun openDoc(f: Media.Item) {
        try {
            a.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW)
                .setDataAndType(f.uri, f.mime.ifEmpty { "*/*" })
                .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: Exception) {
            Toast.makeText(a, "Keine App zum Öffnen von „${f.name}“ gefunden", Toast.LENGTH_LONG).show()
        }
    }

    private fun showImage(f: Media.Item) {
        val fr = root ?: return
        val box = FrameLayout(a).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true
            setOnClickListener { closeViewer() }
        }
        val iv = ImageView(a).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        box.addView(iv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        box.addView(btn("✕", 26f) { closeViewer() }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END))
        (fr.parent as? ViewGroup)?.addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        viewer = box
        h.io {
            val b = h.localBitmap(f.uri, 2048)
            h.ui { if (viewer === box) { if (b != null) iv.setImageBitmap(b) else { closeViewer(); openDoc(f) } } }
        }
    }

    private fun closeViewer() {
        viewer?.let { (it.parent as? ViewGroup)?.removeView(it) }
        viewer = null
    }

    // ------------------------------------------------------------ Player-Leiste

    /** Ein Download ist fertig: Startseite aktualisieren. */
    fun downloadsChanged() {
        if (root != null && screen == "home") showHome()
    }

    fun refresh() {
        if (root == null) return
        if (Podcast.progress.isNotEmpty()) updateStatus()
        pbar?.refresh()
    }
}
