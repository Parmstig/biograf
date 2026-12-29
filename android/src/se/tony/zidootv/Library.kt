package se.tony.zidootv

import android.content.SharedPreferences
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/** Page size for library requests. 402 titles take one call of 0.2-0.6 s. */
private const val PAGE = 2000

/** The player's API. Everything here blocks and runs on background threads. */
object Api {
    const val BASE = "http://127.0.0.1:9529/"
    private const val BUSY_MS = 700L

    open class Failure(message: String) : Exception(message)
    /** The player answers but the library service is not running (803/804, "Url error"). Passes by itself. */
    open class NotReady : Failure("The player's library is not ready")

    /** No answer at all. */
    class Silent : Failure("The player is not responding")
    private class Busy : NotReady()

    /**
     * 804 may simply mean the player is busy, for example right after a write. Then we try once more.
     * [retry] = false for things that must not happen twice, and for the light query asking if the service is alive.
     */
    fun get(path: String, retry: Boolean = true): JSONObject {
        if (!retry) return once(path)
        return try { once(path) } catch (e: Busy) {
            Thread.sleep(BUSY_MS)
            once(path)
        }
    }

    private fun once(path: String): JSONObject {
        val conn = URL(BASE + path).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 5000
            conn.readTimeout = 30000
            val code = conn.responseCode
            val stream = (if (code >= 400) conn.errorStream else conn.inputStream)
                ?: throw Failure("Player responded with $code")
            val d = JSONObject(String(readAll(stream), Charsets.UTF_8))
            val status = d.opt("status")
            if (status is Number && status.toInt() != 200) {
                if (status.toInt() == 804) throw Busy()
                if (status.toInt() == 803) throw NotReady()
                throw Failure(d.text("msg").ifEmpty { "Player responded with $status" })
            }
            return d
        } catch (e: java.io.IOException) {
            throw Silent()
        } catch (e: org.json.JSONException) {
            throw Failure("Unexpected response from the player")
        } finally {
            conn.disconnect()
        }
    }

    fun readAll(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16384)
        input.use {
            while (true) {
                val n = it.read(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
            }
        }
        return out.toByteArray()
    }

    fun poster(id: Int, w: Int = 300) = "ZidooPoster/v2/getPoster?id=$id&w=$w&h=${Math.round(w * 1.5f)}"
    fun backdrop(id: Int, w: Int = 1280) = "ZidooPoster/v2/getBackdrop?id=$id&w=$w&h=${Math.round(w * 9f / 16f)}"
}

class Item(
    val id: Int, val type: Int, val name: String, var year: Int, var vote: Double,
    val is4k: Boolean, val isHdr: Boolean, var position: Long, var duration: Long, var watched: Boolean
) {
    /** As the list said. If the status is missing the title may still be watched: see [Library.check]. */
    val listed = watched
    val inProgress get() = !watched && State.resumable(position, duration)
    val progress get() = if (inProgress && duration > 0) (position.toFloat() / duration).coerceAtMost(1f) else 0f

    companion object {
        fun of(o: JSONObject) = Item(
            o.optInt("id"), o.optInt("type").let { if (it == USER_COLLECTION) COLLECTION else it }, o.text("name"), o.optInt("year"),
            score(o.optDouble("voteAverage", 0.0)),
            o.optBoolean("is4k"), o.optBoolean("isHdr"), o.optLong("position"), o.optLong("duration"), o.optBoolean("watched")
        )
    }
}

class Summary(
    val overview: String = "", val year: Int = 0, val cert: String = "",
    val genres: List<String> = emptyList(), val runtimeMs: Long = 0, val seasons: Int = 0,
    val ratings: Ratings = Ratings(), val imdbId: String = "",
    /** The id of the series at TMDb and TVDb, used to find its IMDb id. */
    val tmdb: Int = 0, val tvdb: Int = 0
) {
    fun with(r: Ratings, imdb: String) = Summary(overview, year, cert, genres, runtimeMs, seasons, r, imdb, tmdb, tvdb)
}

/**
 * Ratings from Zidoo's details: displayRating with displayRatingType 2 is IMDb, voteAverage is TMDB
 * and ratingTomatoes is Rotten Tomatoes. 0 or empty text means the rating is missing.
 */
class Ratings(
    val imdb: Double = 0.0, val imdbVotes: Long = 0, val tmdb: Double = 0.0, val tomatoes: String = "",
    /** True when the value comes from the web (OnlineRatings) instead of Zidoo. */
    val imdbOnline: Boolean = false, val tomatoesOnline: Boolean = false
) {
    /** A rating to show: source, value and whether it was fetched from the web. */
    class Item(val source: String, val value: String, val online: Boolean)

    /** For example IMDb "8.3  805k". Only the ratings that exist. */
    fun items(): List<Item> = ArrayList<Item>().apply {
        if (imdb > 0) add(Item("IMDb", one(imdb) + (if (imdbVotes > 0) "  " + votes(imdbVotes) else ""), imdbOnline))
        if (tmdb > 0) add(Item("TMDB", one(tmdb), false))
        if (tomatoes.isNotEmpty()) add(Item("🍅", tomatoes, tomatoesOnline))
    }

    companion object {
        private fun one(v: Double) = String.format(java.util.Locale.ROOT, "%.1f", v)
        private fun votes(n: Long) = when {
            n >= 999_500 -> String.format(java.util.Locale.ROOT, "%.1fM", n / 1_000_000.0)
            n >= 1_000 -> "${Math.round(n / 1000.0)}k"
            else -> n.toString()
        }
        private fun num(o: JSONObject, key: String) = score(o.optDouble(key, 0.0))

        fun of(o: JSONObject): Ratings {
            val rt = o.text("ratingTomatoes").trim()
            return Ratings(
                if (o.optInt("displayRatingType") == 2) num(o, "displayRating") else 0.0,
                o.optLong("displayRatingCount"),
                if (o.optInt("voteCount") > 0) num(o, "voteAverage") else 0.0,
                if (rt.isEmpty() || rt == "0" || rt == "0%") "" else if (rt.endsWith("%")) rt else "$rt%"
            )
        }
    }
}

/** A rating from 0 to 10. Series from TVDb have a popularity number (221701) in the same place: that is no rating. */
fun score(v: Double) = if (v.isNaN() || v > 10) 0.0 else v

fun runtime(ms: Long): String {
    val min = Math.round(ms / 60000.0).toInt()
    if (min <= 0) return ""
    val h = min / 60
    val m = min % 60
    return if (h > 0) "$h h" + (if (m > 0) " $m min" else "") else "$m min"
}

fun yearOf(date: String): Int = Regex("^(\\d{4})").find(date)?.groupValues?.get(1)?.toInt() ?: 0
fun names(list: JSONArray?, n: Int): List<String> = list.objects().map { it.text("name") }.filter { it.isNotEmpty() }.take(n)

fun formats(name: String): List<String> {
    fun has(p: String) = Regex(p, RegexOption.IGNORE_CASE).containsMatchIn(name)
    val out = ArrayList<String>()
    if (has("2160p|\\bUHD\\b|\\b4K\\b")) out.add("4K UHD") else if (has("1080p")) out.add("1080p")
    if (has("\\bDV\\b|Dolby.?Vision|\\bDoVi\\b")) out.add("Dolby Vision")
    if (has("HDR10\\+|HDR10Plus")) out.add("HDR10+") else if (has("HDR")) out.add("HDR10")
    if (has("Atmos")) out.add("Dolby Atmos")
    when {
        has("TrueHD") -> out.add("Dolby TrueHD")
        has("DTS[-. ]?X\\b") -> out.add("DTS:X")
        has("DTS[-. ]?HD[-. ]?MA") -> out.add("DTS-HD MA")
        has("E-?AC-?3|DDP|DD\\+") -> out.add("Dolby Digital Plus")
    }
    Regex("\\b([257]\\.1)\\b").find(name)?.let { out.add(it.groupValues[1]) }
    if (has("Remux")) out.add("Remux")
    return out
}

/** The library and everything that belongs to it: reading, sorting, watched status and playback. */
class Library(private val prefs: SharedPreferences) {
    /** Fresh ratings from outside Zidoo. If missing, Zidoo's own are used. */
    var online: OnlineRatings? = null
    @Volatile var items: List<Item> = emptyList()
    /** The row "Continue watching": titles in progress, last played first. */
    @Volatile var continuing: List<Item> = emptyList()

    @Volatile var byId: Map<Int, Item> = emptyMap()
    /** The movies in each collection. Filled in by [check]. */
    @Volatile var members: Map<Int, List<Item>> = emptyMap()
        private set
    private var rank: Map<Int, Int> = emptyMap()
    private val last = HashMap<Int, Long>()

    /** A title on the wall or a movie in a collection. */
    fun find(id: Int): Item? = byId[id] ?: members.values.firstNotNullOfOrNull { l -> l.firstOrNull { it.id == id } }
    /** All movies, including those in collections. */
    private fun allMovies(): List<Item> = (items.filter { it.type == MOVIE } + members.values.flatten()).distinctBy { it.id }

    /** The collection the movie belongs to. */
    fun collectionOf(movie: Int): Item? = members.entries.firstOrNull { (_, l) -> l.any { it.id == movie } }?.let { byId[it.key] }

    /** Titles on the wall that share genres with [id]. The player lists each genre in less than a tenth of a second. */
    fun similar(id: Int, genres: List<Int>, movie: Boolean): List<Item> {
        val lists = genres.take(3).map { g ->
            Api.get("ZidooPoster/filter?source=-1&videoType=-1&genre=$g&year=&sort=0&page=1&count=50").optJSONArray("data").objects()
                .map { it.optInt("id") }.filter { x -> byId[x]?.let { if (movie) it.type == MOVIE else isTvKind(it) } == true }.toSet()
        }.filter { it.isNotEmpty() }
        return Fresh.similar(lists, setOf(id), { byId[it]?.vote ?: 0.0 }, 14).mapNotNull { byId[it] }
    }

    /** Show watched titles or not, separately for "movies", "collections" and "tv". Starts from the old shared setting. */
    fun showWatched(kind: String) = prefs.getBoolean("showWatched.$kind", false)
    fun setShowWatched(kind: String, show: Boolean) = prefs.edit().putBoolean("showWatched.$kind", show).apply()
    /**
     * Cleans up saved data that is no longer used: our own play times ("played.*", the player has its own)
     * and the old shared Watched setting, which is first carried over to each category.
     */
    fun tidy() {
        val e = prefs.edit()
        if (prefs.contains("showWatched")) {
            val old = prefs.getBoolean("showWatched", false)
            for (k in listOf("movies", "collections", "tv")) if (!prefs.contains("showWatched.$k")) e.putBoolean("showWatched.$k", old)
            e.remove("showWatched")
        }
        prefs.all.keys.filter { it.startsWith("played.") }.forEach { e.remove(it) }
        e.apply()
    }

    fun toggleWatched(kind: String) = setShowWatched(kind, !showWatched(kind))

    fun kindOf(it: Item) = when (it.type) {
        MOVIE -> "movies"
        COLLECTION -> "collections"
        else -> "tv"
    }

    private val details = ConcurrentHashMap<Int, JSONObject>()
    private val summaries = ConcurrentHashMap<Int, Summary>()
    private var roots: List<String>? = null

    /** The whole list in one call for most libraries. The answer's "total" is wrong, so we page until a page is not full. */
    private fun pageAll(type: Int): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        val seen = HashSet<Int>()
        var start = 0
        while (true) {
            val array = Api.get("ZidooPoster/v2/getAggregations?type=$type&start=$start&count=$PAGE").optJSONArray("array").objects()
            val rows = array.filter { seen.add(it.optInt("id")) }
            out.addAll(rows)
            if (rows.isEmpty() || array.size < PAGE) return out
            start += array.size
        }
    }

    /** Light query (~30 ms) to see if the library answers. Throws Api.Failure if the player is not ready. */
    fun ping() {
        Api.get("ZidooPoster/v2/getAggregations?type=0&start=0&count=1", retry = false)
    }

    /** Does the library service answer? Tells "the service is down" from "just this one thing is missing". */
    fun alive(): Boolean = try {
        ping()
        true
    } catch (e: Api.Failure) {
        false
    }

    /* ---------- Reading ----------
       read() and check() block and run on background threads. publish() runs on the main thread and is the only thing
       that changes the lists, so a read and a mark never collide. */

    class Snapshot(val at: Long, val rows: List<Item>, val recent: List<Int>?, val going: List<Item>?, val last: Map<Int, Long>)

    /** Reads the lists. [all]: also forget saved descriptions (Reload). */
    fun read(all: Boolean): Snapshot {
        val at = now()
        val rows = pageAll(0).map { Item.of(it) }
        if (rows.isEmpty() && items.isNotEmpty()) throw Api.Failure("The player returned an empty library")
        val recent = try { pageAll(9).map { it.optInt("id") } } catch (e: Api.Failure) { null }
        val going = try { pageAll(2).map { Item.of(it) }.filter { it.inProgress } } catch (e: Api.Failure) { null }
        details.clear()
        if (all) summaries.clear()
        val list = going.orEmpty()
        val times = parallel(list) { lastWatched(it) }
        return Snapshot(at, rows, recent, going, list.indices.associate { i -> list[i].id to (times[i] ?: 0L) })
    }

    /** Puts a read into use. Returns the IDs that changed title (the library was rebuilt), whose pictures are out of date. */
    fun publish(s: Snapshot): List<Int> {
        for (r in s.rows) {
            val v = seen[key(r)] ?: continue
            when {
                r.type == COLLECTION -> r.watched = v
                // The list has neither status nor position: that is what the incorrect rows look like.
                r.type == MOVIE -> if (!r.watched && r.position <= 0) r.watched = v
                r.watched -> r.watched = v
            }
        }
        s.recent?.let { rank = it.withIndex().associate { (i, id) -> id to i } }
        last.putAll(s.last)
        byId = s.rows.associateBy { it.id }
        items = s.rows
        members = members.filterKeys { byId[it]?.type == COLLECTION }
        // What the check found but the list lacks is kept until the next check, or the row would flicker on every read.
        val before = continuing.filter { old -> s.going?.none { it.id == old.id } == true && byId[old.id]?.let { r ->
            if (isTvKind(r)) !r.watched else if (r.type == COLLECTION) members[r.id].orEmpty().any { isGoing(it) } else r.type == MOVIE && !r.watched && !r.listed && r.position <= 0
        } == true }
        order((s.going.orEmpty() + (if (s.going == null) continuing else before)).map { g ->
            byId[g.id]?.also { it.position = g.position; it.duration = g.duration } ?: g
        })
        reapply(s.at)

        val renamed = s.rows.filter { r -> names[r.id].let { it != null && it != r.name } }.map { it.id }
        val fresh = s.rows.associate { it.id to it.name }
        if (fresh != names) {
            names = fresh
            prefs.edit().putString("names", JSONObject().apply { fresh.forEach { (k, v) -> put(k.toString(), v) } }.toString()).apply()
        }
        return renamed
    }

    private class Found(val watched: Boolean, val position: Long, val duration: Long, val last: Long)
    class Check internal constructor(internal val at: Long, internal val states: Map<Int, Any>, internal val members: Map<Int, List<Item>>, internal val shows: Shows)

    /**
     * Checks what the player's list can't be trusted with:
     *  - movies without a status may still be watched. The details have the right answer.
     *  - a collection may be called watched although a movie in it is unwatched, and the other way round.
     *  - a season may be called watched although only some episode is.
     * Whatever could not be read is left as it is.
     */
    fun check(): Check {
        val at = now()
        val rows = items
        val states = HashMap<Int, Any>()
        val movies = rows.filter { it.type == MOVIE && !it.listed }
        parallel(movies) { m ->
            val d = Api.get("ZidooPoster/v2/getDetail?id=${m.id}")
            val agg = d.obj("aggregation")
            Found(State.watched(agg), State.position(agg), agg.optLong("duration"), newest(d))
        }.forEachIndexed { i, f -> if (f != null) states[movies[i].id] = f }
        val tv = rows.filter { isTvKind(it) && it.listed }
        parallel(tv) { allEpisodesWatched(it) }.forEachIndexed { i, w -> if (w != null) states[tv[i].id] = w }
        val sets = rows.filter { it.type == COLLECTION }
        val films = HashMap<Int, List<Item>>()
        parallel(sets) { filmsOf(it.id) }.forEachIndexed { i, l -> if (l != null && l.isNotEmpty()) films[sets[i].id] = l }
        val shows = scan(rows.filter { isTvKind(it) && (states[it.id] as? Boolean) ?: it.watched == false })
        return Check(at, states, films, shows)
    }

    /** Puts the check into use. True if something visible changed. */
    fun publish(c: Check): Boolean {
        val before = fingerprint()
        val going = LinkedHashMap<Int, Item>()
        continuing.forEach { going[it.id] = it }
        for ((id, state) in c.states) {
            val item = byId[id] ?: continue
            if (state is Found) {
                item.watched = state.watched
                item.position = state.position
                item.duration = state.duration
                last[id] = state.last
                remember(item)
                if (item.inProgress) going[id] = item else going.remove(id)
            } else if (state is Boolean) {
                item.watched = state
                remember(item)
            }
        }
        members = members + c.members.filterKeys { it in byId }
        for (id in c.members.keys) {
            refreshCollection(id)
            val item = byId[id] ?: continue
            if (item.position > 0) going[id] = item else going.remove(id)
        }
        // Started episodes: the player's list of titles in progress often lacks the series.
        for (item in items.filter { isTvKind(it) }) {
            if (item.watched) { going.remove(item.id); continue }
            if (item.id !in c.shows.going) continue
            val e = c.shows.going[item.id]
            item.position = e?.position ?: 0L
            item.duration = e?.duration ?: 0L
            if (e != null) { going[item.id] = item; last[item.id] = c.shows.last[item.id] ?: 0L } else going.remove(item.id)
        }
        order(going.values.toList())
        reapply(c.at)
        saveSeen()
        if (c.shows.complete) {
            nextEpisode = c.shows.next
            prefs.edit().putString("next", nextEpisode?.json()?.toString() ?: "").apply()
        }
        planTonight()
        return fingerprint() != before
    }

    private fun fingerprint() = items.map { Triple(it.id, it.watched, if (it.inProgress) it.position else 0L) } to (continuing.map { it.id to it.position } to (tonight()?.id to nextEpisode?.let { it.id to it.position }))

    private fun order(list: List<Item>) {
        continuing = list.filter { hidden[it.id] != it.position }
            .sortedWith(compareByDescending<Item> { last[it.id] ?: 0L }.thenBy { it.name })
    }

    /* ---------- The start page's suggestions ----------
       Both are saved, so the start page can show them at once, before the library has been checked. */

    class NextEpisode(
        val showId: Int, val show: String, val seasonId: Int, val id: Int, val seasonNo: Int, val episodeNo: Int,
        val title: String, val position: Long, val duration: Long
    ) {
        fun json() = JSONObject().put("showId", showId).put("show", show).put("seasonId", seasonId).put("id", id).put("s", seasonNo).put("e", episodeNo)
            .put("title", title).put("position", position).put("duration", duration)
        companion object {
            fun of(o: JSONObject) = NextEpisode(o.optInt("showId"), o.text("show"), o.optInt("seasonId"), o.optInt("id"), o.optInt("s"), o.optInt("e"),
                o.text("title"), o.optLong("position"), o.optLong("duration"))
        }
    }

    /** The next unwatched episode of the series watched last. */
    var nextEpisode: NextEpisode? = try { NextEpisode.of(JSONObject(prefs.getString("next", "") ?: "")) } catch (e: Exception) { null }
        private set

    /** What the episodes say. [going]: the started episode per series, null if none is started. [complete]: every series could be read. */
    internal class Shows(val next: NextEpisode?, val going: Map<Int, NextEpisode?>, val last: Map<Int, Long>, val complete: Boolean)

    /** The next episode of the series watched last. If you aren't following any: the most recently added unwatched one. */
    private fun scan(shows: List<Item>): Shows {
        class Row(val season: Int, val e: JSONObject) {
            val inner = e.obj("aggregation")
            val watched = State.watched(e)
            val going = !watched && State.resumable(State.position(e), e.optLong("duration"))
            /** Specials (season 0) last. */
            val order = inner.optInt("seasonNumber").let { if (it == 0) 9999 else it } * 10_000 + inner.optInt("episodeNumber")
        }
        class Found(val item: Item, val next: NextEpisode?, val going: Boolean, val started: Boolean, val last: Long)
        val found = parallel(shows) { show ->
            val seasons = seasonsOf(show).map { it to detail(it) }
            val eps = seasons.flatMap { (id, d) -> episodes(d).map { Row(id, it) } }.sortedBy { it.order }
            val n = Fresh.nextEpisode(eps, { it.watched }, { it.going })
            Found(show, n?.let {
                NextEpisode(show.id, show.name, it.season, it.e.optInt("id"), it.inner.optInt("seasonNumber"), it.inner.optInt("episodeNumber"),
                    it.inner.text("name").ifEmpty { it.e.text("name") }, State.position(it.e), it.e.optLong("duration"))
            }, n?.going == true, eps.any { it.watched || it.going }, seasons.maxOfOrNull { newest(it.second) } ?: 0L)
        }
        val ok = found.filterNotNull()
        val first = ok.filter { it.next != null }.sortedWith(
            compareByDescending<Found> { it.started }.thenByDescending { if (it.started) it.last else 0L }.thenBy { rank[it.item.id] ?: Int.MAX_VALUE }
        ).firstOrNull()
        return Shows(first?.next, ok.associate { f -> f.item.id to f.next.takeIf { f.going } }, ok.associate { it.item.id to it.last }, ok.size == shows.size)
    }

    /** Plays the episode. The season is read again, so that the right file and position are used. */
    fun playEpisode(e: NextEpisode) {
        val file = fileOf(node(e.id, e.seasonId))
        if (file != null) playRow(file) else playItem(e.id)
    }

    /** A chosen movie. The name is saved too, because the player can give an ID to another movie. */
    class Pick(val id: Int, val name: String, val year: Int) {
        fun item() = Item.of(JSONObject().put("id", id).put("type", MOVIE).put("name", name).put("year", year))
        fun json() = JSONObject().put("id", id).put("name", name).put("year", year)
    }

    private fun picked(key: String): Pick? = try {
        JSONObject(prefs.getString(key, "") ?: "").let { o -> Pick(o.getInt("id"), o.text("name"), o.optInt("year")) }
    } catch (e: Exception) { null }

    private fun today() = java.time.LocalDate.now().toString()

    /** The movie of the day. Tomorrow's is chosen in advance, so it is there at once the next time the app starts. */
    fun tonight(): Pick? = picked(if (prefs.getString("tonight.day", "") == today()) "tonight" else "tomorrow")
        ?.takeIf { p -> find(p.id)?.let { it.name == p.name && !it.watched } ?: members.isEmpty() }

    /** Decides today's and tomorrow's movie. Runs once the library has been checked, so watched movies are never chosen. */
    private fun planTonight() {
        val pool = allMovies().filter { !it.watched }.associateBy { it.id }
        val fresh = pool.values.filter { !it.inProgress }.map { it.id }
        val shown = LinkedHashSet((prefs.getString("tonight.shown", "") ?: "").split(',').mapNotNull { it.toIntOrNull() })
        fun choose(skip: Int): Pick? {
            val left = fresh.filter { it != skip }
            // All have been shown: start over.
            if (left.isNotEmpty() && left.all { it in shown }) shown.clear()
            return Fresh.pick(left, shown, System.nanoTime())?.let { pool[it] }?.let { Pick(it.id, it.name, it.year) }
        }
        val now = tonight() ?: choose(0)
        if (now != null) shown.add(now.id)
        val next = picked("tomorrow")?.takeIf { p -> p.id != now?.id && p.id in fresh && pool[p.id]?.name == p.name } ?: choose(now?.id ?: 0)
        prefs.edit().putString("tonight.day", today()).putString("tonight", now?.json()?.toString() ?: "")
            .putString("tomorrow", next?.json()?.toString() ?: "").putString("tonight.shown", shown.joinToString(",")).apply()
    }

    /** The movies in a collection, with watched status, position and year. */
    fun filmsOf(id: Int): List<Item> = State.members(Api.get("ZidooPoster/v2/getCollection?id=$id")).map { Item.of(it) }

    /** Runs [work] for each row, four at a time. null where it failed. */
    private fun <T, R> parallel(list: List<T>, work: (T) -> R): List<R?> {
        if (list.isEmpty()) return emptyList()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            return list.map { x -> pool.submit(java.util.concurrent.Callable { work(x) }) }
                .map { f -> try { f.get(60, java.util.concurrent.TimeUnit.SECONDS) } catch (e: Exception) { null } }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun now() = android.os.SystemClock.elapsedRealtime()

    /* ---------- Things the player doesn't remember for us ----------
       Checked watched status is saved, so the wrong movie doesn't flash by at the next start. The key includes the name:
       the player can give an old ID to another title when the library is rebuilt. */
    private fun key(it: Item) = "${it.id}|${it.name}"
    private fun <T> stored(name: String, value: (JSONObject, String) -> T): HashMap<String, T> = HashMap<String, T>().apply {
        try {
            val o = JSONObject(prefs.getString(name, "{}") ?: "{}")
            for (k in o.keys()) put(k, value(o, k))
        } catch (e: Exception) { }
    }
    private val seen = stored("seen") { o, k -> o.optBoolean(k) }
    private var names: Map<Int, String> = stored("names") { o, k -> o.text(k) }.mapKeys { it.key.toIntOrNull() ?: 0 }
    /** Titles removed from Continue watching although the player kept the position. Holds until the position changes. */
    private val hidden = HashMap(stored("hidden") { o, k -> o.optLong(k) }.mapKeys { it.key.toIntOrNull() ?: 0 })

    private fun remember(it: Item) {
        if (it.type == MOVIE && !it.watched) seen.remove(key(it)) else seen[key(it)] = it.watched
    }

    private fun saveSeen() {
        val keys = items.map { key(it) }.toSet()
        seen.keys.retainAll(keys)
        prefs.edit().putString("seen", JSONObject().apply { seen.forEach { (k, v) -> put(k, v) } }.toString()).apply()
    }

    private fun isGoing(it: Item) = it.inProgress && hidden[it.id] != it.position

    /* ---------- Marks ----------
       A mark confirmed after a read began is newer than the read and is applied again. */
    private class Mark(val watched: Boolean?, val going: Boolean, val at: Long)
    private val marks = HashMap<Int, Mark>()

    private fun reapply(readAt: Long) {
        marks.values.removeAll { !State.newer(it.at, readAt) }
        for ((id, m) in marks.toMap()) put(id, m)
    }

    private fun put(id: Int, m: Mark) {
        val tv = byId[id]?.let { isTvKind(it) } == true
        val inside = members.filterValues { l -> l.any { it.id == id } }.keys
        for (it in listOfNotNull(byId[id]) + inside.mapNotNull { c -> members[c]?.firstOrNull { f -> f.id == id } }) {
            m.watched?.let { w -> it.watched = w }
            if (!tv) it.position = 0
            if (byId[id] === it) remember(it)
        }
        inside.forEach { refreshCollection(it) }
        if (!m.going) continuing = continuing.filter { c -> c.id != id && !(c.id in inside && members[c.id].orEmpty().none { isGoing(it) }) }
    }

    private fun refreshCollection(id: Int) {
        val item = byId[id] ?: return
        val films = members[id] ?: return
        item.watched = State.allWatched(films.map { it.watched })
        val film = films.firstOrNull { isGoing(it) }
        item.position = film?.position ?: 0
        if (film != null) item.duration = film.duration
        remember(item)
    }

    /** A movie has been marked or reset, and the player has confirmed it. Main thread. */
    fun marked(id: Int, watched: Boolean) = store(id, Mark(watched, false, now()))

    /**
     * Episodes of a series have changed. [watched] is the whole series, null if not every season could be read.
     * [going]: some episode is still in progress. Main thread.
     */
    fun markedTv(id: Int, watched: Boolean?, going: Boolean) = store(id, Mark(watched, going, now()))

    private fun store(id: Int, m: Mark) {
        marks[id] = m
        put(id, m)
        saveSeen()
    }

    /** The player would not let go of the position: hide the title in Continue watching until it is played again. Main thread. */
    fun hide(positions: Map<Int, Long>) {
        hidden.putAll(positions)
        prefs.edit().putString("hidden", JSONObject().apply { hidden.forEach { (k, v) -> put(k.toString(), v) } }.toString()).apply()
        order(continuing)
    }

    /** True if every episode of the series (all seasons) or the season is watched. */
    private fun allEpisodesWatched(it: Item): Boolean {
        val eps = seasonsOf(it).flatMap { s -> episodes(detail(s)) }
        return if (eps.isEmpty()) it.watched else eps.all { e -> State.watched(e) }
    }

    /** The IDs of the seasons. A series with a single season is listed as that season. */
    fun seasonsOf(it: Item): List<Int> = if (it.type == SEASON) listOf(it.id) else seasonsOf(it.id)
    fun seasonsOf(show: Int): List<Int> = children(show).filter { r -> r.optInt("type") == SEASON }.map { r -> r.optInt("id") }
    fun episodes(season: JSONObject): List<JSONObject> =
        season.obj("aggregation").optJSONArray("aggregations").objects().filter { it.optInt("type") == EPISODE }

    fun isMovieKind(it: Item) = it.type == MOVIE || it.type == COLLECTION
    fun isTvKind(it: Item) = it.type == SHOW || it.type == SEASON
    fun ofKind(kind: String) = items.filter {
        when (kind) {
            "movies" -> it.type == MOVIE
            "collections" -> it.type == COLLECTION
            else -> isTvKind(it)
        }
    }
    fun visible(it: Item) = !it.watched || showWatched(kindOf(it))

    /** Most recently added first. */
    fun sorted(list: List<Item>): List<Item> = list.sortedWith(compareBy<Item> { rank[it.id] ?: Int.MAX_VALUE }.thenBy { it.name })

    /** The row on the start page. */
    fun recent(n: Int): List<Item> = sorted(items.filter { (isMovieKind(it) || isTvKind(it)) && visible(it) }).take(n)

    /** When something in the title was last played according to the player (ms), 0 if unknown. Collections and series: the latest in them. */
    private fun lastWatched(it: Item): Long = try {
        val parts = when (it.type) {
            COLLECTION -> filmsOf(it.id).filter { f -> f.position > 0 }.map { f -> f.id }
            SHOW -> seasonsOf(it)
            else -> listOf(it.id)
        }
        parts.maxOfOrNull { id -> try { newest(detail(id)) } catch (e: Api.Failure) { 0L } } ?: 0L
    } catch (e: Api.Failure) { 0L }

    /** The largest "lastWatchTime" anywhere in the answer: the movie's files or the season's episodes. */
    private fun newest(o: Any?): Long = when (o) {
        is JSONObject -> o.keys().asSequence().maxOfOrNull { k -> if (k == "lastWatchTime") o.optLong(k) else newest(o.opt(k)) } ?: 0L
        is JSONArray -> (0 until o.length()).maxOfOrNull { i -> newest(o.opt(i)) } ?: 0L
        else -> 0L
    }

    fun detail(id: Int): JSONObject = details[id] ?: Api.get("ZidooPoster/v2/getDetail?id=$id").also { details[id] = it }
    fun children(id: Int): List<JSONObject> = Api.get("ZidooPoster/getCollection?id=$id").optJSONArray("data").objects()

    fun cachedSummary(id: Int): Summary? = summaries[id]

    fun summary(it: Item): Summary {
        summaries[it.id]?.let { s -> return s }
        val s = if (it.type == COLLECTION) {
            // getDetail doesn't answer for collections.
            Summary(Api.get("Poster/v2/getAggregation?id=${it.id}&appends=aggregation").obj("aggregation").text("overview"))
        } else if (it.type == MOVIE) {
            val d = detail(it.id)
            val inner = d.obj("aggregation").obj("aggregation")
            val year = yearOf(inner.text("releaseDate"))
            Summary(
                inner.text("overview"), if (year > 0) year else it.year,
                inner.text("certification"), names(d.optJSONArray("genres"), 3), inner.optLong("runtime") * 60000,
                ratings = Ratings.of(inner), imdbId = inner.text("imdbId")
            )
        } else {
            val season = if (it.type == SEASON) it.id else children(it.id).firstOrNull()?.optInt("id") ?: it.id
            val d = detail(season)
            val tv = d.obj("tv")
            Summary(
                tv.text("overview"), yearOf(tv.text("firstAirDate")), tv.text("certification"),
                names(d.optJSONArray("genres") ?: tv.optJSONArray("genres"), 3), 0, tv.optInt("numberOfSeasons"),
                ratings = Ratings.of(tv), imdbId = tv.text("imdbId"), tmdb = tv.optInt("tmdbId"), tvdb = tv.optInt("tvdbId")
            )
        }
        summaries[it.id] = s
        return s
    }

    /** The description with fresh IMDb and RT ratings. Goes out on the web, so it runs separately. null if there was nothing new. */
    fun rated(it: Item): Summary? {
        val s = summaries[it.id] ?: return null
        if (s.ratings.imdbOnline || s.ratings.tomatoesOnline) return null
        val net = online ?: return null
        val imdb = s.imdbId.ifEmpty { if (isTvKind(it)) net.seriesId(s.tmdb, s.tvdb).orEmpty() else "" }
        if (imdb.isEmpty()) return null
        return s.with(net.improve(imdb, s.ratings), imdb).also { x -> summaries[it.id] = x }
    }

    /* ---------- Writes to the player ----------
       The player can answer "success" without anything having changed, so every write is read back. */

    /** The movie, or the episode in [season], read again. */
    private fun node(id: Int, season: Int?): JSONObject {
        details.remove(season ?: id)
        val d = detail(season ?: id)
        return if (season == null) d.obj("aggregation") else episodes(d).firstOrNull { it.optInt("id") == id } ?: throw Api.Failure("Episode not found")
    }

    private fun markSeen(id: Int) { Api.get("Poster/v2/markAsWatched?aggregationId=$id&watched=1") }
    /** This is how the player's own web page does it. watched=0 can close Home Theater on some players. */
    private fun clearHistory(id: Int) { Api.get("ZidooPoster/remove/history?id=$id") }

    /** Reads until [done] holds, for at most four seconds. False if it never did. */
    private fun settled(id: Int, season: Int?, done: (JSONObject) -> Boolean): Boolean {
        repeat(10) {
            Thread.sleep(400)
            if (try { done(node(id, season)) } catch (e: Api.Failure) { false }) return true
        }
        return false
    }

    /** Writes to each ID in turn. An error doesn't stop it: the read afterwards decides. */
    private fun each(ids: List<Int>, write: (Int) -> Unit) = ids.forEachIndexed { i, x ->
        if (i > 0) Thread.sleep(400)
        try { write(x) } catch (e: Api.Failure) { }
    }

    /** Marks a movie, or an episode in [season]. True once the player has confirmed it. */
    fun setWatched(id: Int, season: Int?, watched: Boolean): Boolean {
        val files = State.fileIds(node(id, season))
        val done = { n: JSONObject -> State.watched(n) == watched }
        // First as documented: the files' IDs for watched, the title's for unwatched. Otherwise the other one.
        each(if (watched) files else listOf(id)) { if (watched) markSeen(it) else clearHistory(it) }
        if (settled(id, season, done)) return true
        each(if (watched) listOf(id) else files) { if (watched) markSeen(it) else clearHistory(it) }
        return settled(id, season, done)
    }

    /** Forgets where you were in a started movie, or an episode in [season]. True once the player has confirmed it. */
    fun reset(id: Int, season: Int?): Boolean {
        val files = State.fileIds(node(id, season))
        val done = { n: JSONObject -> State.position(n) <= 0 && !State.watched(n) }
        each(listOf(id)) { clearHistory(it) }
        if (settled(id, season, done)) return true
        each(files) { clearHistory(it) }
        return settled(id, season, done)
    }

    /* ---------- Playback ----------
       Home Theater 5 has no working PlayVideo. Instead the file is opened by its full path.
       The library gives the path relative to a source (deviceId), for example /new/Movie/movie.mkv.
       The root of the source (for example /mnt/nfs/<server>#movies) is looked up once and saved. */
    private fun listDir(path: String) = Api.get("ZidooFileControl/getFileList?path=${Uri.encode(path)}&type=0")

    private fun candidateRoots(): List<String> {
        roots?.let { return it }
        var complete = true
        val devices = Api.get("ZidooFileControl/getDevices").optJSONArray("devices").objects()
        val found = devices.flatMap { dev ->
            val p = dev.text("path").trimEnd('/')
            when {
                p.isEmpty() -> emptyList()
                dev.optInt("type") == 1004 || Regex("/mnt/(nfs|smb|samba)", RegexOption.IGNORE_CASE).containsMatchIn(p) -> try {
                    // Network sources: every share below /mnt/nfs/ is a root of its own.
                    listDir("$p/").optJSONArray("filelist").objects().map { java.net.URLDecoder.decode(it.text("path"), "UTF-8").trimEnd('/') }
                } catch (e: Api.Failure) { complete = false; emptyList<String>() }
                else -> listOf(p)
            }
        }
        // If the server was off, we ask again next time.
        if (complete && found.isNotEmpty()) roots = found
        return found
    }

    private fun resolvePath(deviceId: String, uri: String): String {
        val cut = uri.lastIndexOf('/')
        val dir = uri.substring(0, cut.coerceAtLeast(0))
        val file = uri.substring(cut + 1)
        fun exists(root: String) = try {
            listDir(root + dir).optJSONArray("filelist").objects().any { it.text("name") == file }
        } catch (e: Api.Failure) { false }

        val key = "root.$deviceId"
        val known = prefs.getString(key, null)
        val root = known?.takeIf { exists(it) } ?: candidateRoots().firstOrNull { exists(it) }
            ?: throw Api.Failure("File not found on the player. Is the server on?")
        prefs.edit().putString(key, root).apply()
        return root + uri
    }

    /** The playable files, in the same order every time (the player's order varies). */
    fun filesOf(node: JSONObject): List<JSONObject> = State.files(node).filter { !it.isNull("aggregationId") }.sortedBy { it.text("name") }

    /** The started file, otherwise the first. */
    fun fileOf(node: JSONObject): JSONObject? = filesOf(node).let { l ->
        l.firstOrNull { State.resumable(it.optLong("position"), it.optLong("duration")) } ?: l.firstOrNull()
    }

    private fun playFile(fileAggId: Int) {
        var last: Api.Failure? = null
        for (path in listOf("ZidooPoster/PlayVideo", "ZidooPoster/v2/PlayVideo", "Poster/v2/PlayVideo")) {
            try {
                Api.get("$path?id=$fileAggId&type=-1", retry = false)
                return
            } catch (e: Api.Failure) { last = e }
        }
        throw last ?: Api.Failure("Unknown error")
    }

    fun playRow(row: JSONObject) {
        val inner = row.obj("aggregation")
        val uri = inner.text("uri")
        if (uri.isEmpty()) {
            if (row.isNull("aggregationId")) throw Api.Failure("No file to play")
            playFile(row.optInt("aggregationId"))
            return
        }
        val full = resolvePath(inner.text("deviceId"), uri)
        Api.get("ZidooFileControl/openFile?path=${Uri.encode(full)}&videoplaymode=0", retry = false)
    }

    fun playItem(id: Int) {
        fileOf(detail(id).obj("aggregation"))?.let { playRow(it); return }
        val row = children(id).firstOrNull { it.optInt("type", -1) == 0 } ?: throw Api.Failure("No file found")
        playFile(row.optInt("aggregationId"))
    }
}
