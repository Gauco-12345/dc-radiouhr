package de.datacreate.radiouhr

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.Random
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** icon: "" = noch nicht gesucht, "-" = keins gefunden, sonst Bild-URL */
data class DayForecast(
    val label: String, val code: Int, val max: Double, val min: Double, val wind: Double, val rain: Double,
    val sun: Double = Double.NaN, val cat: String? = null
)

data class Station(val name: String, val url: String, val icon: String = "")

class MainActivity : ScaledActivity() {

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newFixedThreadPool(2)
    private val rnd = Random()
    private val icons = ConcurrentHashMap<String, Bitmap>()

    private lateinit var prefs: SharedPreferences
    private lateinit var player: ExoPlayer
    private lateinit var audio: AudioManager

    private lateinit var root: LinearLayout
    private lateinit var clockPanel: LinearLayout
    private lateinit var radioPanel: LinearLayout
    private lateinit var tvTime: TextView
    private lateinit var tvDate: TextView
    private lateinit var tvWeatherIcon: TextView
    private lateinit var tvTemp: TextView
    private lateinit var tvWeatherInfo: TextView
    private lateinit var tvEvents: TextView
    private lateinit var tvStation: TextView
    private lateinit var tvNowPlaying: TextView
    private lateinit var favScroll: HorizontalScrollView
    private lateinit var favRow: LinearLayout
    private lateinit var btnPlay: ImageView
    private lateinit var btnTimer: View
    private lateinit var tvTimerBadge: TextView
    private lateinit var btnNight: View
    private lateinit var btnSettings: ImageView
    private lateinit var btnAdd: ImageView
    private lateinit var btnGear: ImageView
    private lateinit var weatherBox: View
    private lateinit var wxDivider: View
    private lateinit var weatherRow: View
    private lateinit var forecastRow: LinearLayout
    private lateinit var favGrid: LinearLayout
    private lateinit var timerIcon: ImageView
    private lateinit var clockView: ClockView
    private lateinit var dialView: DialView
    private lateinit var skin: Skin
    private var lastForecast: List<DayForecast> = emptyList()
    private lateinit var knob: KnobView
    private lateinit var volSlider: VolumeSlider

    private val stations = mutableListOf<Station>()
    private var current = 0
    private var wantPlaying = false

    // ---- Podcasts
    private var pcMode = false
    private var pcPod: Podcast.Pod? = null
    private var pcEp: Podcast.Ep? = null
    private lateinit var btnPod: ImageView
    private var podPanel: PodcastPanel? = null

    private val podHost = object : PodcastHost {
        override fun skin(): Skin = this@MainActivity.skin
        override fun radioPlay() = playCurrent()
        override fun radioStep(d: Int) {
            if (stations.isEmpty()) return
            val base = if (extStation != null) (if (d > 0) -1 else 0) else current
            extStation = null
            current = ((base + d) % stations.size + stations.size) % stations.size
            playCurrent()
        }
        override fun radioNow(idle: Boolean): RadioNow? {
            if (pcMode || videoMode || (!wantPlaying && !idle)) return null
            val st = curStation() ?: return null
            val t = tvNowPlaying.text.toString().trim()
            val song = if (t.startsWith("Verbinde") || t.startsWith("Keine Verbindung")) "" else t
            return RadioNow(if (wantPlaying) song.ifEmpty { st.name } else st.name, st.name, icons[st.url], wantPlaying)
        }
        override fun radioStop() = stopRadio()
        override val activity: Activity get() = this@MainActivity
        override val prefs: SharedPreferences get() = this@MainActivity.prefs
        override fun io(r: () -> Unit) { this@MainActivity.io.execute { r() } }
        override fun ui(r: () -> Unit) { main.post { r() } }
        override fun bitmap(url: String): Bitmap? = loadBitmap(url)
        override fun play(pod: Podcast.Pod, ep: Podcast.Ep) = playEpisode(pod, ep)
        override fun toggle() = pcToggle()
        override fun seekBy(ms: Long) {
            if (!pcMode) return
            val d = duration()
            player.seekTo((player.currentPosition + ms).coerceIn(0L, if (d > 0) d else Long.MAX_VALUE))
            savePcPos()
        }
        override fun seekTo(ms: Long) {
            if (!pcMode) return
            player.seekTo(ms.coerceAtLeast(0L))
            savePcPos()
        }
        override fun position(): Long = if (pcMode && player.playbackState != Player.STATE_IDLE) player.currentPosition
            else pcEp?.let { Podcast.pos(this@MainActivity.prefs, it) } ?: 0L
        override fun duration(): Long {
            val d = if (pcMode && player.playbackState != Player.STATE_IDLE) player.duration else C.TIME_UNSET
            return if (d != C.TIME_UNSET && d > 0) d else (pcEp?.durationSec ?: 0L) * 1000L
        }
        override fun isPlaying(): Boolean = pcPlaying()
        override fun current(): Pair<Podcast.Pod, Podcast.Ep>? {
            val p = pcPod
            val e = pcEp
            return if (p != null && e != null) p to e else null
        }
        override fun speed(): Float = this@MainActivity.prefs.getFloat("pcSpeed", 1f)
        override fun setSpeed(f: Float) {
            this@MainActivity.prefs.edit().putFloat("pcSpeed", f).apply()
            if (pcMode) player.setPlaybackSpeed(f)
        }
        override fun accent(): Int = skin.accent
        override fun localBitmap(uri: android.net.Uri, max: Int): Bitmap? = decodeLocal(uri, max)
        override fun playVideo(uri: android.net.Uri, title: String) = this@MainActivity.playVideo(uri, title)
        override fun setQueue(q: List<Podcast.Ep>) { mediaQueue = q }
        override fun openSettings(tab: Int) {
            startActivity(Intent(this@MainActivity, SettingsActivity::class.java).putExtra("tab", tab))
        }
    }

    // ================================================================ Mediathek

    private var medPanel: PodcastPanel? = null
    private var mediaQueue: List<Podcast.Ep> = emptyList()
    private var videoMode = false
    private var videoBox: View? = null
    private var videoView: androidx.media3.ui.PlayerView? = null

    // ---- Benachrichtigung „läuft gerade“
    private var nowPlaying: NowPlaying? = null
    private var notifOff = false
    private val notifArt = ConcurrentHashMap<String, Bitmap>()
    private val notifLoading = HashSet<String>()

    private fun notifToggle() {
        notifOff = false
        if (pcMode && pcEp != null) pcToggle() else if (wantPlaying) stopRadio() else playCurrent()
    }

    private fun notifStop() {
        if (pcMode && pcEp != null) { if (pcPlaying()) pcToggle() } else if (wantPlaying) stopRadio()
        notifOff = true
        nowPlaying?.clear()
    }

    private fun artFor(url: String): Bitmap? {
        if (url.isEmpty()) return null
        notifArt[url]?.let { return it }
        if (notifLoading.add(url)) io.execute {
            val b = try {
                if (url.startsWith("content:")) decodeLocal(android.net.Uri.parse(url), 256) else loadBitmap(url)
            } catch (_: Throwable) { null }
            if (b != null) { notifArt[url] = b; main.post { updateNotif() } }
        }
        return null
    }

    private fun updateNotif() {
        val np = nowPlaying ?: return
        if (videoMode) { np.clear(); return }
        val pe = pcEp
        val pp = pcPod
        if (pcMode && pe != null && pp != null) {
            val playing = pcPlaying()
            if (playing) notifOff = false
            val active = !notifOff && player.playbackState != Player.STATE_IDLE
            np.update(active, playing, pe.title, pp.title, if (active) artFor(pe.art.ifEmpty { pp.art }) else null)
        } else if (wantPlaying && curStation() != null) {
            notifOff = false
            val st = curStation()!!
            val t = tvNowPlaying.text.toString().trim()
            val song = if (t.startsWith("Verbinde") || t.startsWith("Keine Verbindung")) "" else t
            np.update(true, true, song.ifEmpty { st.name }, if (song.isEmpty()) "Radio" else st.name, icons[st.url])
        } else np.clear()
    }

    private var lookKey = ""

    private fun refreshPanels() {
        if (pid == "podcast") podPanel?.refresh()
        if (pid == "medien") medPanel?.refresh()
        if (pid == "radio") radioBar2?.refresh()
        updateRadioBar()
        updateNotif()
    }

    // ---- Player-Leiste auf der Radio-Seite (wenn Podcast/MP3 läuft)
    private var radioBar: PlayerBar? = null
    private var radioBarSkin = ""

    private var radioBarLand = false

    private fun updateRadioBar() {
        if (!::root.isInitialized) return
        val land = isLand()
        val want = radioPage && !night && videoBox == null && (land || (pcMode && pcEp != null))
        val fr = frameView() ?: return
        val padB = dp(12).toInt()
        if (!want) {
            radioBar?.let { (it.view.parent as? ViewGroup)?.removeView(it.view) }
            radioBar = null
            if (root.paddingBottom != padB) root.setPadding(root.paddingLeft, root.paddingTop, root.paddingRight, padB)
            return
        }
        var b = radioBar
        if (b == null || radioBarSkin != skin.id || radioBarLand != land) {
            b?.let { (it.view.parent as? ViewGroup)?.removeView(it.view) }
            b = PlayerBar(podHost, land, idleRadio = land)
            radioBar = b
            radioBarSkin = skin.id
            radioBarLand = land
            if (land) {
                // Querformat: links 1/3 Player, rechts 2/3 Radio – wie bei Podcast und Mediathek
                if (root.paddingBottom != padB) root.setPadding(root.paddingLeft, root.paddingTop, root.paddingRight, padB)
                b.view.gravity = Gravity.CENTER
                b.view.background = GradientDrawable().apply {
                    cornerRadius = dp(14)
                    setColor(Look(skin).bar)
                }
                root.addView(b.view, 0, LinearLayout.LayoutParams(PlayerBar.sideWidth(this), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                    rightMargin = dp(10).toInt()
                })
            } else {
                fr.addView(b.view, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
                b.view.addOnLayoutChangeListener { v, _, t, _, bt, _, ot, _, ob ->
                    if (bt - t != ob - ot && radioBar?.view === v) root.setPadding(root.paddingLeft, root.paddingTop, root.paddingRight, v.height + dp(6).toInt())
                }
            }
            updateDots()
        }
        b.refresh()
    }

    private fun isMedia(p: Podcast.Pod?) = p?.feed?.startsWith("media:") == true

    /** Vorschaubild mit Datei-Zwischenspeicher (Cover großer Sammlungen laden schnell). */
    private fun decodeLocal(uri: android.net.Uri, max: Int): Bitmap? {
        val key = uri.toString() + "@" + max
        bmpCache.get(key)?.let { return it }
        return decodeLocalDisk(uri, max)?.also { bmpCache.put(key, it) }
    }

    private fun decodeLocalDisk(uri: android.net.Uri, max: Int): Bitmap? {
        val f = java.io.File(java.io.File(cacheDir, "thumbs").apply { mkdirs() },
            Integer.toHexString((uri.toString() + "@" + max).hashCode()) + ".jpg")
        if (f.exists()) BitmapFactory.decodeFile(f.path)?.let { return it }
        val b = decodeLocalRaw(uri, max) ?: return null
        try { f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) } } catch (_: Exception) { }
        return b
    }

    private fun decodeLocalRaw(uri: android.net.Uri, max: Int): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        var sample = 1
        while (o.outWidth / sample > max || o.outHeight / sample > max) sample *= 2
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
    } catch (_: Throwable) { null }

    private fun openMedia() {
        if ("medien" in pages()) showPage("medien", 1) else toast("Mediathek-Seite in den Einstellungen unter „Seiten“ einschalten")
    }

    private fun playVideo(uri: android.net.Uri, title: String) {
        savePcPos()
        if (pcPlaying()) player.pause()
        main.removeCallbacks(retry)
        wantPlaying = false
        videoMode = true
        player.setMediaItem(MediaItem.fromUri(uri))
        player.prepare()
        player.setPlaybackSpeed(1f)
        player.volume = 1f
        player.play()
        val box = android.widget.FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true
        }
        val pv = androidx.media3.ui.PlayerView(this).apply {
            this.player = this@MainActivity.player
            useController = true
            keepScreenOn = true
            setShowNextButton(false)
            setShowPreviousButton(false)
        }
        box.addView(pv, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        box.addView(TextView(this).apply {
            text = "✕"
            textSize = 26f
            setTextColor(Color.WHITE)
            setShadowLayer(6f, 0f, 0f, Color.BLACK)
            val p = dp(14).toInt()
            setPadding(p, p, p, p)
            setOnClickListener { closeVideo() }
        }, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END))
        box.addView(TextView(this).apply {
            text = title
            textSize = 16f
            setTextColor(Color.WHITE)
            setShadowLayer(6f, 0f, 0f, Color.BLACK)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            val p = dp(16).toInt()
            setPadding(p, p, dp(64).toInt(), p)
        }, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        overlayRoot().addView(box, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        videoBox = box
        videoView = pv
    }

    private fun closeVideo() {
        videoView?.player = null
        videoView = null
        videoBox?.let { (it.parent as? ViewGroup)?.removeView(it) }
        videoBox = null
        if (videoMode) {
            videoMode = false
            player.stop()
            player.clearMediaItems()
        }
        Perf.time("showStationName()") { showStationName() }
        updatePlayButton()
        refreshPanels()
    }

    // ================================================================ Seiten (wischen)

    private var pid = "uhr"
    private var radioPage = false
    private var weatherPage: WeatherPage? = null
    private var dots: LinearLayout? = null
    private var swipeX = 0f
    private var swipeY = 0f
    private var swipeOk = false
    private var swipeT = 0L

    private fun frameView() = findViewById<android.widget.FrameLayout>(R.id.frame)

    private fun pages() = Pages.active(prefs)

    // ================================================================ Seiten (echtes Wischen)

    private lateinit var pager: Pager

    private fun overlayRoot(): android.widget.FrameLayout = findViewById(android.R.id.content)

    /** Startseite (Uhr) wird zur ersten Seite im Pager; weitere Seiten bekommen eigene Bereiche. */
    private fun setupPager() {
        val fr = frameView()
        val content = fr.parent as ViewGroup
        val lp = fr.layoutParams
        content.removeView(fr)
        pager = Pager(this)
        pager.container("uhr").addView(fr, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        content.addView(pager, 0, lp)
        pager.blocks = { x, y, dir -> pageBlocked(x, y, dir) }
        pager.onNeed = { id -> ensurePage(id) }
        pager.onPage = { id -> pageChanged(id) }
    }

    private fun pageBlocked(x: Float, y: Float, dir: Int): Boolean {
        if (night || alarming || alarmOverlay != null || videoBox != null || !prefs.getBoolean("pagesOn", true)) return true
        return blocksSwipe(pager.container(pager.current), x, y, dir)
    }

    /** Inhalt einer Seite aufbauen (einmalig; danach bleibt er erhalten). */
    private fun ensurePage(id: String) = Perf.time("ensurePage $id") { ensurePageInner(id) }

    private fun ensurePageInner(id: String) {
        when (id) {
            "podcast" -> {
                val p = podPanel ?: PodcastPanel(podHost).also { podPanel = it }
                if (!p.visible) p.show(pager.container("podcast"))
            }
            "medien" -> {
                val m = medPanel ?: PodcastPanel(podHost, media = true).also { medPanel = it }
                if (!m.visible) m.show(pager.container("medien"))
            }
            "wetter" -> if (weatherPage == null) {
                val wp = WeatherPage(this, showBack = false) { showPage("uhr", -1) }
                weatherPage = wp
                pager.container("wetter").addView(wp.scroll, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
            "radio" -> if (!radioBuilt) buildRadioPage()
        }
    }

    private fun pageChanged(id: String) {
        pid = id
        ensurePage(id)
        if (id == "podcast") podPanel?.refresh()
        if (id == "medien") medPanel?.refresh()
        if (id == "radio") { radioBar2?.refresh(); buildCatList() }
        // Nachbarn vorbereiten, damit beim Ziehen sofort etwas zu sehen ist
        val act = pages()
        val i = act.indexOf(id)
        // nacheinander und erst, wenn die App ruhig ist – schont langsame Geräte beim Start
        if (i >= 0 && act.size > 1) {
            main.postDelayed({ ensurePage(act[(i + 1) % act.size]) }, 1500)
            main.postDelayed({ ensurePage(act[(i - 1 + act.size) % act.size]) }, 2500)
        }
        updateDots()
    }

    /** Zeigt eine Seite (uhr, radio, podcast, medien, wetter). dir != 0: gleitet hinüber. */
    private fun showPage(id0: String, dir: Int = 0) {
        val id = if (id0 in pages()) id0 else "uhr"
        if (night && id != "uhr") setNight(false)
        Perf.time("pager.setPages(pages())") { pager.setPages(pages()) }
        ensurePage(id)
        pager.show(id, dir != 0)
    }

    private fun stepPage(d: Int) {
        val act = pages()
        if (act.size < 2) return
        val i = act.indexOf(pid).coerceAtLeast(0)
        showPage(act[((i + d) % act.size + act.size) % act.size], d)
    }

    private fun updateDots() {
        val fr = overlayRoot()
        var d = dots
        if (d == null) {
            d = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            dots = d
        }
        (d.parent as? ViewGroup)?.removeView(d)
        d.removeAllViews()
        val act = pages()
        if (night || !prefs.getBoolean("pagesOn", true) || act.size < 2 || videoBox != null) return
        val c = skin.fg
        val cur = act.indexOf(pid)
        for ((n, id) in act.withIndex()) {
            val v = View(this)
            val sz = dp(if (n == cur) 9 else 7).toInt()
            v.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(if (n == cur) 230 else 90, Color.red(c), Color.green(c), Color.blue(c)))
            }
            v.setOnClickListener { showPage(id, if (n > cur) 1 else -1) }
            val pad = dp(5).toInt()
            d.addView(v, LinearLayout.LayoutParams(sz, sz).apply { setMargins(pad, pad, pad, pad) })
        }
        fr.addView(d, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(2).toInt() })
    }

    /** Ist unter dem Finger ein Element, das selbst seitlich gezogen wird? Dann kein Seitenwechsel. */
    /** Braucht an dieser Stelle ein Regler oder eine seitlich scrollende Leiste das Ziehen? */
    private fun blocksSwipe(v: View, x: Float, y: Float, dir: Int): Boolean {
        if (v.visibility != View.VISIBLE) return false
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        if (x < loc[0] || y < loc[1] || x > loc[0] + v.width || y > loc[1] + v.height) return false
        if (v.tag == "noswipe") return true
        if (v is android.widget.SeekBar || v is VolumeSlider || v is KnobView || v is DialView || v is EditText) return true
        if (v is android.widget.HorizontalScrollView && v.canScrollHorizontally(dir)) return true
        if (v is ViewGroup) for (n in v.childCount - 1 downTo 0) if (blocksSwipe(v.getChildAt(n), x, y, dir)) return true
        return false
    }

    // ================================================================ Podcasts automatisch laden

    private fun onWifi(): Boolean {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        return if (Build.VERSION.SDK_INT >= 23) {
            val n = cm.activeNetwork ?: return false
            val c = cm.getNetworkCapabilities(n) ?: return false
            c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
        } else {
            @Suppress("DEPRECATION")
            cm.activeNetworkInfo?.type == android.net.ConnectivityManager.TYPE_WIFI
        }
    }

    /** Neue Folgen der Abos herunterladen und Gehörtes aufräumen (stündlich). */
    private fun podcastAuto(force: Boolean = false) {
        val mode = prefs.getString("pcAuto", "off") ?: "off"
        if (!force && System.currentTimeMillis() - prefs.getLong("pcAutoLast", 0L) < 55 * 60_000L) return
        prefs.edit().putLong("pcAutoLast", System.currentTimeMillis()).apply()
        if (prefs.getBoolean("pcAutoDelete", false)) {
            for ((_, ep) in Podcast.downloads(this, prefs)) {
                if (Podcast.done(prefs, ep) && pcEp?.url != ep.url) Podcast.deleteDownload(this, prefs, ep)
            }
        }
        if (mode == "off" || (mode == "wifi" && !onWifi())) return
        val n = prefs.getInt("pcAutoCount", 1)
        val subs = Podcast.subs(prefs)
        if (subs.isEmpty()) return
        io.execute {
            for (sub in subs) {
                val res = try { Podcast.feed(this, sub.feed, force = true) } catch (_: Exception) { null } ?: continue
                val pod = if (res.first.art.isEmpty()) sub else res.first
                for (ep in res.second.take(n)) {
                    if (!Podcast.done(prefs, ep) && !Podcast.isDownloaded(this, ep) && !Podcast.progress.containsKey(ep.url)) {
                        Podcast.download(this, prefs, pod, ep) { }
                    }
                }
            }
        }
    }

    private fun pcPlaying() = pcMode && player.playWhenReady &&
        player.playbackState != Player.STATE_ENDED && player.playbackState != Player.STATE_IDLE

    private fun anyPlaying() = wantPlaying || pcPlaying() || videoMode

    private fun savePcPos() {
        val ep = pcEp ?: return
        if (pcMode && player.playbackState != Player.STATE_IDLE && player.currentPosition > 0) Podcast.setPos(prefs, ep, player.currentPosition)
    }

    private fun loadEpisode(start: Boolean) {
        val ep = pcEp ?: return
        wantPlaying = false
        main.removeCallbacks(retry)
        pcMode = true
        prefs.edit().putBoolean("pcMode", true).apply()
        val local = Podcast.localFile(this, ep)
        player.setMediaItem(if (Podcast.isDownloaded(this, ep)) MediaItem.fromUri(android.net.Uri.fromFile(local)) else MediaItem.fromUri(ep.url))
        player.prepare()
        val pos = Podcast.pos(prefs, ep)
        if (pos > 0 && !Podcast.done(prefs, ep)) player.seekTo(pos)
        player.setPlaybackSpeed(prefs.getFloat("pcSpeed", 1f))
        player.volume = 1f
        if (start) player.play()
        Perf.time("showStationName()") { showStationName() }
    }

    private fun playEpisode(pod: Podcast.Pod, ep: Podcast.Ep) {
        if (videoBox != null) closeVideo()
        videoMode = false
        savePcPos()
        if (!isMedia(pod)) mediaQueue = emptyList()
        pcPod = pod
        pcEp = ep
        Podcast.saveLast(prefs, pod, ep)
        if (Podcast.done(prefs, ep)) Podcast.setDone(prefs, ep, false)
        loadEpisode(true)
    }

    private fun pcToggle() {
        if (pcEp == null) return
        if (pcPlaying()) {
            player.pause()
            savePcPos()
        } else if (!pcMode || player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) {
            loadEpisode(true)
        } else {
            player.play()
        }
        Perf.time("showStationName()") { showStationName() }
        refreshPanels()
    }

    private fun openPodcasts() {
        if ("podcast" in pages()) showPage("podcast", 1) else toast("Podcast-Seite in den Einstellungen unter „Seiten“ einschalten")
    }

    private var night = false
    private var lastAutoNight: Boolean? = null
    private var lastMinute = -1
    private var sleepAt = 0L

    private val timeFmt = SimpleDateFormat("HH:mm", Locale.GERMANY)
    private val dateFmt = SimpleDateFormat("EEEE, d. MMMM", Locale.GERMANY)
    private val dlgTheme = android.R.style.Theme_Material_Dialog_Alert
    private val accent = Color.parseColor("#FF8A3D")

    // ================================================================ Lebenszyklus

    override fun onCreate(savedInstanceState: Bundle?) {
        if (intent?.getBooleanExtra("diag", false) == true) {
            android.os.StrictMode.setThreadPolicy(android.os.StrictMode.ThreadPolicy.Builder()
                .detectDiskReads().detectDiskWrites().detectNetwork().detectCustomSlowCalls().penaltyLog().build())
        }
        super.onCreate(savedInstanceState)
        Perf.time("setContentView") { setContentView(R.layout.activity_main) }
        setupPager()
        @Suppress("DEPRECATION")
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
        )
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        volumeControlStream = AudioManager.STREAM_MUSIC

        prefs = getSharedPreferences("radiouhr", MODE_PRIVATE)
        audio = getSystemService(AUDIO_SERVICE) as AudioManager

        root = findViewById(R.id.root)
        clockPanel = findViewById(R.id.clockPanel)
        radioPanel = findViewById(R.id.radioPanel)
        tvTime = findViewById(R.id.tvTime)
        tvTime.ellipsize = null
        tvDate = findViewById(R.id.tvDate)
        tvWeatherIcon = findViewById(R.id.tvWeatherIcon)
        tvTemp = findViewById(R.id.tvTemp)
        tvWeatherInfo = findViewById(R.id.tvWeatherInfo)
        tvEvents = findViewById(R.id.tvEvents)
        tvStation = findViewById(R.id.tvStation)
        tvNowPlaying = findViewById(R.id.tvNowPlaying)
        favScroll = findViewById(R.id.favScroll)
        favRow = findViewById(R.id.favRow)
        btnPlay = findViewById(R.id.btnPlay)
        btnTimer = findViewById(R.id.btnTimer)
        tvTimerBadge = findViewById(R.id.tvTimerBadge)
        btnNight = findViewById(R.id.btnNight)
        weatherRow = findViewById(R.id.weatherRow)
        forecastRow = findViewById(R.id.forecastRow)
        favGrid = findViewById(R.id.favGrid)
        timerIcon = findViewById(R.id.timerIcon)
        clockView = findViewById(R.id.clockView)
        dialView = findViewById(R.id.dialView)
        dialView.onPick = { i -> stationClick(i) }
        clockView.setOnClickListener { setNight(!night) }
        skin = loadSkin()


        Perf.time("setupPlayer()") { setupPlayer() }
        nowPlaying = try {
            NowPlaying(this, toggleCb = { notifToggle() }, stopCb = { notifStop() })
        } catch (_: Exception) { null }
        Perf.time("loadStations()") { loadStations() }
        Perf.time("setupCats()") { setupCats() }
        Podcast.last(prefs)?.let { (p, e) ->
            pcPod = p
            pcEp = e
            pcMode = prefs.getBoolean("pcMode", false)
        }
        btnPod = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            isClickable = true
            setOnClickListener { openPodcasts() }
            setOnLongClickListener { openMedia(); true }
        }

        btnPlay.setOnClickListener { if (wantPlaying) stopRadio() else playCurrent() }
        tvStation.setOnClickListener {
            if (pcMode && pcEp != null) pcToggle() else if (wantPlaying) stopRadio() else playCurrent()
        }
        tvStation.setOnLongClickListener {
            if (pcMode && pcEp != null) { if (isMedia(pcPod)) openMedia() else openPodcasts() } else showStations()
            true
        }
        volSlider = findViewById(R.id.volSlider)
        volSlider.onChange = { v ->
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(v * max), 0)
        }
        knob = findViewById(R.id.knob)
        knob.onChange = { v ->
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(v * max), 0)
        }
        syncKnob()
        btnTimer.setOnClickListener { showTimer() }
        btnNight.setOnClickListener { setNight(!night) }
        btnSettings = findViewById(R.id.btnSettings)
        btnSettings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        btnGear = findViewById(R.id.btnGear)
        btnGear.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        weatherBox = findViewById(R.id.weatherBox)
        wxDivider = findViewById(R.id.wxDivider)
        weatherBox.setOnClickListener { startActivity(Intent(this, WeatherActivity::class.java)) }
        tvTemp.setOnClickListener { startActivity(Intent(this, WeatherActivity::class.java)) }
        btnAdd = findViewById(R.id.btnAdd)
        btnAdd.setOnClickListener {
            // Sender hinzufügen = Suche auf der Radio-Seite (überall dieselbe Suche)
            if ("radio" in pages()) { showPage("radio", 1); main.postDelayed({ if (radioBuilt) radioSearchOpen() }, 350) } else showStations()
        }
        clockPanel.setOnClickListener { setNight(!night) }
        root.setOnClickListener { if (night) setNight(false) }

        Perf.time("showStationName()") { showStationName() }
        Perf.time("loadIcons()") { loadIcons() }
        Perf.time("applyOrientation(resources.configuration)") { applyOrientation(resources.configuration) }
        setNight(false)
        askPermissionsIfNeeded()

        if (prefs.getBoolean("autoplay", false) && stations.isNotEmpty() && intent?.action != Alarms.ACTION) playCurrent()
        Perf.time("Alarms.schedule(this)") { Alarms.schedule(this) }
        Perf.time("updateNextAlarm()") { updateNextAlarm() }
        if (intent?.action == Alarms.ACTION) main.post { fireAlarm() }
        main.postDelayed({ showLastCrash() }, 800)
        main.postDelayed({ autoUpdateCheck() }, 20_000L)
        main.postDelayed({ podcastAuto(force = true) }, 30_000L)
        val sp = intent?.getStringExtra("page") ?: prefs.getString("startPage", "uhr") ?: "uhr"
        Perf.time("pager.setPages(pages())") { pager.setPages(pages()) }
        if (intent?.action != Alarms.ACTION) main.post { showPage(sp) } else main.post { updateDots() }
    }

    override fun onResume() {
        val t0 = android.os.SystemClock.uptimeMillis()
        super.onResume()
        hideSystemUi()
        skin = loadSkin()
        if (lookKey.isNotEmpty() && lookKey != skin.id) {
            podPanel?.let { if (it.visible) it.relayout(pager.container("podcast")) }
            medPanel?.let { if (it.visible) it.relayout(pager.container("medien")) }
            weatherPage?.restyle()
            if (radioBuilt) buildRadioPage()
        }
        lookKey = skin.id
        Perf.time("updateNextAlarm()") { updateNextAlarm() }
        Perf.time("Alarms.schedule(this)") { Alarms.schedule(this) }
        lastAutoNight = null
        Perf.time("applyLook()") { applyLook() }
        if (night) setNight(true)
        Perf.time("checkAutoNight") { checkAutoNight(Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) }
        Perf.time("showWeather") { showWeather(prefs.getString("wxPlaceName", placeName()) ?: placeName()) }
        main.removeCallbacks(tick)
        main.post(tick)
        main.removeCallbacks(weatherLoop)
        main.post(weatherLoop)
        Perf.time("loadEvents()") { loadEvents() }
        // Seiten können in den Einstellungen ein-/ausgeschaltet worden sein
        Perf.time("pager.setPages(pages())") { pager.setPages(pages()) }
        if (pid !in pages()) showPage("uhr")
        else {
            medPanel?.let { if (it.visible && it.mediaStale()) it.relayout(pager.container("medien")) }
            main.post { updateDots() }
        }
        android.util.Log.i("RadiouhrPerf", "onResume gesamt ${android.os.SystemClock.uptimeMillis() - t0}ms")
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(tick)
        main.removeCallbacks(weatherLoop)
        savePcPos()
        // Radio läuft bewusst weiter
    }

    /** Einmal am Tag prüfen, ob es eine neue Version gibt, und kurz darauf hinweisen. */
    private fun autoUpdateCheck() {
        if (System.currentTimeMillis() - prefs.getLong("updChecked", 0L) < 20 * 3600_000L) return
        prefs.edit().putLong("updChecked", System.currentTimeMillis()).apply()
        io.execute {
            val res = try { Updater.latest() } catch (_: Exception) { null } ?: return@execute
            if (res.first > Updater.installedCode(this) && prefs.getLong("updNotified", 0L) != res.first) {
                prefs.edit().putLong("updNotified", res.first).apply()
                main.post {
                    Toast.makeText(this, "Neue Version ${res.second} verfügbar – Zahnrad → Sichern & Update", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showLastCrash() {
        val txt = prefs.getString("lastCrash", null) ?: return
        val tv = TextView(this).apply {
            text = txt
            textSize = 11f
            setTextColor(Color.WHITE)
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            val p = dp(16).toInt()
            setPadding(p, p, p, p)
        }
        val sv = android.widget.ScrollView(this)
        sv.addView(tv)
        AlertDialog.Builder(this, dlgTheme)
            .setTitle("Die App ist zuletzt abgestürzt")
            .setView(sv)
            .setPositiveButton("Kopieren") { _, _ ->
                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("Absturz", txt))
                Toast.makeText(this, "Kopiert – bitte an Claude schicken", Toast.LENGTH_LONG).show()
                prefs.edit().remove("lastCrash").apply()
            }
            .setNegativeButton("Löschen") { _, _ -> prefs.edit().remove("lastCrash").apply() }
            .show()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val p = podPanel
        val m = medPanel
        if (videoBox != null) closeVideo()
        else if (pid == "radio") { radioBack() }
        else if (pid == "wetter") { }
        else if (pid == "medien" && m != null) m.back()
        else if (pid == "podcast" && p != null) p.back() else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == Alarms.ACTION) fireAlarm()
    }

    // ================================================================ Radiowecker

    private var alarming = false
    private var nextAlarmLabel = ""
    private var ringtone: android.media.Ringtone? = null
    private var alarmOverlay: View? = null
    private var fadeStart = 0L

    private fun updateNextAlarm() {
        val n = Alarms.next(prefs)
        nextAlarmLabel = if (n != null && n.first - System.currentTimeMillis() < 24 * 3600_000L) "   ⏰ " + timeFmt.format(Date(n.first)) else ""
    }

    private fun fireAlarm() {
        val minuteKey = System.currentTimeMillis() / 60_000L
        if (prefs.getLong("lastFire", 0L) == minuteKey || alarming) return
        prefs.edit().putLong("lastFire", minuteKey).apply()
        val due = Alarms.dueNow(prefs)
        var url = prefs.getString("snoozeStation", "") ?: ""
        if (due != null) {
            url = due.station
            if (due.days and Days.ALL == 0) {
                val list = Alarms.load(prefs)
                list.firstOrNull { it.id == due.id }?.on = false
                Alarms.save(this, prefs, list)
            }
        }
        prefs.edit().putLong("snoozeAt", 0L).apply()
        Perf.time("Alarms.schedule(this)") { Alarms.schedule(this) }
        Perf.time("updateNextAlarm()") { updateNextAlarm() }
        startAlarm(url)
    }

    private val fadeStep = object : Runnable {
        override fun run() {
            val fade = prefs.getInt("alarmFade", 60) * 1000L
            val f = if (fade <= 0) 1f else ((System.currentTimeMillis() - fadeStart).toFloat() / fade).coerceIn(0.05f, 1f)
            player.volume = f
            if (f < 1f && alarming) main.postDelayed(this, 500)
        }
    }

    private val alarmFallback = Runnable {
        if (alarming && !player.isPlaying) {
            try {
                val uri = android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM)
                    ?: android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION)
                ringtone = android.media.RingtoneManager.getRingtone(this, uri)
                ringtone?.play()
                tvNowPlaying.text = "Sender nicht erreichbar – Weckton"
            } catch (_: Exception) { }
        }
    }

    private val alarmAutoEnd = Runnable { if (alarming) endAlarm(stopRadio = true) }

    private fun startAlarm(url: String) {
        if (videoBox != null) closeVideo()
        if (pid != "uhr") showPage("uhr")
        alarming = true
        main.removeCallbacks(backToNight)
        if (night) setNight(false)
        val idx = stations.indexOfFirst { it.url == url }
        if (idx >= 0) current = idx
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(max * prefs.getInt("alarmVol", 50) / 100f).coerceAtLeast(1), 0)
        fadeStart = System.currentTimeMillis()
        player.volume = if (prefs.getInt("alarmFade", 60) > 0) 0.05f else 1f
        playCurrent()
        main.removeCallbacks(fadeStep)
        main.post(fadeStep)
        main.removeCallbacks(alarmFallback)
        main.postDelayed(alarmFallback, 30_000L)
        main.removeCallbacks(alarmAutoEnd)
        val end = prefs.getInt("alarmEnd", 60)
        if (end > 0) main.postDelayed(alarmAutoEnd, end * 60_000L)
        showAlarmOverlay()
    }

    private fun endAlarm(stopRadio: Boolean) {
        alarming = false
        main.removeCallbacks(fadeStep)
        main.removeCallbacks(alarmFallback)
        main.removeCallbacks(alarmAutoEnd)
        try { ringtone?.stop() } catch (_: Exception) { }
        ringtone = null
        player.volume = 1f
        if (stopRadio) stopRadio()
        alarmOverlay?.let { (it.parent as? ViewGroup)?.removeView(it) }
        alarmOverlay = null
        syncKnob()
    }

    private fun snooze() {
        val min = prefs.getInt("snoozeMin", 9)
        val url = stations.getOrNull(current)?.url ?: ""
        endAlarm(stopRadio = true)
        val at = System.currentTimeMillis() + min * 60_000L
        prefs.edit().putLong("snoozeAt", at).putString("snoozeStation", url).apply()
        Perf.time("Alarms.schedule(this)") { Alarms.schedule(this) }
        Perf.time("updateNextAlarm()") { updateNextAlarm() }
        tvNowPlaying.visibility = View.VISIBLE
        tvNowPlaying.text = "Schlummern bis " + timeFmt.format(Date(at))
    }

    private fun showAlarmOverlay() {
        alarmOverlay?.let { (it.parent as? ViewGroup)?.removeView(it) }
        val frame = overlayRoot()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.argb(235, 0, 0, 0))
            isClickable = true
            val p = dp(24).toInt()
            setPadding(p, p, p, p)
        }
        fun tv(t: String, sp: Float, color: Int) = TextView(this).apply {
            text = t
            textSize = sp
            setTextColor(color)
            gravity = Gravity.CENTER
        }
        box.addView(tv("⏰  Guten Morgen", 22f, skin.accent))
        box.addView(tv(timeFmt.format(Date()), 72f, Color.WHITE).apply { typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL) })
        box.addView(tv(stations.getOrNull(current)?.name ?: "", 18f, col("#BBBBBB")))
        fun big(t: String, fill: Int, txt: Int, onClick: () -> Unit) = TextView(this).apply {
            text = t
            textSize = 20f
            setTextColor(txt)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dp(18)
                setColor(fill)
            }
            setOnClickListener { onClick() }
        }
        val lp = { LinearLayout.LayoutParams(dp(300).toInt(), dp(64).toInt()).apply { topMargin = dp(14).toInt() } }
        box.addView(View(this), LinearLayout.LayoutParams(1, dp(16).toInt()))
        box.addView(big("Schlummern  ·  ${prefs.getInt("snoozeMin", 9)} min", skin.accent, Color.BLACK) { snooze() }, lp())
        box.addView(big("Radio weiterhören", col("#333333"), Color.WHITE) { endAlarm(stopRadio = false) }, lp())
        box.addView(big("Aus", col("#333333"), Color.WHITE) { endAlarm(stopRadio = true) }, lp())
        frame.addView(box, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        alarmOverlay = box
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        try { nowPlaying?.release() } catch (_: Exception) { }
        player.release()
        io.shutdownNow()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        podPanel?.let { if (it.visible) it.relayout(pager.container("podcast")) }
        medPanel?.let { if (it.visible) it.relayout(pager.container("medien")) }
        if (radioBuilt) main.post { buildRadioPage() }
        weatherPage?.relayout()
        main.post { updateDots() }
        applyOrientation(newConfig)
        updateRadioBar()
        buildFavorites()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            or View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
    }

    // ================================================================ Berechtigungen

    private fun hasPerm(p: String): Boolean =
        Build.VERSION.SDK_INT < 23 || checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun hasLocationPerm() =
        hasPerm(Manifest.permission.ACCESS_COARSE_LOCATION) || hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun askPermissionsIfNeeded() {
        if (Build.VERSION.SDK_INT < 23) return
        val need = mutableListOf<String>()
        if (prefs.getBoolean("useGps", true) && !hasLocationPerm()) {
            need.add(Manifest.permission.ACCESS_COARSE_LOCATION)
            need.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (prefs.getBoolean("showEvents", true) && !hasPerm(Manifest.permission.READ_CALENDAR)) {
            need.add(Manifest.permission.READ_CALENDAR)
        }
        if (Build.VERSION.SDK_INT >= 33 && !hasPerm(Manifest.permission.POST_NOTIFICATIONS) && !prefs.getBoolean("askedNotif", false)) {
            prefs.edit().putBoolean("askedNotif", true).apply()
            need.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshWeather()
        Perf.time("loadEvents()") { loadEvents() }
    }

    // ================================================================ Layout

    private fun applyOrientation(cfg: Configuration) {
        val dm = resources.displayMetrics
        val ts: Float
        val availH: Float
        if (cfg.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            root.orientation = LinearLayout.HORIZONTAL
            clockPanel.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.3f)
            radioPanel.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                leftMargin = dp(8).toInt()
            }
            val panelW = dm.widthPixels * 0.55f
            ts = skin.clockScale * (if (night) minOf(dm.widthPixels / 2.7f, dm.heightPixels * 0.7f)
            else minOf(panelW / 2.55f, dm.heightPixels * 0.42f))
            availH = dm.heightPixels * (if (night) 0.92f else 0.86f)
        } else {
            root.orientation = LinearLayout.VERTICAL
            clockPanel.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            radioPanel.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8).toInt() }
            ts = skin.clockScale * dm.widthPixels / (if (night) 2.5f else 2.6f)
            availH = dm.heightPixels * (if (night) 0.85f else 0.55f)
        }
        if (radioPage && !night) {
            // Radio-Seite: Radiobereich über den ganzen Bildschirm
            clockPanel.visibility = View.GONE
            radioPanel.layoutParams = if (cfg.orientation == Configuration.ORIENTATION_LANDSCAPE)
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            else LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        } else {
            clockPanel.visibility = View.VISIBLE
        }
        tvTime.setTextSize(TypedValue.COMPLEX_UNIT_PX, ts)
        arrangeControls(cfg.orientation == Configuration.ORIENTATION_LANDSCAPE)
        val ch = when (skin.clock) {
            ClockStyle.CUCKOO -> availH
            ClockStyle.ANALOG_BRAUN, ClockStyle.ANALOG_WOOD, ClockStyle.STATION, ClockStyle.KIDS -> minOf(ts * 2.1f, availH)
            else -> minOf(ts * 1.3f, availH)
        }
        baseTs = ts
        baseCh = ch.toInt()
        refitClock()
    }

    private var fitPending = 0
    private var baseTs = 0f
    private var baseCh = 0

    /** Uhr auf Grundgröße setzen und bei Platzmangel verkleinern. */
    private fun refitClock() {
        if (baseTs <= 0f) return
        tvTime.setTextSize(TypedValue.COMPLEX_UNIT_PX, baseTs)
        clockView.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, baseCh)
        fitPending = 0
        clockPanel.removeCallbacks(fitClock)
        clockPanel.post(fitClock)
    }

    /** Passt die Uhr nicht mehr hin (Wetter, Termine …), wird sie verkleinert. */
    private val fitClock: Runnable = object : Runnable {
        override fun run() {
            try {
                fit()
            } catch (e: Exception) {
                android.util.Log.e("Radiouhr", "fitClock", e)
            }
        }

        private fun fit() {
            if (clockPanel.height <= 0 || fitPending > 4) return
            var used = 0
            for (i in 0 until clockPanel.childCount) {
                val c = clockPanel.getChildAt(i)
                if (c.visibility == View.GONE) continue
                val lp = c.layoutParams as? LinearLayout.LayoutParams
                used += c.measuredHeight + (lp?.topMargin ?: 0) + (lp?.bottomMargin ?: 0)
            }
            // Breite: Ziffern-Uhr darf nicht abgeschnitten werden
            if (tvTime.visibility == View.VISIBLE) {
                val availW = clockPanel.width - clockPanel.paddingLeft - clockPanel.paddingRight - dp(8)
                val need = tvTime.paint.measureText("88:88") + tvTime.paddingLeft + tvTime.paddingRight
                if (availW > 0 && need > availW) {
                    tvTime.setTextSize(TypedValue.COMPLEX_UNIT_PX, tvTime.textSize * availW / need)
                    fitPending++
                    clockPanel.post(this)
                    return
                }
            }
            val avail = clockPanel.height - clockPanel.paddingTop - clockPanel.paddingBottom
            val over = used - avail
            if (over <= dp(2)) return
            fitPending++
            if (tvTime.visibility == View.VISIBLE) {
                val h = tvTime.measuredHeight.coerceAtLeast(1)
                val f = ((h - over).toFloat() / h).coerceIn(0.3f, 1f)
                tvTime.setTextSize(TypedValue.COMPLEX_UNIT_PX, tvTime.textSize * f)
            } else {
                val lp = clockView.layoutParams
                lp.height = (clockView.measuredHeight - over).coerceAtLeast(dp(60).toInt())
                clockView.layoutParams = lp
            }
            clockPanel.post(this)
        }
    }

    /** Timer und ＋ in derselben Spalte wie der Lautstärke-Schieber (oben die Tasten, darunter der Schieber). */
    @Suppress("UNUSED_PARAMETER")
    private fun arrangeControls(land: Boolean) {
        try {
            arrangeControlsInner(land)
        } catch (e: Exception) {
            android.util.Log.e("Radiouhr", "arrangeControls", e)
        }
    }

    private fun arrangeControlsInner(land: Boolean) {
        val row = findViewById<LinearLayout>(R.id.controlRow)
        val side = findViewById<LinearLayout>(R.id.sideCol)
        for (v in listOf<View>(btnTimer, btnAdd)) (v.parent as? ViewGroup)?.removeView(v)
        side.orientation = LinearLayout.VERTICAL
        side.gravity = Gravity.CENTER_HORIZONTAL
        val size = bdp(40)
        val m = dp(3).toInt()
        val pad = bdp(9)
        timerIcon.setPadding(pad, pad, pad, pad)
        btnAdd.setPadding(pad, pad, pad, pad)
        side.addView(btnTimer, 0, LinearLayout.LayoutParams(size, size).apply { setMargins(0, m, 0, m) })
        side.addView(btnAdd, 1, LinearLayout.LayoutParams(size, size).apply { setMargins(0, m, 0, m) })
        (btnPod.parent as? ViewGroup)?.removeView(btnPod)
        btnPod.setPadding(pad, pad, pad, pad)
        side.addView(btnPod, 2, LinearLayout.LayoutParams(size, size).apply { setMargins(0, m, 0, m) })
        volSlider.layoutParams = LinearLayout.LayoutParams(maxOf(dp(40).toInt(), size), 0, 1f).apply { topMargin = m }
        findViewById<View>(R.id.radioMain).layoutParams = LinearLayout.LayoutParams(0,
            if (land || radioPage) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        // genug Höhe für Tasten + Schieber
        radioPanel.minimumHeight = if (land || radioPage) 0 else dp(210).toInt()
        row.visibility = View.GONE
        // Querformat: Zahnrad oben in dieser Spalte (überdeckt dann nichts), Hochformat: oben rechts in der Ecke
        (btnGear.parent as? ViewGroup)?.removeView(btnGear)
        if (land || radioPage) {
            btnGear.setPadding(bdp(8), bdp(8), bdp(8), bdp(8))
            side.addView(btnGear, 0, LinearLayout.LayoutParams(size, size).apply { setMargins(0, 0, 0, m * 2) })
        } else {
            btnGear.setPadding(bdp(11), bdp(11), bdp(11), bdp(11))
            val frame = findViewById<android.widget.FrameLayout>(R.id.frame)
            frame.addView(btnGear, android.widget.FrameLayout.LayoutParams(bdp(44), bdp(44),
                Gravity.TOP or Gravity.END).apply { setMargins(m, m, m, m) })
        }
    }

    private fun dp(v: Int): Float = v * resources.displayMetrics.density

    // ================================================================ Uhr & Nachtmodus

    private val tick = object : Runnable {
        override fun run() = Perf.time("tick") { runTick() }
        fun runTick() {
            val now = Date()
            tvTime.text = timeFmt.format(now)
            tvDate.text = dateFmt.format(now) + nextAlarmLabel

            val cal = Calendar.getInstance()
            clockView.setTime(cal)
            val minute = cal.get(Calendar.MINUTE)
            if (minute != lastMinute) {
                val first = lastMinute == -1
                lastMinute = minute
                // leichtes Verschieben gegen Einbrennen
                clockPanel.translationX = (rnd.nextInt(13) - 6) * dp(1)
                clockPanel.translationY = (rnd.nextInt(13) - 6) * dp(1)
                checkAutoNight(cal.get(Calendar.HOUR_OF_DAY))
                if (!first) loadEvents()
                Perf.time("updateNextAlarm()") { updateNextAlarm() }
                if (!first) podcastAuto()
                if (!first) {
                    val snooze = prefs.getLong("snoozeAt", 0L)
                    if (Alarms.dueNow(prefs) != null || (snooze > 0 && snooze <= System.currentTimeMillis() + 30_000L)) fireAlarm()
                }
            }

            syncKnob()

            if (pcMode) {
                refreshPanels()
                if (cal.get(Calendar.SECOND) % 15 == 0 && player.isPlaying) savePcPos()
            }

            if (sleepAt > 0) {
                val left = sleepAt - System.currentTimeMillis()
                if (left <= 0) {
                    sleepAt = 0
                    stopRadio()
                    tvTimerBadge.text = ""
                } else {
                    tvTimerBadge.text = "${(left / 60000) + 1}′"
                }
            }
            main.postDelayed(this, 1000 - System.currentTimeMillis() % 1000)
        }
    }

    /** Drehrad an Systemlautstärke angleichen (z. B. nach Lautstärketasten). */
    private fun syncKnob() {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (max <= 0) return
        val v = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max
        if (!knob.dragging) knob.value = v
        if (::volSlider.isInitialized && !volSlider.dragging) volSlider.value = v
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val r = super.dispatchKeyEvent(event)
        main.postDelayed({ syncKnob() }, 100)
        return r
    }

    @Suppress("UNUSED_PARAMETER")
    private fun checkAutoNight(hour: Int) {
        if (!prefs.getBoolean("autoNight", true)) {
            lastAutoNight = null
            return
        }
        // Läuft das Radio, bleibt die normale Ansicht – der Nachtmodus kommt erst, wenn es aus ist
        val should = NightZones.isNight(prefs) && !anyPlaying()
        if (lastAutoNight != should) {
            lastAutoNight = should
            if (!(should && alarming)) setNight(should)
        }
    }

    private fun isNightHour(): Boolean = NightZones.isNight(prefs)

    private val backToNight = Runnable { if (!night && !alarming && !anyPlaying() && isNightHour()) setNight(true) }

    private fun setNight(on: Boolean) {
        night = on
        if (on && ::pager.isInitialized && pager.current != "uhr") {
            pager.show("uhr", false)
            pid = "uhr"
        }
        Perf.time("applyLook()") { applyLook() }
        updateDots()
        val lp = window.attributes
        lp.screenBrightness = if (on) nightLevel().coerceAtLeast(0.01f) else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
        // nachts kurz angetippt: nach 1 Minute wieder nur Uhr
        main.removeCallbacks(backToNight)
        if (!on && prefs.getBoolean("autoNight", true) && isNightHour()) main.postDelayed(backToNight, 60_000L)
    }

    /** Nachtuhr: Helligkeit 0..1 und Farbe aus den Einstellungen. */
    private fun nightLevel(): Float = prefs.getInt("nightBright", 5) / 100f

    private fun nightColor(): Int {
        val base = try { Color.parseColor(prefs.getString("nightColor", "#B8432F")) } catch (_: Exception) { Color.parseColor("#B8432F") }
        val f = 0.55f + 0.45f * nightLevel()
        return Color.rgb((Color.red(base) * f).toInt(), (Color.green(base) * f).toInt(), (Color.blue(base) * f).toInt())
    }

    private fun vis(show: Boolean) = if (show) View.VISIBLE else View.GONE

    private fun shape(fill: Int, stroke: Int): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(1) * skin.corner
        setColor(fill)
        setStroke(maxOf(1, dp(1).toInt()), stroke)
    }

    private fun btnBg(primary: Boolean = false, style: BtnStyle = skin.btn, latched: Boolean = false): StateListDrawable {
        val den = resources.displayMetrics.density
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), ButtonDrawable(style, skin, true, primary, den))
            addState(intArrayOf(), ButtonDrawable(style, skin, latched, primary, den))
        }
    }

    /** Design (Skin) und Tag/Nacht auf alle Elemente anwenden. */
    private fun applyLook() {
        val k = skin
        val on = night
        val den = resources.displayMetrics.density
        root.background = if (on) ColorDrawable(Color.BLACK) else BgDrawable(k.bg, k, den)
        clockPanel.background = if (on || k.clockPanel == PanelStyle.NONE) null else PanelDrawable(k.clockPanel, k, den)
        radioPanel.background = if (k.radioPanel == PanelStyle.NONE) null else PanelDrawable(k.radioPanel, k, den)
        val cp = if (!on && k.clockPanel != PanelStyle.NONE) dp(16).toInt() else 0
        clockPanel.setPadding(cp, cp, cp, cp)
        val rp = if (k.radioPanel != PanelStyle.NONE) dp(12).toInt() else 0
        radioPanel.setPadding(rp, rp, rp, rp)

        // Uhr
        val drawn = k.clock != ClockStyle.TEXT
        tvTime.visibility = vis(!drawn)
        clockView.visibility = vis(drawn)
        clockView.style = k.clock
        clockView.litColor = if (on) nightColor() else k.fg
        clockView.alpha = if (on && (k.clock == ClockStyle.ANALOG_BRAUN || k.clock == ClockStyle.FLIP || k.clock == ClockStyle.CUCKOO || k.clock == ClockStyle.STATION || k.clock == ClockStyle.KIDS)) (0.2f + 0.6f * nightLevel()).coerceAtMost(1f)
        else if (on) (0.45f + 0.55f * nightLevel()).coerceAtMost(1f) else 1f
        tvTime.typeface = Typeface.create(k.clockFamily, k.clockStyle)
        if (k.textGlow && !on) tvTime.setShadowLayer(dp(14), 0f, 0f, k.accent) else tvTime.setShadowLayer(0f, 0f, 0f, 0)

        val tf = Typeface.create(k.textFamily, Typeface.NORMAL)
        tvTemp.typeface = tf
        tvDate.typeface = tf
        tvWeatherInfo.typeface = tf
        tvEvents.typeface = tf
        tvTime.setTextColor(if (on) nightColor() else k.fg)
        tvTemp.setTextColor(k.fg)
        tvDate.setTextColor(k.sub)
        tvWeatherInfo.setTextColor(k.sub)
        tvNowPlaying.setTextColor(k.sub)
        tvEvents.setTextColor(k.fg)
        tvWeatherIcon.setTextColor(k.icon)
        tvTimerBadge.setTextColor(if (k.btn == BtnStyle.IVORY || k.btn == BtnStyle.ROUND) col("#B5300B") else k.accent)
        if (k.textGlow) {
            tvTemp.setShadowLayer(dp(8), 0f, 0f, k.accent)
        } else {
            tvTemp.setShadowLayer(0f, 0f, 0f, 0)
        }

        // Sender-Anzeige
        dialView.visibility = vis(k.station == StationStyle.DIAL)
        tvStation.visibility = vis(k.station != StationStyle.DIAL)
        if (k.station == StationStyle.LCD) {
            tvStation.typeface = Typeface.create("monospace", Typeface.BOLD)
            tvStation.isAllCaps = true
            tvStation.setTextColor(k.accent)
            tvStation.setShadowLayer(dp(4), 0f, 0f, k.accent)
            tvStation.background = GradientDrawable().apply {
                cornerRadius = dp(6)
                setColor(k.lcdScreen)
                setStroke(dp(2).toInt(), col("#000000"))
            }
            val pd = dp(8).toInt()
            tvStation.setPadding(pd, pd / 2, pd, pd / 2)
        } else {
            tvStation.typeface = Typeface.create(k.textFamily, Typeface.BOLD)
            tvStation.isAllCaps = false
            tvStation.setTextColor(k.fg)
            tvStation.setShadowLayer(if (k.textGlow) dp(6) else 0f, 0f, 0f, if (k.textGlow) k.accent else 0)
            tvStation.background = null
            tvStation.setPadding(0, 0, 0, 0)
        }

        radioPanel.visibility = vis(!on)
        tvDate.visibility = vis(!on)
        val fc = k.weather && k.forecast && prefs.getBoolean("wxForecast", true)
        weatherBox.visibility = vis(!on && k.weather)
        weatherRow.visibility = vis(!on && k.weather)
        tvWeatherInfo.visibility = vis(!on && k.weather && k.details && tvWeatherInfo.text.isNotEmpty())
        forecastRow.visibility = vis(!on && fc)
        wxDivider.visibility = vis(!on && fc)
        wxDivider.setBackgroundColor(Color.argb(70, Color.red(k.sub), Color.green(k.sub), Color.blue(k.sub)))
        btnGear.visibility = vis(!on)
        btnGear.setImageDrawable(GearDrawable(k.fg))
        btnGear.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(110, Color.red(k.bgTop), Color.green(k.bgTop), Color.blue(k.bgTop)))
        }
        btnGear.alpha = 0.8f
        tvNowPlaying.visibility = vis(k.details)
        if (k.presets == Presets.NONE) {
            favScroll.visibility = View.GONE
            findViewById<View>(R.id.favGridScroll).visibility = View.GONE
        }
        btnTimer.visibility = vis(k.extraButtons)
        btnNight.visibility = View.GONE
        if (on) tvEvents.visibility = View.GONE else loadEvents()

        // Tasten
        btnPlay.background = btnBg(primary = true)
        btnTimer.background = btnBg()
        btnNight.background = btnBg()
        btnSettings.background = btnBg()
        btnAdd.background = btnBg()
        btnPod.background = btnBg()
        btnPod.setImageDrawable(MicDrawable(if (k.btn == BtnStyle.ROUND) col("#2A2A2A") else k.iconTint))
        btnAdd.setColorFilter(if (k.btn == BtnStyle.ROUND) col("#2A2A2A") else k.iconTint)
        val tint = if (k.btn == BtnStyle.ROUND) col("#2A2A2A") else k.iconTint
        btnPlay.setColorFilter(if (k.btn == BtnStyle.ROUND) Color.WHITE else tint)
        timerIcon.setColorFilter(tint)
        (btnNight as ImageView).setColorFilter(tint)
        btnSettings.setColorFilter(tint)
        val ip = if (k.btn == BtnStyle.IVORY) dp(2).toInt() else 0
        for (v in listOf<View>(btnPlay, btnNight, btnSettings)) {
            v.setPadding(dp(14).toInt(), dp(14).toInt() - ip, dp(14).toInt(), dp(14).toInt() + ip)
        }
        btnNight.visibility = View.GONE
        knob.visibility = View.GONE
        volSlider.visibility = vis(!on)
        volSlider.fillColor = k.accent
        volSlider.iconColor = k.fg
        volSlider.trackColor = Color.argb(60, Color.red(k.fg), Color.green(k.fg), Color.blue(k.fg))


        knob.style = k.knob
        knob.accent = k.accent
        knob.bodyColor = k.knobBody
        knob.trackColor = k.knobTrack
        knob.dotColor = k.fg

        buildFavorites()
        showForecast(lastForecast)
        Perf.time("applyOrientation(resources.configuration)") { applyOrientation(resources.configuration) }
    }

    private fun showSkins() {
        val list = Skins.all
        val idx = list.indexOfFirst { it.id == skin.id }
        AlertDialog.Builder(this, dlgTheme)
            .setTitle("Design wählen")
            .setSingleChoiceItems(list.map { "${it.name}  –  ${it.desc}" }.toTypedArray(), idx) { d, w ->
                skin = list[w]
                prefs.edit().putString("skin", skin.id).apply()
                Perf.time("applyLook()") { applyLook() }
                d.dismiss()
            }
            .setNegativeButton("Schließen", null)
            .showFit()
    }

    // ================================================================ Wetter

    private val weatherLoop = object : Runnable {
        override fun run() {
            refreshWeather()
            main.postDelayed(this, 15 * 60 * 1000L)
        }
    }

    private fun loadSkin(): Skin {
        val base = Skins.byId(prefs.getString("skin", "standard"))
        val o = prefs.getString("clockStyle", "") ?: ""
        return if (o.isEmpty()) base else try { base.copy(clock = ClockStyle.valueOf(o)) } catch (_: Exception) { base }
    }

    private fun placeName() = prefs.getString("placeName", "Todtnau") ?: "Todtnau"

    private fun refreshWeather() {
        val ntPlace = if (prefs.getBoolean("ntPlace", false) && Netatmo.connected(prefs)) Netatmo.place(prefs) else null
        if (ntPlace != null) {
            fetchWeather(ntPlace.first, ntPlace.second, ntPlace.third)
        } else if (prefs.getBoolean("useGps", true) && hasLocationPerm()) {
            findLocation { loc ->
                if (loc == null) {
                    fetchWeather(prefs.getFloat("lat", 47.8295f).toDouble(), prefs.getFloat("lon", 7.9447f).toDouble(), placeName())
                } else {
                    io.execute {
                        val name = reverseName(loc.latitude, loc.longitude)
                        if (name != null) prefs.edit().putString("gpsName", name).apply()
                        val label = name ?: prefs.getString("gpsName", null) ?: "Aktueller Standort"
                        main.post { fetchWeather(loc.latitude, loc.longitude, label) }
                    }
                }
            }
        } else {
            fetchWeather(prefs.getFloat("lat", 47.8295f).toDouble(), prefs.getFloat("lon", 7.9447f).toDouble(), placeName())
        }
    }

    @SuppressLint("MissingPermission")
    private fun findLocation(cb: (Location?) -> Unit) {
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        var best: Location? = null
        try {
            for (p in lm.getProviders(true)) {
                val l = lm.getLastKnownLocation(p) ?: continue
                val b = best
                if (b == null || l.time > b.time) best = l
            }
        } catch (_: Exception) { }
        val known = best
        if (known != null && System.currentTimeMillis() - known.time < 30 * 60_000L) {
            cb(known)
            return
        }
        val provider = when {
            lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            else -> null
        }
        if (provider == null) {
            cb(known)
            return
        }
        var done = false
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (!done) {
                    done = true
                    cb(location)
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) { }
            override fun onProviderEnabled(provider: String) { }
            override fun onProviderDisabled(provider: String) { }
        }
        try {
            @Suppress("DEPRECATION")
            lm.requestSingleUpdate(provider, listener, Looper.getMainLooper())
        } catch (_: Exception) {
            cb(known)
            return
        }
        main.postDelayed({
            if (!done) {
                done = true
                try { lm.removeUpdates(listener) } catch (_: Exception) { }
                cb(known)
            }
        }, 30_000L)
    }

    private fun reverseName(lat: Double, lon: Double): String? {
        // 1. Android-Geocoder
        try {
            if (Geocoder.isPresent()) {
                @Suppress("DEPRECATION")
                val a = Geocoder(this, Locale.GERMANY).getFromLocation(lat, lon, 1)
                val first = a?.firstOrNull()
                val n = first?.locality ?: first?.subAdminArea
                if (!n.isNullOrBlank()) return n
            }
        } catch (_: Exception) { }
        // 2. Fallback: OpenStreetMap Nominatim
        return try {
            val j = JSONObject(
                httpGet("https://nominatim.openstreetmap.org/reverse?format=json&zoom=10&accept-language=de&lat=$lat&lon=$lon")
            ).optJSONObject("address")
            j?.optString("village")?.ifEmpty { null }
                ?: j?.optString("town")?.ifEmpty { null }
                ?: j?.optString("city")?.ifEmpty { null }
                ?: j?.optString("municipality")?.ifEmpty { null }
        } catch (_: Exception) { null }
    }

    private fun fetchWeather(lat: Double, lon: Double, place: String) {
        prefs.edit()
            .putFloat("wxLat", lat.toFloat())
            .putFloat("wxLon", lon.toFloat())
            .putString("wxPlaceName", place)
            .apply()
        io.execute {
            var ok = false
            try {
                val json = Net.get(Wx.forecastUrl(lat, lon))
                JSONObject(json)
                prefs.edit().putString("wxJson", json).putLong("wxTime", System.currentTimeMillis()).apply()
                ok = true
            } catch (_: Exception) { }
            if (prefs.getString("wxSource", "meta") == "meta") {
                try {
                    if (Meta.fetch(prefs, lat, lon) != null) ok = true
                } catch (_: Exception) { }
            }
            if (Netatmo.connected(prefs) && System.currentTimeMillis() - prefs.getLong("ntTime", 0L) > 4 * 60_000L) {
                try { Netatmo.fetch(prefs) } catch (_: Exception) { }
            }
            main.post {
                showWeather(place)
                if (!ok) {
                    main.removeCallbacks(weatherLoop)
                    main.postDelayed(weatherLoop, 60 * 1000L)
                }
            }
        }
    }

    /** Wetter aus dem Zwischenspeicher anzeigen (Open-Meteo + ggf. Netatmo). */
    private fun showWeather(place: String) {
        val j = try { prefs.getString("wxJson", null)?.let { JSONObject(it) } } catch (_: Exception) { null }
        val cur = j?.optJSONObject("current")
        val daily = j?.optJSONObject("daily")
        if (cur == null) {
            tvWeatherInfo.text = "$place\nWetter nicht abrufbar"
            return
        }
        var temp = cur.optDouble("temperature_2m", Double.NaN)
        var hum = cur.optDouble("relative_humidity_2m", Double.NaN)
        val code = cur.optInt("weather_code", -1)
        var icon = Wx.icon(code, cur.optInt("is_day", 1) == 1)
        val meta = if (prefs.getString("wxSource", "meta") == "meta") Meta.cached(prefs) else null
        val metaNow = meta?.let { Meta.now(it) }
        if (meta != null && metaNow != null && !metaNow.temp.isNaN()) {
            temp = metaNow.temp
            if (!metaNow.rh.isNaN()) hum = metaNow.rh
            val h = Meta.localHour(meta, metaNow.t)
            if (metaNow.cat != null) icon = Meta.icon(metaNow.cat, h < 7 || h >= 19)
        }
        var fromNetatmo = false
        var indoor = Double.NaN
        if (Netatmo.connected(prefs)) {
            val dev = Netatmo.cached(prefs)
            if (dev != null) {
                val od = Netatmo.outdoor(dev)?.optJSONObject("dashboard_data")
                if (prefs.getBoolean("ntOutdoor", true) && od != null && !od.optDouble("Temperature", Double.NaN).isNaN()) {
                    temp = od.optDouble("Temperature")
                    hum = od.optDouble("Humidity", hum)
                    fromNetatmo = true
                }
                indoor = dev.optJSONObject("dashboard_data")?.optDouble("Temperature", Double.NaN) ?: Double.NaN
            }
        }
        tvTemp.text = if (fromNetatmo) Wx.deg1(temp) else Wx.deg(temp)
        tvWeatherIcon.text = icon

        val parts = mutableListOf<String>()
        if (prefs.getBoolean("wxPlace", true)) parts.add(place)
        if (prefs.getBoolean("wxFeels", false)) parts.add("gefühlt ${Wx.deg(cur.optDouble("apparent_temperature", Double.NaN))}")
        if (prefs.getBoolean("wxWind", false)) parts.add("Wind ${Math.round(cur.optDouble("wind_speed_10m", 0.0))} km/h")
        if (prefs.getBoolean("wxHum", false) && !hum.isNaN()) parts.add("${Math.round(hum)} % Feuchte")
        if (prefs.getBoolean("ntIndoor", false) && !indoor.isNaN()) parts.add("innen ${Wx.deg1(indoor)}")
        tvWeatherInfo.text = parts.joinToString("\n")
        tvWeatherInfo.visibility = vis(!night && skin.weather && skin.details && parts.isNotEmpty())

        val days = mutableListOf<DayForecast>()
        val times = daily?.optJSONArray("time")
        if (daily != null && times != null) {
            val parse = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            val wd = SimpleDateFormat("EEE", Locale.GERMANY)
            for (i in 0 until minOf(times.length(), prefs.getInt("wxDays", 3))) {
                val label = when (i) {
                    0 -> "Heute"
                    1 -> "Morgen"
                    else -> (try { wd.format(parse.parse(times.getString(i))!!) } catch (_: Exception) { "" }).trimEnd('.')
                }
                days.add(
                    DayForecast(
                        label,
                        daily.optJSONArray("weather_code")?.optInt(i, -1) ?: -1,
                        daily.optJSONArray("temperature_2m_max")?.optDouble(i) ?: Double.NaN,
                        daily.optJSONArray("temperature_2m_min")?.optDouble(i) ?: Double.NaN,
                        daily.optJSONArray("wind_speed_10m_max")?.optDouble(i) ?: Double.NaN,
                        daily.optJSONArray("precipitation_sum")?.optDouble(i, 0.0) ?: 0.0,
                        daily.optJSONArray("sunshine_duration")?.optDouble(i, Double.NaN) ?: Double.NaN
                    )
                )
            }
        }
        if (meta != null) {
            val md = Meta.days(meta, days.size)
            for (i in days.indices) {
                val m = md.getOrNull(i) ?: continue
                val o = days[i]
                days[i] = DayForecast(
                    o.label, o.code,
                    if (m.tmax.isNaN()) o.max else m.tmax,
                    if (m.tmin.isNaN()) o.min else m.tmin,
                    if (m.wind.isNaN()) o.wind else m.wind,
                    if (m.psum.isNaN()) o.rain else m.psum,
                    o.sun, m.cat
                )
            }
        }
        showForecast(days)
        refitClock()
    }

    private fun mm(v: Double): String = Wx.mm(v)

    private fun showForecast(days: List<DayForecast>) {
        lastForecast = days
        forecastRow.removeAllViews()
        val k = skin
        val colW = dp(64).toInt()
        val showSun = prefs.getBoolean("wxSun", true)
        val showRain = prefs.getBoolean("wxRain", true)
        for (f in days) {
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            fun line(t: String, sp: Float, color: Int) = TextView(this).apply {
                text = t
                textSize = sp
                setTextColor(color)
                gravity = Gravity.CENTER
                setSingleLine(true)
            }
            col.addView(line(f.label, 11f, k.sub))
            col.addView(line(if (f.cat != null) Meta.icon(f.cat) else weatherIcon(f.code, true), 20f, k.icon))
            col.addView(line("${Wx.deg(f.max)} / ${Wx.deg(f.min)}", 13f, k.fg))
            if (showSun) col.addView(line("☀ " + Wx.sunHours(f.sun), 10f, k.sub))
            if (showRain) col.addView(line("☂ " + Wx.mm(f.rain), 10f, k.wind))
            forecastRow.addView(col, LinearLayout.LayoutParams(colW, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun weatherIcon(code: Int, day: Boolean): String = when (code) {
        0, 1, 2 -> if (day) "☀" else "☾"
        3 -> "☁"
        45, 48 -> "≋"
        in 51..67, in 80..82 -> "☂"
        in 71..77, 85, 86 -> "❄"
        in 95..99 -> "⚡"
        else -> "☁"
    }

    private fun weatherText(code: Int): String = when (code) {
        0 -> "klar"
        1 -> "überwiegend klar"
        2 -> "teilweise bewölkt"
        3 -> "bewölkt"
        45, 48 -> "Nebel"
        in 51..57 -> "Nieselregen"
        in 61..67 -> "Regen"
        in 71..77 -> "Schnee"
        in 80..82 -> "Regenschauer"
        85, 86 -> "Schneeschauer"
        in 95..99 -> "Gewitter"
        else -> "–"
    }

    // ================================================================ Termine

    private fun loadEvents() {
        if (!prefs.getBoolean("showEvents", true) || (!hasPerm(Manifest.permission.READ_CALENDAR) && Ics.subs(prefs).isEmpty())) {
            tvEvents.visibility = View.GONE
            return
        }
        io.execute {
            val lines = try { queryToday() } catch (_: Exception) { null }
            main.post {
                if (lines == null || night) {
                    tvEvents.visibility = View.GONE
                } else {
                    tvEvents.text = if (lines.isEmpty()) (if (prefs.getInt("evDays", 1) > 1) "Keine Termine" else "Heute keine Termine mehr") else lines.joinToString("\n")
                    tvEvents.visibility = View.VISIBLE
                    refitClock()
                }
            }
        }
    }

    private fun queryToday(): List<String> = Events.query(this, prefs).let { list ->
        val max = prefs.getInt("evMax", 5)
        val lines = list.map { it.label }
        if (lines.size > max) lines.take(max - 1) + "+ ${lines.size - max + 1} weitere" else lines
    }


    // ================================================================ Radio

    private val retry = Runnable { if (wantPlaying) playCurrent() }

    private fun setupPlayer() {
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setUserAgent("DC-Radiouhr/1.1")
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(20000)
        // größerer Puffer: Podcasts laufen auch bei kurzen Funklöchern/langsamen Servern ohne Hänger
        val load = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(30_000, 120_000, 2_500, 5_000)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(
                androidx.media3.datasource.DefaultDataSource.Factory(this, http)))
            .setLoadControl(load)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            true
        )
        player.setWakeMode(C.WAKE_MODE_NETWORK)
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (videoMode) return
                if (pcMode) {
                    Perf.time("showStationName()") { showStationName() }
                    refreshPanels()
                    return
                }
                if (isPlaying && tvNowPlaying.text.startsWith("Verbinde")) tvNowPlaying.text = ""
                updatePlayButton()
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (videoMode) return
                if (pcMode) {
                    if (state == Player.STATE_ENDED) {
                        pcEp?.let { Podcast.setDone(prefs, it, true) }
                        val pp = pcPod
                        if (isMedia(pp) && mediaQueue.isNotEmpty() && prefs.getBoolean("mediaNext", true)) {
                            val nx = mediaQueue.first()
                            mediaQueue = mediaQueue.drop(1)
                            main.post { playEpisode(pp!!, nx) }
                        }
                    }
                    Perf.time("showStationName()") { showStationName() }
                    refreshPanels()
                    return
                }
                if (state == Player.STATE_BUFFERING && wantPlaying) tvNowPlaying.text = "Verbinde …"
                if (state == Player.STATE_ENDED && wantPlaying) main.postDelayed(retry, 3000)
            }

            override fun onPlayerError(error: PlaybackException) {
                if (videoMode) {
                    Toast.makeText(this@MainActivity, "Video kann nicht abgespielt werden", Toast.LENGTH_LONG).show()
                    return
                }
                if (pcMode) {
                    tvNowPlaying.text = "Folge kann nicht abgespielt werden"
                    Toast.makeText(this@MainActivity, "Folge kann nicht abgespielt werden", Toast.LENGTH_LONG).show()
                    return
                }
                if (wantPlaying) {
                    tvNowPlaying.text = "Keine Verbindung – neuer Versuch …"
                    main.removeCallbacks(retry)
                    main.postDelayed(retry, 5000)
                }
            }

            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                if (pcMode || videoMode) return
                val t = mediaMetadata.title?.toString()?.trim()
                if (!t.isNullOrEmpty()) { tvNowPlaying.text = t; refreshPanels() }
            }
        })
    }

    private fun playCurrent() {
        val ext = extStation
        if (stations.isEmpty() && ext == null) {
            showStations()
            return
        }
        if (stations.isNotEmpty()) current = current.coerceIn(0, stations.size - 1)
        val s = ext ?: stations[current]
        if (pcMode) {
            savePcPos()
            pcMode = false
            prefs.edit().putBoolean("pcMode", false).apply()
            player.setPlaybackSpeed(1f)
        }
        wantPlaying = true
        main.removeCallbacks(retry)
        player.setMediaItem(MediaItem.fromUri(s.url))
        player.prepare()
        player.play()
        tvNowPlaying.text = "Verbinde …"
        prefs.edit().putInt("current", current).apply()
        Perf.time("showStationName()") { showStationName() }
        updatePlayButton()
    }

    private fun stopRadio() {
        savePcPos()
        wantPlaying = false
        main.removeCallbacks(retry)
        player.stop()
        tvNowPlaying.text = ""
        updatePlayButton()
        Perf.time("showStationName()") { showStationName() }
    }

    private fun step(dir: Int) {
        if (stations.isEmpty()) return
        current = (current + dir + stations.size) % stations.size
        if (wantPlaying) playCurrent() else {
            prefs.edit().putInt("current", current).apply()
            Perf.time("showStationName()") { showStationName() }
        }
    }

    private fun updatePlayButton() {
        btnPlay.setImageResource(if (wantPlaying) R.drawable.ic_stop else R.drawable.ic_play)
        updateAdBadge()
        refreshPanels()
    }

    private fun showStationName() {
        val pe = pcEp
        val pp = pcPod
        if (pcMode && pe != null && pp != null) {
            tvStation.text = (if (pcPlaying()) "" else "▶  ") + (if (isMedia(pp)) "♪  " else "🎙  ") + pp.title
            tvNowPlaying.text = pe.title
            updateAdBadge()
            buildFavorites()
            refreshPanels()
            return
        }
        val cs = curStation()
        tvStation.text = if (cs == null) "Keine Sender – tippe auf ＋"
        else (if (wantPlaying) "" else "▶  ") + cs.name
        updateAdBadge()
        buildFavorites()
        buildCatList()
        refreshPanels()
    }

    // ================================================================ Favoriten-Kacheln

    private fun shortLabel(name: String): String {
        val words = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return "?"
        if (words[0].length <= 5) return words[0].uppercase(Locale.GERMANY)
        return words.take(3).joinToString("") { it.take(1) }.uppercase(Locale.GERMANY)
    }

    private fun colorFor(name: String): Int {
        val palette = intArrayOf(
            0xFFE8572A.toInt(), 0xFF2A7FE8.toInt(), 0xFF2AA876.toInt(), 0xFF9B4DCA.toInt(),
            0xFFD4A017.toInt(), 0xFFCC3D6B.toInt(), 0xFF3AA6B9.toInt(), 0xFF6B7A8F.toInt()
        )
        return palette[(name.hashCode() and 0x7fffffff) % palette.size]
    }

    private fun stationClick(i: Int) {
        if (i == current && wantPlaying && extStation == null) stopRadio() else {
            extStation = null
            current = i
            playCurrent()
        }
    }

    private fun logoView(s: Station, size: Int): View {
        val bmp = icons[s.url]
        val rad = dp(1) * minOf(skin.corner, 16f)
        val v: View = if (bmp != null) {
            ImageView(this).apply {
                setImageBitmap(bmp)
                if (skin.mono) colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
                scaleType = ImageView.ScaleType.FIT_CENTER
                val p = size / 10
                setPadding(p, p, p, p)
                background = GradientDrawable().apply {
                    cornerRadius = rad
                    setColor(Color.WHITE)
                }
            }
        } else {
            TextView(this).apply {
                text = shortLabel(s.name)
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
                textSize = if (size > dp(56)) 16f else 13f
                background = GradientDrawable().apply {
                    cornerRadius = rad
                    setColor(if (skin.mono) col("#3A3A3A") else colorFor(s.name))
                }
            }
        }
        v.clipToOutline = true
        return v
    }

    /** Kachel mit Logo (Designs mit Senderleiste). */
    private fun favItem(i: Int, s: Station, size: Int, captionSp: Float, active: Int): View {
        val item = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val p = dp(4).toInt()
            setPadding(p, p, p, p)
        }
        val iconView = logoView(s, size)
        if (i == active) {
            val bg = iconView.background
            if (bg is GradientDrawable) bg.setStroke(dp(3).toInt(), if (wantPlaying) skin.accent else skin.sub)
        }
        item.addView(iconView, LinearLayout.LayoutParams(size, size))
        item.addView(TextView(this).apply {
            text = s.name
            textSize = captionSp
            setTextColor(if (i == active) skin.fg else skin.sub)
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        item.setOnClickListener { stationClick(i) }
        item.setOnLongClickListener {
            favMenu(i)
            true
        }
        return item
    }

    /** Elfenbein-Stationstaste (Retro): die gewählte Taste bleibt eingerastet. */
    private fun ivoryKey(label: String, latched: Boolean): TextView = TextView(this).apply {
        text = label
        gravity = Gravity.CENTER
        textSize = 14f
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        typeface = Typeface.create("serif", Typeface.BOLD)
        setTextColor(if (latched) col("#7A1010") else col("#3B2A1A"))
        background = btnBg(style = BtnStyle.IVORY, latched = latched)
        val p = dp(4).toInt()
        setPadding(p, p, p, p + dp(5).toInt())
    }

    /** Autoradio-Taste mit Speicherplatz-Nummer. */
    private fun keypadKey(i: Int, s: Station, active: Boolean): View {
        val key = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = btnBg(style = BtnStyle.KEYPAD, latched = active)
            val p = dp(6).toInt()
            setPadding(p, p, p, p + dp(4).toInt())
        }
        key.addView(TextView(this).apply {
            text = (i + 1).toString()
            textSize = 13f
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            setTextColor(if (active) skin.accent else col("#9AA3AD"))
            gravity = Gravity.CENTER
        })
        val size = fdp(44)
        key.addView(logoView(s, size), LinearLayout.LayoutParams(size, size))
        key.addView(TextView(this).apply {
            text = s.name
            textSize = 11f
            setTextColor(if (active) Color.WHITE else col("#C8CDD3"))
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        key.setOnClickListener { stationClick(i) }
        key.setOnLongClickListener {
            favMenu(i)
            true
        }
        return key
    }

    private fun addTile(size: Int, captionSp: Float): View {
        val add = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val p = dp(4).toInt()
            setPadding(p, p, p, p)
            setOnClickListener { showStations() }
        }
        add.addView(TextView(this).apply {
            text = "＋"
            gravity = Gravity.CENTER
            textSize = 24f
            setTextColor(skin.iconTint)
            background = btnBg()
        }, LinearLayout.LayoutParams(size, size))
        add.addView(TextView(this).apply {
            text = "Sender"
            textSize = captionSp
            gravity = Gravity.CENTER
            setTextColor(skin.sub)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return add
    }

    /** Breite des Radiobereichs (für Umbruch der Senderkacheln). */
    private fun panelWidthPx(): Int {
        val dm = resources.displayMetrics
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val side = dp(18) + maxOf(dp(40), bdp(40).toFloat())
        val w = (if (land && !radioPage) (dm.widthPixels - dp(24)) / 2.3f - dp(8)
            else if (land) dm.widthPixels - dp(24) - PlayerBar.sideWidth(this) - dp(10)
            else dm.widthPixels - dp(24)) - side
        return (w - radioPanel.paddingLeft - radioPanel.paddingRight).toInt()
    }

    /** Senderkacheln mehrzeilig anordnen. */
    /** Größe der Senderkacheln bzw. der kleinen Tasten (Einstellungen → Darstellung). */
    private fun fdp(v: Int): Int = (dp(v) * prefs.getInt("favScale", 100) / 100f).toInt()
    private fun fsp(v: Float): Float = v * (0.6f + 0.4f * prefs.getInt("favScale", 100) / 100f)
    private fun bdp(v: Int): Int = (dp(v) * prefs.getInt("btnScale", 100) / 100f).toInt()

    private fun isLand() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    /** Senderkacheln füllen den Platz (Querformat oder Radio-Seite). */
    private fun fillMode() = isLand() || radioPage

    /** Raster (mehrere Reihen) oder eine wischbare Reihe zeigen. Im Querformat füllt das Raster die Resthöhe. */
    private fun showGrid(grid: Boolean, portraitMaxH: Int = 0) {
        val gs = findViewById<View>(R.id.favGridScroll)
        favScroll.visibility = vis(!grid)
        gs.visibility = vis(grid)
        val land = fillMode()
        gs.layoutParams = (gs.layoutParams as LinearLayout.LayoutParams).apply {
            height = if (land) 0 else if (portraitMaxH > 0) portraitMaxH else ViewGroup.LayoutParams.WRAP_CONTENT
            weight = if (land) 1f else 0f
        }
    }

    private fun scrollToActive(active: Int) {
        favScroll.post {
            val child = favRow.getChildAt(active) ?: return@post
            favScroll.smoothScrollTo(maxOf(0, child.left - (favScroll.width - child.width) / 2), 0)
        }
    }

    private fun fillGrid(views: List<View>, cols: Int, itemH: Int) {
        val cellW = panelWidthPx() / cols
        var row: LinearLayout? = null
        views.forEachIndexed { n, v ->
            if (n % cols == 0) {
                row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_HORIZONTAL
                }
                favGrid.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            row?.addView(v, LinearLayout.LayoutParams(cellW - dp(4).toInt(), itemH).apply {
                setMargins(dp(2).toInt(), dp(3).toInt(), dp(2).toInt(), dp(3).toInt())
            })
        }
    }

    private fun buildFavorites() {
        try {
            buildFavoritesInner()
        } catch (e: Exception) {
            android.util.Log.e("Radiouhr", "buildFavorites", e)
        }
    }

    private fun buildFavoritesInner() {
        if (!::favRow.isInitialized || !::skin.isInitialized) return
        favRow.removeAllViews()
        favGrid.removeAllViews()

        val active = current.coerceIn(0, maxOf(0, stations.size - 1))
        dialView.setStations(stations.map { it.name }, active, wantPlaying)

        // Listenansicht: Logo vorne, Name dahinter
        if (skin.presets != Presets.NONE && prefs.getString("favStyle", "auto") == "list") {
            val rowH = fdp(52)
            stations.forEachIndexed { i, s ->
                val on = i == active
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    val p = dp(6).toInt()
                    setPadding(p, p / 2, dp(10).toInt(), p / 2)
                    background = GradientDrawable().apply {
                        cornerRadius = dp(1) * minOf(skin.corner, 14f)
                        setColor(if (on && wantPlaying) Color.argb(70, Color.red(skin.accent), Color.green(skin.accent), Color.blue(skin.accent))
                        else Color.argb(if (on) 40 else 18, Color.red(skin.fg), Color.green(skin.fg), Color.blue(skin.fg)))
                    }
                    setOnClickListener { stationClick(i) }
                    setOnLongClickListener {
                        favMenu(i)
                        true
                    }
                }
                val logo = fdp(40)
                row.addView(logoView(s, logo), LinearLayout.LayoutParams(logo, logo).apply { rightMargin = dp(10).toInt() })
                row.addView(TextView(this).apply {
                    text = s.name
                    textSize = fsp(16f)
                    setTextColor(skin.fg)
                    typeface = Typeface.create(skin.textFamily, if (on) Typeface.BOLD else Typeface.NORMAL)
                    setSingleLine(true)
                    ellipsize = TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                if (on && wantPlaying) row.addView(TextView(this).apply {
                    text = "♪"
                    textSize = fsp(18f)
                    setTextColor(skin.accent)
                })
                favGrid.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rowH).apply {
                    setMargins(0, dp(2).toInt(), 0, dp(2).toInt())
                })
            }
            showGrid(true, if (stations.size > 3) 3 * (rowH + dp(4).toInt()) else 0)
            findViewById<View>(R.id.favGridScroll).post {
                val child = favGrid.getChildAt(active) ?: return@post
                (findViewById<View>(R.id.favGridScroll) as android.widget.ScrollView).smoothScrollTo(0, maxOf(0, child.top - rowH))
            }
            return
        }

        when (skin.presets) {
            Presets.NONE -> return
            Presets.ROW, Presets.KEYS -> if (fillMode()) {
                // Querformat: mehrere Reihen, füllen den freien Platz, bei vielen Sendern nach oben wischen
                val keys = skin.presets == Presets.KEYS
                val views = mutableListOf<View>()
                stations.forEachIndexed { i, s ->
                    if (keys) {
                        val key = ivoryKey(s.name, i == active && wantPlaying)
                        key.textSize = fsp(12f)
                        key.setOnClickListener { stationClick(i) }
                        key.setOnLongClickListener {
                            favMenu(i)
                            true
                        }
                        views.add(key)
                    } else views.add(favItem(i, s, fdp(50), fsp(11f), active))
                }
                val cellW = if (keys) fdp(86) else fdp(74)
                fillGrid(views, maxOf(1, panelWidthPx() / cellW), if (keys) fdp(62) else fdp(88) + (fsp(11f) * 1.6f * resources.displayMetrics.scaledDensity).toInt() - dp(18).toInt())
                showGrid(true)
                return
            } else when (skin.presets) {
            Presets.ROW -> {
                // eine Reihe kleiner, gleich großer Kacheln – bei vielen Sendern seitlich wischen
                val size = fdp(50)
                val w = fdp(68)
                stations.forEachIndexed { i, s ->
                    favRow.addView(favItem(i, s, size, fsp(11f), active), LinearLayout.LayoutParams(w, fdp(88) + (fsp(11f) * 1.6f * resources.displayMetrics.scaledDensity).toInt() - dp(18).toInt()))
                }
                scrollToActive(active)
                showGrid(false)
                return
            }
            Presets.KEYS -> {
                stations.forEachIndexed { i, s ->
                    val key = ivoryKey(s.name, i == active && wantPlaying)
                    key.textSize = fsp(12f)
                    key.setOnClickListener { stationClick(i) }
                    key.setOnLongClickListener {
                        favMenu(i)
                        true
                    }
                    favRow.addView(key, LinearLayout.LayoutParams(fdp(74), fdp(60)).apply {
                        setMargins(dp(2).toInt(), 0, dp(2).toInt(), 0)
                    })
                }
                scrollToActive(active)
                showGrid(false)
                return
            }
            else -> {}
            }
            Presets.GRID -> {
                val views = mutableListOf<View>()
                stations.forEachIndexed { i, s -> views.add(keypadKey(i, s, i == active && wantPlaying)) }
                val rowH = fdp(104)
                fillGrid(views, 4, rowH)
                showGrid(true, if ((views.size + 3) / 4 > 2) 2 * (rowH + dp(6).toInt()) else 0)
                return
            }
        }
    }

    private fun loadIcons() {
        val list = stations.toList()
        io.execute {
            var changed = false
            for (s in list) {
                if (icons.containsKey(s.url)) continue
                var iconUrl = s.icon
                if (iconUrl.isEmpty()) {
                    iconUrl = lookupFavicon(s.name).ifEmpty { "-" }
                    val found = iconUrl
                    main.post {
                        val idx = stations.indexOfFirst { it.url == s.url }
                        if (idx >= 0) {
                            stations[idx] = stations[idx].copy(icon = found)
                            saveStations()
                        }
                    }
                }
                if (iconUrl == "-") continue
                val bmp = loadBitmap(iconUrl) ?: continue
                icons[s.url] = bmp
                changed = true
            }
            if (changed) main.post { buildFavorites() }
        }
    }

    private fun lookupFavicon(name: String): String {
        return try {
            val arr = radioBrowser(
                "/json/stations/search?name=${URLEncoder.encode(name, "UTF-8")}&limit=10&order=clickcount&reverse=true"
            ) ?: return ""
            var fallback = ""
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val fav = o.optString("favicon")
                if (fav.isEmpty()) continue
                if (o.optString("name").trim().equals(name.trim(), ignoreCase = true)) return fav
                if (fallback.isEmpty()) fallback = fav
            }
            fallback
        } catch (_: Exception) { "" }
    }

    /** Bilder im Arbeitsspeicher (begrenzt), damit Listen beim Scrollen/Wischen nicht neu dekodieren. */
    private val bmpCache = object : android.util.LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 16).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    private fun loadBitmap(url: String): Bitmap? {
        bmpCache.get(url)?.let { return it }
        return loadBitmapRaw(url)?.also { bmpCache.put(url, it) }
    }

    private fun loadBitmapRaw(url: String): Bitmap? {
        val f = File(cacheDir, "ic_" + Integer.toHexString(url.hashCode()))
        try {
            val bytes = if (f.exists()) f.readBytes() else {
                val b = httpGetBytes(url, 1_500_000)
                f.writeBytes(b)
                b
            }
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            var sample = 1
            while (opts.outWidth / sample > 256 || opts.outHeight / sample > 256) sample *= 2
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            if (bmp == null) f.delete()
            return bmp
        } catch (_: Exception) {
            f.delete()
            return null
        }
    }

    // ================================================================ Senderliste

    private fun loadStations() {
        stations.clear()
        val raw = prefs.getString("stations", null)
        if (raw == null) {
            stations.add(Station("SWR3", "https://liveradio.swr.de/sw282p3/swr3/play.mp3"))
            stations.add(Station("SWR1 Baden-Württemberg", "https://liveradio.swr.de/sw282p3/swr1bw/play.mp3"))
            stations.add(Station("Deutschlandfunk", "https://st01.sslstream.dlf.de/dlf/01/128/mp3/stream.mp3"))
            stations.add(Station("Deutschlandfunk Kultur", "https://st02.sslstream.dlf.de/dlf/02/128/mp3/stream.mp3"))
            saveStations()
        } else {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    stations.add(Station(o.getString("name"), o.getString("url"), o.optString("icon", "")))
                }
            } catch (_: Exception) { }
        }
        current = prefs.getInt("current", 0)
    }

    private fun saveStations() {
        val arr = JSONArray()
        for (s in stations) arr.put(JSONObject().put("name", s.name).put("url", s.url).put("icon", s.icon))
        prefs.edit().putString("stations", arr.toString()).putInt("current", current).apply()
    }

    private fun showStations() {
        val names = stations.map { it.name }.toTypedArray()
        val checked = if (stations.isEmpty()) -1 else current.coerceIn(0, stations.size - 1)
        val d = AlertDialog.Builder(this, dlgTheme)
            .setTitle("Sender  (lange drücken = entfernen)")
            .setSingleChoiceItems(names, checked) { dlg, which ->
                current = which
                playCurrent()
                dlg.dismiss()
            }
            .setPositiveButton("Sender suchen") { _, _ -> askSearch() }
            .setNeutralButton("Eigene URL") { _, _ -> askCustomUrl() }
            .setNegativeButton("Schließen", null)
            .create()
        d.setOnShowListener {
            d.listView?.setOnItemLongClickListener { _, _, pos, _ ->
                d.dismiss()
                confirmRemove(pos)
                true
            }
        }
        d.show()
        fitDialog(d)
    }

    // ================================================================ Kategorien

    /** Sender aus einer Kategorie/Vorschlag, der gerade läuft (nicht in den Favoriten). */
    private var extStation: Station? = null
    private var radioCat = RadioCats.FAV
    private lateinit var catStrip: android.widget.HorizontalScrollView
    private lateinit var catStripRow: LinearLayout
    private lateinit var catBox: android.widget.ScrollView
    private lateinit var catList: LinearLayout
    private val catSugg = HashMap<String, List<Station>>()
    private val catLoading = HashSet<String>()

    private fun curStation(): Station? = extStation ?: stations.getOrNull(current.coerceIn(0, maxOf(0, stations.size - 1)))

    /** Radio-Seite aufgebaut? (eigene Seite mit Kategorien, Liste und Player) */
    private var radioBuilt = false
    private var radioBar2: PlayerBar? = null

    private fun catListMode() = radioBuilt

    private fun setupCats() {
        radioCat = prefs.getString("radioCat", RadioCats.FAV) ?: RadioCats.FAV
        if (RadioCats.cats(prefs).none { it.id == radioCat }) radioCat = RadioCats.FAV
    }

    /** Radio als eigene Seite – gleicher Aufbau wie Podcast und Mediathek. */
    private fun buildRadioPage() {
        val c = pager.container("radio")
        c.removeAllViews()
        val land = isLand()
        val L = Look(skin)
        c.background = BgDrawable(skin.bg, skin, resources.displayMetrics.density)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val hd = PageUi.header(this, L, "Radio", "Suchen", onAction = { radioSearchOpen() }, onBack = { radioBack() })
        radioHead = hd
        col.addView(hd.view)
        catStrip = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        catStripRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        catStrip.addView(catStripRow)
        col.addView(catStrip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(12).toInt(), dp(2).toInt(), dp(12).toInt(), dp(6).toInt())
        })
        catBox = android.widget.ScrollView(this)
        catList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12).toInt(), dp(4).toInt(), dp(12).toInt(), dp(26).toInt())
        }
        catBox.addView(catList)
        col.addView(catBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val bar = PlayerBar(podHost, land, idleRadio = true)
        radioBar2 = bar
        if (land) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            bar.view.gravity = Gravity.CENTER
            row.addView(bar.view, LinearLayout.LayoutParams(PlayerBar.sideWidth(this), ViewGroup.LayoutParams.MATCH_PARENT))
            row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            c.addView(row, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } else {
            val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            v.addView(col, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            v.addView(bar.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            c.addView(v, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        radioBuilt = true
        bar.refresh()
        buildCatStrip()
        buildCatList()
    }

    /** Kategorie-Leiste und Liste neu aufbauen. */
    private fun updateCatUi() {
        if (!radioBuilt) return
        buildCatStrip()
        buildCatList()
    }

    private fun pill(text: String, selected: Boolean, onClick: () -> Unit, onLong: (() -> Unit)? = null) = TextView(this).apply {
        this.text = text
        textSize = 14f
        gravity = Gravity.CENTER
        setSingleLine(true)
        val ph = dp(14).toInt()
        setPadding(ph, dp(9).toInt(), ph, dp(9).toInt())
        setTextColor(if (selected) Look(skin).onAccent else skin.fg)
        typeface = Typeface.create(skin.textFamily, if (selected) Typeface.BOLD else Typeface.NORMAL)
        background = GradientDrawable().apply {
            cornerRadius = dp(1) * minOf(skin.corner + 6f, 20f)
            setColor(if (selected) skin.accent else Color.argb(36, Color.red(skin.fg), Color.green(skin.fg), Color.blue(skin.fg)))
        }
        setOnClickListener { onClick() }
        if (onLong != null) setOnLongClickListener { onLong(); true }
    }

    private fun buildCatStrip() {
        catStripRow.removeAllViews()
        val lpf = { LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(6).toInt() } }
        for (c in RadioCats.cats(prefs)) {
            catStripRow.addView(pill(c.name, c.id == radioCat, onClick = {
                radioCat = c.id
                prefs.edit().putString("radioCat", c.id).apply()
                updateCatUi()
            }, onLong = { catMenu(c) }), lpf())
        }
        catStripRow.addView(pill("＋ Kategorie", false, onClick = { newCat() }), lpf())
        catStrip.post {
            val v = (0 until catStripRow.childCount).map { catStripRow.getChildAt(it) }
                .firstOrNull { (it as? TextView)?.typeface?.isBold == true } ?: return@post
            if (v.right > catStrip.scrollX + catStrip.width || v.left < catStrip.scrollX) catStrip.smoothScrollTo(maxOf(0, v.left - dp(20).toInt()), 0)
        }
    }

    private fun newCat() {
        val et = input("Name, z. B. Hörspiele")
        AlertDialog.Builder(this, dlgTheme)
            .setTitle("Neue Kategorie")
            .setView(padded(et))
            .setPositiveButton("Anlegen") { _, _ ->
                val n = et.text.toString().trim()
                if (n.isEmpty()) return@setPositiveButton
                val l = RadioCats.cats(prefs)
                val c = RadioCat(RadioCats.newId(), n, n.lowercase(Locale.GERMANY))
                l.add(c)
                RadioCats.saveCats(prefs, l)
                radioCat = c.id
                prefs.edit().putString("radioCat", c.id).apply()
                updateCatUi()
            }
            .setNegativeButton("Abbrechen", null)
            .showFit()
    }

    private fun catMenu(c: RadioCat) {
        val l = RadioCats.cats(prefs)
        val i = l.indexOfFirst { it.id == c.id }
        val items = ArrayList<Pair<String, () -> Unit>>()
        if (i > 0) items.add("◀  Nach links" to { l.add(i - 1, l.removeAt(i)); RadioCats.saveCats(prefs, l); updateCatUi() })
        if (i < l.size - 1) items.add("▶  Nach rechts" to { l.add(i + 1, l.removeAt(i)); RadioCats.saveCats(prefs, l); updateCatUi() })
        if (c.id != RadioCats.FAV) {
            items.add("Umbenennen" to {
                val et = input("Name").apply { setText(c.name) }
                AlertDialog.Builder(this, dlgTheme).setTitle("Kategorie umbenennen").setView(padded(et))
                    .setPositiveButton("OK") { _, _ ->
                        val n = et.text.toString().trim()
                        if (n.isNotEmpty()) { l[i].name = n; RadioCats.saveCats(prefs, l); updateCatUi() }
                    }.setNegativeButton("Abbrechen", null).showFit()
            })
            items.add("Löschen" to {
                AlertDialog.Builder(this, dlgTheme).setMessage("Kategorie „${c.name}“ löschen? Die Sender bleiben in anderen Kategorien und Favoriten erhalten.")
                    .setPositiveButton("Löschen") { _, _ ->
                        RadioCats.removeCat(prefs, c.id)
                        if (radioCat == c.id) { radioCat = RadioCats.FAV; prefs.edit().putString("radioCat", radioCat).apply() }
                        updateCatUi()
                    }.setNegativeButton("Abbrechen", null).showFit()
            })
        }
        AlertDialog.Builder(this, dlgTheme).setTitle(c.name)
            .setItems(items.map { it.first }.toTypedArray()) { _, w -> items[w].second() }
            .showFit()
    }

    private fun isFav(s: Station) = stations.any { it.url == s.url }

    private fun toggleFav(s: Station) {
        val i = stations.indexOfFirst { it.url == s.url }
        if (i >= 0) {
            val wasCur = i == current
            stations.removeAt(i)
            if (i < current) current--
            if (current >= stations.size) current = 0
            if (wasCur && wantPlaying && extStation == null) extStation = s
            toast("Aus den Favoriten entfernt")
        } else {
            stations.add(s)
            toast("Zu den Favoriten hinzugefügt")
            Perf.time("loadIcons()") { loadIcons() }
        }
        saveStations()
        Perf.time("showStationName()") { showStationName() }
    }

    private fun addToCat(cat: String, s: Station, play: Boolean = false) {
        if (cat == RadioCats.FAV) { if (!isFav(s)) toggleFav(s) }
        else {
            val l = RadioCats.stations(prefs, cat)
            if (l.none { it.url == s.url }) { l.add(s); RadioCats.saveStations(prefs, cat, l) }
        }
        if (play) playStation(s)
        buildCatList()
    }

    /** Sender abspielen – ist er ein Favorit, wird er dort ausgewählt. */
    private fun playStation(s: Station) {
        val i = stations.indexOfFirst { it.url == s.url }
        if (i >= 0) { extStation = null; current = i } else extStation = s
        playCurrent()
    }

    /** Welche Kategorien hat ein Sender? Mehrfachauswahl. */
    private fun chooseCats(s: Station) {
        val cats = RadioCats.cats(prefs)
        val names = cats.map { it.name }.toTypedArray()
        val checked = BooleanArray(cats.size) { k ->
            val c = cats[k]
            if (c.id == RadioCats.FAV) isFav(s) else RadioCats.stations(prefs, c.id).any { it.url == s.url }
        }
        AlertDialog.Builder(this, dlgTheme)
            .setTitle("„${s.name}“ in Kategorien")
            .setMultiChoiceItems(names, checked) { _, w, v -> checked[w] = v }
            .setPositiveButton("OK") { _, _ ->
                cats.forEachIndexed { k, c ->
                    if (c.id == RadioCats.FAV) { if (checked[k] != isFav(s)) toggleFav(s) }
                    else {
                        val l = RadioCats.stations(prefs, c.id)
                        val has = l.any { it.url == s.url }
                        if (checked[k] && !has) l.add(s)
                        if (!checked[k] && has) l.removeAll { it.url == s.url }
                        if (checked[k] != has) RadioCats.saveStations(prefs, c.id, l)
                    }
                }
                buildCatList()
            }
            .setNegativeButton("Abbrechen", null)
            .showFit()
    }

    /** Lange drücken auf einen Favoriten. */
    private fun favMenu(i: Int) {
        if (i !in stations.indices) return
        val s = stations[i]
        val items = ArrayList<Pair<String, () -> Unit>>()
        if (i > 0) items.add("◀  Nach vorne" to { moveFav(i, i - 1) })
        if (i < stations.size - 1) items.add("▶  Nach hinten" to { moveFav(i, i + 1) })
        items.add("Kategorien …" to { chooseCats(s) })
        items.add("Aus Favoriten entfernen" to { confirmRemove(i) })
        AlertDialog.Builder(this, dlgTheme).setTitle(s.name)
            .setItems(items.map { it.first }.toTypedArray()) { _, w -> items[w].second() }
            .showFit()
    }

    private fun moveFav(from: Int, to: Int) {
        val cur = stations.getOrNull(current)
        stations.add(to, stations.removeAt(from))
        if (cur != null) current = stations.indexOf(cur).coerceAtLeast(0)
        saveStations()
        Perf.time("showStationName()") { showStationName() }
    }

    private fun ensureIcon(s: Station) {
        if (icons.containsKey(s.url) || !s.icon.startsWith("http") || !catLoading.add("ic" + s.url)) return
        io.execute {
            val b = loadBitmap(s.icon)
            if (b != null) { icons[s.url] = b; main.post { buildCatListSoon() } }
        }
    }

    private val catRebuild = Runnable { buildCatList() }
    private fun buildCatListSoon() { main.removeCallbacks(catRebuild); main.postDelayed(catRebuild, 300) }

    private var radioHead: PageUi.Header? = null
    /** null = keine Suche, "" = Eingabe, sonst Suchbegriff mit Treffern. */
    private var radioSearch: String? = null
    private var radioResults: List<Station>? = null
    private var radioSearching = false

    private fun radioSearchOpen() {
        radioSearch = radioSearch ?: ""
        catBox.scrollTo(0, 0)
        buildCatList()
    }

    /** Zurück innerhalb der Radio-Seite; false, wenn es nichts zurückzugehen gibt. */
    private fun radioBack(): Boolean {
        if (radioSearch == null) return false
        radioSearch = if (radioSearch!!.isNotEmpty()) "" else null
        radioResults = null
        buildCatList()
        return true
    }

    private fun radioSearchRun(q: String) {
        radioSearch = q
        radioSearching = true
        radioResults = null
        catBox.scrollTo(0, 0)
        buildCatList()
        if (q.startsWith("http")) {
            // eigene Stream-Adresse
            val name = try { java.net.URL(q).host.removePrefix("www.") } catch (_: Exception) { q }
            radioSearching = false
            radioResults = listOf(Station(name, q, "-"))
            buildCatList()
            return
        }
        val enc = URLEncoder.encode(q, "UTF-8")
        io.execute {
            val result = radioBrowser("/json/stations/search?name=$enc&limit=60&hidebroken=true&order=clickcount&reverse=true")
            val found = ArrayList<Station>()
            if (result != null) {
                val seen = HashSet<String>()
                val de = ArrayList<Station>()
                val other = ArrayList<Station>()
                for (i in 0 until result.length()) {
                    val o = result.getJSONObject(i)
                    val url = o.optString("url_resolved").ifEmpty { o.optString("url") }
                    val name = o.optString("name").trim()
                    if (url.isEmpty() || name.isEmpty() || !seen.add(url)) continue
                    val st = Station(name, url, o.optString("favicon").ifEmpty { "-" })
                    // deutsche Sender zuerst – wie bei der Podcast-Suche
                    if (o.optString("countrycode").equals("DE", true)) de.add(st) else other.add(st)
                }
                found.addAll(de); found.addAll(other)
            }
            main.post {
                if (radioSearch != q) return@post
                radioSearching = false
                radioResults = if (result == null) null else found
                buildCatList()
            }
        }
    }

    private fun catRow(s: Station, own: Boolean, cat: String, search: Boolean = false): View {
        val playing = wantPlaying && !pcMode && curStation()?.url == s.url
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10).toInt(), dp(6).toInt(), dp(10).toInt(), dp(6).toInt())
            val lk = Look(skin)
            background = PageUi.cardBg(this@MainActivity, lk.card).apply {
                if (playing) setStroke((resources.displayMetrics.density * 2).toInt(), skin.accent)
            }
            setOnClickListener { if (playing) stopRadio() else playStation(s) }
            setOnLongClickListener {
                if (search) { chooseCats(s); return@setOnLongClickListener true }
                if (cat == RadioCats.FAV) { favMenu(stations.indexOfFirst { it.url == s.url }); return@setOnLongClickListener true }
                val items = ArrayList<Pair<String, () -> Unit>>()
                if (own) {
                    val l = RadioCats.stations(prefs, cat)
                    val i = l.indexOfFirst { it.url == s.url }
                    if (i > 0) items.add("▲  Nach oben" to { l.add(i - 1, l.removeAt(i)); RadioCats.saveStations(prefs, cat, l); buildCatList() })
                    if (i in 0 until l.size - 1) items.add("▼  Nach unten" to { l.add(i + 1, l.removeAt(i)); RadioCats.saveStations(prefs, cat, l); buildCatList() })
                } else items.add("＋  In diese Kategorie" to { addToCat(cat, s) })
                items.add("Kategorien …" to { chooseCats(s) })
                if (own) items.add("Aus dieser Kategorie entfernen" to {
                    RadioCats.saveStations(prefs, cat, RadioCats.stations(prefs, cat).filter { it.url != s.url })
                    buildCatList()
                })
                AlertDialog.Builder(this@MainActivity, dlgTheme).setTitle(s.name)
                    .setItems(items.map { it.first }.toTypedArray()) { _, w -> items[w].second() }
                    .showFit()
                true
            }
        }
        ensureIcon(s)
        val logo = dp(44).toInt()
        row.addView(logoView(s, logo), LinearLayout.LayoutParams(logo, logo).apply { rightMargin = dp(12).toInt() })
        row.addView(TextView(this).apply {
            text = s.name
            textSize = 15f
            setTextColor(skin.fg)
            typeface = if (playing) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (!own && cat != RadioCats.FAV) row.addView(TextView(this).apply {
            text = "＋"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(skin.fg)
            setPadding(dp(10).toInt(), 0, dp(6).toInt(), 0)
            setOnClickListener { addToCat(cat, s); toast("In „${RadioCats.cats(prefs).firstOrNull { it.id == cat }?.name}“ aufgenommen") }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44).toInt()))
        row.addView(adDot(s), LinearLayout.LayoutParams(dp(26).toInt(), dp(26).toInt()).apply { leftMargin = dp(6).toInt() })
        val fav = isFav(s)
        row.addView(TextView(this).apply {
            text = if (fav) "★" else "☆"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(if (fav) skin.accent else skin.fg)
            setPadding(dp(10).toInt(), 0, dp(4).toInt(), 0)
            setOnClickListener { toggleFav(s); buildCatList() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44).toInt()))
        return row
    }

    private fun catHead(t: String) = PageUi.section(this, Look(skin), t)

    /** Liste der gewählten Kategorie: eigene Sender, darunter Top-Sender als Vorschläge. */
    private fun buildCatList() {
        if (!::catList.isInitialized || !catListMode()) return
        val cat = RadioCats.cats(prefs).firstOrNull { it.id == radioCat } ?: return
        val lk = Look(skin)
        val y = catBox.scrollY
        catList.removeAllViews()
        val lp = { LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, dp(4).toInt(), 0, dp(4).toInt()) } }
        val searching = radioSearch != null
        radioHead?.showBack(searching)
        radioHead?.title?.text = when { !searching -> "Radio"; radioSearch!!.isEmpty() -> "Sender suchen"; else -> "„$radioSearch“" }
        catStrip.visibility = vis(!searching)
        if (searching) {
            val et = EditText(this).apply {
                hint = "Name, Ort oder Stream-Adresse"
                setText(radioSearch)
                setSingleLine(true)
                setTextColor(lk.fg)
                setHintTextColor(lk.sub)
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            }
            val go = {
                val q = et.text.toString().trim()
                if (q.isNotEmpty()) {
                    (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(et.windowToken, 0)
                    radioSearchRun(q)
                }
            }
            et.setOnEditorActionListener { _, id, _ -> if (id == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) { go(); true } else false }
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            r.addView(et, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(PageUi.textButton(this, lk, "Los", 16f) { go() })
            catList.addView(r)
            val res = radioResults
            when {
                radioSearch!!.isEmpty() -> {
                    catList.addView(PageUi.hint(this, lk, "Gesucht wird im freien Senderverzeichnis – z. B. „SWR4“, „Antenne“ oder „Jazz“.\n\nAntippen spielt den Sender, ＋ nimmt ihn in „${cat.name}“ auf, ☆ in die Favoriten.\n\nStatt eines Namens kannst du auch die Stream-Adresse (http…) eines Senders einfügen."))
                    et.requestFocus()
                }
                radioSearching -> catList.addView(PageUi.hint(this, lk, "Suche …"))
                res == null -> catList.addView(PageUi.hint(this, lk, "Sendersuche nicht erreichbar.\n\n$rbLastError\n\nIst das Gerät online und stimmen Datum und Uhrzeit?"))
                res.isEmpty() -> catList.addView(PageUi.hint(this, lk, "Nichts gefunden."))
                else -> {
                    catList.addView(catHead("Sender"))
                    val ownUrls = (if (cat.id == RadioCats.FAV) stations else RadioCats.stations(prefs, cat.id)).map { it.url }.toSet()
                    for (st in res) catList.addView(catRow(st, st.url in ownUrls && cat.id != RadioCats.FAV, cat.id, search = true), lp())
                }
            }
            catBox.post { catBox.scrollTo(0, y) }
            return
        }
        val own = if (cat.id == RadioCats.FAV) stations.toMutableList() else RadioCats.stations(prefs, cat.id)
        for (s in own) catList.addView(catRow(s, true, cat.id), lp())
        if (own.isEmpty()) catList.addView(PageUi.hint(this, lk,
            if (cat.id == RadioCats.FAV) "Noch keine Favoriten.\nOben auf „Suchen“ tippen – oder eine Kategorie wählen und bei einem Sender auf ☆ tippen."
            else "Noch keine eigenen Sender in „${cat.name}“.\nTippe bei einem Vorschlag auf ＋, auf ☆ für die Favoriten – oder oben auf „Suchen“."))
        if (cat.tags.isNotBlank()) {
            catList.addView(catHead("Vorschläge · Top-Sender " + cat.name))
            val sug = catSugg[cat.id]
            if (sug == null) {
                catList.addView(PageUi.hint(this, lk, "Lade …"))
                if (catLoading.add("s" + cat.id)) io.execute {
                    val l = try { RadioCats.suggestions(this, cat) { radioBrowser(it) } } catch (_: Exception) { emptyList() }
                    main.post { catSugg[cat.id] = l; catLoading.remove("s" + cat.id); buildCatList() }
                }
            } else {
                val ownUrls = own.map { it.url }.toSet()
                val rest = sug.filter { it.url !in ownUrls }.sortedBy { if (adState(it) == 1) 1 else 0 }
                if (rest.isEmpty()) catList.addView(PageUi.hint(this, lk, if (sug.isEmpty()) "Keine Vorschläge gefunden." else "Alle Vorschläge sind schon drin."))
                for (s in rest) catList.addView(catRow(s, false, cat.id), lp())
            }
        }
        catBox.post { catBox.scrollTo(0, y) }
    }

    // ================================================================ Werbung beim Start

    /** 0 = unbekannt, 1 = Werbung beim Start, 2 = werbefrei – je Stream-Adresse gemerkt. */
    private fun adFlags(): JSONObject = try { JSONObject(prefs.getString("adFlags", "{}")) } catch (_: Exception) { JSONObject() }
    private fun adState(s: Station) = adFlags().optInt(s.url, 0)
    private fun adMark(s: Station) = when (adState(s)) { 1 -> "  📢"; 2 -> "  ✓"; else -> "" }

    private lateinit var adBadge: TextView

    /** Kleiner Kreis mit $: grau = unbekannt, rot = Werbung beim Start, grün = werbefrei. Antippen wechselt. */
    private fun adDot(s: Station): TextView = TextView(this).apply {
        val st = adState(s)
        val col = when (st) { 1 -> 0xFFE0453A.toInt(); 2 -> 0xFF35A85F.toInt(); else -> Color.argb(110, Color.red(skin.fg), Color.green(skin.fg), Color.blue(skin.fg)) }
        text = "$"
        textSize = 13f
        gravity = Gravity.CENTER
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(if (st == 0) col else Color.WHITE)
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            if (st == 0) setStroke((resources.displayMetrics.density * 1.5f).toInt().coerceAtLeast(1), col) else setColor(col)
        }
        contentDescription = when (st) { 1 -> "Werbung beim Start"; 2 -> "werbefrei"; else -> "Werbung unbekannt" }
        setOnClickListener {
            val o = adFlags()
            val next = (o.optInt(s.url, 0) + 1) % 3
            if (next == 0) o.remove(s.url) else o.put(s.url, next)
            prefs.edit().putString("adFlags", o.toString()).apply()
            toast(when (next) { 1 -> "„${s.name}“: Werbung beim Einschalten"; 2 -> "„${s.name}“: werbefrei"; else -> "Markierung entfernt" })
            buildCatList()
        }
    }

    private fun setupAdBadge() {
        val rm = findViewById<LinearLayout>(R.id.radioMain)
        adBadge = TextView(this).apply {
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(dp(12).toInt(), dp(4).toInt(), dp(12).toInt(), dp(4).toInt())
            visibility = View.GONE
            setOnClickListener {
                val st = curStation() ?: return@setOnClickListener
                val o = adFlags()
                val next = (o.optInt(st.url, 0) + 1) % 3
                if (next == 0) o.remove(st.url) else o.put(st.url, next)
                prefs.edit().putString("adFlags", o.toString()).apply()
                toast(when (next) { 1 -> "Gemerkt: „${st.name}“ hat Werbung beim Einschalten"; 2 -> "Gemerkt: „${st.name}“ ist werbefrei"; else -> "Markierung entfernt" })
                updateAdBadge()
                buildFavorites()
                buildCatList()
            }
        }
        val i = rm.indexOfChild(tvNowPlaying)
        rm.addView(adBadge, i + 1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(2).toInt()
        })
    }

    /** Kleines Zeichen unter dem Sendernamen: antippen schaltet ? → Werbung → werbefrei. */
    private fun updateAdBadge() {
        radioBar2?.refresh()
        if (!::adBadge.isInitialized || !::skin.isInitialized) return
        val st = curStation()
        if (st == null || pcMode || !wantPlaying || night) { adBadge.visibility = View.GONE; return }
        adBadge.visibility = View.VISIBLE
        val (txt, col) = when (adState(st)) {
            1 -> "📢 Werbung beim Start" to 0xFFE0563B.toInt()
            2 -> "✓ werbefrei" to 0xFF3FAE6A.toInt()
            else -> "📢 Werbung?" to skin.sub
        }
        adBadge.text = txt
        adBadge.setTextColor(col)
        adBadge.background = GradientDrawable().apply {
            cornerRadius = dp(12)
            setStroke(dp(1).toInt(), col)
        }
    }

    private fun confirmRemove(pos: Int) {
        if (pos !in stations.indices) return
        val s = stations[pos]
        AlertDialog.Builder(this, dlgTheme)
            .setMessage("„${s.name}“ aus den Favoriten entfernen?")
            .setPositiveButton("Entfernen") { _, _ ->
                val wasCurrent = pos == current
                stations.removeAt(pos)
                icons.remove(s.url)
                if (pos < current) current--
                if (current >= stations.size) current = 0
                if (wasCurrent && wantPlaying) stopRadio()
                saveStations()
                Perf.time("showStationName()") { showStationName() }
            }
            .setNegativeButton("Abbrechen", null)
            .showFit()
    }

    private fun addStation(s: Station) {
        val idx = stations.indexOfFirst { it.url == s.url }
        current = if (idx >= 0) idx else {
            stations.add(s)
            stations.size - 1
        }
        saveStations()
        playCurrent()
        Perf.time("loadIcons()") { loadIcons() }
    }

    private fun input(hint: String, type: Int = InputType.TYPE_CLASS_TEXT): EditText =
        EditText(this).apply {
            this.hint = hint
            inputType = type
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }

    private fun padded(vararg views: View): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val p = dp(20).toInt()
        setPadding(p, p / 2, p, 0)
        for (v in views) addView(v)
    }

    private fun askSearch() {
        val et = input("z. B. SWR4, Antenne, Jazz …")
        AlertDialog.Builder(this, dlgTheme)
            .setTitle("Radiosender suchen")
            .setView(padded(et))
            .setPositiveButton("Suchen") { _, _ ->
                val q = et.text.toString().trim()
                if (q.isNotEmpty()) searchStations(q)
            }
            .setNegativeButton("Abbrechen", null)
            .showFit()
    }

    @Volatile private var rbLastError = ""
    @Volatile private var rbServers: List<String>? = null

    /** Aktuelle Server des Senderverzeichnisses (wechseln gelegentlich) – per DNS ermitteln, sonst feste Liste. */
    private fun rbServerList(): List<String> {
        rbServers?.let { return it }
        val found = ArrayList<String>()
        try {
            for (a in java.net.InetAddress.getAllByName("all.api.radio-browser.info")) {
                val h = a.canonicalHostName
                if (h.endsWith("radio-browser.info")) found.add("https://$h")
            }
        } catch (_: Exception) { }
        val fixed = listOf("https://de1.api.radio-browser.info", "https://de2.api.radio-browser.info",
            "https://fi1.api.radio-browser.info", "https://nl1.api.radio-browser.info", "https://at1.api.radio-browser.info",
            "https://all.api.radio-browser.info")
        val l = (found.shuffled() + fixed).distinct()
        rbServers = l
        return l
    }

    private fun radioBrowser(path: String): JSONArray? {
        val errs = ArrayList<String>()
        for (srv in rbServerList()) {
            try {
                val r = JSONArray(httpGet(srv + path))
                // funktionierenden Server nach vorne
                rbServers = listOf(srv) + (rbServers ?: emptyList()).filter { it != srv }
                rbLastError = ""
                return r
            } catch (e: Exception) {
                errs.add(srv.removePrefix("https://").substringBefore('.') + ": " + (e.message ?: e.javaClass.simpleName).take(60))
            }
        }
        rbServers = null
        rbLastError = errs.take(3).joinToString("\n")
        return null
    }

    private fun searchStations(q: String) {
        toast("Suche „$q“ …")
        val enc = URLEncoder.encode(q, "UTF-8")
        io.execute {
            val result = radioBrowser("/json/stations/search?name=$enc&limit=40&hidebroken=true&order=clickcount&reverse=true")
            main.post {
                if (result == null) {
                    AlertDialog.Builder(this, dlgTheme)
                        .setTitle("Sendersuche nicht erreichbar")
                        .setMessage("Das Senderverzeichnis antwortet nicht.\n\n$rbLastError\n\nIst das Gerät online und stimmen Datum und Uhrzeit?")
                        .setPositiveButton("OK", null)
                        .showFit()
                    return@post
                }
                val found = mutableListOf<Station>()
                val labels = mutableListOf<String>()
                for (i in 0 until result.length()) {
                    val o = result.getJSONObject(i)
                    val url = o.optString("url_resolved").ifEmpty { o.optString("url") }
                    val name = o.optString("name").trim()
                    if (url.isEmpty() || name.isEmpty()) continue
                    found.add(Station(name, url, o.optString("favicon").ifEmpty { "-" }))
                    val br = o.optInt("bitrate", 0)
                    val info = listOf(o.optString("countrycode"), o.optString("codec"), if (br > 0) "$br kbit/s" else "")
                        .filter { it.isNotEmpty() }.joinToString(" · ")
                    labels.add(if (info.isEmpty()) name else "$name\n$info")
                }
                if (found.isEmpty()) {
                    toast("Nichts gefunden")
                    return@post
                }
                AlertDialog.Builder(this, dlgTheme)
                    .setTitle("Treffer – antippen zum Hinzufügen")
                    .setItems(labels.toTypedArray()) { _, which ->
                        if (catListMode()) addToCat(radioCat, found[which], play = true) else addStation(found[which])
                    }
                    .setNegativeButton("Abbrechen", null)
                    .showFit()
            }
        }
    }

    private fun askCustomUrl() {
        val name = input("Name")
        val url = input("Stream-URL (http…)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        AlertDialog.Builder(this, dlgTheme)
            .setTitle("Sender per URL hinzufügen")
            .setView(padded(name, url))
            .setPositiveButton("Hinzufügen") { _, _ ->
                val u = url.text.toString().trim()
                val n = name.text.toString().trim().ifEmpty { u }
                if (u.startsWith("http")) addStation(Station(n, u)) else toast("Ungültige URL")
            }
            .setNegativeButton("Abbrechen", null)
            .showFit()
    }

    // ================================================================ Timer & Optionen

    private fun showTimer() {
        val mins = intArrayOf(0, 15, 30, 45, 60, 90, 120)
        val labels = mins.map { if (it == 0) "Aus" else "$it Minuten" }.toTypedArray()
        AlertDialog.Builder(this, dlgTheme)
            .setTitle("Einschlaf-Timer")
            .setItems(labels) { _, which ->
                val m = mins[which]
                if (m == 0) {
                    sleepAt = 0
                    tvTimerBadge.text = ""
                } else {
                    sleepAt = System.currentTimeMillis() + m * 60_000L
                    tvTimerBadge.text = "$m′"
                    if (!wantPlaying) playCurrent()
                }
            }
            .showFit()
    }

    private fun showSettings() {
        val labels = arrayOf(
            "Wetter für aktuellen Standort",
            "Heutige Termine anzeigen",
            "Nachtmodus automatisch (22–7 Uhr)",
            "Radio beim Start automatisch abspielen"
        )
        val checked = booleanArrayOf(
            prefs.getBoolean("useGps", true),
            prefs.getBoolean("showEvents", true),
            prefs.getBoolean("autoNight", true),
            prefs.getBoolean("autoplay", false)
        )
        AlertDialog.Builder(this, dlgTheme)
            .setTitle("Optionen")
            .setMultiChoiceItems(labels, checked) { _, i, v -> checked[i] = v }
            .setPositiveButton("OK") { _, _ ->
                prefs.edit()
                    .putBoolean("useGps", checked[0])
                    .putBoolean("showEvents", checked[1])
                    .putBoolean("autoNight", checked[2])
                    .putBoolean("autoplay", checked[3])
                    .apply()
                lastAutoNight = null
                checkAutoNight(Calendar.getInstance().get(Calendar.HOUR_OF_DAY))
                askPermissionsIfNeeded()
                refreshWeather()
                Perf.time("loadEvents()") { loadEvents() }
            }
            .setNeutralButton("Fester Ort") { _, _ -> askPlace() }
            .setNegativeButton("Design") { _, _ -> showSkins() }
            .showFit()
    }

    private fun askPlace() {
        val et = input("Ort, z. B. Todtnau")
        AlertDialog.Builder(this, dlgTheme)
            .setTitle("Fester Ort für das Wetter")
            .setView(padded(et))
            .setPositiveButton("Suchen") { _, _ ->
                val q = et.text.toString().trim()
                if (q.isNotEmpty()) searchPlace(q)
            }
            .setNegativeButton("Abbrechen", null)
            .showFit()
    }

    private fun searchPlace(q: String) {
        val enc = URLEncoder.encode(q, "UTF-8")
        io.execute {
            val res: JSONArray? = try {
                JSONObject(httpGet("https://geocoding-api.open-meteo.com/v1/search?name=$enc&count=8&language=de&format=json"))
                    .optJSONArray("results")
            } catch (_: Exception) { null }
            main.post {
                if (res == null || res.length() == 0) {
                    toast("Ort nicht gefunden")
                    return@post
                }
                val labels = Array(res.length()) { i ->
                    val o = res.getJSONObject(i)
                    listOf(o.optString("name"), o.optString("admin1"), o.optString("country"))
                        .filter { it.isNotEmpty() }.joinToString(", ")
                }
                AlertDialog.Builder(this, dlgTheme)
                    .setTitle("Welcher Ort?")
                    .setItems(labels) { _, which ->
                        val o = res.getJSONObject(which)
                        prefs.edit()
                            .putString("placeName", o.optString("name"))
                            .putFloat("lat", o.getDouble("latitude").toFloat())
                            .putFloat("lon", o.getDouble("longitude").toFloat())
                            .putBoolean("useGps", false)
                            .apply()
                        refreshWeather()
                    }
                    .setNegativeButton("Abbrechen", null)
                    .showFit()
            }
        }
    }

    // ================================================================ Hilfen

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun open(url: String): HttpURLConnection {
        var u = URL(url)
        var redirects = 0
        while (true) {
            val c = u.openConnection() as HttpURLConnection
            c.connectTimeout = 10000
            c.readTimeout = 15000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", "DC-Radiouhr/1.1 (Android)")
            val code = c.responseCode
            if (code in 300..399 && redirects < 5) {
                val loc = c.getHeaderField("Location")
                c.disconnect()
                if (loc == null) throw IOException("Redirect ohne Ziel")
                u = URL(u, loc)
                redirects++
                continue
            }
            if (code !in 200..299) {
                c.disconnect()
                throw IOException("HTTP $code")
            }
            return c
        }
    }

    private fun httpGet(url: String): String {
        val c = open(url)
        try {
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private fun httpGetBytes(url: String, max: Int): ByteArray {
        val c = open(url)
        try {
            c.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > max) throw IOException("zu groß")
                }
                return out.toByteArray()
            }
        } finally {
            c.disconnect()
        }
    }
}
