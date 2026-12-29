package se.tony.zidootv

import java.time.LocalDate

/** Pure rules for what is new and what resembles something. Tested in test/StateTest.kt. */
object Fresh {
    const val MONTHS = 6L

    /**
     * Is the title new? [first]: first known premiere ("2026-11-25..."). [year]: the earliest year mentioned at all.
     * A re-release of an old film has an earlier year and counts as old. Unknown dates and upcoming titles are not new.
     */
    fun isNew(first: String, year: Int, today: LocalDate): Boolean {
        val day = try { LocalDate.parse(first.take(10)) } catch (e: Exception) { return false }
        return !day.isAfter(today) && !day.isBefore(today.minusMonths(MONTHS)) && (year <= 0 || year >= day.year)
    }

    /**
     * Titles that share genres, the most similar first. [genres]: one list of titles per genre.
     * An unusual genre (Western) says more than a common one (Drama), so each hit weighs 1/the length of the list.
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

    /** The earliest full premiere date in a Wikipedia infobox: {{Film date|2027|4|28|...}}. null if there is only a year or month. */
    fun firstDate(infobox: String): LocalDate? = DATES.findAll(infobox.replace(REFS, "")).flatMap { m ->
        val n = m.groupValues[1].split('|').map { it.trim() }.filter { '=' !in it }
        (0..n.size - 3).asSequence().mapNotNull { i ->
            val y = n[i].takeIf { it.length == 4 }?.toIntOrNull()
            val month = n[i + 1].toIntOrNull()
            val day = n[i + 2].toIntOrNull()
            if (y == null || month == null || day == null) null else try { LocalDate.of(y, month, day) } catch (e: Exception) { null }
        }
    }.minOrNull()

    /** Does the film premiere after today? */
    fun isUpcoming(first: String, today: LocalDate) = try { LocalDate.parse(first.take(10)).isAfter(today) } catch (e: Exception) { false }

    /** Next episode: the started one, otherwise the first unwatched after the last watched, otherwise the first unwatched. */
    fun <T> nextEpisode(eps: List<T>, watched: (T) -> Boolean, going: (T) -> Boolean): T? =
        eps.firstOrNull(going) ?: eps.drop(eps.indexOfLast(watched) + 1).firstOrNull { !watched(it) } ?: eps.firstOrNull { !watched(it) }

    /** The movie of the day: none is repeated until all have been shown. */
    fun pick(pool: List<Int>, shown: Set<Int>, seed: Long): Int? {
        val left = pool.filter { it !in shown }.ifEmpty { pool }.sorted()
        return if (left.isEmpty()) null else left[java.util.Random(seed).nextInt(left.size)]
    }
}
