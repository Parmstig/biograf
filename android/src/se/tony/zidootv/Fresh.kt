package se.tony.zidootv

import java.time.LocalDate

/** Rena regler för vad som är nytt och vad som liknar något. Testade i test/StateTest.kt. */
object Fresh {
    const val MONTHS = 6L

    /**
     * Är titeln ny? [first]: första kända premiärdag ("2026-11-25..."). [year]: tidigaste år som nämns alls.
     * En nypremiär av en gammal film har ett äldre år och räknas som gammal. Okänt datum och kommande titlar är inte nya.
     */
    fun isNew(first: String, year: Int, today: LocalDate): Boolean {
        val day = try { LocalDate.parse(first.take(10)) } catch (e: Exception) { return false }
        return !day.isAfter(today) && !day.isBefore(today.minusMonths(MONTHS)) && (year <= 0 || year >= day.year)
    }

    /**
     * Titlar som delar genrer, de mest lika först. [genres]: en lista med titlar per genre.
     * En ovanlig genre (Western) säger mer än en vanlig (Drama), så varje träff väger 1/listans längd.
     */
    fun similar(genres: List<Set<Int>>, skip: Set<Int>, vote: (Int) -> Double, n: Int): List<Int> {
        val score = HashMap<Int, Double>()
        val hits = HashMap<Int, Int>()
        for (g in genres) for (id in g) if (id !in skip) {
            score[id] = (score[id] ?: 0.0) + 1.0 / g.size
            hits[id] = (hits[id] ?: 0) + 1
        }
        val need = minOf(2, genres.size)
        return score.keys.filter { (hits[it] ?: 0) >= need }
            .sortedWith(compareByDescending<Int> { score[it] }.thenByDescending { vote(it) }.thenBy { it }).take(n)
    }

    private val REFS = Regex("(?s)<ref[^>]*/>|<ref.*?</ref>")
    private val DATES = Regex("(?i)\\{\\{\\s*(?:film date|start date|film release date)[^}|]*\\|([^}]*)\\}\\}")

    /** Tidigaste hela premiärdatumet i en Wikipedia-faktaruta: {{Film date|2027|4|28|...}}. null om det bara finns år eller månad. */
    fun firstDate(infobox: String): LocalDate? = DATES.findAll(infobox.replace(REFS, "")).flatMap { m ->
        val n = m.groupValues[1].split('|').map { it.trim() }.filter { '=' !in it }
        (0..n.size - 3).asSequence().mapNotNull { i ->
            val y = n[i].takeIf { it.length == 4 }?.toIntOrNull()
            val month = n[i + 1].toIntOrNull()
            val day = n[i + 2].toIntOrNull()
            if (y == null || month == null || day == null) null else try { LocalDate.of(y, month, day) } catch (e: Exception) { null }
        }
    }.minOrNull()

    /** Kommer filmen efter i dag? */
    fun isUpcoming(first: String, today: LocalDate) = try { LocalDate.parse(first.take(10)).isAfter(today) } catch (e: Exception) { false }

    /** Nästa avsnitt: det påbörjade, annars det första osedda efter det senast sedda, annars det första osedda. */
    fun <T> nextEpisode(eps: List<T>, watched: (T) -> Boolean, going: (T) -> Boolean): T? =
        eps.firstOrNull(going) ?: eps.drop(eps.indexOfLast(watched) + 1).firstOrNull { !watched(it) } ?: eps.firstOrNull { !watched(it) }

    /** Dagens film: ingen upprepas förrän alla har visats. */
    fun pick(pool: List<Int>, shown: Set<Int>, seed: Long): Int? {
        val left = pool.filter { it !in shown }.ifEmpty { pool }.sorted()
        return if (left.isEmpty()) null else left[java.util.Random(seed).nextInt(left.size)]
    }
}
