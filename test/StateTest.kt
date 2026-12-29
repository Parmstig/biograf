import org.json.JSONObject
import se.tony.zidootv.Fresh
import se.tony.zidootv.State

/** Körs med ./testa.sh på datorn, i byggcontainern. Rör aldrig spelaren. */
private var bad = 0
private fun check(name: String, ok: Boolean) { println((if (ok) "ok    " else "FEL   ") + name); if (!ok) bad++ }
private fun file(id: Int, watched: Boolean?, pos: Long = 0, dur: Long = 7_200_000) =
    """{"id":$id,"type":0,"aggregationId":${id + 1000},"name":"f$id"${if (watched == null) "" else ",\"watched\":$watched"},"position":$pos,"duration":$dur}"""
private fun node(watched: Boolean?, vararg files: String) =
    JSONObject("""{"id":1,"type":1${if (watched == null) "" else ",\"watched\":$watched"},"aggregations":[${files.joinToString(",")}]}""")

fun main() {
    check("titeln saknar status men filen är sedd", State.watched(node(null, file(1, true))))
    check("två filer, bara en sedd: inte sedd", !State.watched(node(null, file(1, true), file(2, false))))
    check("två filer, båda sedda", State.watched(node(null, file(1, true), file(2, true))))
    check("inga filer och ingen status: inte sedd", !State.watched(node(null)))
    check("titelns egen status räcker", State.watched(node(true)))
    check("fil-ID, inte titelns", State.fileIds(node(null, file(18, null), file(19, null))) == listOf(18, 19))

    check("mitt i filmen går att återuppta", State.resumable(3_000_000, 7_200_000))
    check("färdig film (position = längd) gör det inte", !State.resumable(7_200_000, 7_200_000))
    check("95 % in räknas som färdig", !State.resumable(7_512_255, 7_862_000))
    check("negativ position gör det inte", !State.resumable(-1, 7_200_000))
    check("okänd längd går att återuppta", State.resumable(60_000, 0))
    check("position hämtas från filen om titeln saknar den", State.position(node(null, file(1, false, 5000))) == 5000L)

    val coll = JSONObject("""{"name":"x","list":[{"aggregation":{"id":5,"type":1,"watched":true}},{"aggregation":{"id":6,"type":1}},{"aggregation":{"id":7,"type":0}}]}""")
    check("samlingens filmer", State.members(coll).map { it.optInt("id") } == listOf(5, 6))
    check("samling med en osedd film är inte sedd", !State.allWatched(listOf(true, false)))
    check("tom samling är inte sedd", !State.allWatched(emptyList()))
    check("alla sedda", State.allWatched(listOf(true, true)))

    check("markering efter läsningen vinner", State.newer(markAt = 200, readAt = 100))
    check("markering före läsningen gäller inte längre", !State.newer(markAt = 100, readAt = 200))

    val today = java.time.LocalDate.of(2026, 12, 29)
    check("premiär i november är ny", Fresh.isNew("2026-11-25T00:00:00Z", 2026, today))
    check("exakt sex månader är med", Fresh.isNew("2026-06-29", 2026, today))
    check("en dag för gammal", !Fresh.isNew("2026-06-28", 2026, today))
    check("nypremiär av gammal film är gammal", !Fresh.isNew("2026-11-25", 1994, today))
    check("kommande film är inte med", !Fresh.isNew("2027-01-10", 2027, today))
    check("okänt datum är inte med", !Fresh.isNew("", 2026, today))
    check("årsskifte: premiär i december syns i januari", Fresh.isNew("2026-12-20", 2026, java.time.LocalDate.of(2027, 1, 5)))
    val big = (1..50).toSet()
    check("ovanlig genre väger tyngst", Fresh.similar(listOf(big, setOf(7, 9), big), setOf(9), { 0.0 }, 3).first() == 7)
    check("titeln själv är inte med", 9 !in Fresh.similar(listOf(big, setOf(7, 9)), setOf(9), { 0.0 }, 50))
    check("en delad genre av två räcker inte", Fresh.similar(listOf(setOf(1, 2), setOf(2)), emptySet(), { 0.0 }, 9) == listOf(2))
    check("betyg avgör vid lika", Fresh.similar(listOf(setOf(1, 2)), emptySet(), { it.toDouble() }, 9) == listOf(2, 1))

    fun d(s: String) = java.time.LocalDate.parse(s)
    check("datum ur faktarutan", Fresh.firstDate("| released = {{Film date|2027|4|28|Japan|2027|4|29|United States}}") == d("2027-04-28"))
    check("tidigaste datumet gäller", Fresh.firstDate("{{Film date|df=yes|2026|12|18|US<ref>{{cite|date=2020|1|1}}</ref>|2026|12|14|[[Los Angeles]]}}") == d("2026-12-14"))
    check("bara månad duger inte", Fresh.firstDate("{{Film date|2027|5}}") == null)
    check("serie med startdatum", Fresh.firstDate("| first_aired = {{Start date|2026|11|11}}") == d("2026-11-11"))
    check("ingen faktaruta", Fresh.firstDate("text") == null)
    check("i morgon är kommande, i dag är premiär", Fresh.isUpcoming("2026-12-30", today) && !Fresh.isUpcoming("2026-12-29", today))
    val seen = setOf(1, 2, 4); fun next(n: Int, going: Int = 0) = Fresh.nextEpisode((1..n).toList(), { it in seen }, { it == going })
    check("nästa efter det senast sedda", next(6) == 5)
    check("överhoppat avsnitt när resten är sedda", next(4) == 3)
    check("påbörjat avsnitt går först", next(6, 3) == 3)
    check("helt osedd serie börjar från början", Fresh.nextEpisode(listOf(7, 8), { false }, { false }) == 7)
    check("allt sett ger inget", Fresh.nextEpisode(listOf(1, 2), { true }, { false }) == null)
    val days = HashSet<Int>(); repeat(5) { days.add(Fresh.pick(listOf(1, 2, 3, 4, 5), days, it.toLong())!!) }
    check("fem dagar ger fem olika filmer", days.size == 5)
    check("börjar om när alla visats", Fresh.pick(listOf(1, 2), setOf(1, 2), 1) != null)
    check("inga osedda filmer", Fresh.pick(emptyList(), emptySet(), 1) == null)

    println(if (bad == 0) "Alla tester gick igenom" else "$bad fel"); if (bad > 0) kotlin.system.exitProcess(1)
}
