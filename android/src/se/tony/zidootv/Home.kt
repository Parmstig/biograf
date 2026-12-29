package se.tony.zidootv

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max

/**
 * The two pictures of the start page with a soft, slanted blend in the middle. The chosen side is bright and the other dimmed.
 * Everything is drawn by one view, and only when something changes: at rest it costs nothing.
 */
class SplitBackdrop(ctx: Context, private val images: Images) : View(ctx) {
    private inner class Side(val left: Boolean) {
        var path = ""
        var bmp: Bitmap? = null
        var shown = 0f
        /** 0 = dimmed, 1 = bright. */
        var light = .5f
        val picture = Paint(Paint.FILTER_BITMAP_FLAG)
        val shade = Paint()
    }

    private val sides = listOf(Side(true), Side(false))
    private val bottom = Paint()
    private val top = Paint()
    private var glow: ValueAnimator? = null

    fun show(leftPath: String?, rightPath: String?) {
        for ((side, path) in sides.zip(listOf(leftPath, rightPath))) {
            if (path == null || path == side.path) continue
            side.path = path
            val ready = images.peek(path) != null
            images.load(path, { side.path == path }) { b ->
                if (b == null || side.path != path) return@load
                side.bmp = b
                paint(side)
                if (ready) { side.shown = 1f; invalidate() } else ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 450
                    addUpdateListener { side.shown = it.animatedValue as Float; invalidate() }
                    start()
                }
            }
        }
    }

    /** [side]: 0 = left chosen, 1 = right, -1 = none (the focus is somewhere else). */
    fun light(side: Int, animate: Boolean = true) {
        val from = sides.map { it.light }
        val to = listOf(0, 1).map { if (side < 0) .5f else if (side == it) 1f else 0f }
        glow?.cancel()
        if (!animate) {
            sides.forEachIndexed { i, s -> s.light = to[i] }
            invalidate()
            return
        }
        glow = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener { a ->
                sides.forEachIndexed { i, s -> s.light = Ui.lerp(from[i], to[i], a.animatedValue as Float) }
                invalidate()
            }
            start()
        }
    }

    /** Gradient across the slanted seam. */
    private fun seam(width: Float, from: Int, to: Int): Shader {
        val w = this.width.toFloat()
        val h = height.toFloat()
        val lean = .1f
        val x = width * w / 2
        val y = x * lean * w / h
        return LinearGradient(w / 2 - x, h / 2 - y, w / 2 + x, h / 2 + y, from, to, Shader.TileMode.CLAMP)
    }

    private fun paint(s: Side) {
        val b = s.bmp ?: return
        if (width == 0 || height == 0) return
        val area = width * PART
        val scale = max(area / b.width, height / b.height.toFloat())
        val picture = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply {
                setScale(scale, scale)
                // Faces are usually in the upper half.
                postTranslate((if (s.left) 0f else width - area) + (area - b.width * scale) / 2, (height - b.height * scale) * .3f)
            })
        }
        // The right picture fades in over the left one. The left one fades out at its right edge, in case the right one is missing.
        val edge = if (s.left) LinearGradient(width * .5f, 0f, area, 0f, -1, 0x00FFFFFF, Shader.TileMode.CLAMP) else seam(.1f, 0x00FFFFFF, -1)
        s.picture.shader = ComposeShader(picture, edge, PorterDuff.Mode.DST_IN)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w == 0 || h == 0) return
        sides.forEach { paint(it) }
        sides[0].shade.shader = seam(.1f, 0xFF07090D.toInt(), 0x0007090D)
        sides[1].shade.shader = seam(.1f, 0x0007090D, 0xFF07090D.toInt())
        bottom.shader = LinearGradient(0f, h.toFloat(), 0f, 0f, intArrayOf(Ui.BG, 0xCC07090D.toInt(), 0x3307090D, 0x0007090D),
            floatArrayOf(0f, .3f, .7f, 1f), Shader.TileMode.CLAMP)
        top.shader = LinearGradient(0f, 0f, 0f, h * .34f, 0xF007090D.toInt(), 0x0007090D, Shader.TileMode.CLAMP)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        for (s in sides) if (s.bmp != null) {
            s.picture.alpha = (255 * s.shown).toInt()
            if (s.left) c.drawRect(0f, 0f, w * PART, h, s.picture) else c.drawRect(w * (1 - PART), 0f, w, h, s.picture)
        }
        for (s in sides) {
            s.shade.alpha = (165 * (1 - s.light)).toInt()
            c.drawRect(0f, 0f, w, h, s.shade)
        }
        c.drawRect(0f, 0f, w, h, top)
        c.drawRect(0f, 0f, w, h, bottom)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        glow?.cancel()
    }

    private companion object {
        /** How much of the width each picture covers. They overlap in the middle. */
        const val PART = .6f
    }
}

/* ----- Home ----- */
class Home(a: MainActivity) : Screen(a), MusicListener {
    private var hadMusic = false
    override val listsLibrary = true

    /** The "Now playing" pill only shows while music is playing. */
    override fun musicChanged() {
        if (current && a.player.active != hadMusic) redrawHere()
    }

    /** New or upcoming titles have been fetched. */
    fun picksArrived() {
        if (current) redrawHere()
    }

    private fun redrawHere() = a.redraw(a.window.currentFocus?.tag as? String)

    private fun clock(): String = java.util.Calendar.getInstance().let { c ->
        String.format(java.util.Locale.ROOT, "%02d:%02d", c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE))
    }

    private fun left(pos: Long, duration: Long) = runtime(duration - pos).let { if (it.isEmpty()) "" else "$it left" }

    /** One half of the header: texts, and a button showing what OK does. The whole half takes focus. */
    private inner class Half(key: String, kicker: String, private val side: Int, private val backdrop: SplitBackdrop) {
        val title = ui.label("", 2.8f, light = true, lines = 2)
        val facts = ui.label("", 1.1f, Ui.INK, lines = 1)
        val ratings = ui.label("", 1.1f, Ui.BODY, lines = 1)
        private val shape = GradientDrawable().apply { cornerRadius = 3 * ui.rem; setColor(0x26FFFFFF) }
        val action = ui.label("", 1.05f, bold = true, lines = 1).apply {
            setPadding(ui.px(1.5f), ui.px(.65f), ui.px(1.5f), ui.px(.65f))
            background = shape
        }
        private val texts = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            fun add(v: View, top: Float) = addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.px(top) })
            add(ui.label(kicker, .95f, Ui.GOLD, bold = true).apply { letterSpacing = .28f }, 0f)
            add(title, .5f)
            add(facts, .6f)
            add(ratings, .35f)
            add(action, .9f)
        }
        val view = FrameLayout(a).apply {
            tag = key
            isFocusable = true
            isClickable = true
            defaultFocusHighlightEnabled = false
            addView(texts, FrameLayout.LayoutParams(ui.px(38f), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
                leftMargin = ui.px(if (side == 0) 5f else 4f)
                bottomMargin = ui.px(1f)
            })
            setOnFocusChangeListener { _, on -> chosen(on) }
        }

        fun chosen(on: Boolean) {
            shape.setColor(if (on) Ui.INK else 0x26FFFFFF)
            action.setTextColor(if (on) 0xFF0B0E14.toInt() else Ui.INK)
            texts.animate().alpha(if (on) 1f else .72f).setDuration(200).start()
            if (on) backdrop.light(side) else backdrop.light(-1)
        }
    }

    private fun ratingText(r: Ratings) = r.items().joinToString("  ·  ") { "${it.source} ${it.value}" }

    private fun fillMovie(h: Half, backdrop: SplitBackdrop): Boolean {
        val pick = lib.tonight() ?: run {
            h.title.text = if (lib.items.none { it.type == MOVIE }) "No movies yet" else "All caught up"
            h.facts.text = "Every movie in your library is watched"
            h.action.text = "Browse movies"
            h.view.setOnClickListener { a.go(Browse(a, "movies")) }
            return false
        }
        val item = lib.find(pick.id) ?: pick.item()
        h.title.text = pick.name
        h.action.text = "More about tonight's movie"
        h.view.setOnClickListener { a.go(Movie(a, pick.id)) }
        fun fill(s: Summary) {
            h.facts.text = listOf((if (s.year > 0) s.year else pick.year).takeIf { it > 0 }?.toString() ?: "", runtime(s.runtimeMs), s.genres.take(3).joinToString(", "))
                .filter { it.isNotEmpty() }.joinToString("  ·  ")
            h.ratings.text = ratingText(s.ratings)
        }
        h.facts.text = if (pick.year > 0) pick.year.toString() else ""
        lib.cachedSummary(pick.id)?.let { fill(it) }
        a.bg({ lib.summary(item) }, { s ->
            if (current) fill(s)
            a.net({ lib.rated(item) }) { r -> if (r != null && current) fill(r) }
        }, {})
        return true
    }

    private fun fillEpisode(h: Half): Boolean {
        val e = lib.nextEpisode ?: run {
            h.title.text = "No episode waiting"
            h.facts.text = "Every episode in your library is watched"
            h.action.text = "Browse TV shows"
            h.view.setOnClickListener { a.go(Browse(a, "tv")) }
            return false
        }
        val no = "S${e.seasonNo} · E${e.episodeNo}"
        val going = State.resumable(e.position, e.duration)
        h.title.text = e.show
        h.facts.text = listOf("Season ${e.seasonNo}, episode ${e.episodeNo}", e.title).filter { it.isNotEmpty() }.joinToString("  ·  ")
        h.ratings.text = if (going) left(e.position, e.duration) else runtime(e.duration)
        h.action.text = (if (going) "▶  Resume " else "▶  Play ") + no
        h.view.setOnClickListener { a.play { lib.playEpisode(e) } }
        // Hold OK: the page of the series.
        h.view.setOnLongClickListener { a.go(Series(a, e.showId)); true }
        return true
    }

    private fun ring(radius: Float) = GradientDrawable().apply { cornerRadius = radius * ui.rem; setStroke(ui.px(.18f), Ui.INK) }

    private fun focusable(box: FrameLayout, key: String, radius: Float, grow: Float) {
        box.tag = key
        box.isFocusable = true
        box.isClickable = true
        box.defaultFocusHighlightEnabled = false
        box.setBackgroundColor(Ui.PANEL)
        ui.rounded(box, radius)
        val ring = ring(radius)
        box.setOnFocusChangeListener { _, on ->
            box.foreground = if (on) ring else null
            box.elevation = if (on) ui.rem else 0f
            box.animate().scaleX(if (on) grow else 1f).scaleY(if (on) grow else 1f).setDuration(140).start()
        }
    }

    /** Card for a title that is not in the library. */
    private fun discoverCard(t: Discover.Title, key: String, line: String): View {
        val box = FrameLayout(a)
        focusable(box, "$key${t.id}", .6f, 1.1f)
        // The title lies beneath the poster and shows until it has loaded, or if there is none.
        box.addView(ui.label(t.title, 1.1f, Ui.BODY, bold = true, lines = 4).apply {
            gravity = Gravity.CENTER
            setPadding(ui.px(.8f), ui.px(.8f), ui.px(.8f), 0)
        }, ui.at(0f, 0f, 10f, 11.5f))
        if (t.tall) box.addView(image(t.image), ui.fill())
        box.addView(View(a).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x00000000, 0xE6000000.toInt()))
        }, ui.atBottom(0f, 0f, 10f, 5f))
        box.addView(ui.label(line, .82f, Ui.INK, bold = true, lines = 1), ui.atBottom(.8f, .8f, 8.6f))
        box.setOnClickListener { a.go(DiscoverTitle(a, t, a.picks.scores[t.id] ?: 0.0)) }
        return box
    }

    /** Card in the Continue row: poster, title and how much is left. No backdrop needed. */
    private fun continueCard(it: Item): View {
        val box = FrameLayout(a)
        focusable(box, "c${it.id}", .6f, 1.05f)
        box.addView(image(Api.poster(it.id)), ui.at(0f, 0f, 8f, 12f))
        val title = ui.label(it.name, 1.2f, bold = true, lines = 3)
        val sub = ui.label(left(it.position, it.duration), .95f, Ui.BODY, lines = 2).apply { setPadding(0, ui.px(.5f), 0, 0) }
        box.addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            addView(title)
            addView(sub)
        }, ui.at(9.2f, 1.2f, CARD_W - 10.4f))
        box.addView(View(a).apply { setBackgroundColor(0x33FFFFFF) }, ui.atBottom(9.2f, 1.2f, CARD_W - 10.4f, .32f))
        box.addView(View(a).apply { setBackgroundColor(Ui.GOLD) }, ui.atBottom(9.2f, 1.2f, (CARD_W - 10.4f) * it.progress.coerceAtLeast(.02f), .32f))

        var open: () -> Unit = { openItem(a, it) }
        val redraw = { if (current) a.redraw("c${it.id}") }
        // Hold OK: reset what has been started. Seasons and collections only know what that is further down.
        var reset: (() -> Unit)? = if (it.type == MOVIE) ({ askReset(a, it.id, null, it.name, it.position, it, redraw) }) else null
        // Series: which episode. Collection: which movie, and open it directly.
        when (it.type) {
            SEASON, SHOW -> a.bg({
                lib.seasonsOf(it).firstNotNullOfOrNull { sid ->
                    lib.episodes(lib.detail(sid))
                        .firstOrNull { e -> !State.watched(e) && State.resumable(State.position(e), e.optLong("duration")) }
                        ?.let { e -> Triple(sid, e.obj("aggregation"), e) }
                }
            }, { r ->
                if (r != null) {
                    val (sid, inner, e) = r
                    val no = "S${inner.optInt("seasonNumber")} · E${inner.optInt("episodeNumber")}"
                    val pos = State.position(e)
                    sub.text = listOf(no, left(pos, e.optLong("duration"))).filter { t -> t.isNotEmpty() }.joinToString("  ·  ")
                    reset = { askReset(a, e.optInt("id"), sid, "${it.name}  $no", pos, it, redraw) }
                }
            }, {})
            COLLECTION -> a.bg({
                (lib.members[it.id] ?: lib.filmsOf(it.id)).firstOrNull { f -> f.inProgress }
            }, { f ->
                if (f != null) {
                    title.text = f.name
                    sub.text = left(f.position, f.duration)
                    open = { a.go(Movie(a, f.id)) }
                    reset = { askReset(a, f.id, null, f.name, f.position, it, redraw) }
                }
            }, {})
        }
        box.setOnClickListener { _ -> open() }
        box.setOnLongClickListener { _ ->
            reset?.invoke() ?: a.toast("Open the title to choose what to remove")
            true
        }
        return box
    }

    override fun render() {
        hadMusic = a.player.active
        val root = FrameLayout(a)
        val page = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(0, 0, 0, ui.px(2.4f))
        }

        // The header: the movie of the day on the left, the next episode on the right.
        val hero = FrameLayout(a)
        val backdrop = SplitBackdrop(a, images)
        hero.addView(backdrop, ui.fill())
        val movie = Half("tonight", "TONIGHT'S MOVIE", 0, backdrop)
        val episode = Half("next", "NEXT EPISODE", 1, backdrop)
        val hasMovie = fillMovie(movie, backdrop)
        val hasEpisode = fillEpisode(episode)
        backdrop.show(lib.tonight()?.takeIf { hasMovie }?.let { Api.backdrop(it.id, 1280) }, lib.nextEpisode?.takeIf { hasEpisode }?.let { Api.backdrop(it.showId, 1280) })
        hero.addView(movie.view, ui.at(0f, 6f, 48f, HERO - 6f))
        hero.addView(episode.view, ui.at(48f, 6f, 48f, HERO - 6f))

        // The menu at the top.
        val clock = ui.label(clock(), 1.8f, light = true)
        hero.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            fun add(v: View, gap: Float = .7f) = addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = ui.px(gap) })
            add(ui.brand(), 2.4f)
            add(ui.pill("Movies", "movies") { a.go(Browse(a, "movies")) })
            add(ui.pill("Collections", "collections") { a.go(Browse(a, "collections")) })
            add(ui.pill("TV Shows", "tv") { a.go(Browse(a, "tv")) })
            add(ui.pill("Music", "music") { a.go(MusicHome(a)) })
        }, ui.at(5f, 2.2f))
        hero.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            fun add(v: View, gap: Float) = addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = ui.px(gap) })
            if (a.player.active) add(ui.pill("♪  Now playing", "nowplaying", true) { a.go(NowPlaying(a)) }, .7f)
            add(ui.pill("Reload", "reload") { a.refresh(true) }, 1.6f)
            add(clock, 0f)
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END).apply {
            rightMargin = ui.px(5f)
            topMargin = ui.px(2.2f)
        })
        page.addView(hero, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.px(HERO)))

        fun row(name: String, hint: String, cards: List<View>, w: Float, h: Float) {
            if (cards.isEmpty()) return
            page.addView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                clipToPadding = false
                addView(LinearLayout(a).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.BOTTOM
                    setPadding(ui.px(5f), ui.px(1.2f), 0, 0)
                    addView(ui.label(name, .9f, Ui.MUTED, bold = true).apply { letterSpacing = .28f })
                    if (hint.isNotEmpty()) addView(ui.label(hint, .8f, Ui.DIM).apply { setPadding(ui.px(1.4f), 0, 0, 0) })
                })
                addView(railOf(cards, w, h))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val today = java.time.LocalDate.now()
        val picks = a.picks
        row("RECENTLY ADDED", "", lib.recent(14).map { posterCard(it) }, 10f, 15f)
        row("CONTINUE WATCHING", "Hold OK to remove", lib.continuing.filter { it.id != lib.nextEpisode?.showId }.take(12).map { continueCard(it) }, CARD_W, 12f)
        row("HOT RIGHT NOW", "New releases you don't have", picks.hot.map { t ->
            discoverCard(t, "h", (if (t.isMovie) "Movie" else "Series") + "  ★ " + String.format(java.util.Locale.ROOT, "%.1f", picks.scores[t.id] ?: 0.0))
        }, 10f, 15f)
        row("UPCOMING MOVIES", "", picks.upcoming.filter { Fresh.isUpcoming(it.first, today) }.map { t ->
            discoverCard(t, "u", t.date().split(' ').let { d -> if (d.size == 3) "${d[0]} ${d[1].take(3)} ${d[2]}" else t.first })
        }, 10f, 15f)

        // Say what is going on while the lists are missing, instead of the rows just being absent.
        val d = a.discover
        if (picks.hot.isEmpty() || picks.upcoming.isEmpty()) {
            val missing = listOf("Hot Right Now".takeIf { picks.hot.isEmpty() }, "Upcoming Movies".takeIf { picks.upcoming.isEmpty() }).filterNotNull().joinToString(" and ")
            val text = when {
                d.busy -> "Fetching $missing … This takes a few minutes the first time"
                d.problem.isNotEmpty() -> "Could not fetch $missing: ${d.problem.take(70)}. Press OK to try again"
                d.stale -> "Press OK to fetch $missing"
                else -> "Nothing to show in $missing today"
            }
            page.addView(ui.pill(text, "discover") { a.refreshDiscover() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = ui.px(5f)
                topMargin = ui.px(1.2f)
            })
        }

        val scroll = PageScroll(a).apply {
            addView(page, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        root.addView(scroll, ui.fill())
        a.setScreen(root)
        backdrop.light(-1, animate = false)
        every(10000) { clock.text = clock() }
        a.restoreFocus(this, movie.view)
    }

    private companion object {
        /** Height of the header. Below it, Recently added and half of the next row fit, so you can tell there is more further down. */
        const val HERO = 24f
        const val CARD_W = 24f
    }
}

/* ----- A title that is not in the library ----- */
class DiscoverTitle(a: MainActivity, private val t: Discover.Title, private val score: Double) : Screen(a) {
    override val usesLibrary = false

    override fun render() {
        val root = FrameLayout(a)
        val cover = FrameLayout(a).apply {
            setBackgroundColor(Ui.PANEL)
            ui.rounded(this, .8f)
            addView(ui.label(t.title, 2f, Ui.BODY, bold = true).apply { gravity = Gravity.CENTER; setPadding(ui.px(1.5f), 0, ui.px(1.5f), 0) }, ui.fill())
            if (t.tall) addView(image(t.image), ui.fill())
        }
        root.addView(cover, FrameLayout.LayoutParams(ui.px(21f), ui.px(31.5f), Gravity.CENTER_VERTICAL).apply { leftMargin = ui.px(5f) })

        val soon = Fresh.isUpcoming(t.first, java.time.LocalDate.now())
        val ratingRow = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        fun rate(r: Ratings) {
            ratingRow.removeAllViews()
            for (i in r.items()) ratingRow.addView(ui.rating(i), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = ui.px(.8f) })
        }
        if (score > 0) rate(Ratings(imdb = score, imdbOnline = true))
        val review = reviewLabel(1.2f, 3)
        val extract = ui.label(t.extract, 1.2f, Ui.BODY, lines = 9).apply { setLineSpacing(0f, 1.4f) }
        val button = ui.button("Back", "back") { a.onBackPressed() }
        root.addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            fun add(v: View, top: Float) = addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.px(top) })
            add(ui.label(if (soon) "UPCOMING MOVIE" else if (t.isMovie) "NEW MOVIE" else "NEW SERIES", .95f, Ui.GOLD, bold = true).apply { letterSpacing = .28f }, 0f)
            add(ui.label(t.title, 3.6f, light = true, lines = 2), .8f)
            add(ui.label((if (soon) "Premieres " else "Premiered ") + t.date(), 1.3f, Ui.INK, bold = true), .9f)
            if (t.description.isNotEmpty()) add(ui.label(t.description, 1.05f, Ui.MUTED, lines = 1), .5f)
            add(ratingRow, 1f)
            add(review, 0f)
            add(extract, 1f)
            add(button, 1.6f)
            add(ui.label("Not in your library  ·  Text and picture from Wikipedia", .9f, Ui.DIM), 1.4f)
        }, FrameLayout.LayoutParams(ui.px(60f), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL).apply { leftMargin = ui.px(30.5f) })
        a.setScreen(root)
        if (!soon && t.imdb.isNotEmpty()) a.net({ a.online.improve(t.imdb, Ratings()) to a.online.consensus(t.imdb).orEmpty() }) { (r, c) ->
            if (!current) return@net
            rate(r)
            if (c.isNotEmpty()) {
                extract.maxLines = 6
                showReview(review, c)
            }
        }
        a.restoreFocus(this, button)
    }
}
