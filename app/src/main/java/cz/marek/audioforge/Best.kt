package cz.marek.audioforge

/** Měsíční a roční přehledy poslechu. Čistá logika; stejná je v AudioForge pro počítač (history.py). */
object Best {
    /** Kolikrát a jak dlouho skladba hrála za jeden měsíc. */
    data class Song(val artist: String, val title: String, val album: String, val n: Int, val sec: Long)

    class Recap(val key: String, val title: String, val songs: List<Pair<Track, Int>>, val plays: Int, val sec: Long,
                val artists: List<Pair<String, Int>>, val style: String, val count: Int) {
        /** „12 h 5 min · 214 přehrání · 63 interpretů“ */
        val info get() = listOf(time(sec), "$plays přehrání", "$count ${if (count == 1) "interpret" else if (count in 2..4) "interpreti" else "interpretů"}").joinToString(" · ")
    }

    private val MONTHS = listOf("leden", "únor", "březen", "duben", "květen", "červen", "červenec", "srpen", "září", "říjen", "listopad", "prosinec")
    const val MIN = 5

    fun time(sec: Long) = if (sec >= 3600) "${sec / 3600} h ${sec % 3600 / 60} min" else "${sec / 60} min"

    fun key(artist: String, title: String) = Home.lead(Track("", artist = artist)) + "|" + fold(title)

    fun title(key: String, now: String): String {
        val m = key.substringAfter('-', "").toIntOrNull() ?: return "Best of $key"
        val s = "${MONTHS[(m - 1).coerceIn(0, 11)]} ${key.take(4)}"
        return if (key == now) s.replaceFirstChar { it.uppercase() } + " zatím" else "Best of $s"
    }

    /** Součet ze všech zařízení a měsíců; stejná skladba se pozná podle interpreta a názvu. */
    fun merge(l: List<Song>): List<Song> = l.groupBy { key(it.artist, it.title) }.values
        .map { g -> g.maxBy { it.n }.copy(n = g.sumOf { it.n }, sec = g.sumOf { it.sec }) }
        .sortedWith(compareByDescending<Song> { it.n }.thenByDescending { it.sec }.thenBy { fold(it.title) })

    /** Období od nejnovějšího: letošní rozjetý měsíc, pak hotové měsíce a roky. Rok stojí před svým prosincem. */
    fun periods(months: Collection<String>, now: String): List<String> {
        val m = months.filter { Regex("\\d{4}-\\d\\d").matches(it) && it <= now }.toSortedSet()
        val y = m.map { it.take(4) }.filter { it < now.take(4) }.toSet()
        return (m + y).sortedByDescending { if (it.length == 4) "$it-13" else it }
    }

    /** Přehledy, ke kterým je v knihovně dost skladeb. */
    fun recaps(data: Map<String, List<Song>>, all: List<Track>, now: String): List<Recap> {
        if (data.isEmpty()) return emptyList()
        val lib = HashMap<String, Track>()
        for (t in all) if (t.artist.isNotEmpty() && !t.bare) lib.merge(key(t.artist, t.title), t) { a, b -> if (b.plays > a.plays) b else a }
        val st = Home.styles(lib.values.toList())
        return periods(data.keys, now).mapNotNull { p ->
            val l = merge(data.filterKeys { it.startsWith(p) }.values.flatten())
            val songs = l.mapNotNull { s -> lib[key(s.artist, s.title)]?.let { it to s.n } }.distinctBy { it.first.id }.take(if (p.length == 4) 100 else 50)
            if (songs.size < MIN) return@mapNotNull null
            val who = l.groupBy { Home.lead(Track("", artist = it.artist)) }.values.map { g -> g.maxBy { it.n }.artist to g.sumOf { it.n } }.sortedByDescending { it.second }
            val style = songs.groupBy { st[it.first.id].orEmpty() }.filterKeys { it.isNotEmpty() }.maxByOrNull { g -> g.value.sumOf { it.second } }?.key.orEmpty()
            Recap(p, title(p, now), songs, l.sumOf { it.n }, l.sumOf { it.sec }, who.take(5), style, who.size)
        }
    }
}
