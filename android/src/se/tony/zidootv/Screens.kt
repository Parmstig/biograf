package se.tony.zidootv

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.util.Calendar

abstract class Screen(val a: MainActivity) {
    var focusKey: String? = null
    private val timers = ArrayList<Runnable>()
    private val cleanups = ArrayList<() -> Unit>()
    val ui get() = a.ui
    val lib get() = a.lib
    val images get() = a.images

    /** The screen shows something from the movie library and is redrawn when it has been read again. */
    open val usesLibrary = true
    /** The screen shows lists from the library and is redrawn when watched status has been corrected. */
    open val listsLibrary = false

    abstract fun render()

    fun leave() {
        timers.forEach { a.main.removeCallbacks(it) }
        timers.clear()
        cleanups.forEach { it() }
        cleanups.clear()
    }

    /** Runs when the screen is left or redrawn. */
    fun onLeave(block: () -> Unit) {
        cleanups.add(block)
    }

    fun every(ms: Long, block: () -> Unit) {
        val r = object : Runnable {
            override fun run() {
                block()
                a.main.postDelayed(this, ms)
            }
        }
        timers.add(r)
        a.main.postDelayed(r, ms)
    }

    val current get() = a.top === this

    fun loadingView(path: String? = null) {
        val root = FrameLayout(a)
        if (path != null) root.addView(BackdropView(a, images).apply { show(path) }, ui.fill())
        root.addView(ui.spinner(), FrameLayout.LayoutParams(ui.px(3f), ui.px(3f), Gravity.CENTER))
        a.setScreen(root)
    }

    /** Room for a short review: italic, in gold, hidden until there is text. */
    fun reviewLabel(size: Float, lines: Int): TextView = ui.label("", size, Ui.GOLD, lines = lines).apply {
        setPadding(0, ui.px(1f), 0, 0)
        setLineSpacing(0f, 1.3f)
        setTypeface(typeface, android.graphics.Typeface.ITALIC)
        visibility = View.GONE
    }

    fun showReview(label: TextView, text: String) {
        label.text = "“$text”  — Rotten Tomatoes"
        label.visibility = View.VISIBLE
    }

    fun image(path: String): ImageView = ImageView(a).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        images.load(path) { setImageBitmap(it) }
    }

    /** Poster card in a row. [key]: start of the tag, so the same movie can be in several rows. */
    fun posterCard(it: Item, key: String = "p"): View {
        val box = FrameLayout(a).apply {
            tag = "$key${it.id}"
            isFocusable = true
            defaultFocusHighlightEnabled = false
            isClickable = true
            setBackgroundColor(Ui.PANEL)
        }
        ui.rounded(box, .6f)
        // The title shows if there is no poster.
        box.addView(ui.label(it.name, 1.05f, Ui.MUTED, lines = 4).apply {
            gravity = Gravity.CENTER
            setPadding(ui.px(.8f), 0, ui.px(.8f), 0)
        }, ui.fill())
        box.addView(image(Api.poster(it.id)), ui.fill())
        if (it.watched) box.addView(ui.label("✓", .9f, Ui.GOLD, bold = true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xD1000000.toInt()) }
        }, ui.at(7.7f, .6f, 1.7f, 1.7f))
        if (it.progress > 0f) {
            box.addView(View(a).apply { setBackgroundColor(Ui.GOLD) }, ui.atBottom(0f, 0f, 10f * it.progress, .3f))
        }
        val ring = GradientDrawable().apply { cornerRadius = .6f * ui.rem; setStroke(ui.px(.18f), Ui.INK) }
        box.setOnFocusChangeListener { _, on ->
            box.foreground = if (on) ring else null
            box.elevation = if (on) ui.rem else 0f
            box.animate().scaleX(if (on) 1.1f else 1f).scaleY(if (on) 1.1f else 1f).setDuration(140).start()
        }
        box.setOnClickListener { _ -> openItem(a, it) }
        return box
    }

    fun railOf(cards: List<View>, w: Float, h: Float): HorizontalScrollView {
        val row = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ui.px(5f), ui.px(1.2f), ui.px(5f), ui.px(1.2f))
            clipToPadding = false
            clipChildren = false
            for (c in cards) addView(c, LinearLayout.LayoutParams(ui.px(w), ui.px(h)).apply { rightMargin = ui.px(1.1f) })
        }
        return HorizontalScrollView(a).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            clipChildren = false
            addView(row)
        }
    }

    /** Connects the wall to the library: the plot is only fetched once you have stopped on a title. */
    fun wire(wall: PosterWall, info: WallInfo) {
        wall.onInfo = { item, s -> info.show(item, s) }
        wall.summaryOf = { lib.cachedSummary(it.id) }
        wall.loadSummary = { item, wanted, done ->
            // If you scrolled on while the job was queued, it is not done.
            a.bg({ if (wanted()) lib.summary(item) else null }, { s ->
                if (s != null && wanted()) {
                    done(s)
                    a.net({ if (wanted()) lib.rated(item) else null }) { r -> if (r != null) done(r) }
                }
            }, {})
        }
    }

    /** If the chosen title has gone (watched ones are hidden), the one that took its place is chosen. */
    fun keepPlace(list: List<Item>, id: Int?, index: Int): Int? =
        if (id == null || list.any { it.id == id }) id else list.getOrNull(index.coerceAtMost(list.lastIndex))?.id
}

const val NOT_SAVED = "The player did not save it. Open Home Theater once and try again."

fun openItem(a: MainActivity, it: Item) {
    when (it.type) {
        MOVIE -> a.go(Movie(a, it.id))
        COLLECTION -> a.go(Collection(a, it.id))
        else -> a.go(Series(a, it.id))
    }
}

/**
 * Asks, and then resets a started movie or an episode in [season]. [card]: the title in Continue watching
 * if it is another one (the collection or the season). If it can't be reset in the player, the title is hidden from the row instead.
 */
fun askReset(a: MainActivity, id: Int, season: Int?, name: String, position: Long, card: Item?, after: () -> Unit) {
    android.app.AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
        .setTitle("Remove from Continue watching?")
        .setMessage("“$name” will start from the beginning next time and count as unwatched.")
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Remove") { _, _ ->
            a.toast("Removing …")
            a.act({ a.lib.reset(id, season) }, { ok ->
                if (ok) {
                    if (season == null) a.lib.marked(id, false)
                    if (card != null && card.id != id) a.lib.markedTv(card.id, null, going = false)
                    a.toast("Removed from Continue watching")
                } else {
                    a.lib.hide(mapOf(id to position) + (if (card != null) mapOf(card.id to card.position) else emptyMap()))
                    a.toast("Hidden from Continue watching. The player kept your place.")
                }
                after()
            }, { e -> a.toast("Failed: ${e.message}") })
        }
        .show()
}

/* ----- Browse ----- */
/** Title, facts, ratings and a short plot for the chosen title, above the poster wall. */
class WallInfo(a: MainActivity) {
    private val ui = a.ui
    private val title = ui.label("", 2.1f, bold = true, lines = 1)
    private val facts = ui.label("", 1.05f, Ui.INK, lines = 1)
    private val overview = ui.label("", 1.1f, Ui.BODY, lines = 2).apply { setLineSpacing(0f, 1.3f) }
    private var shown: Item? = null
    val view = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        addView(title)
        addView(facts, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.px(.55f) })
        addView(overview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.px(.55f) })
    }

    fun show(item: Item, s: Summary?) {
        val parts = ArrayList<String>()
        val year = if (s != null && s.year > 0) s.year else if (item.type != COLLECTION) item.year else 0
        if (year > 0) parts.add(year.toString())
        if (item.type == MOVIE) runtime(if (s != null && s.runtimeMs > 0) s.runtimeMs else item.duration).takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        if (s != null && s.cert.isNotEmpty()) parts.add(s.cert)
        if (s != null && s.seasons > 0) parts.add(Ui.plural(s.seasons, "season", "seasons"))
        val rated = s?.ratings?.items().orEmpty()
        if (rated.isNotEmpty()) rated.forEach { parts.add("${it.source} ${it.value}") }
        else if (item.vote > 0) parts.add("★ " + String.format(java.util.Locale.ROOT, "%.1f", item.vote))
        if (item.is4k) parts.add("4K")
        if (item.isHdr) parts.add("HDR")
        if (item.inProgress) parts.add("In progress")
        if (item.watched) parts.add("Watched")
        title.text = item.name
        facts.text = parts.joinToString("  ·  ")
        val text = s?.overview.orEmpty()
        // The plot fades in when it arrives later, but doesn't flash when only the ratings are updated.
        val late = shown === item && overview.text.isEmpty() && text.isNotEmpty()
        shown = item
        overview.text = text
        overview.animate().cancel()
        if (late) {
            overview.alpha = 0f
            overview.animate().alpha(1f).setDuration(200).start()
        } else overview.alpha = 1f
    }
}

class Browse(a: MainActivity, private var kind: String) : Screen(a) {
    private var selectedId: Int? = null
    private var selectedIndex = 0
    private var entered = false
    override val listsLibrary = true

    private fun heading() = when (kind) {
        "movies" -> "Movies"
        "collections" -> "Collections"
        else -> "TV Shows"
    }

    override fun render() {
        val all = lib.ofKind(kind)
        val showSeen = lib.showWatched(kind)
        val shown = all.filter { showSeen || !it.watched }
        val list = lib.sorted(shown)
        val hidden = all.size - shown.size

        val root = FrameLayout(a)
        val count = if (showSeen) Ui.plural(list.size, "title", "titles")
        else Ui.nf(list.size) + " unwatched" + (if (hidden > 0) " · ${Ui.nf(hidden)} watched hidden" else "")
        root.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(ui.label(heading(), 2.3f, light = true))
            addView(ui.label(count, 1f, Ui.DIM).apply { setPadding(ui.px(1.5f), 0, 0, 0) })
        }, ui.at(4.5f, 2.6f))

        val bar = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            fun add(v: View) {
                addView(View(a), LinearLayout.LayoutParams(ui.px(.6f), 1))
                addView(v)
            }
            add(ui.pill("Movies", "k-movies", kind == "movies") { switchKind("movies") })
            add(ui.pill("Collections", "k-collections", kind == "collections") { switchKind("collections") })
            add(ui.pill("TV Shows", "k-tv", kind == "tv") { switchKind("tv") })
            // Only applies to the tab you are on.
            add(ui.pill(ui.strong("Watched: ", if (showSeen) "Shown" else "Hidden"), "toggle") {
                lib.toggleWatched(kind)
                a.redraw("toggle")
            })
        }
        root.addView(bar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END).apply {
            rightMargin = ui.px(4.5f)
            topMargin = ui.px(2.7f)
        })

        val wall = PosterWall(a, ui, images)
        wall.tag = "wall"
        val info = WallInfo(a)
        if (list.isNotEmpty()) root.addView(info.view, ui.at(4.5f, 6.8f, 70f))
        wire(wall, info)
        wall.onSelect = { selectedId = it.id; selectedIndex = list.indexOf(it) }
        wall.onOpen = { openItem(a, it) }
        selectedId = keepPlace(list, selectedId, selectedIndex)
        wall.setItems(list, selectedId)
        if (!entered) {
            entered = true
            wall.playEntrance()
        }
        root.addView(wall, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = ui.px(14.2f) })

        if (list.isEmpty()) {
            root.addView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                addView(ui.label("All caught up", 2f, bold = true))
                addView(ui.label("Nothing unwatched here. Choose Watched: Shown to see everything.", 1.4f, Ui.MUTED).apply { setPadding(0, ui.px(.6f), 0, 0) })
            }, ui.at(4.5f, 12f))
            wall.isFocusable = false
        }
        a.setScreen(root)
        a.restoreFocus(this, if (list.isEmpty()) bar.getChildAt(1) else wall)
    }

    private fun switchKind(next: String) {
        if (kind == next) return
        kind = next
        selectedId = null
        selectedIndex = 0
        a.redraw("k-$next")
    }
}

/* ----- Collection ----- */
class Collection(a: MainActivity, private val id: Int) : Screen(a) {
    private var selectedId: Int? = null
    private var selectedIndex = 0

    override fun render() {
        val title = lib.byId[id]?.name ?: "Collection"
        loadingView()
        a.bg({ a.patient {
            val films = lib.filmsOf(id).sortedBy { if (it.year > 0) it.year else 9999 }
            // A missing description is no reason not to show the movies.
            val text = try { lib.summary(lib.byId[id] ?: Item.of(JSONObject().put("id", id).put("type", COLLECTION))).overview } catch (e: Api.Failure) { "" }
            text to films
        } }, { (text, films) -> if (current) build(title, text, films) }, { e -> if (current) a.failed(e) { render() } })
    }

    private fun build(title: String, overview: String, movies: List<Item>) {
        // The movies in a collection follow the setting for Collections.
        val shown = movies.filter { lib.showWatched("collections") || !it.watched }
        val root = FrameLayout(a)
        val count = Ui.plural(movies.size, "movie", "movies") +
            if (movies.size > shown.size) " · ${Ui.nf(movies.size - shown.size)} watched hidden" else ""
        root.addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            addView(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(ui.label(title, 2.3f, light = true, lines = 1))
                addView(ui.label(count, 1f, Ui.DIM, lines = 1).apply { setPadding(ui.px(1.5f), 0, 0, 0) })
            })
            addView(ui.label(overview, 1f, Ui.MUTED, lines = 1).apply { setPadding(0, ui.px(.5f), 0, 0) })
        }, ui.at(4.5f, 2.6f, 70f))
        val toggle = ui.pill(ui.strong("Watched: ", if (lib.showWatched("collections")) "Shown" else "Hidden"), "toggle") {
            lib.toggleWatched("collections")
            a.redraw("toggle")
        }
        root.addView(toggle, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END).apply {
            rightMargin = ui.px(4.5f)
            topMargin = ui.px(2.7f)
        })

        val wall = PosterWall(a, ui, images)
        wall.tag = "wall"
        val info = WallInfo(a)
        if (shown.isNotEmpty()) root.addView(info.view, ui.at(4.5f, 8f, 70f))
        wire(wall, info)
        wall.onSelect = { selectedId = it.id; selectedIndex = shown.indexOf(it) }
        wall.onOpen = { a.go(Movie(a, it.id)) }
        selectedId = keepPlace(shown, selectedId, selectedIndex)
        wall.setItems(shown, selectedId)
        root.addView(wall, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = ui.px(15.2f) })
        if (shown.isEmpty()) {
            wall.isFocusable = false
            root.addView(ui.label("All movies in this collection are watched. Choose Watched: Shown to see them.", 1.4f, Ui.MUTED), ui.at(5f, 16f))
        }
        a.setScreen(root)
        a.restoreFocus(this, if (shown.isEmpty()) toggle else wall)
    }
}
