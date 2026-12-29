package se.tony.zidootv

import org.json.JSONObject

/**
 * Interprets the player's answers about watched status and position. Pure functions, tested in test/StateTest.kt.
 * The player's list sometimes leaves out the status of watched titles. The files in the title's details have the right answer.
 */
object State {
    /** The player counts a file as watched from 5 minutes before the end or 93 %, whichever comes first. */
    private const val END_MS = 5 * 60_000L
    private const val END_PART = .93

    /** The file rows below a movie or an episode. */
    fun files(node: JSONObject): List<JSONObject> =
        node.optJSONArray("aggregations").objects().filter { it.optInt("type", -1) == 0 }

    /** The files' own IDs. Those are what markAsWatched needs, not the title's. */
    fun fileIds(node: JSONObject): List<Int> = files(node).map { it.optInt("id") }.filter { it > 0 }

    /** Watched if the title says so, or if every file is watched. */
    fun watched(node: JSONObject): Boolean =
        node.optBoolean("watched") || allWatched(files(node).map { it.optBoolean("watched") })

    fun position(node: JSONObject): Long =
        node.optLong("position").takeIf { it > 0 } ?: files(node).maxOfOrNull { it.optLong("position") }?.takeIf { it > 0 } ?: 0L

    /** Started but not practically finished. A finished movie can have position = length without being marked as watched. */
    fun resumable(pos: Long, duration: Long) =
        pos > 0 && (duration <= 0 || (pos < duration - END_MS && pos < duration * END_PART))

    /** The movies in the answer from v2/getCollection. */
    fun members(collection: JSONObject): List<JSONObject> =
        collection.optJSONArray("list").objects().mapNotNull { it.optJSONObject("aggregation") }.filter { it.optInt("type") == MOVIE }

    fun allWatched(list: List<Boolean>) = list.isNotEmpty() && list.all { it }

    /** Does a mark still hold, or is the read from the player newer? */
    fun newer(markAt: Long, readAt: Long) = markAt >= readAt
}
