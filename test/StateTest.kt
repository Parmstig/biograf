import org.json.JSONObject
import se.tony.zidootv.Fresh
import se.tony.zidootv.State

/** Run with ./test.sh on the computer, in the build container. Never touches the player. */
private var bad = 0
private fun check(name: String, ok: Boolean) { println((if (ok) "ok    " else "FAIL  ") + name); if (!ok) bad++ }
private fun file(id: Int, watched: Boolean?, pos: Long = 0, dur: Long = 7_200_000) =
    """{"id":$id,"type":0,"aggregationId":${id + 1000},"name":"f$id"${if (watched == null) "" else ",\"watched\":$watched"},"position":$pos,"duration":$dur}"""
private fun node(watched: Boolean?, vararg files: String) =
    JSONObject("""{"id":1,"type":1${if (watched == null) "" else ",\"watched\":$watched"},"aggregations":[${files.joinToString(",")}]}""")

fun main() {
    check("title has no status but the file is watched", State.watched(node(null, file(1, true))))
    check("two files, only one watched: not watched", !State.watched(node(null, file(1, true), file(2, false))))
    check("two files, both watched", State.watched(node(null, file(1, true), file(2, true))))
    check("no files and no status: not watched", !State.watched(node(null)))
    check("the title's own status is enough", State.watched(node(true)))
    check("file IDs, not the title's", State.fileIds(node(null, file(18, null), file(19, null))) == listOf(18, 19))

    check("halfway through can be resumed", State.resumable(3_000_000, 7_200_000))
    check("a finished movie (position = length) cannot", !State.resumable(7_200_000, 7_200_000))
    check("95 % in counts as finished", !State.resumable(7_512_255, 7_862_000))
    check("a negative position cannot", !State.resumable(-1, 7_200_000))
    check("unknown length can be resumed", State.resumable(60_000, 0))
    check("position comes from the file if the title has none", State.position(node(null, file(1, false, 5000))) == 5000L)

    val coll = JSONObject("""{"name":"x","list":[{"aggregation":{"id":5,"type":1,"watched":true}},{"aggregation":{"id":6,"type":1}},{"aggregation":{"id":7,"type":0}}]}""")
    check("the movies of a collection", State.members(coll).map { it.optInt("id") } == listOf(5, 6))
    check("a collection with one unwatched movie is not watched", !State.allWatched(listOf(true, false)))
    check("an empty collection is not watched", !State.allWatched(emptyList()))
    check("all watched", State.allWatched(listOf(true, true)))

    check("a mark made after the read wins", State.newer(markAt = 200, readAt = 100))
    check("a mark made before the read no longer holds", !State.newer(markAt = 100, readAt = 200))

    val today = java.time.LocalDate.of(2026, 12, 29)
    check("a November premiere is new", Fresh.isNew("2026-11-25T00:00:00Z", 2026, today))
    check("exactly six months is included", Fresh.isNew("2026-06-29", 2026, today))
    check("one day too old", !Fresh.isNew("2026-06-28", 2026, today))
    check("a re-release of an old film is old", !Fresh.isNew("2026-11-25", 1994, today))
    check("an upcoming film is not included", !Fresh.isNew("2027-01-10", 2027, today))
    check("an unknown date is not included", !Fresh.isNew("", 2026, today))
    check("new year: a December premiere shows in January", Fresh.isNew("2026-12-20", 2026, java.time.LocalDate.of(2027, 1, 5)))
    val big = (1..50).toSet()
    check("an unusual genre weighs the most", Fresh.similar(listOf(big, setOf(7, 9), big), setOf(9), { 0.0 }, 3).first() == 7)
    check("the title itself is not included", 9 !in Fresh.similar(listOf(big, setOf(7, 9)), setOf(9), { 0.0 }, 50))
    check("sharing one genre of two is not enough", Fresh.similar(listOf(setOf(1, 2), setOf(2)), emptySet(), { 0.0 }, 9) == listOf(2))
    check("the rating settles a tie", Fresh.similar(listOf(setOf(1, 2)), emptySet(), { it.toDouble() }, 9) == listOf(2, 1))

    fun d(s: String) = java.time.LocalDate.parse(s)
    check("date from the infobox", Fresh.firstDate("| released = {{Film date|2027|4|28|Japan|2027|4|29|United States}}") == d("2027-04-28"))
    check("the earliest date applies", Fresh.firstDate("{{Film date|df=yes|2026|12|18|US<ref>{{cite|date=2020|1|1}}</ref>|2026|12|14|[[Los Angeles]]}}") == d("2026-12-14"))
    check("a month alone is not enough", Fresh.firstDate("{{Film date|2027|5}}") == null)
    check("series with a start date", Fresh.firstDate("| first_aired = {{Start date|2026|11|11}}") == d("2026-11-11"))
    check("no infobox", Fresh.firstDate("text") == null)
    check("tomorrow is upcoming, today is the premiere", Fresh.isUpcoming("2026-12-30", today) && !Fresh.isUpcoming("2026-12-29", today))
    val seen = setOf(1, 2, 4); fun next(n: Int, going: Int = 0) = Fresh.nextEpisode((1..n).toList(), { it in seen }, { it == going })
    check("the next one after the last watched", next(6) == 5)
    check("a skipped episode when the rest are watched", next(4) == 3)
    check("a started episode goes first", next(6, 3) == 3)
    check("an unwatched series starts at the beginning", Fresh.nextEpisode(listOf(7, 8), { false }, { false }) == 7)
    check("everything watched gives nothing", Fresh.nextEpisode(listOf(1, 2), { true }, { false }) == null)
    val days = HashSet<Int>(); repeat(5) { days.add(Fresh.pick(listOf(1, 2, 3, 4, 5), days, it.toLong())!!) }
    check("five days give five different movies", days.size == 5)
    check("starts over once all have been shown", Fresh.pick(listOf(1, 2), setOf(1, 2), 1) != null)
    check("no unwatched movies", Fresh.pick(emptyList(), emptySet(), 1) == null)

    println(if (bad == 0) "All tests passed" else "$bad failed"); if (bad > 0) kotlin.system.exitProcess(1)
}
