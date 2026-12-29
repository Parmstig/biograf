package se.tony.zidootv

import android.content.SharedPreferences
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Pictures of the artist being played, from Wikimedia Commons. No key needed.
 *
 * The artist is looked up on Wikidata (a hit with a MusicBrainz id is an artist or a band). The pictures are
 * the artist's main picture plus files on Commons tagged as showing the artist ("depicts").
 * Logos, record covers and the like are filtered out. Answers are kept for 30 days, empty ones for a week.
 */
class Artists(private val prefs: SharedPreferences) {
    class Photo(val url: String, val credit: String)

    private val memory = HashMap<String, List<Photo>>()

    /** Background thread. Empty list if nothing is found. */
    fun photos(artist: String): List<Photo> {
        val key = artist.trim().lowercase()
        if (key.isEmpty()) return emptyList()
        synchronized(memory) { memory[key] }?.let { return it }
        cached(key)?.let { synchronized(memory) { memory[key] = it }; return it }
        // The full name first ("Simon & Garfunkel"), then each one if there are several ("A feat. B", "A; B").
        var found = lookup(artist.trim())
        if (found.isEmpty()) {
            val parts = artist.split(Regex("\\s*(;|/|,|&| feat\\.? | ft\\.? | featuring | and | with )\\s*", RegexOption.IGNORE_CASE)).map { it.trim() }.filter { it.length > 1 }
            if (parts.size > 1) found = parts.take(3).flatMap { lookup(it) }
        }
        val list = found.distinctBy { it.url }.take(MAX)
        save(key, list)
        synchronized(memory) { memory[key] = list }
        return list
    }

    /**
     * The fallback when the artist has no pictures: featured pictures on Commons of concerts, instruments,
     * landscapes and night skies, shuffled. A new selection every week.
     */
    fun mood(): List<Photo> {
        synchronized(memory) { memory[MOOD] }?.let { return it }
        cached(MOOD, WEEK)?.takeIf { it.isNotEmpty() }?.let { synchronized(memory) { memory[MOOD] = it }; return it }
        val list = MOOD_SETS.flatMap { (category, count) ->
            val d = get("https://commons.wikimedia.org/w/api.php?action=query&format=json&generator=search&gsrnamespace=6&gsrlimit=$count&gsrsort=random" +
                "&gsrsearch=" + Uri.encode("incategory:\"$category\" filetype:bitmap") + INFO)
            pages(d) { t -> JUNK.none { it in t.lowercase() } }
        }.distinctBy { it.url }.shuffled()
        if (list.isNotEmpty()) save(MOOD, list)
        synchronized(memory) { memory[MOOD] = list }
        return list
    }

    private fun lookup(name: String): List<Photo> {
        val hits = get("https://www.wikidata.org/w/api.php?action=wbsearchentities&format=json&language=en&type=item&limit=7&search=" + Uri.encode(name))
            ?.optJSONArray("search").objects().map { it.text("id") }
        if (hits.isNullOrEmpty()) return emptyList()
        val entities = get("https://www.wikidata.org/w/api.php?action=wbgetentities&format=json&props=claims&ids=" + hits.joinToString("|"))
            ?.obj("entities") ?: return emptyList()
        // In the order of the search hits, the first one with a MusicBrainz artist id.
        val id = hits.firstOrNull { entities.obj(it).obj("claims").has("P434") } ?: return emptyList()
        val main = entities.obj(id).obj("claims").optJSONArray("P18").objects()
            .mapNotNull { it.obj("mainsnak").obj("datavalue").optString("value", null) }
        val out = ArrayList<Photo>()
        if (main.isNotEmpty()) out.addAll(files(main.map { "File:$it" }, null))
        val words = name.lowercase().split(Regex("\\W+")).filter { it.length > 2 && it != "the" }
        val depicts = get("https://commons.wikimedia.org/w/api.php?action=query&format=json&generator=search&gsrnamespace=6&gsrlimit=50" +
            "&gsrsearch=" + Uri.encode("haswbstatement:P180=$id filetype:bitmap") + INFO)
        out.addAll(pages(depicts) { title ->
            val t = title.lowercase()
            (words.isEmpty() || words.all { it in t }) && JUNK.none { it in t }
        }.shuffled())
        return out
    }

    private fun files(titles: List<String>, keep: ((String) -> Boolean)?): List<Photo> =
        pages(get("https://commons.wikimedia.org/w/api.php?action=query&format=json&titles=" + Uri.encode(titles.joinToString("|")) + INFO), keep)

    /** The pictures in an answer from Commons: only jpeg, large enough and not too narrow. */
    private fun pages(d: JSONObject?, keep: ((String) -> Boolean)?): List<Photo> {
        val pages = d?.obj("query")?.optJSONObject("pages") ?: return emptyList()
        val out = ArrayList<Photo>()
        for (k in pages.keys()) {
            val p = pages.obj(k)
            val title = p.text("title")
            if (keep != null && !keep(title)) continue
            val i = p.optJSONArray("imageinfo").objects().firstOrNull() ?: continue
            val w = i.optInt("width")
            val h = i.optInt("height")
            if (i.text("mime") != "image/jpeg" || w < 900 || h < 600 || w.toFloat() / h !in .65f..2.4f) continue
            val url = i.text("thumburl").ifEmpty { i.text("url") }
            if (url.isEmpty()) continue
            val meta = i.obj("extmetadata")
            val author = meta.obj("Artist").text("value").replace(Regex("<[^>]+>"), "").replace(Regex("\\s+"), " ").trim()
                .let { if (it.length > 40) it.take(38) + "…" else it }
            val license = meta.obj("LicenseShortName").text("value")
            out.add(Photo(url, listOf(author, license).filter { it.isNotEmpty() }.joinToString("  ·  ")))
        }
        return out
    }

    private fun get(url: String): JSONObject? {
        val conn = URL(url).openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 8000
            conn.readTimeout = 15000
            conn.setRequestProperty("User-Agent", Discover.USER_AGENT)
            if (conn.responseCode != 200) null else JSONObject(String(Api.readAll(conn.inputStream), Charsets.UTF_8))
        } catch (e: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun cached(key: String, maxAge: Long? = null): List<Photo>? {
        val raw = prefs.getString("a.$key", null) ?: return null
        return try {
            val o = JSONObject(raw)
            val list = o.optJSONArray("p").objects().map { Photo(it.text("u"), it.text("c")) }
            val age = System.currentTimeMillis() - o.optLong("at")
            if (age > (maxAge ?: if (list.isEmpty()) WEEK else MONTH)) null else list
        } catch (e: Exception) { null }
    }

    private fun save(key: String, list: List<Photo>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("u", it.url).put("c", it.credit)) }
        prefs.edit().putString("a.$key", JSONObject().put("at", System.currentTimeMillis()).put("p", arr).toString()).apply()
    }

    /** Removes saved answers that are too old. */
    fun tidy() {
        val now = System.currentTimeMillis()
        val e = prefs.edit()
        for ((k, v) in prefs.all) {
            val at = try { JSONObject(v as String).optLong("at") } catch (x: Exception) { 0L }
            if (now - at > MONTH) e.remove(k)
        }
        e.apply()
    }

    private companion object {
        const val MAX = 16
        const val MOOD = "__mood"
        /** Category, and how many pictures to fetch from it. */
        val MOOD_SETS = listOf(
            "Featured_pictures_of_concerts" to 20,
            "Featured_pictures_of_musical_instruments" to 10,
            "Featured_pictures_of_landscapes" to 24,
            "Featured_pictures_of_astronomy" to 8,
        )
        const val WEEK = 7L * 24 * 3600 * 1000
        const val MONTH = 30L * 24 * 3600 * 1000
        /** 1920 is one of Wikimedia's standard thumbnail widths. */
        const val INFO = "&prop=imageinfo&iiprop=url%7Csize%7Cmime%7Cextmetadata&iiurlwidth=1920&iiextmetadatafilter=Artist%7CLicenseShortName"
        val JUNK = listOf("logo", "cover", "vinyl", "poster", "flier", "flyer", "ticket", "sleeve", "label", "album", "single", "setlist", "autograph", "signature", "track sheet")
    }
}
