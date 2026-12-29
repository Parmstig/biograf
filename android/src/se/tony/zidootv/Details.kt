package se.tony.zidootv

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import org.json.JSONObject

/**
 * The scrolling page of the detail screens. The part with focus is placed mid-screen, and at the top the whole
 * header is always shown. Android otherwise scrolls as little as possible, which hides the title and the headings.
 */
class PageScroll(ctx: Context) : ScrollView(ctx) {
    /** The page has left the top, or is back there. */
    var onLowered: (Boolean) -> Unit = {}
    private var lowered = false
    private var waiting: View? = null
    private var placed = false

    init {
        isVerticalScrollBarEnabled = false
        isFocusable = false
        clipChildren = false
    }

    // Up and down move the focus as usual, instead of scrolling a bit at a time.
    override fun executeKeyEvent(event: KeyEvent) = false
    override fun computeScrollDeltaToGetChildRectOnScreen(rect: Rect?) = 0

    override fun requestChildFocus(child: View?, focused: View?) {
        super.requestChildFocus(child, focused)
        if (focused == null) return
        if (isLaidOut && !isLayoutRequested) reveal(focused) else waiting = focused
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        waiting?.let { waiting = null; reveal(it) }
    }

    private fun reveal(v: View) {
        val page = getChildAt(0) as? ViewGroup ?: return
        var part = v
        while (part.parent !== page) part = part.parent as? View ?: return
        // What already fits on the first screen must not make the page jump.
        val to = if (page.indexOfChild(part) == 0 || part.bottom <= height) 0
        else (part.top + part.height / 2 - height / 2).coerceIn(0, maxOf(0, page.height - height))
        if (placed) smoothScrollTo(0, to) else scrollTo(0, to)
        placed = true
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        val now = t > height / 8
        if (now != lowered) { lowered = now; onLowered(now) }
    }
}

/** Shared by the movie and series pages: a full-screen backdrop, facts and buttons, and rows below. */
abstract class DetailScreen(a: MainActivity, protected val id: Int) : Screen(a) {
    protected var busy = false

    /** The parts of the page from the top. The first is the header with title and buttons. */
    protected class Page(val root: FrameLayout, val backdrop: BackdropView, val column: LinearLayout)

    protected fun page(): Page {
        val root = FrameLayout(a)
        val bd = BackdropView(a, images)
        root.addView(bd, ui.fill())
        val column = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(0, 0, 0, ui.px(3f))
        }
        root.addView(PageScroll(a).apply {
            addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            // The rows are easier to read when the picture is dimmed.
            onLowered = { down -> bd.animate().alpha(if (down) .35f else 1f).setDuration(260).start() }
        }, ui.fill())
        return Page(root, bd, column)
    }

    /** The header's texts and ratings. The ratings are filled in once they have been fetched from the web. */
    protected inner class Hero(kicker: String, title: String, facts: List<String>, badges: List<String>, overview: String, credit: String, private val vote: Double) {
        private val ratingRow = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        private val text = ui.label(overview, 1.25f, Ui.BODY, lines = 4).apply { setLineSpacing(0f, 1.3f) }
        private val review = reviewLabel(1.1f, 2)
        val buttons = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        val view = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.px(5f), ui.px(4.4f), ui.px(5f), ui.px(1.2f))
            fun add(v: View, top: Float, width: Float = 60f) = addView(v, LinearLayout.LayoutParams(ui.px(width), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.px(top) })
            if (kicker.isNotEmpty()) add(ui.label(kicker.uppercase(), .95f, Ui.GOLD, bold = true, lines = 1).apply { letterSpacing = .22f }, 0f)
            add(ui.label(title, 3.8f, light = true, lines = 2), .8f)
            add(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(ui.label(facts.joinToString("  ·  "), 1.15f, Ui.INK, lines = 1))
                for ((n, b) in badges.withIndex()) {
                    addView(View(a), LinearLayout.LayoutParams(ui.px(if (n == 0) 1.4f else .5f), 1))
                    addView(badge(b))
                }
            }, 1f, 84f)
            add(ratingRow, 1.1f)
            if (overview.isNotEmpty()) add(text, 1.2f)
            add(review, 0f)
            if (credit.isNotEmpty()) add(ui.label(credit, 1.05f, Ui.MUTED, lines = 1), 1f)
            add(buttons, 1.6f, 86f)
        }

        fun rate(r: Ratings) {
            ratingRow.removeAllViews()
            val chips = r.items().map { ui.rating(it) }.ifEmpty {
                if (vote > 0) listOf(ui.chip("★ " + String.format(java.util.Locale.ROOT, "%.1f", vote))) else emptyList()
            }
            for (c in chips) ratingRow.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = ui.px(.8f) })
        }

        fun quote(c: String) {
            if (c.isEmpty()) return
            text.maxLines = 3
            showReview(review, c)
        }

        fun button(v: View): View {
            buttons.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = ui.px(1f) })
            return v
        }

        /** Fresh ratings from IMDb and Rotten Tomatoes, and the critics' consensus. [imdb] may need a lookup on the web. */
        fun fetch(base: Ratings, imdb: () -> String?) = a.net({
            val key = imdb().orEmpty()
            if (key.isEmpty()) null else a.online.improve(key, base) to a.online.consensus(key).orEmpty()
        }) { x ->
            if (x != null && current) {
                rate(x.first)
                quote(x.second)
            }
        }
    }

    /** Format badge. 4K in gold, Dolby in white, the rest outlined. */
    private fun badge(f: String): View {
        val gold = f.startsWith("4K")
        val dolby = f.startsWith("Dolby")
        return ui.label(f, .82f, if (gold) 0xFF17110A.toInt() else Color.WHITE, bold = true).apply {
            letterSpacing = .04f
            setPadding(ui.px(.55f), ui.px(.22f), ui.px(.55f), ui.px(.22f))
            background = GradientDrawable().apply {
                cornerRadius = .25f * ui.rem
                when {
                    gold -> setColor(Ui.GOLD)
                    dolby -> { setColor(0x33000000); setStroke(ui.px(.08f), Color.WHITE) }
                    else -> setStroke(ui.px(.08f), 0x99FFFFFF.toInt())
                }
            }
        }
    }

    /** A row with a heading. */
    protected fun row(p: Page, title: String, cards: List<View>, w: Float, h: Float) {
        if (cards.isEmpty()) return
        p.column.addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(0, ui.px(1.4f), 0, 0)
            addView(ui.label(title.uppercase(), .9f, Ui.MUTED, bold = true, lines = 1).apply {
                letterSpacing = .28f
                setPadding(ui.px(5f), 0, ui.px(5f), 0)
            })
            addView(railOf(cards, w, h))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    protected fun castRow(p: Page, actors: List<JSONObject>) =
        row(p, "Cast", actors.filter { it.text("name").isNotEmpty() }.distinctBy { it.text("name") }.take(14).mapIndexed { i, x -> person(x, i) }, 9f, 11.6f)

    private fun person(o: JSONObject, no: Int): View {
        val name = o.text("name")
        val face = FrameLayout(a).apply { setBackgroundColor(Ui.PANEL) }
        ui.rounded(face, 3.6f)
        // The initials show if the photo is missing.
        face.addView(ui.label(name.split(' ').filter { it.isNotEmpty() }.let { w -> listOfNotNull(w.firstOrNull(), w.drop(1).lastOrNull()) }
            .joinToString("") { it.take(1) }, 1.8f, Ui.DIM, light = true).apply { gravity = Gravity.CENTER }, ui.fill())
        val path = o.text("profilePath")
        val url = if (path.startsWith("https://")) path else if (path.startsWith("/")) "https://image.tmdb.org/t/p/w185$path" else ""
        if (url.isNotEmpty()) face.addView(image(url), ui.fill())
        val label = ui.label(name, .92f, Ui.BODY, bold = true, lines = 1).apply { gravity = Gravity.CENTER }
        val ring = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(ui.px(.2f), Ui.INK) }
        return LinearLayout(a).apply {
            tag = "a$no"
            isFocusable = true
            defaultFocusHighlightEnabled = false
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(face, LinearLayout.LayoutParams(ui.px(7.2f), ui.px(7.2f)).apply { topMargin = ui.px(.3f) })
            addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.px(.8f) })
            addView(ui.label(o.text("character"), .82f, Ui.DIM, lines = 1).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.px(.3f) })
            setOnFocusChangeListener { _, on ->
                face.foreground = if (on) ring else null
                label.setTextColor(if (on) Color.WHITE else Ui.BODY)
            }
        }
    }

    /** Similar titles from the library. Fetched afterwards and placed last. */
    protected fun similarRow(p: Page, genres: List<Int>, movie: Boolean) {
        if (genres.isEmpty()) return
        a.bg({ lib.similar(id, genres, movie) }, { list ->
            if (!current) return@bg
            row(p, "More like this", list.map { posterCard(it, "r") }, 10f, 15f)
            // Was the focus here before the page was redrawn?
            if (focusKey?.startsWith("r") == true) p.column.findViewWithTag<View>(focusKey)?.requestFocus()
        }, {})
    }

    protected fun genreIds(d: JSONObject) = d.optJSONArray("genres").objects().map { it.optInt("id") }.filter { it > 0 }
}

/* ----- Movie ----- */
class Movie(a: MainActivity, id: Int) : DetailScreen(a, id) {
    /** The chosen file when the movie exists in several versions. null: the started one, otherwise the first. */
    private var version: Int? = null

    override fun render() {
        val it = lib.find(id)
        loadingView(Api.backdrop(id))
        a.bg({ a.patient { lib.detail(id) } }, { d -> if (current) build(it, d) }, { e -> if (current) a.failed(e) { render() } })
    }

    private fun build(it: Item?, d: JSONObject) {
        val agg = d.obj("aggregation")
        val inner = agg.obj("aggregation")
        val files = lib.filesOf(agg)
        val file = version?.let { v -> files.getOrNull(v) } ?: lib.fileOf(agg)
        val watched = State.watched(agg)
        val duration = file?.optLong("duration")?.takeIf { x -> x > 0 } ?: agg.optLong("duration")
        // A finished movie may still have its position at the end. It should start over, not resume.
        val pos = (if (files.size > 1) file?.optLong("position") ?: 0L else State.position(agg)).takeIf { x -> State.resumable(x, duration) } ?: 0L
        val name = inner.text("title").ifEmpty { agg.text("name").ifEmpty { it?.name ?: "" } }

        val facts = ArrayList<String>()
        val year = yearOf(inner.text("releaseDate")).takeIf { y -> y > 0 } ?: it?.year ?: 0
        if (year > 0) facts.add(year.toString())
        runtime(inner.optLong("runtime") * 60000).ifEmpty { runtime(duration) }.takeIf { t -> t.isNotEmpty() }?.let { t -> facts.add(t) }
        inner.text("certification").takeIf { t -> t.isNotEmpty() }?.let { t -> facts.add(t) }
        val country = d.text("displayCountry").split(",").firstOrNull()?.trim().orEmpty()
        if (country.isNotEmpty()) facts.add(COUNTRY[country] ?: country)
        val badges = formats(file?.text("name") ?: "").ifEmpty {
            listOfNotNull("4K UHD".takeIf { agg.optBoolean("is4k") }, "HDR".takeIf { agg.optBoolean("isHdr") })
        }
        val state = if (watched) "✓ Watched" else if (pos > 0) "In progress" else ""
        val kicker = (listOf(state).filter { x -> x.isNotEmpty() } + names(d.optJSONArray("genres"), 3)).joinToString("  ·  ")
        val directors = names(d.optJSONArray("directors"), 2)
        val known = lib.cachedSummary(id)?.ratings ?: Ratings.of(inner)

        val p = page()
        val hero = Hero(
            kicker, name, facts, badges, inner.text("overview").ifEmpty { lib.cachedSummary(id)?.overview ?: "" },
            if (directors.isEmpty()) "" else (if (directors.size > 1) "Directors  " else "Director  ") + directors.joinToString(", "),
            score(agg.optDouble("voteAverage", 0.0)).takeIf { v -> v > 0 } ?: it?.vote ?: 0.0
        )
        hero.rate(known)
        p.column.addView(hero.view)

        val left = if (pos > 0 && duration > 0) runtime(duration - pos) else ""
        val play = hero.button(ui.button(if (pos > 0) "▶  Resume movie" + (if (left.isEmpty()) "" else "  ·  $left left") else "▶  Play movie", "play", primary = true) {
            a.play { if (file != null) lib.playRow(file) else lib.playItem(id) }
        })
        hero.button(ui.button(if (watched) "Mark as unwatched" else "✓  Mark as watched", "watch") { mark(!watched) })
        if (pos > 0 && !watched) hero.button(ui.button("Reset progress", "reset") {
            askReset(a, id, null, name, pos, lib.byId[id]) { if (current) a.redraw("play") }
        })
        if (files.size > 1) {
            val now = files.indexOf(file).coerceAtLeast(0)
            hero.button(ui.button("Version ${now + 1} of ${files.size}", "version") {
                version = (now + 1) % files.size
                a.toast(files[(now + 1) % files.size].text("name"))
                a.redraw("version")
            })
        }

        castRow(p, d.optJSONArray("actors").objects())
        val set = lib.collectionOf(id)
        if (set != null) row(p, set.name, lib.members[set.id].orEmpty().filter { f -> f.id != id }
            .sortedBy { f -> if (f.year > 0) f.year else 9999 }.map { f -> posterCard(f, "q") }, 10f, 15f)
        similarRow(p, genreIds(d), movie = true)

        a.setScreen(p.root)
        p.backdrop.show(Api.backdrop(id))
        val imdb = inner.text("imdbId")
        if (imdb.isNotEmpty()) hero.fetch(known) { imdb }
        a.restoreFocus(this, play)
    }

    private fun mark(seen: Boolean) {
        if (busy) return
        busy = true
        a.toast("Saving …")
        a.act({ lib.setWatched(id, null, seen) }, { ok ->
            busy = false
            if (ok) lib.marked(id, seen)
            a.toast(if (!ok) NOT_SAVED else if (seen) "Marked as watched" else "Marked as unwatched")
            if (current) a.redraw("watch")
        }, { e -> busy = false; a.toast("Failed: ${e.message}") })
    }

    private companion object {
        val COUNTRY = mapOf("United States" to "USA", "United Kingdom" to "UK", "United States of America" to "USA")
    }
}

/* ----- Series ----- */
class Episode(
    val id: Int, val name: String, val no: Int, val season: Int, val overview: String,
    val watched: Boolean, val position: Long, val duration: Long, val file: JSONObject?
)

class SeasonRow(val id: Int, val no: Int, val name: String, val eps: List<Episode>)

class Series(a: MainActivity, id: Int) : DetailScreen(a, id) {
    private var season: Int? = null

    /** [complete]: every season could be read. */
    private class Data(val tv: JSONObject, val genres: List<String>, val seasons: List<SeasonRow>, val complete: Boolean,
        val actors: List<JSONObject>, val genreIds: List<Int>)
    private var complete = true

    override fun render() {
        val it = lib.byId[id]
        loadingView(Api.backdrop(id))
        a.bg({ a.patient { load(it) } }, { d -> if (current) build(it, d) }, { e -> if (current) a.failed(e) { render() } })
    }

    private fun load(it: Item?): Data {
        val ids = if (it != null) lib.seasonsOf(it) else lib.seasonsOf(id)
        val rows = ids.mapNotNull { s ->
            // A season without details is skipped, just as before. Only if the service is down do we wait.
            try { s to lib.detail(s) } catch (e: Api.NotReady) {
                if (lib.alive()) null else throw e
            } catch (e: Api.Failure) { null }
        }
        var tv = JSONObject()
        val seasons = rows.map { (sid, d) ->
            if (d.has("tv")) tv = d.obj("tv")
            val agg = d.obj("aggregation")
            val eps = lib.episodes(d).map { e ->
                val inner = e.obj("aggregation")
                Episode(
                    e.optInt("id"), inner.text("name").ifEmpty { e.text("name") }, inner.optInt("episodeNumber"), inner.optInt("seasonNumber"),
                    inner.text("overview"), State.watched(e), State.position(e), e.optLong("duration"), lib.fileOf(e)
                )
            }.sortedBy { e -> e.no }
            val no = eps.firstOrNull()?.season ?: 0
            SeasonRow(sid, no, if (no > 0) "Season $no" else agg.text("name").ifEmpty { "Season" }, eps)
        }.sortedBy { s -> s.no }
        val d = rows.firstOrNull()?.second ?: JSONObject()
        return Data(tv, names(d.optJSONArray("genres"), 3), seasons, rows.size == ids.size,
            rows.flatMap { r -> r.second.optJSONArray("actors").objects() }, genreIds(d))
    }

    private fun playEpisode(e: Episode) {
        val f = e.file
        a.play { if (f != null) lib.playRow(f) else lib.playItem(e.id) }
    }

    private fun toggleWatched(e: Episode, seasons: List<SeasonRow>, nextKey: String?) {
        val seen = !e.watched
        val seasonId = seasons.first { s -> e in s.eps }.id
        if (busy) return
        busy = true
        a.toast("Saving …")
        a.act({ lib.setWatched(e.id, seasonId, seen) }, { ok ->
            busy = false
            if (ok) {
                val rest = seasons.flatMap { s -> s.eps }.filter { x -> x !== e }
                val going = rest.any { x -> !x.watched && State.resumable(x.position, x.duration) }
                // If a season is missing we can't tell whether the whole series is watched.
                lib.markedTv(id, if (complete) seen && rest.all { x -> x.watched } else null, going)
            }
            a.toast(if (!ok) NOT_SAVED else if (seen) "Marked as watched" else "Marked as unwatched")
            if (current) a.redraw(if (ok && seen && !lib.showWatched("tv")) nextKey else "w${e.id}")
        }, { err -> busy = false; a.toast("Failed: ${err.message}") })
    }

    private fun build(it: Item?, d: Data) {
        val seasons = d.seasons
        if (!d.complete && complete) a.toast("Some seasons could not be read")
        complete = d.complete
        val showSeen = lib.showWatched("tv")
        val visibleSeasons = seasons.filter { s -> showSeen || s.eps.any { e -> !e.watched } }
        if (season == null || visibleSeasons.none { s -> s.id == season }) {
            season = (visibleSeasons.firstOrNull { s -> s.eps.any { e -> !e.watched } } ?: visibleSeasons.firstOrNull())?.id
        }
        val eps = seasons.firstOrNull { s -> s.id == season }?.eps?.filter { e -> showSeen || !e.watched } ?: emptyList()
        val next = seasons.flatMap { s -> s.eps }.firstOrNull { e -> !e.watched }

        val facts = ArrayList<String>()
        val y = yearOf(d.tv.text("firstAirDate"))
        if (y > 0) facts.add(y.toString())
        if (seasons.isNotEmpty()) facts.add(Ui.plural(seasons.size, "season", "seasons"))
        if (d.tv.text("certification").isNotEmpty()) facts.add(d.tv.text("certification"))
        when (d.tv.text("status")) {
            "Returning Series" -> facts.add("Returning series")
            "Ended" -> facts.add("Ended")
        }
        val all = seasons.flatMap { s -> s.eps }
        val state = if (all.isNotEmpty() && all.all { e -> e.watched }) listOf("✓ Watched") else listOf("TV show")
        val known = lib.cachedSummary(id)?.ratings ?: Ratings.of(d.tv)
        val makers = names(d.tv.optJSONArray("createdBy"), 2)

        val p = page()
        val hero = Hero((state + d.genres).joinToString("  ·  "), d.tv.text("name").ifEmpty { it?.name ?: "" }, facts,
            listOfNotNull("4K UHD".takeIf { _ -> it?.is4k == true }, "HDR".takeIf { _ -> it?.isHdr == true }),
            d.tv.text("overview"), if (makers.isEmpty()) "" else "Created by  " + makers.joinToString(", "), it?.vote ?: 0.0)
        hero.rate(known)
        p.column.addView(hero.view)
        val play = next?.let { e ->
            val going = State.resumable(e.position, e.duration)
            hero.button(ui.button((if (going) "▶  Resume " else "▶  Play ") + "S${e.season} · E${e.no}" +
                (if (going && e.duration > 0) "  ·  " + runtime(e.duration - e.position) + " left" else ""), "next", primary = true) { playEpisode(e) })
        }
        hero.button(ui.button(ui.strong("Watched: ", if (showSeen) "Shown" else "Hidden"), "toggle") {
            lib.toggleWatched("tv")
            a.redraw("toggle")
        })

        val tabs = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ui.px(5f), ui.px(.5f), ui.px(5f), ui.px(.5f))
            clipToPadding = false
            clipChildren = false
            fun add(v: View) {
                addView(v)
                addView(View(a), LinearLayout.LayoutParams(ui.px(.8f), 1))
            }
            for (s in visibleSeasons) {
                val left = s.eps.count { e -> !e.watched }
                val text = if (left > 0 && !showSeen) ui.strong(s.name, " · $left left") else s.name
                add(ui.pill(text, "s${s.id}", s.id == season) {
                    season = s.id
                    a.redraw("s${s.id}")
                })
            }
        }
        if (visibleSeasons.isNotEmpty()) p.column.addView(HorizontalScrollView(a).apply {
            isHorizontalScrollBarEnabled = false
            isFocusable = false
            clipChildren = false
            setPadding(0, ui.px(.6f), 0, ui.px(1.2f))
            addView(tabs)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        for ((i, e) in eps.withIndex()) {
            val neighbour = eps.getOrNull(i + 1) ?: eps.getOrNull(i - 1)
            val row = episodeRow(e, seasons, neighbour?.let { n -> "e${n.id}" })
            p.column.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.px(8.4f)).apply {
                leftMargin = ui.px(4f)
                rightMargin = ui.px(4f)
                bottomMargin = ui.px(.5f)
            })
        }
        if (eps.isEmpty()) {
            p.column.addView(ui.label(if (seasons.isNotEmpty()) "All episodes are watched. Choose Watched: Shown to see them." else "No episodes found.", 1.4f, Ui.MUTED).apply { setPadding(ui.px(5f), ui.px(1f), 0, ui.px(1f)) })
        }
        castRow(p, d.actors)
        similarRow(p, d.genreIds, movie = false)

        a.setScreen(p.root)
        p.backdrop.show(Api.backdrop(id))
        // The player doesn't know the IMDb id of a series. It is looked up from TMDb or TVDb and saved.
        val tv = d.tv
        hero.fetch(known) { tv.text("imdbId").ifEmpty { a.online.seriesId(tv.optInt("tmdbId"), tv.optInt("tvdbId")) } }
        a.restoreFocus(this, play ?: hero.buttons.getChildAt(0))
    }

    private fun episodeRow(e: Episode, seasons: List<SeasonRow>, nextKey: String?): View {
        val row = FrameLayout(a).apply {
            tag = "e${e.id}"
            isFocusable = true
            defaultFocusHighlightEnabled = false
            isClickable = true
            ui.rounded(this, .8f)
            setOnClickListener { playEpisode(e) }
            setOnFocusChangeListener { _, on -> setBackgroundColor(if (on) 0x24FFFFFF else Color.TRANSPARENT) }
        }
        val seenColor = if (e.watched) Ui.DIM else Ui.INK
        row.addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            addView(ui.label("EPISODE ${e.no}   " + runtime(e.duration), .95f, Ui.GOLD, bold = true))
            addView(ui.label(e.name, 1.45f, seenColor, bold = true, lines = 1).apply { setPadding(0, ui.px(.35f), 0, 0) })
            addView(ui.label(e.overview, 1f, if (e.watched) Ui.DIM else Ui.MUTED, lines = 2).apply {
                setPadding(0, ui.px(.45f), 0, 0)
                setLineSpacing(0f, 1.3f)
            })
            // How far into a started episode you are.
            if (e.duration > 0 && !e.watched && State.resumable(e.position, e.duration)) addView(FrameLayout(a).apply {
                setBackgroundColor(0x33FFFFFF)
                addView(View(a).apply { setBackgroundColor(Ui.GOLD) }, ui.at(0f, 0f, 20f * (e.position.toFloat() / e.duration).coerceIn(0f, 1f), .3f))
            }, LinearLayout.LayoutParams(ui.px(20f), ui.px(.3f)).apply { topMargin = ui.px(.6f) })
        }, FrameLayout.LayoutParams(ui.px(68f), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL).apply { leftMargin = ui.px(1f) })
        if (e.watched) row.addView(ui.label("✓", 1.2f, Ui.GOLD), FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END
        ).apply {
            rightMargin = ui.px(1.6f)
            topMargin = ui.px(1.2f)
        })
        val mark = ui.pill(if (e.watched) "Mark as unwatched" else "Mark as watched", "w${e.id}") { toggleWatched(e, seasons, nextKey) }
        row.addView(mark, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL
        ).apply { rightMargin = ui.px(1.6f) })
        // The button is inside the row, so Android can't find it by itself with left and right.
        row.setOnKeyListener { _, code, ev ->
            (code == KeyEvent.KEYCODE_DPAD_RIGHT && ev.action == KeyEvent.ACTION_DOWN) && mark.requestFocus()
        }
        mark.setOnKeyListener { _, code, ev ->
            (code == KeyEvent.KEYCODE_DPAD_LEFT && ev.action == KeyEvent.ACTION_DOWN) && row.requestFocus()
        }
        return row
    }
}
