package se.tony.zidootv

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import java.util.Locale

/**
 * New and upcoming titles from English Wikipedia. No keys and no accounts.
 *  1. Wikipedia's categories tell which this year's films, new series and upcoming films are.
 *  2. How many people read the articles shows what is popular or anticipated.
 *  3. The article's infobox gives the premiere date, and the article gives the poster and description.
 * The rating comes from IMDb's file (OnlineRatings). Fetched at most once a day, slowly, and saved.
 */
class Discover(private val prefs: SharedPreferences) {
    /** [id]: Wikidata's number, which stays the same even if the article is renamed. [tall]: the picture is a portrait poster. */
    class Title(
        val id: String, val isMovie: Boolean, val title: String, val page: String, val first: String, val imdb: String,
        val image: String, val tall: Boolean, val description: String, val extract: String, val views: Long
    ) {
        val year get() = yearOf(first)

        fun json() = JSONObject().put("id", id).put("movie", isMovie).put("title", title).put("page", page).put("first", first).put("imdb", imdb)
            .put("image", image).put("tall", tall).put("description", description).put("extract", extract).put("views", views)

        /** "28 April 2027" */
        fun date(): String = try {
            LocalDate.parse(first).let { d -> "${d.dayOfMonth} ${d.month.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)} ${d.year}" }
        } catch (e: Exception) { first }

        companion object {
            fun of(o: JSONObject) = Title(o.text("id"), o.optBoolean("movie"), o.text("title"), o.text("page"), o.text("first"), o.text("imdb"),
                o.text("image"), o.optBoolean("tall"), o.text("description"), o.text("extract"), o.optLong("views"))
        }
    }

    /** Recently released films and series, most read first. */
    @Volatile var released: List<Title> = load("released")
        private set
    @Volatile var upcoming: List<Title> = load("upcoming")
        private set
    private fun load(key: String): List<Title> = try {
        JSONArray(prefs.getString(key, "[]")).objects().map { Title.of(it) }
    } catch (e: Exception) { emptyList() }

    private fun store(edit: SharedPreferences.Editor, key: String, list: List<Title>) =
        edit.putString(key, JSONArray().apply { list.forEach { put(it.json()) } }.toString())

    /** A fetch is in progress. */
    @Volatile var busy = false
        private set
    /** Why the latest fetch failed. "" if it succeeded. */
    @Volatile var problem = ""
        private set

    private fun old(key: String) = System.currentTimeMillis() - prefs.getLong(key, 0L) > DAY_MS

    /** One of the lists is more than a day old. */
    val stale get() = old("at.upcoming") || old("at.released")

    @Synchronized
    private fun claim(): Boolean {
        if (busy || !stale) return false
        busy = true
        problem = ""
        return true
    }

    /**
     * Fetches the lists that are old. Blocks for a few minutes. [changed] is called when there is something new to show.
     * Each list is saved as soon as it is done, so nothing is lost if the app is closed.
     */
    fun refresh(changed: () -> Unit) {
        if (!claim()) return
        changed()
        try {
            val today = LocalDate.now()
            if (old("at.upcoming")) fetchUpcoming(today)
            changed()
            if (old("at.released")) fetchReleased(today)
        } catch (e: Exception) {
            problem = e.message ?: e.javaClass.simpleName
        } finally {
            busy = false
            changed()
        }
    }

    private fun fetchUpcoming(today: LocalDate) {
        val views = views(category("Upcoming films"))
        val top = views.keys.sortedByDescending { views[it] }.take(CANDIDATES)
        val info = info(top, emptySet(), views)
        val byPage = info.associateBy { it.page }
        val list = top.mapNotNull { byPage[it] }.filter { Fresh.isUpcoming(it.first, today) }.distinctBy { it.id }
        if (list.isEmpty()) throw Exception("Wikipedia gave no upcoming movies")
        synchronized(this) {
            upcoming = list
            val e = prefs.edit().putLong("at.upcoming", System.currentTimeMillis())
            store(e, "upcoming", upcoming)
            e.apply()
        }
    }

    private fun fetchReleased(today: LocalDate) {
        val read = mostRead(today)
        if (read.isEmpty()) throw Exception("Wikipedia did not answer")
        // Early in the year, the last films of the previous year are new as well.
        val years = setOf(today.minusMonths(Fresh.MONTHS).year, today.year)
        val films = years.flatMap { category("$it films") }.toSet()
        val shows = years.flatMap { y -> COUNTRIES.flatMap { category("$y $it television series debuts") } }.toSet()
        fun popular(pages: Iterable<String>) = pages.filter { it in read }.sortedByDescending { read[it] }.take(CANDIDATES)
        val topShows = popular(shows - films)
        val list = info((popular(films) + topShows).distinct(), topShows.toSet(), read)
            .filter { Fresh.isNew(it.first, 0, today) }.distinctBy { it.id }.sortedByDescending { it.views }
        if (list.isEmpty()) throw Exception("Wikipedia gave no new titles")
        synchronized(this) {
            released = list
            val e = prefs.edit().putLong("at.released", System.currentTimeMillis())
            store(e, "released", released)
            e.apply()
        }
    }

    /** Wikipedia's most read articles over the past week (the top 1000 of each day), with the number of views. */
    private fun mostRead(today: LocalDate): Map<String, Long> {
        val views = HashMap<String, Long>()
        for (back in 1L..7L) {
            val d = today.minusDays(back)
            val url = TOP_URL + String.format(Locale.ROOT, "%d/%02d/%02d", d.year, d.monthValue, d.dayOfMonth)
            // Yesterday's list can be late. A missing day does no harm.
            val o = try { get(url) } catch (e: Exception) { null } ?: continue
            for (x in o.optJSONArray("items").objects().firstOrNull()?.optJSONArray("articles").objects()) {
                val page = x.text("article").replace('_', ' ')
                views[page] = (views[page] ?: 0L) + x.optLong("views")
            }
        }
        return views
    }

    /** All answers to a Wikipedia query, even when they come in several parts. */
    private fun ask(params: Map<String, String>, each: (JSONObject) -> Unit) {
        var more = emptyMap<String, String>()
        do {
            val o = get(WIKI_API + (params + more).entries.joinToString("&") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8") })
                ?: throw Exception("Wikipedia did not answer")
            each(o.obj("query"))
            val c = o.optJSONObject("continue")
            more = c?.keys()?.asSequence()?.associateWith { c.optString(it) } ?: emptyMap()
        } while (more.isNotEmpty())
    }

    private fun category(name: String): List<String> = ArrayList<String>().apply {
        ask(mapOf("list" to "categorymembers", "cmtitle" to "Category:$name", "cmlimit" to "500", "cmnamespace" to "0")) { q ->
            q.optJSONArray("categorymembers").objects().forEach { add(it.text("title")) }
        }
    }

    /** Views over the past week per article. */
    private fun views(pages: List<String>): Map<String, Long> = HashMap<String, Long>().apply {
        for (part in pages.chunked(50)) ask(mapOf("prop" to "pageviews", "pvipdays" to "7", "titles" to part.joinToString("|"))) { q ->
            for (p in q.optJSONArray("pages").objects()) {
                val days = p.optJSONObject("pageviews") ?: continue
                put(p.text("title"), days.keys().asSequence().sumOf { days.optLong(it) })
            }
        }
    }

    private fun info(pages: List<String>, shows: Set<String>, views: Map<String, Long>): List<Title> {
        class Raw(var id: String = "", var first: String = "", var image: String = "", var tall: Boolean = false, var description: String = "", var extract: String = "")
        val raw = LinkedHashMap<String, Raw>()
        for (part in pages.chunked(20)) ask(mapOf(
            "prop" to "revisions|extracts|description|pageimages|pageprops", "titles" to part.joinToString("|"),
            "rvprop" to "content", "rvslots" to "main", "rvsection" to "0", "exintro" to "1", "explaintext" to "1", "exlimit" to "20",
            "piprop" to "thumbnail", "pithumbsize" to "500", "pilicense" to "any", "pilimit" to "50", "ppprop" to "wikibase_item"
        )) { q ->
            for (p in q.optJSONArray("pages").objects()) raw.getOrPut(p.text("title")) { Raw() }.apply {
                // The answer can come in parts: only fill in what is included.
                p.obj("pageprops").text("wikibase_item").takeIf { it.isNotEmpty() }?.let { id = it }
                p.optJSONArray("revisions").objects().firstOrNull()?.let { r -> first = Fresh.firstDate(r.obj("slots").obj("main").text("content"))?.toString() ?: "" }
                p.optJSONObject("thumbnail")?.let { t -> image = t.text("source"); tall = t.optInt("height") > t.optInt("width") }
                p.text("description").takeIf { it.isNotEmpty() }?.let { description = it }
                p.text("extract").takeIf { it.isNotEmpty() }?.let { extract = it.replace(Regex("\\s+"), " ").trim().let { t -> if (t.length <= 900) t else t.take(900).let { c -> c.substringBeforeLast(". ", c.dropLast(1)) + "." } } }
            }
        }
        val known = raw.filterValues { it.id.isNotEmpty() && it.first.isNotEmpty() }
        val imdb = imdbIds(known.values.map { it.id })
        return known.map { (page, r) ->
            Title(r.id, page !in shows, page.replace(PARENS, ""), page, r.first, imdb[r.id] ?: "", r.image, r.tall, r.description, r.extract, views[page] ?: 0L)
        }
    }

    /** IMDb ids for Wikidata's numbers. */
    private fun imdbIds(ids: List<String>): Map<String, String> {
        if (ids.isEmpty()) return emptyMap()
        val query = "SELECT ?i ?id WHERE { VALUES ?i { ${ids.joinToString(" ") { "wd:$it" }} } ?i wdt:P345 ?id }"
        val o = get("$WIKIDATA_URL?format=json&query=" + URLEncoder.encode(query, "UTF-8")) ?: throw Exception("Wikidata did not answer")
        return o.obj("results").optJSONArray("bindings").objects()
            .associate { it.obj("i").text("value").substringAfterLast('/') to it.obj("id").text("value") }
    }

    /**
     * One request at a time with a pause in between. If the server asks us to wait, we do.
     * null if the answer is missing (404). Throws if it can't be done at all.
     */
    private fun get(url: String): JSONObject? {
        var last: Exception? = null
        for (attempt in 1..5) {
            Thread.sleep(PAUSE_MS * attempt)
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 8000
                conn.readTimeout = 40000
                conn.setRequestProperty("User-Agent", USER_AGENT)
                conn.setRequestProperty("Accept", "application/json")
                when (conn.responseCode) {
                    200 -> return JSONObject(String(Api.readAll(conn.inputStream), Charsets.UTF_8))
                    404 -> return null
                    429, 503 -> Thread.sleep(((conn.getHeaderField("Retry-After")?.toLongOrNull() ?: 30L) + 1).coerceIn(5, 120) * 1000)
                    else -> throw Exception("Wikipedia ${conn.responseCode}")
                }
            } catch (e: java.io.IOException) {
                // The network hiccuped: try again.
                last = e
            } finally {
                conn.disconnect()
            }
        }
        throw last ?: Exception("Wikipedia is busy")
    }

    companion object {
        const val USER_AGENT = "Biograf/0.3 (Android TV app for Zidoo players)"
        private const val CANDIDATES = 40
        private const val PAUSE_MS = 1500L
        private const val DAY_MS = 24 * 3600_000L
        private const val TOP_URL = "https://wikimedia.org/api/rest_v1/metrics/pageviews/top/en.wikipedia/all-access/"
        private const val WIKI_API = "https://en.wikipedia.org/w/api.php?action=query&format=json&formatversion=2&"
        private const val WIKIDATA_URL = "https://query.wikidata.org/sparql"
        private val COUNTRIES = listOf("American", "British", "Canadian", "Australian", "South Korean", "Japanese", "Spanish", "Swedish")
        /** "Heartland (2026 film)" -> "Heartland". */
        private val PARENS = Regex("\\s*\\([^)]*\\)$")

        /** To recognise titles in the library: lower case, letters and digits only. */
        fun norm(s: String) = s.lowercase(Locale.ROOT).replace("&", "and").filter { it.isLetterOrDigit() }
    }
}

/** The rows HOT RIGHT NOW and UPCOMING MOVIES, ready to show. [scores]: IMDb rating per title. */
class Picks(val hot: List<Discover.Title> = emptyList(), val upcoming: List<Discover.Title> = emptyList(), val scores: Map<String, Double> = emptyMap()) {
    private fun key() = (hot + upcoming).map { it.id + it.first + it.image } to scores
    fun same(o: Picks) = key() == o.key()

    companion object {
        private const val EACH = 8
        private const val SOON = 20
        private const val VOTES = 2_000L
        private const val SCORE = 6.5

        /** [library]: everything on the wall and the movies in collections. Reads the IMDb file, so it runs in the background. */
        fun of(d: Discover, library: List<Item>, online: OnlineRatings): Picks {
            val today = LocalDate.now()
            val films = library.filter { it.type == MOVIE }.groupBy({ Discover.norm(it.name) }, { it.year })
            val shows = library.filter { it.type == SHOW || it.type == SEASON }.map { Discover.norm(it.name) }.toSet()
            fun owned(t: Discover.Title): Boolean {
                val key = Discover.norm(t.title)
                return if (t.isMovie) films[key].orEmpty().any { y -> y == 0 || Math.abs(y - t.year) <= 1 } else key in shows
            }
            val scores = HashMap<String, Double>()
            fun good(t: Discover.Title): Boolean {
                val (score, votes) = (if (t.imdb.isEmpty()) null else try { online.imdb(t.imdb) } catch (e: Exception) { null }) ?: return false
                if (votes < VOTES || score < SCORE) return false
                scores[t.id] = score
                return true
            }
            val hot = listOf(true, false).flatMap { movie ->
                d.released.asSequence().filter { it.isMovie == movie && Fresh.isNew(it.first, 0, today) && !owned(it) && good(it) }.take(EACH).toList()
            }
            val soon = d.upcoming.filter { Fresh.isUpcoming(it.first, today) && !owned(it) }.take(SOON)
            return Picks(hot, soon, scores)
        }
    }
}
