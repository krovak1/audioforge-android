package cz.marek.audioforge

import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

/** Položka na Domů i v knihovně: album, mix, playlist, interpret nebo skladba. */
class Tile(val kind: String, val key: String, val title: String, val sub: String, val tracks: List<Track>,
           val covers: List<Track> = tracks.take(1)) {
    val uid get() = "$kind|$key"
    val duration get() = tracks.sumOf { it.duration }
}

/** Výběr hudby pro kartu Domů. Stejná pravidla jako AudioForge pro počítač. Bez Androidu, testuje se na JVM. */
object Home {
    const val MIX_LEN = 50
    const val MIXES = 6
    private const val PER_ARTIST = 3
    private const val PER_ALBUM = 4
    const val MIN_MIX = 25
    private const val DAY = 86_400_000L
    private val NOGENRE = setOf("", "other", "unknown", "misc", "genre", "none", "ostatni", "jine", "neznamy", "undefined",
        "unclassifiable", "default", "<unknown>")

    class Sec(val id: String, val on: Boolean)
    class Shelf(val id: String, val title: String, val tiles: List<Tile>)

    // id, název, výchozí zapnuto
    val SECTIONS = listOf(
        Triple("daily", "Daily Mix", true), Triple("recent", "Naposledy hrané", true), Triple("added", "Nově přidaná alba", true),
        Triple("random", "Náhodný výběr alb", true), Triple("saved", "Moje playlisty", true),
        Triple("offline", "Stažené do telefonu", true), Triple("top_genres", "Nejčastější žánry (4 řady)", false),
        Triple("top", "Nejhranější skladby", false), Triple("forgotten", "Dlouho nehrané", false), Triple("decades", "Desetiletí", false),
    )
    private val NAMES = SECTIONS.associate { it.first to it.second }

    fun name(id: String) = if (id.startsWith("genre:")) "Žánr: ${id.removePrefix("genre:")}" else NAMES[id] ?: id
    fun defaults() = SECTIONS.map { Sec(it.first, it.third) }

    /** Uložené pořadí doplněné o řady, které přibyly v nové verzi. */
    fun complete(l: List<Sec>): List<Sec> {
        val ok = l.filter { it.id in NAMES || it.id.startsWith("genre:") }
        val have = ok.map { it.id }.toSet()
        return ok + SECTIONS.filter { it.first !in have }.map { Sec(it.first, it.third) }
    }

    val SOURCES = listOf("prefer" to "Hlavně cloud", "cloud" to "Jen cloud", "all" to "Všechno stejně", "local" to "Jen telefon")

    /**
     * Z čeho Domů vybírá. „Hlavně cloud“: celý cloud a k němu z telefonu nejvýš čtvrtina toho, každý den jiná alba.
     * Dokud v cloudu nic není, bere se telefon. Jen skladby s vyplněným ID3.
     */
    fun source(lib: List<Track>, mode: String, day: String): List<Track> {
        val all = tagFilter(lib, 1)         // bez interpreta a názvu do výběrů nepatří
        val (cloud, phone) = all.partition { it.cloud }
        return when (mode) {
            "cloud" -> cloud
            "local" -> phone
            "all" -> all
            else -> {
                if (cloud.isEmpty()) return phone
                val out = ArrayList(cloud)
                val rng = Random(day.hashCode())
                for (g in phone.groupBy { it.coverKey }.toSortedMap().values.shuffled(rng))
                    if (out.size - cloud.size + g.size <= cloud.size / 4) out += g
                out
            }
        }
    }

    /** Filtr značek: 0 všechno, 1 s ID3, 2 bez ID3. Soubor, který se z cloudu teprve čte, je zatím jen ve „všechno“. */
    fun tagFilter(l: List<Track>, f: Int) = when (f) { 1 -> l.filter { it.tagged && !it.bare }; 2 -> l.filter { it.bare }; else -> l }

    private fun inOrder(l: List<Track>) = l.sortedWith(compareBy({ natural(it.dir) }, { if (it.cloud) natural(it.id) else "" }, { it.trackNo }, { natural(it.title) }))

    /** Složky knihovny. key = zdroj|cesta; prázdný = zdroje (telefon a cloudy). */
    fun folder(all: List<Track>, key: String, names: Map<String, String>): Pair<List<Tile>, List<Track>> {
        fun tile(k: String, n: String, l: List<Track>) = inOrder(l).let { Tile("folder", k, n, plural(l.size), it, mosaic(it)) }
        if (key.isEmpty()) return all.groupBy { it.src }.map { (s, l) -> tile("$s|", names[s] ?: s, l) }.sortedBy { fold(it.title) } to emptyList()
        val src = key.substringBefore('|')
        val dir = key.substringAfter('|')
        val here = ArrayList<Track>()
        val sub = HashMap<String, MutableList<Track>>()
        for (t in all) {
            if (t.src != src) continue
            val d = t.dir.trim('/')
            if (d == dir) here += t
            else if (dir.isEmpty() || d.startsWith("$dir/")) sub.getOrPut((if (dir.isEmpty()) d else d.substring(dir.length + 1)).substringBefore('/')) { ArrayList() } += t
        }
        return sub.map { (n, l) -> tile("$src|" + if (dir.isEmpty()) n else "$dir/$n", n, l) }.sortedBy { natural(it.title) } to inOrder(here)
    }

    /** Přeskočí složky, ve kterých je jen jedna další složka. */
    fun folderStart(all: List<Track>, key: String, names: Map<String, String>): Tile? {
        var x: Tile? = null
        var k = key
        while (true) {
            val (f, t) = folder(all, k, names)
            if (f.size != 1 || t.isNotEmpty()) return x
            x = f[0]
            k = f[0].key
        }
    }

    private val SPLIT = Regex("\\s*(?:,|;|/| & | feat\\.? | ft\\.? | featuring | vs\\.? | x )\\s*")

    /** Hlavní interpret: „A*Teens feat. Host“ je pořád A*Teens. */
    fun lead(t: Track): String = SPLIT.split(fold(t.artist), 2)[0].trim().ifEmpty { "?" + fold(t.album).ifEmpty { t.dir } }

    fun names(l: List<Track>, n: Int = 3) = l.map { it.artist }.filter { it.isNotEmpty() }.groupingBy { it }.eachCount()
        .entries.sortedByDescending { it.value }.take(n).joinToString(", ") { it.key }

    /** Čtyři různé obaly do jednoho čtverce. */
    fun mosaic(l: List<Track>): List<Track> {
        val four = l.distinctBy { fold(it.album).ifEmpty { it.id } }.take(4)
        return if (four.size == 4) four else four.take(1)
    }

    /** Hodinové sety a krátké zvuky do mixů nepatří. */
    fun songs(l: List<Track>) = l.filter { it.duration == 0L || it.duration in 60_000..900_000 }

    /** Alba v pořadí stop. Bez interpreta alba se drží pohromadě podle složky (výběry). */
    fun albums(l: List<Track>): List<Tile> = l.filter { it.album.isNotEmpty() }
        .groupBy { fold(it.album) + "|" + fold(it.albumArtist).ifEmpty { it.src + it.dir } }
        .map { (k, g) ->
            val ts = g.sortedWith(compareBy({ it.discNo }, { it.trackNo }, { it.id }))
            val who = ts[0].albumArtist.ifEmpty { if (ts.distinctBy { fold(it.artist) }.size == 1) ts[0].artist else "Různí interpreti" }
            Tile("album", k, ts[0].album, listOf(who, ts.maxOf { it.year }).filter { it.isNotEmpty() }.joinToString(" · "), ts)
        }

    fun artists(l: List<Track>): List<Tile> = l.filter { it.artist.isNotEmpty() || it.albumArtist.isNotEmpty() }
        .groupBy { fold(it.albumArtist.ifEmpty { it.artist }) }
        .map { (k, g) ->
            val ts = g.sortedWith(compareBy({ it.year }, { fold(it.album) }, { it.discNo }, { it.trackNo }))
            Tile("artist", k, ts[0].albumArtist.ifEmpty { ts[0].artist }, plural(ts.size), ts)
        }.sortedBy { it.key }

    /** Žánr → (název, skladby); „House/Dance“ patří do obou. */
    fun genres(l: List<Track>): Map<String, Pair<String, List<Track>>> {
        val g = sortedMapOf<String, MutableList<Track>>()
        val nm = HashMap<String, HashMap<String, Int>>()
        for (t in l) for (x in t.genre.split('/', ';', ',', '|', '\\').map { it.trim() }.toSet()) {
            val k = fold(x)
            if (k in NOGENRE || k.all { it.isDigit() }) continue
            g.getOrPut(k) { ArrayList() }.add(t)
            nm.getOrPut(k) { HashMap() }.merge(x, 1, Int::plus)
        }
        return g.mapValues { (k, v) -> nm.getValue(k).maxBy { it.value }.key to v }
    }

    private val YEAR = Regex("(19|20)\\d\\d")
    fun decades(l: List<Track>): Map<Int, List<Track>> =
        l.filter { YEAR.matches(it.year) }.groupBy { it.year.toInt() / 10 * 10 }.toSortedMap()

    fun decadeName(d: Int) = "$d–${d + 9}"

    /** Kolik skladeb jde vzít, aby ve výběru nepřevládl jeden interpret nebo album. */
    fun variety(l: List<Track>): Int {
        val per = HashMap<String, Int>()
        l.groupBy { fold(it.album).ifEmpty { it.id } }.values.forEach { al ->
            var left = PER_ALBUM
            al.groupingBy { lead(it) }.eachCount().forEach { (a, n) ->
                val k = minOf(n, left, PER_ARTIST)
                per.merge(a, k, Int::plus)
                left -= k
            }
        }
        return per.values.sumOf { min(it, PER_ARTIST) }
    }

    /**
     * Proud: hudba podle posluchače, která nekončí. Vychází z oblíbených interpretů a žánrů, nedávno hrané odloží,
     * přeskakované ubere a každou čtvrtou skladbu vybere z těch, které ještě nehrály. [last] = konec fronty, [skips] = přeskočení podle interpreta.
     */
    fun stream(all: List<Track>, last: List<Track>, skips: Map<String, Double>, n: Int, rng: Random, now: Long): List<Track> {
        val pool = songs(all)
        val who = HashMap<String, Int>()
        val style = HashMap<String, Int>()
        for (t in pool) if (t.plays > 0) { who.merge(lead(t), min(t.plays, 30), Int::plus); style.merge(fold(t.genre), min(t.plays, 30), Int::plus) }
        val used = last.mapTo(HashSet()) { it.id }
        val songs = last.mapTo(HashSet()) { lead(it) + "|" + fold(it.title) }
        val out = ArrayList(last.takeLast(6))
        val skip = out.size
        fun weight(t: Track): Double {
            val a = lead(t)
            val w = 1 + 1.6 * (who[a] ?: 0).toDouble().pow(.5) + (if (t.genre.isEmpty()) 0.0 else .5 * (style[fold(t.genre)] ?: 0).toDouble().pow(.5)) + .3 * min(t.plays, 20)
            val age = now - t.last
            val rest = when { t.last == 0L -> 1.0; age < DAY / 6 -> .01; age < DAY -> .15; age < 7 * DAY -> .5; else -> 1.2 }
            return w * rest * .5.pow((skips[a] ?: 0.0).coerceAtMost(6.0))
        }
        val base = pool.filter { it.id !in used }.map { it to weight(it) }
        repeat(n) { i ->
            val near = out.takeLast(4).mapTo(HashSet()) { lead(it) }
            val disc = out.takeLast(8).mapTo(HashSet()) { fold(it.album) }.apply { remove("") }
            fun ok(t: Track) = t.id !in used && (lead(t) + "|" + fold(t.title)) !in songs
            fun draw(f: (Track) -> Boolean): Track? {
                var best: Track? = null
                var top = -1.0
                for ((t, w) in base) if (ok(t) && f(t)) { val x = rng.nextDouble().pow(1 / w); if (x > top) { top = x; best = t } }
                return best
            }
            val fresh = (skip + i) % 4 == 3
            val t = (if (fresh) draw { it.plays == 0 && lead(it) !in near && fold(it.album) !in disc } else null)
                ?: draw { lead(it) !in near && fold(it.album) !in disc } ?: draw { lead(it) != out.lastOrNull()?.let(::lead) } ?: draw { true } ?: return@repeat
            out += t
            used += t.id
            songs += lead(t) + "|" + fold(t.title)
        }
        return out.drop(skip)
    }

    /** Náhodně, ale častěji to, co posluchač hraje. Od interpreta i z alba jen pár skladeb a ne za sebou. */
    fun pick(pool: List<Track>, n: Int, rng: Random, now: Long = 0, loose: Boolean = false): List<Track> {
        val order = pool.map { t ->
            val w = (1 + min(t.plays, 20) * .5) * if (now - t.last < DAY) .3 else 1.0
            t to rng.nextDouble().pow(1 / w)
        }.sortedByDescending { it.second }.map { it.first }
        val out = ArrayList<Track>()
        val seen = HashSet<String>()
        val a = HashMap<String, Int>()
        val b = HashMap<String, Int>()
        for (k in if (loose) listOf(1, 3, 1_000_000) else listOf(1)) for (t in order) {
            if (out.size >= n) break
            val who = lead(t)
            val al = fold(t.album)
            val song = who + "|" + fold(t.title)
            if (t.id in seen || song in seen || (a[who] ?: 0) >= PER_ARTIST * k || al.isNotEmpty() && (b[al] ?: 0) >= PER_ALBUM * k) continue
            out += t
            seen += t.id
            seen += song
            a.merge(who, 1, Int::plus)
            b.merge(al, 1, Int::plus)
        }
        out.shuffle(rng)
        for (i in 1 until out.size) if (lead(out[i]) == lead(out[i - 1])) {
            val j = (i + 1 until out.size).firstOrNull { lead(out[it]) != lead(out[i]) } ?: continue
            val x = out[i]; out[i] = out[j]; out[j] = x
        }
        return out
    }

    class Mix(val name: String, val ids: List<String>)

    fun makeDaily(all: List<Track>, day: String, now: Long): List<Mix> {
        val rng = Random(day.hashCode())
        val pool = songs(all)
        // oblíbené žánry mají větší šanci, ale každý den to vyjde jinak
        val themes = genres(pool).values.filter { variety(it.second) >= MIN_MIX }.map { g ->
            g to rng.nextDouble().pow(1 / g.second.sumOf { 1.0 + 2 * min(it.plays, 20) }.pow(.5))
        }.sortedByDescending { it.second }.map { it.first }
        val rest = decades(pool).filter { variety(it.value) >= MIN_MIX }.map { decadeName(it.key) to it.value }.shuffled(rng)
        val small = variety(pool) < MIN_MIX * 2
        val used = HashSet<String>()
        val out = ArrayList<Mix>()
        for ((name, l) in themes + rest + List(MIXES) { "" to pool }) {
            if (out.size == MIXES) break
            val free = l.filter { it.id !in used }
            if (variety(free) >= MIN_MIX || small && name.isEmpty() && free.size >= 8) {
                val m = pick(free, MIX_LEN, rng, now, small)
                used += m.map { it.id }
                out += Mix(name, m.map { it.id })
            }
        }
        return out
    }

    fun mix(key: String, title: String, l: List<Track>, prefix: String = "") =
        Tile("mix", key, title, listOf(prefix, names(l)).filter { it.isNotEmpty() }.joinToString(" · "), l, mosaic(l))

    fun randomAlbum(als: List<Tile>, avoid: String?): Tile? {
        val l = als.filter { it.key != avoid }
        return l.filter { it.tracks.size >= 4 }.ifEmpty { l }.randomOrNull()
    }

    /** Uložený playlist, nebo namátkou složený z jednoho žánru, desetiletí či ze všeho. */
    fun randomPlaylist(all: List<Track>, saved: List<Tile>, avoid: String?, rng: Random = Random.Default): Tile? {
        val pool = songs(all)
        val lists = saved.filter { it.key != avoid && it.tracks.isNotEmpty() }
        fun ok(l: List<Pair<String, List<Track>>>) = l.filter { "random:" + it.first != avoid }
        val g = ok(genres(pool).values.filter { variety(it.second) >= MIN_MIX })
        val d = ok(decades(pool).filter { variety(it.value) >= MIN_MIX }.map { decadeName(it.key) to it.value })
        val any = ok(if (pool.isEmpty()) emptyList() else listOf("Od všeho něco" to pool))
        val kinds = List(min(2, lists.size)) { null } + List(min(2, g.size)) { g } + listOf(d, any).filter { it.isNotEmpty() }
        if (kinds.isEmpty()) return null
        val k = kinds.random(rng) ?: return lists.random(rng)
        val (name, l) = k.random(rng)
        return mix("random:$name", name, pick(l, MIX_LEN, rng, loose = variety(l) < MIN_MIX))
    }

    fun shelves(all: List<Track>, saved: List<Tile>, daily: List<Mix>, offline: Set<String>, lay: List<Sec>, seed: Long, now: Long,
                /** Pro řady podle poslechu: tam rozhoduje, co hrálo, ne odkud. */ heard: List<Track> = all): List<Shelf> {
        val rng = Random(seed)
        val als by lazy { albums(all) }
        val told = tagFilter(heard, 1)
        val gs by lazy { genres(songs(all)) }
        val out = ArrayList<Shelf>()
        fun song(t: Track) = Tile("song", t.id, t.title, t.artist, listOf(t))
        for (s in lay.filter { it.on }) {
            val tiles: List<Tile> = when (s.id) {
                "daily" -> {
                    val by = all.associateBy { it.id }
                    daily.mapIndexedNotNull { i, m ->
                        val l = m.ids.mapNotNull { by[it] }
                        if (l.isEmpty()) null else mix("daily$i", "Daily Mix ${i + 1}", l, m.name)
                    }
                }
                "recent" -> albums(told).filter { a -> a.tracks.any { it.last > 0 } }.sortedByDescending { a -> a.tracks.maxOf { it.last } }.take(20)
                "added" -> als.sortedWith(compareByDescending<Tile> { a -> a.tracks.maxOf { it.added } / DAY }
                    .thenByDescending { a -> a.tracks.maxOf { it.mtime } }).take(20)
                "random" -> als.filter { it.tracks.size >= 4 }.ifEmpty { als }.sortedBy { it.key }.shuffled(rng).take(20)
                "saved" -> saved
                "offline" -> albums(heard.filter { it.id in offline }).ifEmpty { heard.filter { it.id in offline }.take(20).map(::song) }
                "top" -> told.filter { it.plays > 0 }.sortedByDescending { it.plays }.take(20).map(::song)
                "forgotten" -> told.filter { it.plays > 0 && now - it.last > 60 * DAY }.sortedByDescending { it.plays }.take(20).map(::song)
                "decades" -> decades(songs(all)).filter { variety(it.value) >= MIN_MIX }
                    .map { (d, l) -> mix("d$d", decadeName(d), pick(l, MIX_LEN, rng)) }
                else -> {
                    val want = if (s.id == "top_genres") gs.entries.sortedByDescending { it.value.second.size }.take(4).map { it.key }
                    else listOf(s.id.removePrefix("genre:"))
                    for (k in want) {
                        val (name, l) = gs[k] ?: continue
                        val m = mix("g:$k", "$name namátkou", pick(l, MIX_LEN, rng, loose = true))
                        out += Shelf("${s.id}#$k", name, listOf(m) + albums(l).sortedBy { it.key }.shuffled(rng).take(19))
                    }
                    emptyList()
                }
            }
            if (tiles.isNotEmpty()) out += Shelf(s.id, name(s.id), tiles)
        }
        return out
    }
}
