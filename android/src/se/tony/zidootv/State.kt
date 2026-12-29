package se.tony.zidootv

import org.json.JSONObject

/**
 * Tolkar spelarens svar om sett-status och position. Rena funktioner, testade i test/StateTest.kt.
 * Spelarens lista utelämnar ibland statusen för sedda titlar. Filerna i titelns detaljer har rätt svar.
 */
object State {
    /** Spelaren räknar en fil som sedd från 5 minuter före slutet eller 93 %, det som kommer först. */
    private const val END_MS = 5 * 60_000L
    private const val END_PART = .93

    /** Filraderna under en film eller ett avsnitt. */
    fun files(node: JSONObject): List<JSONObject> =
        node.optJSONArray("aggregations").objects().filter { it.optInt("type", -1) == 0 }

    /** Filernas egna ID:n. Det är de som markAsWatched ska ha, inte titelns. */
    fun fileIds(node: JSONObject): List<Int> = files(node).map { it.optInt("id") }.filter { it > 0 }

    /** Sedd om titeln säger det, eller om varje fil är sedd. */
    fun watched(node: JSONObject): Boolean =
        node.optBoolean("watched") || allWatched(files(node).map { it.optBoolean("watched") })

    fun position(node: JSONObject): Long =
        node.optLong("position").takeIf { it > 0 } ?: files(node).maxOfOrNull { it.optLong("position") }?.takeIf { it > 0 } ?: 0L

    /** Påbörjad men inte i praktiken färdig. En färdig film kan ha position = längd utan att vara markerad som sedd. */
    fun resumable(pos: Long, duration: Long) =
        pos > 0 && (duration <= 0 || (pos < duration - END_MS && pos < duration * END_PART))

    /** Filmerna i svaret från v2/getCollection. */
    fun members(collection: JSONObject): List<JSONObject> =
        collection.optJSONArray("list").objects().mapNotNull { it.optJSONObject("aggregation") }.filter { it.optInt("type") == MOVIE }

    fun allWatched(list: List<Boolean>) = list.isNotEmpty() && list.all { it }

    /** Gäller en markering fortfarande, eller är läsningen från spelaren nyare? */
    fun newer(markAt: Long, readAt: Long) = markAt >= readAt
}
