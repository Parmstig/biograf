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
 * Nya och kommande titlar från engelska Wikipedia. Inga nycklar och inga konton.
 *  1. Wikipedias kategorier säger vilka årets filmer, nya serier och kommande filmer är.
 *  2. Hur många som läser artiklarna visar vad som är populärt eller efterlängtat.
 *  3. Artikelns faktaruta ger premiärdatum, och artikeln ger affisch och beskrivning.
 * Betyget kommer från IMDb:s fil (OnlineRatings). Hämtas högst en gång per dygn, långsamt, och sparas.
 */
class Discover(private val prefs: SharedPreferences) {
    /** [id]: Wikidatas nummer, som är detsamma även om artikeln byter namn. [tall]: bilden är en stående affisch. */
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

    /** Nysläppta filmer och serier, mest lästa först. */
    @Volatile var released: List<Title> = load("released")
        private set
    @Volatile var upcoming: List<Title> = load("upcoming")
        private set
    private fun load(key: String): List<Title> = try {
        JSONArray(prefs.getString(key, "[]")).objects().map { Title.of(it) }
    } catch (e: Exception) { emptyList() }

    private fun store(edit: SharedPreferences.Editor, key: String, list: List<Title>) =
        edit.putString(key, JSONArray().apply { list.forEach { put(it.json()) } }.toString())

    /** Hämtning pågår. */
    @Volatile var busy = false
        private set
    /** Varför den senaste hämtningen misslyckades. "" om den lyckades. */
    @Volatile var problem = ""
        private set

    private fun old(key: String) = System.currentTimeMillis() - prefs.getLong(key, 0L) > DAY_MS

    /** Någon av listorna är äldre än ett dygn. */
    val stale get() = old("at.upcoming") || old("at.released")

    @Synchronized
    private fun claim(): Boolean {
        if (busy || !stale) return false
        busy = true
        problem = ""
        return true
    }

    /**
     * Hämtar de listor som är gamla. Blockerar i några minuter. [changed] anropas när något nytt finns att visa.
     * Varje lista sparas så fort den är klar, så att inget går förlorat om appen stängs.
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
        // I början av året är även förra årets sista filmer nya.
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

    /** Wikipedias mest lästa artiklar den senaste veckan (de 1000 främsta varje dag), med antal läsningar. */
    private fun mostRead(today: LocalDate): Map<String, Long> {
        val views = HashMap<String, Long>()
        for (back in 1L..7L) {
            val d = today.minusDays(back)
            val url = TOP_URL + String.format(Locale.ROOT, "%d/%02d/%02d", d.year, d.monthValue, d.dayOfMonth)
            // Gårdagens lista kan dröja. En dag som saknas gör inget.
            val o = try { get(url) } catch (e: Exception) { null } ?: continue
            for (x in o.optJSONArray("items").objects().firstOrNull()?.optJSONArray("articles").objects()) {
                val page = x.text("article").replace('_', ' ')
                views[page] = (views[page] ?: 0L) + x.optLong("views")
            }
        }
        return views
    }

    /** Alla svar på en fråga till Wikipedia, även när de kommer i flera delar. */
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

    /** Antal läsningar den senaste veckan per artikel. */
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
                // Svaret kan komma i delar: fyll bara på det som finns med.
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

    /** IMDb-id för Wikidatas nummer. */
    private fun imdbIds(ids: List<String>): Map<String, String> {
        if (ids.isEmpty()) return emptyMap()
        val query = "SELECT ?i ?id WHERE { VALUES ?i { ${ids.joinToString(" ") { "wd:$it" }} } ?i wdt:P345 ?id }"
        val o = get("$WIKIDATA_URL?format=json&query=" + URLEncoder.encode(query, "UTF-8")) ?: throw Exception("Wikidata did not answer")
        return o.obj("results").optJSONArray("bindings").objects()
            .associate { it.obj("i").text("value").substringAfterLast('/') to it.obj("id").text("value") }
    }

    /**
     * En fråga i taget med paus emellan. Ber servern oss vänta gör vi det.
     * null om svaret saknas (404). Kastar om det inte går alls.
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
                // Nätet hackade till: försök igen.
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

        /** För att känna igen titlar i biblioteket: små bokstäver, bara bokstäver och siffror. */
        fun norm(s: String) = s.lowercase(Locale.ROOT).replace("&", "and").filter { it.isLetterOrDigit() }
    }
}

/** Raderna HOT RIGHT NOW och UPCOMING MOVIES, färdiga att visa. [scores]: IMDb-betyg per titel. */
class Picks(val hot: List<Discover.Title> = emptyList(), val upcoming: List<Discover.Title> = emptyList(), val scores: Map<String, Double> = emptyMap()) {
    private fun key() = (hot + upcoming).map { it.id + it.first + it.image } to scores
    fun same(o: Picks) = key() == o.key()

    companion object {
        private const val EACH = 8
        private const val SOON = 20
        private const val VOTES = 2_000L
        private const val SCORE = 6.5

        /** [library]: allt på väggen och filmerna i samlingar. Läser IMDb-filen, så den körs i bakgrunden. */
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
