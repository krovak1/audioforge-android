package cz.marek.audioforge

/** Řádek textu; at = čas v ms, -1 bez časování. */
data class Line(val at: Long, val text: String)

class Lyrics(val lines: List<Line>, val instrumental: Boolean = false, val shift: Long = 0) {
    val synced get() = lines.isNotEmpty() && lines[0].at >= 0

    /** Index právě zpívaného řádku, -1 před začátkem. */
    fun at(pos: Long): Int = if (!synced) -1 else lines.indexOfLast { it.at <= pos + shift + 50 }
}

object Lrc {
    private val STAMP = Regex("^\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]")
    private val WORD = Regex("<\\d{1,3}:\\d{1,2}(?:[.:]\\d{1,3})?>")
    private val META = Regex("^\\[[a-zA-Z#]+:.*]$")
    private val OFFSET = Regex("^\\[offset:\\s*([+-]?\\d+)\\s*]", setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE))
    val NOISE = Regex("\\s*[(\\[][^)\\]]*(official|lyric|video|audio|remaster|live|edit|version|visuali)[^)\\]]*[)\\]]|\\s+-\\s+(\\d{4} )?remaster\\w*.*$",
        RegexOption.IGNORE_CASE)

    /** LRC i prostý text. Časované řádky mají přednost, jinak vrátí text bez časů. */
    fun parse(s: String): List<Line> {
        val text = s.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        val off = OFFSET.find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 0
        val timed = ArrayList<Line>()
        val plain = ArrayList<Line>()
        for (raw in text.split('\n')) {
            val ln = raw.trim()
            var rest = ln
            val ts = ArrayList<Long>()
            while (true) {
                val m = STAMP.find(rest) ?: break
                val f = m.groupValues[3].ifEmpty { "0" }
                ts += m.groupValues[1].toLong() * 60_000 + m.groupValues[2].toLong() * 1000 + f.padEnd(3, '0').toLong()
                rest = rest.substring(m.range.last + 1).trimStart()
            }
            rest = WORD.replace(rest, "").trim()
            if (ts.isNotEmpty()) ts.forEach { timed += Line(maxOf(0, it - off), rest) }
            else if (!META.matches(ln)) plain += Line(-1, rest)
        }
        if (timed.isNotEmpty()) return timed.sortedBy { it.at }
        return plain.dropWhile { it.text.isEmpty() }.dropLastWhile { it.text.isEmpty() }
    }

    /** Podobnost 0–1 bez diakritiky a interpunkce (Dice na dvojicích písmen). */
    fun like(a: String, b: String): Double {
        fun bi(s: String) = fold(s).filter { it.isLetterOrDigit() }.let { x -> if (x.length < 2) listOf(x) else x.windowed(2) }
        val x = bi(a)
        val y = bi(b).toMutableList()
        val n = x.size + y.size
        val hit = x.count { y.remove(it) }
        return 2.0 * hit / n
    }
}
