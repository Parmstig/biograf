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
 * Färska betyg utan nycklar och konton.
 *
 * IMDb: IMDb:s öppna datafil (title.ratings.tsv.gz, uppdateras varje dygn, fri för personligt bruk)
 * hämtas högst en gång i veckan och sparas uppackad (~30 MB). Den är sorterad på id, så ett betyg
 * slås upp med binärsökning direkt i filen utan att något läses in i minnet.
 *
 * Rotten Tomatoes: Wikidata, en fråga per film. Svaret sparas i 30 dagar.
 *
 * Allt här blockerar och körs på bakgrundstrådar. Går något fel blir det Zidoos betyg som visas.
 */
class OnlineRatings(private val dir: File, private val prefs: SharedPreferences) {
    private val file get() = File(dir, "imdb-ratings.tsv")
    private val lock = Any()

    fun hasImdb() = file.length() > 0

    /** Rotten Tomatoes-svar och recensioner äldre än 30 dagar hämtas ändå om: ta bort dem. Och en avbruten IMDb-nedladdning. */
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

    /** Hämtar IMDb-filen om den saknas eller är äldre än en vecka. Sant om en ny fil hämtades. */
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

    /** IMDb-betyg och antal röster, eller null om filmen inte finns i filen (eller filen inte är hämtad än). */
    fun imdb(id: String): Pair<Double, Long>? = synchronized(lock) {
        val f = file
        if (f.length() == 0L) return null
        RandomAccessFile(f, "r").use { raf ->
            // Halvera tills fönstret är litet. Raden som börjar efter lo har alltid ett id som är mindre än det sökta.
            var lo = 0L
            var hi = raf.length()
            while (hi - lo > WINDOW) {
                val mid = (lo + hi) / 2
                raf.seek(mid)
                raf.readLine()
                val line = raf.readLine()
                if (line != null && line.substringBefore('\t') < id) lo = mid else hi = mid
            }
            // Läs fönstret i ett svep och leta raden.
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
     * IMDb-id för en serie utifrån dess id hos TMDb eller TVDb, som är det spelaren har. Wikidata känner till båda.
     * "" om serien inte finns där (frågas om efter en månad), null om nätet inte svarar.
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

    /** Rotten Tomatoes (Tomatometer), till exempel "94%". "" om betyget saknas, null om Wikidata inte gick att nå. */
    fun tomatoes(id: String): String? {
        val key = "rt.$id"
        val now = System.currentTimeMillis()
        prefs.getString(key, null)?.let { saved ->
            val value = saved.substringBefore('|')
            val at = saved.substringAfter('|', "0").toLongOrNull() ?: 0L
            if (now - at < MONTH_MS) return value
        }
        val e = try { entity(id) } catch (e: Exception) { null } ?: return null
        // Bara procentvärden (Tomatometer) från Rotten Tomatoes, det senast daterade vinner.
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

    /** De senast hämtade Wikidata-objekten, så att betyg och recension för samma titel bara kostar en hämtning. */
    private val entities = object : LinkedHashMap<String, JSONObject>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, JSONObject>?) = size > 12
    }

    /**
     * Wikidata-objektet (påståenden och länken till engelska Wikipedia) för ett IMDb-id, via Wikidatas vanliga API.
     * [id] kan också vara ett annat påstående, som "P4983=106379" (TMDb-id för en serie).
     * Tomt objekt om titeln saknas i Wikidata, null om nätet inte svarar.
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
     * Kort recension: Rotten Tomatoes kritikersammanfattning ("critics consensus"), som de flesta filmers och
     * många seriers artiklar på engelska Wikipedia citerar. Wikidata ger artikeln utifrån IMDb-id.
     * "" om den saknas, null om nätet inte svarar. Sparas i 30 dagar.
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

    /** Zidoos betyg med IMDb och Rotten Tomatoes utbytta mot färska värden där sådana finns. */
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
        /** Citatet efter "consensus reads/states/says ..." i en artikels wikitext, rensat från märkning. "" om inget finns. */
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
        /** Rotten Tomatoes i Wikidata. */
        const val ROTTEN_TOMATOES = "Q105584"
        const val WEEK_MS = 7L * 24 * 3600 * 1000
        const val MONTH_MS = 30L * 24 * 3600 * 1000
        const val WINDOW = 32L * 1024
        val IMDB_ID = Regex("^tt\\d{5,10}$")
        val PERCENT = Regex("^\\d{1,3}%$")
    }
}
