package se.tony.zidootv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Screens that want to know when the music changes track, pauses or stops. */
interface MusicListener {
    fun musicChanged()
}

private fun clockOf(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return String.format(java.util.Locale.ROOT, "%d:%02d", s / 60, s % 60)
}

/** Square album cover from the music app. Without a picture: a note on a dark background. */
private fun Screen.coverView(album: Album, size: Float, now: Boolean = true): FrameLayout {
    val box = FrameLayout(a).apply { setBackgroundColor(Ui.PANEL) }
    ui.rounded(box, .4f)
    box.addView(ui.label("♪", size * .35f, 0x33FFFFFF).apply { gravity = Gravity.CENTER }, ui.fill())
    if (now) box.addView(image(album.cover), ui.fill())
    return box
}

/* ----- Music: all albums ----- */
class MusicHome(a: MainActivity) : Screen(a), MusicListener {
    private var scanning = false
    /** The latest read failed. Then we wait for Reload instead of trying over and over again. */
    private var failed = false
    private var hadMusic = false
    override val usesLibrary = false

    override fun musicChanged() {
        if (current && a.player.active != hadMusic) a.redraw(a.window.currentFocus?.tag as? String)
    }

    private fun rescan() {
        if (scanning) return
        scanning = true
        failed = false
        a.bg({ a.music.scan() }, {
            scanning = false
            if (current) a.redraw(a.window.currentFocus?.tag as? String)
        }, {
            scanning = false
            failed = true
            a.toast("Could not read the music: ${it.message}")
            if (current) a.redraw(null)
        })
    }

    override fun render() {
        hadMusic = a.player.active
        val root = FrameLayout(a)
        root.setBackgroundColor(Ui.BG)
        val albums = a.music.albums
        root.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(ui.label("Music", 2.3f, light = true))
            if (a.music.scanned) addView(ui.label(Ui.plural(albums.size, "album", "albums") + " · " + Ui.plural(albums.sumOf { it.count }, "track", "tracks"), 1f, Ui.DIM)
                .apply { setPadding(ui.px(1.5f), 0, 0, 0) })
        }, ui.at(4.5f, 2.6f))

        val bar = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            if (a.player.active) {
                addView(ui.pill("♪  Now playing", "nowplaying", true) { a.go(NowPlaying(a)) })
                addView(View(a), LinearLayout.LayoutParams(ui.px(.6f), 1))
            }
            addView(ui.pill("Reload", "rescan") { rescan(); a.redraw("rescan") })
        }
        root.addView(bar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END).apply {
            rightMargin = ui.px(4.5f)
            topMargin = ui.px(2.7f)
        })

        if (scanning || (!a.music.scanned && !failed)) {
            if (!scanning) rescan()
            root.addView(ui.spinner(), FrameLayout.LayoutParams(ui.px(3f), ui.px(3f), Gravity.CENTER))
            a.setScreen(root)
            a.restoreFocus(this, bar.getChildAt(bar.childCount - 1))
            return
        }
        if (albums.isEmpty()) {
            root.addView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                addView(ui.label(if (failed) "The music could not be read" else "No music found", 2f, bold = true))
                addView(ui.label(if (failed) "Choose Reload to try again." else "Add a music folder in Zidoo's Music Player, let it scan, then choose Reload.", 1.3f, Ui.MUTED)
                    .apply { setPadding(0, ui.px(.6f), 0, 0) })
            }, ui.at(4.5f, 12f))
            a.setScreen(root)
            a.restoreFocus(this, bar.getChildAt(bar.childCount - 1))
            return
        }

        // The albums in rows of six.
        val grid = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.px(4.5f), ui.px(1f), ui.px(4.5f), ui.px(4f))
            clipChildren = false
            clipToPadding = false
        }
        var first: View? = null
        val lines = ArrayList<Pair<View, List<Pair<Album, FrameLayout>>>>()
        for (row in albums.chunked(COLS)) {
            val covers = ArrayList<Pair<Album, FrameLayout>>()
            val line = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                clipChildren = false
                clipToPadding = false
            }
            for (al in row) {
                val cover = coverView(al, CARD, now = false)
                covers.add(al to cover)
                val card = albumCard(al, cover)
                if (first == null) first = card
                line.addView(card, LinearLayout.LayoutParams(ui.px(CARD), ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = ui.px(GAP) })
            }
            lines.add(line to covers)
            grid.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.px(1.6f) })
        }
        val scroll = ScrollView(a).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            clipChildren = false
            addView(grid)
        }
        root.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = ui.px(6.8f) })
        // Only the covers near the screen are kept in memory. From the top last, so the topmost are fetched first.
        val shown = HashMap<FrameLayout, View>()
        fun fillCovers() {
            val from = scroll.scrollY - scroll.height
            val to = scroll.scrollY + 2 * scroll.height
            for ((line, covers) in lines.asReversed()) {
                val near = line.bottom >= from && line.top <= to
                for ((al, box) in covers) {
                    if (near && box !in shown) {
                        val v = image(al.cover)
                        shown[box] = v
                        box.addView(v, ui.fill())
                    } else if (!near) shown.remove(box)?.let { v -> box.removeView(v) }
                }
            }
        }
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> fillCovers() }
        a.setScreen(root)
        scroll.post { fillCovers() }
        a.restoreFocus(this, first)
    }

    private fun albumCard(al: Album, cover: FrameLayout): View {
        val px = ui.px(CARD)
        val ring = GradientDrawable().apply { cornerRadius = .4f * ui.rem; setStroke(ui.px(.18f), Ui.INK) }
        val playing = a.player.active && a.player.albumId == al.id
        val col = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            tag = "a${al.id}"
            isFocusable = true
            isClickable = true
            clipChildren = false
            addView(cover, LinearLayout.LayoutParams(px, px))
            addView(ui.label((if (playing) "♪ " else "") + al.name, 1f, if (playing) Ui.GOLD else Ui.INK, bold = true, lines = 1).apply { setPadding(0, ui.px(.7f), 0, 0) })
            addView(ui.label(Ui.plural(al.count, "track", "tracks"), .9f, Ui.MUTED, lines = 1).apply { setPadding(0, ui.px(.2f), 0, 0) })
        }
        col.setOnFocusChangeListener { _, on ->
            cover.foreground = if (on) ring else null
            cover.elevation = if (on) ui.rem else 0f
            cover.animate().scaleX(if (on) 1.07f else 1f).scaleY(if (on) 1.07f else 1f).setDuration(140).start()
        }
        col.setOnClickListener { a.go(AlbumScreen(a, al)) }
        return col
    }

    private companion object {
        const val COLS = 6
        const val CARD = 12.6f
        const val GAP = 2f
    }
}

/* ----- An album ----- */
class AlbumScreen(a: MainActivity, private val album: Album) : Screen(a), MusicListener {
    override val usesLibrary = false

    override fun musicChanged() {
        if (current) a.redraw(a.window.currentFocus?.tag as? String)
    }

    private fun play(t: Track) {
        a.player.play(album, t)
        a.startedMusic()
        a.go(NowPlaying(a))
    }

    override fun render() {
        val tracks = a.music.cachedTracks(album)
        if (tracks == null) {
            val root = FrameLayout(a)
            root.setBackgroundColor(Ui.BG)
            root.addView(ui.spinner(), FrameLayout.LayoutParams(ui.px(3f), ui.px(3f), Gravity.CENTER))
            a.setScreen(root)
            a.bg({ a.music.tracks(album) }, { if (current) render() }, { e -> if (current) a.failed(e) { render() } })
            return
        }
        val root = FrameLayout(a)
        root.setBackgroundColor(Ui.BG)
        val size = 26f
        root.addView(coverView(album, size), ui.at(5f, 5f, size, size))

        val artists = tracks.map { it.artist }.filter { it.isNotEmpty() }.distinct()
        val info = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            addView(ui.label("ALBUM", .95f, Ui.GOLD, bold = true).apply { letterSpacing = .28f })
            addView(ui.label(album.name, 3.4f, light = true, lines = 2).apply { setPadding(0, ui.px(.6f), 0, 0) })
            val minutes = tracks.sumOf { it.duration } / 60000
            val sub = listOf(if (artists.size > 2) "Various artists" else artists.joinToString(", "), Ui.plural(tracks.size, "track", "tracks"),
                if (minutes > 0) "$minutes min" else "").filter { it.isNotEmpty() }.joinToString("  ·  ")
            addView(ui.label(sub, 1.1f, Ui.BODY).apply { setPadding(0, ui.px(.7f), 0, 0) })
        }
        root.addView(info, ui.at(5f, 33f, 26f))

        val playingHere = a.player.active && a.player.albumId == album.id
        val play = ui.button("▶  Play", "play", primary = true) { tracks.firstOrNull()?.let { play(it) } }
        val buttons = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(play)
            if (playingHere) {
                addView(View(a), LinearLayout.LayoutParams(ui.px(.8f), 1))
                addView(ui.button("♪  Now playing", "nowplaying") { a.go(NowPlaying(a)) })
            }
        }
        root.addView(buttons, ui.at(5f, 44.5f))

        val list = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, ui.px(5f), 0, ui.px(5f))
        }
        var nowRow: View? = null
        tracks.forEachIndexed { i, t ->
            val now = playingHere && a.player.trackId == t.id
            val row = trackRow(i, t, now)
            if (now) nowRow = row
            list.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.px(.3f) })
        }
        val scroll = ScrollView(a).apply {
            isVerticalScrollBarEnabled = false
            addView(list)
        }
        root.addView(scroll, FrameLayout.LayoutParams(ui.px(54f), ViewGroup.LayoutParams.MATCH_PARENT).apply { leftMargin = ui.px(37f) })
        a.setScreen(root)
        a.restoreFocus(this, nowRow ?: play)
    }

    private fun trackRow(i: Int, t: Track, now: Boolean): View {
        val color = if (now) Ui.GOLD else Ui.INK
        val no = ui.label(if (now) "♪" else (i + 1).toString(), 1.1f, if (now) Ui.GOLD else Ui.DIM).apply { gravity = Gravity.END }
        val title = ui.label(t.title, 1.25f, color, lines = 1)
        val meta = ui.label(listOf(Music.channels(t.channels), if (t.duration > 0) clockOf(t.duration) else "").filter { it.isNotEmpty() }.joinToString("    "), .9f, Ui.DIM)
        val row = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = "t${t.id}"
            isFocusable = true
            isClickable = true
            setPadding(ui.px(1.2f), ui.px(.9f), ui.px(1.4f), ui.px(.9f))
            addView(no, LinearLayout.LayoutParams(ui.px(2.2f), ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = ui.px(1.6f) })
            addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(meta)
        }
        val bg = GradientDrawable().apply { cornerRadius = .4f * ui.rem; setColor(0) }
        row.background = bg
        row.setOnFocusChangeListener { _, on ->
            bg.setColor(if (on) Ui.INK else 0)
            val dark = 0xFF0B0E14.toInt()
            title.setTextColor(if (on) dark else color)
            no.setTextColor(if (on) dark else if (now) Ui.GOLD else Ui.DIM)
            meta.setTextColor(if (on) dark else Ui.DIM)
        }
        row.setOnClickListener { play(t) }
        return row
    }
}

/* ----- Now playing ----- */
class NowPlaying(a: MainActivity) : Screen(a), MusicListener {
    override val usesLibrary = false
    private var mood: MoodView? = null
    private var title: TextView? = null
    private var sub: TextView? = null
    private var kicker: TextView? = null
    private var format: TextView? = null
    private var timeNow: TextView? = null
    private var timeAll: TextView? = null
    private var bar: View? = null
    private var shownTrack = -2

    override fun musicChanged() {
        if (current) update()
    }

    override fun render() {
        a.askForFiles()
        val root = FrameLayout(a)
        root.setBackgroundColor(Ui.BG)
        val mv = MoodView(a, a.player, ui)
        mv.tag = "mood"
        mood = mv
        root.addView(mv, ui.fill())

        // The text to the right of the cover (which is drawn by MoodView).
        kicker = ui.label("", .95f, Ui.GOLD, bold = true).apply { letterSpacing = .28f }
        title = ui.label("", 3.4f, light = true, lines = 2).apply { setPadding(0, ui.px(.8f), 0, 0) }
        sub = ui.label("", 1.35f, Ui.BODY, lines = 2).apply { setPadding(0, ui.px(.8f), 0, 0) }
        format = ui.label("", .9f, Ui.MUTED, bold = true).apply { letterSpacing = .1f; setPadding(0, ui.px(1.2f), 0, 0) }
        timeNow = ui.label("0:00", .95f, Ui.BODY)
        timeAll = ui.label("0:00", .95f, Ui.BODY)
        val track = FrameLayout(a)
        track.addView(View(a).apply { setBackgroundColor(0x33FFFFFF) }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.px(.25f)))
        val fill = View(a).apply { setBackgroundColor(Ui.GOLD) }
        bar = fill
        track.addView(fill, FrameLayout.LayoutParams(0, ui.px(.25f)))
        val times = FrameLayout(a).apply {
            addView(timeNow)
            addView(timeAll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END))
        }
        root.addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            addView(kicker)
            addView(title)
            addView(sub)
            addView(format)
            addView(track, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.px(.25f)).apply { topMargin = ui.px(3f) })
            addView(times, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.px(.7f) })
        }, ui.atBottom(5f, 19f, 52f))
        val credit = ui.label("", .7f, 0x99C9CFD7.toInt(), lines = 1).apply { gravity = Gravity.END }
        root.addView(credit, FrameLayout.LayoutParams(ui.px(40f), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            rightMargin = ui.px(5f)
            topMargin = ui.px(5f)
        })
        mv.onCredit = { credit.text = if (it.isEmpty()) "" else "Photo: $it  ·  Wikimedia Commons" }
        root.addView(ui.label("OK  pause     ◀ ▶  track     ⏪ ⏩  seek", .8f, Ui.DIM).apply { letterSpacing = .08f },
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
                rightMargin = ui.px(5f)
                topMargin = ui.px(3f)
            })

        a.setScreen(root)
        mv.requestFocus()
        shownTrack = -2
        update()
        every(250) { tick() }
        onLeave { mv.release() }
    }

    private fun tick() {
        val p = a.player
        val dur = p.duration
        val pos = p.position
        timeNow?.text = clockOf(pos)
        timeAll?.text = if (dur > 0) clockOf(dur) else "–:––"
        val b = bar ?: return
        val full = (b.parent as? View)?.width ?: 0
        (b.layoutParams as? FrameLayout.LayoutParams)?.let {
            it.width = if (dur > 0) (full * (pos.toFloat() / dur)).toInt().coerceIn(0, full) else 0
            b.layoutParams = it
        }
        format?.text = p.format
    }

    private fun update() {
        val p = a.player
        if (!p.active) {
            kicker?.text = "NOTHING PLAYING"
            if (shownTrack != -1) {
                shownTrack = -1
                title?.text = "Choose an album in Music"
                sub?.text = ""
                mood?.load(null, null)
            }
            tick()
            return
        }
        kicker?.text = if (p.playing) "NOW PLAYING" else "PAUSED"
        if (shownTrack != p.trackId) {
            shownTrack = p.trackId
            title?.text = p.title
            sub?.text = listOf(p.artist, p.albumName).filter { it.isNotEmpty() }.joinToString("  ·  ")
            mood?.load(p.path, p.artist)
        }
        tick()
        mood?.invalidate()
    }
}

/**
 * The picture for the music, deliberately calm. Photos of the artist (from Wikimedia Commons) fill the screen and change with a
 * slow cross-fade and a barely noticeable zoom. Along the bottom edge, a soft frequency band in the colour of the photo
 * rises and falls with the music (bass on the left). Everything glides: up quickly, down slowly.
 */
class MoodView(private val act: MainActivity, private val player: MusicPlayer, private val ui: Ui) : View(act) {
    var onCredit: (String) -> Unit = {}
    private var wave: Waveform? = null
    private var artist: String? = null
    private var photos: List<Artists.Photo> = emptyList()
    private var next = 0
    private var loadingPhoto = false
    private var cur: android.graphics.Bitmap? = null
    private var old: android.graphics.Bitmap? = null
    private var curAt = 0L
    private var flip = false
    private var tint = Ui.GOLD
    val failed get() = wave?.failed == true

    private val n = FFT
    private val l = FloatArray(n)
    private val r = FloatArray(n)
    private val re = FloatArray(n)
    private val im = FloatArray(n)
    private val window = FloatArray(n) { (.5 - .5 * Math.cos(2 * Math.PI * it / (n - 1))).toFloat() }
    private val bands = FloatArray(BANDS)
    private val slow = FloatArray(BANDS)
    private var level = 0f
    private var loud = 1e-3f
    private val edges = IntArray(BANDS + 1)
    private var edgesRate = 0

    private val bmpPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    private val shade = android.graphics.Paint()
    private val leftShade = android.graphics.Paint()
    private val bottomShade = android.graphics.Paint()
    private val fillPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val backPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val linePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.STROKE }
    private val glow = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val looks = HashMap<android.graphics.Paint, List<Any>>()
    private val path = android.graphics.Path()
    private val dst = android.graphics.RectF()
    private val src = android.graphics.Rect()

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    fun load(file: String?, who: String?) {
        wave?.stop()
        wave = file?.let { Waveform(it) }
        if (who != artist) {
            artist = who
            photos = emptyList()
            next = 0
            onCredit("")
            // No pictures of the artist: beautiful photos of concerts, instruments and nature.
            act.net({ (if (who.isNullOrBlank()) emptyList() else act.artists.photos(who)).ifEmpty { act.artists.mood() } }) { list ->
                if (artist == who) {
                    photos = list
                    next = 0
                    // The picture shown now belongs to the previous artist: change at once.
                    curAt = 0
                    invalidate()
                }
            }
        }
        invalidate()
    }

    /** The next photo, when it is time. It is fetched first and fades in once it is there. */
    private fun advance(now: Long) {
        if (loadingPhoto || photos.isEmpty()) return
        if (cur != null && now - curAt < SLIDE) return
        val photo = photos[next % photos.size]
        next++
        loadingPhoto = true
        val who = artist
        act.images.load(photo.url) { bmp ->
            loadingPhoto = false
            if (who != artist || bmp == null) return@load
            old = cur
            cur = bmp
            curAt = android.os.SystemClock.uptimeMillis()
            flip = !flip
            act.images.work({ colorOf(bmp) }) { c -> if (cur === bmp) { tint = c; invalidate() } }
            onCredit(photo.credit)
            invalidate()
        }
    }

    private fun colorOf(bmp: android.graphics.Bitmap): Int = try {
        val soft = bmp.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
        vivid(android.graphics.Bitmap.createScaledBitmap(soft, 10, 10, true))
    } catch (e: Exception) { Ui.GOLD }

    /** The most saturated of the picture's colours, lightened to stand out against the dark. */
    private fun vivid(b: android.graphics.Bitmap): Int {
        val hsv = FloatArray(3)
        var best = Ui.GOLD
        var score = -1f
        for (y in 0 until b.height) for (x in 0 until b.width) {
            android.graphics.Color.colorToHSV(b.getPixel(x, y), hsv)
            val s = hsv[1] * (.4f + hsv[2])
            if (s > score) { score = s; best = b.getPixel(x, y) }
        }
        android.graphics.Color.colorToHSV(best, hsv)
        if (hsv[1] < .25f) return Ui.GOLD
        hsv[1] = hsv[1].coerceIn(.45f, .8f)
        hsv[2] = hsv[2].coerceAtLeast(.85f)
        return android.graphics.Color.HSVToColor(hsv)
    }

    fun release() {
        wave?.stop()
        wave = null
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> player.toggle()
            KeyEvent.KEYCODE_DPAD_LEFT -> if (event.repeatCount == 0) player.previous()
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (event.repeatCount == 0) player.next()
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val fw = w.toFloat()
        val fh = h.toFloat()
        leftShade.shader = android.graphics.LinearGradient(0f, 0f, fw * .65f, 0f, 0xD907090D.toInt(), 0x0007090D, android.graphics.Shader.TileMode.CLAMP)
        bottomShade.shader = android.graphics.LinearGradient(0f, fh, 0f, fh * .4f, 0xF207090D.toInt(), 0x0007090D, android.graphics.Shader.TileMode.CLAMP)
    }

    /** The photo fills the screen. Cropped towards the top, where faces tend to be, and zooms slowly. */
    private fun drawPhoto(c: Canvas, bmp: android.graphics.Bitmap, since: Long, alpha: Int, right: Boolean) {
        val w = width.toFloat()
        val h = height.toFloat()
        val t = (since / (SLIDE + FADE).toFloat()).coerceIn(0f, 1f)
        val zoom = 1.03f + .05f * t
        val want = w / h
        val have = bmp.width / bmp.height.toFloat()
        val cw: Float
        val ch: Float
        if (have > want) { ch = bmp.height / zoom; cw = ch * want } else { cw = bmp.width / zoom; ch = cw / want }
        val pan = if (right) t else 1f - t
        val x = (bmp.width - cw) * (.35f + .3f * pan)
        val y = (bmp.height - ch) * .3f
        src.set(x.toInt(), y.toInt(), (x + cw).toInt(), (y + ch).toInt())
        dst.set(0f, 0f, w, h)
        bmpPaint.alpha = alpha
        c.drawBitmap(bmp, src, dst, bmpPaint)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (h == 0f) return
        val now = android.os.SystemClock.uptimeMillis()
        advance(now)
        analyse()

        val since = now - curAt
        val mix = (since / FADE.toFloat()).coerceIn(0f, 1f)
        old?.let { if (mix < 1f) drawPhoto(c, it, since + SLIDE, 255, !flip) }
        cur?.let { drawPhoto(c, it, since, (255 * mix).toInt(), flip) }
        if (mix >= 1f) old = null
        if (cur == null) {
            // No photos: a soft glow in the middle that follows the loudness.
            glow.shader = android.graphics.RadialGradient(w / 2, h * .45f, h * (.55f + .1f * level),
                intArrayOf(withAlpha(tint, (25 + 45 * level).toInt()), withAlpha(tint, 0)), null, android.graphics.Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, h, glow)
        }
        shade.color = 0x40000000
        c.drawRect(0f, 0f, w, h, shade)
        c.drawRect(0f, 0f, w, h, leftShade)
        c.drawRect(0f, 0f, w, h, bottomShade)

        // The frequency band along the bottom edge: a slow layer behind and a faster one in front.
        val height = h * .26f
        drawBand(c, slow, w, h, height * 1.1f, backPaint, null, 60)
        drawBand(c, bands, w, h, height, fillPaint, linePaint, 130)

        // Redrawn 30 times a second while the music plays, and during cross-fades.
        if (isAttachedToWindow && (player.playing || level > .01f || mix < 1f)) postInvalidateDelayed(33)
        else if (isAttachedToWindow) postInvalidateDelayed(1000)
    }

    private fun withAlpha(color: Int, alpha: Int) = (color and 0xFFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    /** A smooth curve through the bands, filled downwards with a gradient. */
    private fun drawBand(c: Canvas, v: FloatArray, w: Float, base: Float, height: Float, fill: android.graphics.Paint, line: android.graphics.Paint?, alpha: Int) {
        path.reset()
        val step = w / (BANDS - 1)
        fun y(i: Int) = base - ui.rem * .4f - v[i.coerceIn(0, BANDS - 1)] * height
        path.moveTo(0f, base)
        path.lineTo(0f, y(0))
        for (i in 0 until BANDS - 1) {
            val x0 = i * step
            val x1 = (i + 1) * step
            val mx = (x0 + x1) / 2
            path.cubicTo(mx, y(i), mx, y(i + 1), x1, y(i + 1))
        }
        path.lineTo(w, base)
        path.close()
        // The gradient is only rebuilt when the colour or size changes, not on every frame.
        val look = listOf(tint, base, height)
        if (looks[fill] != look) {
            looks[fill] = look
            fill.shader = android.graphics.LinearGradient(0f, base - height, 0f, base,
                withAlpha(tint, alpha), withAlpha(tint, 0), android.graphics.Shader.TileMode.CLAMP)
        }
        c.drawPath(path, fill)
        if (line != null) {
            line.color = withAlpha(tint, 200)
            line.strokeWidth = ui.rem * .12f
            // Only the upper edge: the same curve without the bottom.
            path.reset()
            path.moveTo(0f, y(0))
            for (i in 0 until BANDS - 1) {
                val x0 = i * step
                val x1 = (i + 1) * step
                val mx = (x0 + x1) / 2
                path.cubicTo(mx, y(i), mx, y(i + 1), x1, y(i + 1))
            }
            c.drawPath(path, line)
        }
    }

    /** The frequencies right now. The bands are spaced logarithmically from 40 Hz to 16 kHz, the way the ear hears. */
    private fun analyse() {
        val wv = wave
        val got = player.playing && wv != null && wv.read(player.position * 1000 - 20_000, n, l, r)
        if (!got) {
            for (i in 0 until BANDS) { bands[i] *= .92f; slow[i] *= .96f }
            level *= .92f
            return
        }
        val rate = wv!!.rate
        if (rate != edgesRate) {
            edgesRate = rate
            for (i in 0..BANDS) {
                val f = 40.0 * Math.pow(16000.0 / 40.0, i.toDouble() / BANDS)
                edges[i] = (f * n / rate).toInt().coerceIn(1, n / 2 - 1)
            }
        }
        var sum = 0f
        for (i in 0 until n) {
            val m = (l[i] + r[i]) * .5f
            sum += m * m
            re[i] = m * window[i]
            im[i] = 0f
        }
        fft(re, im)
        val rms = Math.sqrt((sum / n).toDouble()).toFloat()
        // The gain follows the music slowly, so quiet and loud records move equally much.
        loud = if (rms > loud) loud + (rms - loud) * .05f else loud + (rms - loud) * .005f
        val lvl = (rms / loud.coerceAtLeast(1e-3f) * .6f).coerceIn(0f, 1f)
        level += (lvl - level) * (if (lvl > level) .25f else .05f)
        for (b in 0 until BANDS) {
            var e = 0f
            val from = edges[b]
            val to = maxOf(edges[b + 1], from + 1)
            for (k in from until to) e = maxOf(e, re[k] * re[k] + im[k] * im[k])
            // Decibels relative to full scale (a tone with amplitude 1 gives 0 dB), with a tilt so the treble doesn't vanish.
            val mag = Math.sqrt(e.toDouble()) / (n / 4.0)
            val db = 20f * Math.log10(mag + 1e-9).toFloat() + 12f * b / BANDS
            val ref = 20f * Math.log10(loud.coerceAtLeast(1e-4f).toDouble()).toFloat()
            val v = ((db - ref + 40f) / 40f).coerceIn(0f, 1f)
            bands[b] += (v - bands[b]) * (if (v > bands[b]) .35f else .08f)
            slow[b] += (v - slow[b]) * .03f
        }
        // Neighbouring bands are evened out, so the curve is smooth and not jagged.
        for (pass in 0 until 2) for (b in 1 until BANDS - 1) bands[b] = (bands[b - 1] + 2 * bands[b] + bands[b + 1]) / 4f
    }

    /** Ordinary FFT (radix 2, in place). */
    private fun fft(x: FloatArray, y: FloatArray) {
        val size = x.size
        var j = 0
        for (i in 1 until size) {
            var bit = size shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                var t = x[i]; x[i] = x[j]; x[j] = t
                t = y[i]; y[i] = y[j]; y[j] = t
            }
        }
        var len = 2
        while (len <= size) {
            val ang = -2 * Math.PI / len
            val wr = Math.cos(ang).toFloat()
            val wi = Math.sin(ang).toFloat()
            var i = 0
            while (i < size) {
                var cr = 1f
                var ci = 0f
                for (k in 0 until len / 2) {
                    val a = i + k
                    val b = a + len / 2
                    val tr = x[b] * cr - y[b] * ci
                    val ti = x[b] * ci + y[b] * cr
                    x[b] = x[a] - tr; y[b] = y[a] - ti
                    x[a] += tr; y[a] += ti
                    val ncr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = ncr
                }
                i += len
            }
            len = len shl 1
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        release()
    }

    companion object {
        const val FFT = 2048
        const val BANDS = 36
        /** How long a photo is shown, and the cross-fade to the next. */
        const val SLIDE = 14_000L
        const val FADE = 2_500L
    }
}
