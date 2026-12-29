package se.tony.zidootv

import org.json.JSONArray
import org.json.JSONObject

const val MOVIE = 1
const val COLLECTION = 2
const val SHOW = 3
const val SEASON = 4
const val EPISODE = 5
/** A collection made by the user. Shown as an ordinary collection. */
const val USER_COLLECTION = 6

/** optString returns the text "null" for JSON null. This one returns empty text. */
fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key, "")
fun JSONObject.obj(key: String): JSONObject = optJSONObject(key) ?: JSONObject()
fun JSONArray?.objects(): List<JSONObject> {
    if (this == null) return emptyList()
    return (0 until length()).mapNotNull { optJSONObject(it) }
}
