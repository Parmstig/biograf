package se.tony.zidootv

import android.content.SharedPreferences
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.GZIPInputStream

/**
 * Fresh ratings without keys or accounts.
 *
 * IMDb: IMDb's open data file (title.ratings.tsv.gz, updated daily, free for personal use)
 * is fetched at most once a week and saved unpacked (~30 MB). It is sorted by id, so a rating
 * is found by binary search directly in the file without loading anything into memory.
 *
 * Rotten Tomatoes: Wikidata, one query per film. The answer is kept for 30 days.
 *
 * Everything here blocks and runs on background threads. If something goes wrong, Zidoo's ratings are shown.
 */
class OnlineRatings(private val dir: File, private val prefs: SharedPreferences) {
    private val file get() = File(dir, "imdb-ratings.tsv")
    private val lock = Any()

    fun hasImdb() = file.length() > 0

    /** Rotten Tomatoes answers and reviews older than 30 days are fetched again anyway: delete them. And an interrupted IMDb download. */
    fun tidy() {
        val now = System.currentTimeMillis()
        val old = prefs.all.filter { (k, v) ->
            val at = when {
                k.startsWith("rt.") -> (v as? String)?.substringAfter('|', "0")?.toLongOrNull() ?: 0L
                k.startsWith("cc.") || k.startsWith("ta.") -> (v as? String)?.substringBefore('|')?.toLongOrNull() ?: 0L
                else -> return@filter false
            }
            now - at >= MONTH_MS
        }.keys
        if (old.isNotEmpty()) prefs.edit().apply { old.forEach { remove(it) } }.apply()
        File(dir, "imdb-ratings.tmp").delete()
    }

    /** Fetches the IMDb file if it is missing or more than a week old. True if a new file was fetched. */
    fun refreshImdb(): Boolean {
        val f = file
        if (f.length() > 0 && System.currentTimeMillis() - f.lastModified() < WEEK_MS) return false
        val tmp = File(dir, "imdb-ratings.tmp")
        var conn: HttpURLConnection? = null
        try {
            conn = URL(IMDB_URL).openConnection() as HttpURLConnection
            conn.connectTimeout = 10000
            conn.readTimeout = 60000
            if (conn.responseCode != 200) return false
            GZIPInputStream(conn.inputStream, 65536).use { input -> tmp.outputStream().use { input.copyTo(it, 65536) } }
            synchronized(lock) { tmp.renameTo(f) }
            return true
        } catch (e: Exception) {
            tmp.delete()
            return false
        } finally {
            conn?.disconnect()
        }
    }

    /** IMDb rating and number of votes, or null if the film is not in the file (or the file hasn't been fetched yet). */
    fun imdb(id: String): Pair<Double, Long>? = synchronized(lock) {
        val f = file
        if (f.length() == 0L) return null
        RandomAccessFile(f, "r").use { raf ->
            // Halve until the window is small. The line starting after lo always has an id smaller than the one we want.
            var lo = 0L
            var hi = raf.length()
            while (hi - lo > WINDOW) {
                val mid = (lo + hi) / 2
                raf.seek(mid)
                raf.readLine()
                val line = raf.readLine()
                if (line != null && line.substringBefore('\t') < id) lo = mid else hi = mid
            }
            // Read the window in one go and find the line.
            raf.seek(lo)
            val buf = ByteArray(minOf(raf.length() - lo, hi - lo + 4096).toInt())
            raf.readFully(buf)
            val lines = String(buf, Charsets.US_ASCII).split('\n')
            for (line in if (lo > 0) lines.drop(1) else lines) {
                val key = line.substringBefore('\t')
                if (key == id) {
                    val cols = line.split('\t')
                    val rating = cols.getOrNull(1)?.toDoubleOrNull() ?: return null
                    return rating to (cols.getOrNull(2)?.trim()?.toLongOrNull() ?: 0L)
                }
                if (key > id && key.startsWith("tt")) return null
            }
            null
        }
    }

    /**
     * The IMDb id of a series from its id at TMDb or TVDb, which is what the player has. Wikidata knows both.
     * "" if the series is not there (asked again after a month), null if the network doesn't answer.
     */
    fun seriesId(tmdb: Int, tvdb: Int): String? {
        if (tmdb <= 0 && tvdb <= 0) return ""
        val key = if (tmdb > 0) "id.tmdb$tmdb" else "id.tvdb$tvdb"
        val now = System.currentTimeMillis()
        prefs.getString(key, null)?.split('|')?.let { (at, id) ->
            if (id.isNotEmpty() || now - (at.toLongOrNull() ?: 0L) < MONTH_MS) return id
        }
        var id = try {
            entity(if (tmdb > 0) "P4983=$tmdb" else "P4835=$tvdb")?.let { e ->
                e.obj("claims").optJSONArray("P345").objects().firstOrNull()?.obj("mainsnak")?.obj("datavalue")?.optString("value", "") ?: ""
            }
        } catch (e: Exception) { null } ?: return null
        if (!IMDB_ID.matches(id)) id = ""
        prefs.edit().putString(key, "$now|$id").apply()
        return id
    }

    /** Rotten Tomatoes (Tomatometer), for example "94%". "" if there is no rating, null if Wikidata could not be reached. */
    fun tomatoes(id: String): String? {
        val key = "rt.$id"
        val now = System.currentTimeMillis()
        prefs.getString(key, null)?.let { saved ->
            val value = saved.substringBefore('|')
            val at = saved.substringAfter('|', "0").toLongOrNull() ?: 0L
            if (now - at < MONTH_MS) return value
        }
        val e = try { entity(id) } catch (e: Exception) { null } ?: return null
        // Only percentages (Tomatometer) from Rotten Tomatoes; the most recently dated one wins.
        val best = e.obj("claims").optJSONArray("P444").objects().mapNotNull { c ->
            val q = c.obj("qualifiers")
            val fromRt = q.optJSONArray("P447").objects().any { x -> x.obj("datavalue").obj("value").text("id") == ROTTEN_TOMATOES }
            val score = c.obj("mainsnak").obj("datavalue").optString("value", "").trim()
            val date = q.optJSONArray("P585").objects().firstOrNull()?.obj("datavalue")?.obj("value")?.text("time") ?: ""
            if (fromRt && PERCENT.matches(score)) score to date else null
        }.maxByOrNull { it.second }?.first ?: ""
        prefs.edit().putString(key, "$best|$now").apply()
        return best
    }

    /** The most recently fetched Wikidata items, so the rating and review of the same title only cost one fetch. */
    private val entities = object : LinkedHashMap<String, JSONObject>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, JSONObject>?) = size > 12
    }

    /**
     * The Wikidata item (claims and the link to English Wikipedia) for an IMDb id, through Wikidata's ordinary API.
     * [id] can also be another claim, such as "P4983=106379" (TMDb id of a series).
     * An empty object if the title is not on Wikidata, null if the network doesn't answer.
     */
    private fun entity(id: String): JSONObject? {
        synchronized(entities) { entities[id] }?.let { return it }
        val found = fetch(WD_API + "action=query&list=search&format=json&srlimit=1&srsearch=" +
            URLEncoder.encode("haswbstatement:" + (if ('=' in id) id else "P345=$id"), "UTF-8"), "application/json") ?: return null
        val q = JSONObject(found).obj("query").optJSONArray("search").objects().firstOrNull()?.text("title") ?: ""
        val e = if (!QID.matches(q)) JSONObject() else {
            val body = fetch(WD_API + "action=wbgetentities&format=json&props=sitelinks%7Cclaims&sitefilter=enwiki&ids=$q",
                "application/json") ?: return null
            JSONObject(body).obj("entities").obj(q)
        }
        synchronized(entities) { entities[id] = e }
        return e
    }

    /**
     * Short review: the Rotten Tomatoes critics' consensus, which the English Wikipedia articles of most films and
     * many series quote. Wikidata gives the article from the IMDb id.
     * "" if there is none, null if the network doesn't answer. Kept for 30 days.
     */
    fun consensus(id: String): String? {
        if (!IMDB_ID.matches(id)) return ""
        val key = "cc.$id"
        val now = System.currentTimeMillis()
        prefs.getString(key, null)?.let { saved ->
            val at = saved.substringBefore('|').toLongOrNull() ?: 0L
            if (now - at < MONTH_MS) return saved.substringAfter('|', "")
        }
        return try {
            val e = entity(id) ?: return null
            val article = e.obj("sitelinks").obj("enwiki").text("title")
            val text = if (article.isEmpty()) "" else {
                val title = URLEncoder.encode(article.replace(' ', '_'), "UTF-8").replace("+", "%20")
                val raw = fetch("https://en.wikipedia.org/w/index.php?action=raw&title=$title", "text/plain") ?: return null
                consensusOf(raw)
            }
            prefs.edit().putString(key, "$now|$text").apply()
            text
        } catch (e: Exception) {
            null
        }
    }

    private fun fetch(url: String, accept: String): String? {
        var conn: HttpURLConnection? = null
        try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 4000
            conn.readTimeout = 8000
            conn.setRequestProperty("Accept", accept)
            conn.setRequestProperty("User-Agent", "Biograf/0.2 (Android TV app for Zidoo players)")
            if (conn.responseCode != 200) return null
            return String(Api.readAll(conn.inputStream), Charsets.UTF_8)
        } finally {
            conn?.disconnect()
        }
    }

    /** Zidoo's ratings with IMDb and Rotten Tomatoes replaced by fresh values where there are any. */
    fun improve(imdbId: String, base: Ratings): Ratings {
        if (!IMDB_ID.matches(imdbId)) return base
        val imdb = try { imdb(imdbId) } catch (e: Exception) { null }
        val rt = tomatoes(imdbId)
        return Ratings(
            imdb?.first ?: base.imdb, imdb?.second ?: base.imdbVotes, base.tmdb,
            if (rt.isNullOrEmpty()) base.tomatoes else rt,
            imdbOnline = imdb != null, tomatoesOnline = !rt.isNullOrEmpty()
        )
    }

    companion object {
        /** The quote after "consensus reads/states/says ..." in an article's wikitext, stripped of markup. "" if there is none. */
        fun consensusOf(wikitext: String): String {
            val m = CONSENSUS.find(wikitext) ?: return ""
            val t = m.groupValues[1]
                .replace(Regex("<ref[^>]*/>"), "").replace(Regex("(?s)<ref.*?</ref>"), "")
                .replace(Regex("\\{\\{[^{}]*\\}\\}"), "")
                .replace(Regex("\\[\\[(?:[^\\]|]*\\|)?([^\\]]*)\\]\\]"), "$1")
                .replace(Regex("<[^>]+>"), "")
                .replace("'''", "").replace("''", "")
                .replace(Regex("\\s+"), " ").trim()
            return if (t.length in 15..400) t else ""
        }

        private val CONSENSUS = Regex("(?is)consensus[^\"“\\n]{0,60}?\\b(?:reads|states|says|summarizes|summarises|is)\\b[^\"“\\n]{0,15}[\"“](.{15,500}?)[\"”]")
        const val IMDB_URL = "https://datasets.imdbws.com/title.ratings.tsv.gz"
        const val WD_API = "https://www.wikidata.org/w/api.php?"
        val QID = Regex("^Q\\d+$")
        /** Rotten Tomatoes on Wikidata. */
        const val ROTTEN_TOMATOES = "Q105584"
        const val WEEK_MS = 7L * 24 * 3600 * 1000
        const val MONTH_MS = 30L * 24 * 3600 * 1000
        const val WINDOW = 32L * 1024
        val IMDB_ID = Regex("^tt\\d{5,10}$")
        val PERCENT = Regex("^\\d{1,3}%$")
    }
}
