package cz.marek.audioforge

import kotlin.math.ln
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

    data class Sec(val id: String, val on: Boolean)
    class Shelf(val id: String, val title: String, val tiles: List<Tile>)

    // id, název, výchozí zapnuto
    val SECTIONS = listOf(
        Triple("daily", "Daily Mix", true), Triple("best", "Best of", true), Triple("recent", "Naposledy hrané", true), Triple("added", "Nově přidaná alba", true),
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

    private const val WORDS = "remaster\\w*|version|verze|edit|mix|remix|live|mono|stereo|feat|ft|bonus|single|album|explicit|original|extended|radio|club|demo|acoustic"
    private val TAIL = Regex("\\s*(?:[(\\[][^()\\[\\]]*\\b(?:$WORDS)\\b[^()\\[\\]]*[)\\]]|\\s-\\s[^-]*\\b(?:$WORDS)\\b[^-]*|\\s(?:feat|ft)\\.?\\s.*)$")

    /** Název bez „(Remastered 2011)“, „- Radio Edit“ a podobně: jiné vydání je pořád stejná skladba. */
    fun core(title: String): String {
        var t = fold(title)
        while (true) {
            val k = TAIL.replace(t, "").trim()
            if (k.isEmpty() || k == t) return t
            t = k
        }
    }

    /** Klíč skladby společný pro všechny kopie i zařízení; stejný dělá home.song na počítači. */
    fun song(t: Track) = lead(t) + "|" + core(t.title)

    /**
     * Proud: hudba podle posluchače, která nekončí. Vychází z oblíbených interpretů a stylů, přeskakované ubere a každou třetí skladbu vybere
     * z těch, které ještě nehrály. Co hrálo za posledních čtrnáct dní ([heard]: klíč skladby → čas v s, ze všech zařízení), se nevrátí, dokud se
     * nevystřídá půlka jeho stylu. [last] = konec fronty, [skips] = přeskočení podle interpreta.
     */
    fun stream(all: List<Track>, last: List<Track>, skips: Map<String, Double>, n: Int, rng: Random, now: Long,
               /** Držet styl konce fronty pořád (pokračování po konci playlistu). */ keep: Boolean = false, heard: Map<String, Long> = emptyMap()): List<Track> {
        class Song(val t: Track, val lead: String, val key: String, val st: String, val album: String, val year: Int?) { var w = 0.0 }
        val st = styles(songs(all))
        val pool = songs(all).map { Song(it, lead(it), song(it), st[it.id].orEmpty(), fold(it.album), it.year.toIntOrNull()) }
        val who = HashMap<String, Int>()
        val liked = HashMap<String, Int>()
        val time = HashMap<String, Long>()
        heard.forEach { (k, v) -> time[k] = v * 1000 }
        for (x in pool) {
            val m = min(x.t.plays, 30) + if (x.t.fav) 10 else 0        // srdíčko platí jako deset poslechů interpreta i stylu
            if (m > 0) { who.merge(x.lead, m, Int::plus); liked.merge(x.st, m, Int::plus) }
            if (x.t.last > 0) time.merge(x.key, x.t.last, ::maxOf)
        }
        val groups = pool.groupBy { it.st }
        val acts = groups.mapValues { (_, l) -> l.distinctBy { it.lead }.size }
        val rested = HashSet<String>()          // odpočívají: naposledy hrané skladby, nejvýš půlka každého stylu
        for (l in groups.values) l.map { it.key }.distinct().let { g ->
            rested += g.filter { (time[it] ?: 0) > now - 14 * DAY }.sortedByDescending { time[it] }.take(g.size / 2)
        }
        val today = HashMap<String, Int>()
        time.forEach { (k, v) -> if (v > now - DAY) today.merge(k.substringBefore('|'), 1, Int::plus) }
        fun weight(x: Song): Double {
            val w = 1 + min(16.0, 2.4 * (who[x.lead] ?: 0).toDouble().pow(.5)) + (if (x.st.isEmpty()) 0.0 else .5 * (liked[x.st] ?: 0).toDouble().pow(.5)) + .3 * min(x.t.plays, 20) + if (x.t.fav) 4.0 else 0.0
            val age = now - (time[x.key] ?: 0)
            val rest = when { x.key in rested -> 1e-4; age < DAY / 6 -> .01; age < DAY -> .1; age < 7 * DAY -> .5; age < 30 * DAY -> .7; else -> 1.0 }
            return w * rest * .75.pow(min(today[x.lead] ?: 0, 8)) * .5.pow((skips[x.lead] ?: 0.0).coerceAtMost(6.0))
        }
        val used = last.mapTo(HashSet()) { it.id }
        val had = last.mapTo(HashSet()) { song(it) }
        val base = pool.filter { it.t.id !in used && it.key !in had }.onEach { it.w = weight(it) }
        val out = ArrayList(last.takeLast(20))
        val skip = out.size
        repeat(n) { i ->
            val disc = out.takeLast(8).mapTo(HashSet()) { fold(it.album) }.apply { remove("") }
            // styl se drží několik skladeb za sebou a pak se plynule vymění
            val tail = out.lastOrNull()
            // skladba mimo výběr (jiná kopie, bez značek) má styl aspoň podle žánru
            val cur = (if (keep && skip > 0) out[skip - 1] else tail)?.let { x -> st[x.id].orEmpty().ifEmpty { style(x.genre) } }.orEmpty()
            val near = out.takeLast(4).mapTo(HashSet()) { lead(it) }
            val far = out.takeLast(((acts[cur] ?: 0) / 3).coerceIn(4, 8)).mapTo(HashSet()) { lead(it) }      // kde je interpretů dost, vrací se až po osmi
            val run = if (keep || cur.isEmpty()) 0 else out.takeLastWhile { st[it.id] == cur }.size
            val y = tail?.year?.toIntOrNull()
            fun fit(x: Song): Double {
                val same = cur.isEmpty() || x.st == cur
                val a = if (cur.isEmpty()) 1.0 else if (run >= 6) (if (same) .02 else 1.0) else if (same) 1.0 else if (keep) .0005 else .02
                return a * if (y != null && x.year != null && kotlin.math.abs(y - x.year) > 10) .5 else 1.0
            }
            fun draw(f: (Song) -> Boolean): Song? {
                var best: Song? = null
                var top = 0.0
                for (x in base) if (x.t.id !in used && x.key !in had && f(x)) {
                    val v = ln(1 - rng.nextDouble()) / (x.w * fit(x))       // logaritmus se nezaokrouhlí na nulu ani u malých vah
                    if (best == null || v > top) { top = v; best = x }
                }
                return best
            }
            fun other(x: Song) = x.lead !in far && x.album !in disc
            val x = (if ((skip + i) % 3 == 2) draw { it.t.plays == 0 && it.key !in time && (cur.isEmpty() || it.st == cur) && other(it) } else null)
                ?: draw { other(it) } ?: draw { it.lead !in near && it.album !in disc } ?: draw { it.lead != out.lastOrNull()?.let(::lead) } ?: draw { true } ?: return@repeat
            out += x.t
            used += x.t.id
            had += x.key
        }
        return out.drop(skip)
    }

    /** Náhodně, ale častěji to, co posluchač hraje. Od interpreta i z alba jen pár skladeb a ne za sebou. */
    fun pick(pool: List<Track>, n: Int, rng: Random, now: Long = 0, loose: Boolean = false): List<Track> {
        val order = pool.map { t ->
            val w = (1 + min(t.plays, 20) * .5 + if (t.fav) 6.0 else 0.0) * if (now - t.last < DAY) .3 else 1.0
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
        val themes = themes(pool).map { it to rng.nextDouble().pow(1 / it.tracks.sumOf { t -> 1.0 + 2 * min(t.plays, 20) + if (t.fav) 20 else 0 }.pow(.5)) }
            .sortedByDescending { it.second }.map { it.first }
        val used = HashMap<String, Int>()
        val per = HashMap<String, Int>()
        val out = ArrayList<Pair<String, Mix>>()
        fun take(l: List<Track>, style: String, name: String, n: Int = MIX_LEN, loose: Boolean = false) {
            val m = pick(l, n, rng, now, loose)
            m.forEach { used.merge(it.id, 1, Int::plus) }
            per.merge(style, 1, Int::plus)
            out += style to Mix(name, m.map { it.id })
        }
        // nejdřív každý styl jednou, pak víckrát stejný styl s jinými skladbami, nakonec i menší výběry
        for ((cap, least) in listOf(1 to MIN_MIX, 2 to MIN_MIX, MIXES to MIN_MIX, MIXES to MIN_SMALL)) for (x in themes) {
            if (out.size == MIXES) break
            if ((per[x.style] ?: 0) >= cap) continue
            val free = x.tracks.filter { it.id !in used }
            if (variety(free) >= least) take(free, x.style, x.name)
        }
        // pořád málo: stejný styl znovu, přednost mají skladby, které dnes ještě v žádném mixu nejsou
        val big = themes.filter { variety(it.tracks) >= MIN_MIX }
        if (big.isNotEmpty()) for (i in 0 until MIXES - out.size) {
            val x = big[i % big.size]
            val l = x.tracks.shuffled(rng).sortedBy { used[it.id] ?: 0 }
            take(l.take(maxOf(60, l.size / 2)), x.style, x.name, 30, true)
        }
        // hudba bez žánrů a roků nebo úplně malá knihovna: raději něco než nic
        while (themes.isEmpty() && out.size < MIXES) {
            val free = pool.filter { it.id !in used }
            if (variety(free) < MIN_MIX && free.size < 8) break
            take(free, "", "", loose = variety(free) < MIN_MIX)
        }
        val order = out.map { it.first }.distinct()         // mixy stejného stylu vedle sebe
        return out.sortedBy { order.indexOf(it.first) }.map { it.second }
    }

    /** Fronta skončila Daily Mixem: pořadí dalšího, ze kterého ještě nic nehrálo. Null: fronta není Daily Mix. */
    fun nextMix(last: List<String>, mixes: List<List<String>>): Int? {
        val end = last.takeLast(10)
        val had = last.toSet()
        for ((i, m) in mixes.withIndex()) {
            val s = m.toSet()
            if (s.isEmpty() || s.count { it in had } < .6 * s.size || end.count { it in s } < .9 * end.size) continue
            return (1 until mixes.size).map { (i + it) % mixes.size }.firstOrNull { j -> mixes[j].toSet().let { x -> x.isNotEmpty() && x.count { it !in had } >= .5 * x.size } }
        }
        return null
    }

    /** Téma mixu; [style] je skupina, do které patří i užší žánr. */
    class Theme(val style: String, val name: String, val tracks: List<Track>)

    private const val MIN_SMALL = 15
    private const val OLD = 1980            // starší pop a rock jsou Oldies

    /** Styl, jeho období, užší žánr (Eurodance v Taneční) a Oldies. Různé styly se v jednom tématu nesejdou, jen Oldies berou starý pop i rock. */
    fun themes(all: List<Track>): List<Theme> {
        val st = styles(all)
        val out = ArrayList<Theme>()
        val old = all.filter { t -> (t.year.toIntOrNull() ?: 0) in 1901 until OLD && st[t.id] in setOf("Pop", "Rock", "") }
        val oldies = variety(old) >= MIN_SMALL
        if (oldies) out += Theme("Oldies", "Oldies", old)
        val gone = if (oldies) old.mapTo(HashSet()) { it.id } else emptySet<String>()
        for ((style, l) in all.filter { it.id !in gone }.groupBy { st[it.id].orEmpty() }.toSortedMap()) {
            fun name(d: Int?) = listOfNotNull(style.ifEmpty { null }, d?.let { decadeName(it) }).joinToString(" · ")
            val dec = decades(l).filter { variety(it.value) >= MIN_MIX }.toSortedMap()
            dec.forEach { (d, x) -> out += Theme(style, name(d), x) }
            if (style.isEmpty()) continue
            val inDec = dec.values.flatten().mapTo(HashSet()) { it.id }
            val rest = l.filter { it.id !in inDec }
            if (variety(rest) >= MIN_SMALL) out += Theme(style, style, rest)
            // „Rock“ ve stylu Rock není nic navíc
            for ((k, v) in genres(l).toSortedMap()) if (k != fold(style) && style(v.first) == style && v.second.size < .9 * l.size && variety(v.second) >= MIN_MIX)
                out += Theme(style, v.first, v.second)
        }
        return out
    }

    // příbuzné žánry patří k sobě; rozhoduje první shoda, proto je Metal před Rockem a Taneční před Popem
    private val STYLES = listOf(
        "Pro děti" to listOf("child", "kids", "detsk", "pohad"),
        "Vánoce" to listOf("christmas", "xmas", "vanoc", "koled"),
        "Film a klasika" to listOf("classic", "klasi", "soundtrack", "score", "film", "opera", "baro", "symphon", "ost"),
        "Metal" to listOf("metal", "hardcore punk", "djent", "grindcore"),
        "Klidná" to listOf("ambient", "chill", "lounge", "downtempo", "new age", "relax", "easy listening", "trip-hop", "trip hop", "meditat"),
        "Hip-hop a R&B" to listOf("hip-hop", "hip hop", "hiphop", "rap", "r&b", "rnb", "trap", "soul", "funk", "urban"),
        "Taneční" to listOf("dance", "euro", "house", "techno", "trance", "edm", "electro", "disco", "drum", "dnb", "hardstyle", "rave", "dubstep", "club", "bass", "breakbeat", "jungle", "hardcore", "tanec"),
        "Reggae a latino" to listOf("reggae", "ska", "latin", "salsa", "dub", "bachata"),
        "Jazz a blues" to listOf("jazz", "blues", "swing", "bossa"),
        "Folk a country" to listOf("folk", "country", "tramp", "bluegrass", "acoustic", "celtic", "singer", "pisnickar"),
        "Dechovka a lidové" to listOf("dechov", "lidov", "polka", "cimbal"),
        "Rock" to listOf("rock", "punk", "grunge", "indie", "alternativ", "new wave", "bigbit", "emo"),
        "Pop" to listOf("pop", "schlager", "k-pop", "top 40", "chanson", "oldies"),
    )

    fun style(genre: String): String {
        for (g in genre.split('/', ';', ',', '|', '\\')) {
            val k = fold(g.trim())
            if (k in NOGENRE || k.all { it.isDigit() }) continue
            // jeden žánr = krátká slova jen celá („rap“ není v „therapy“), delší i jako část
            val words = k.split(' ', '-', '_').toSet()
            return STYLES.firstOrNull { (_, l) -> l.any { if (it.length <= 3) it in words || it == "pop" && k.endsWith(it) else it in k } }?.first ?: g.trim()
        }
        return ""
    }

    /** Styl každé skladby; chybí-li žánr, převezme se ten, který má interpret nejčastěji. */
    fun styles(l: List<Track>): Map<String, String> {
        val memo = HashMap<String, String>()
        val own = l.associate { it.id to memo.getOrPut(it.genre) { style(it.genre) } }
        val who = HashMap<String, HashMap<String, Int>>()
        for (t in l) own.getValue(t.id).let { if (it.isNotEmpty()) who.getOrPut(lead(t)) { HashMap() }.merge(it, 1, Int::plus) }
        val main = who.mapValues { (_, m) -> m.maxBy { it.value }.key }
        return l.associate { t -> t.id to own.getValue(t.id).ifEmpty { main[lead(t)].orEmpty() } }
    }

    fun mix(key: String, title: String, l: List<Track>, prefix: String = "") =
        Tile("mix", key, title, listOf(prefix, names(l)).filter { it.isNotEmpty() }.joinToString(" · "), l, mosaic(l))

    fun randomAlbum(als: List<Tile>, avoid: String?): Tile? {
        val l = als.filter { it.key != avoid }
        return l.filter { it.tracks.size >= 4 }.ifEmpty { l }.randomOrNull()
    }

    /** Uložený playlist, nebo namátkou složený z jednoho stylu a období. */
    fun randomPlaylist(all: List<Track>, saved: List<Tile>, avoid: String?, rng: Random = Random.Default): Tile? {
        val pool = songs(all)
        val lists = saved.filter { it.key != avoid && it.tracks.isNotEmpty() }
        fun ok(l: List<Pair<String, List<Track>>>) = l.filter { "random:" + it.first != avoid }
        val g = ok(themes(pool).map { it.name to it.tracks })
        // namátkou ze všeho, jen když se žádné téma složit nedá
        val any = if (g.isNotEmpty()) emptyList() else ok(if (pool.isEmpty()) emptyList() else listOf("Od všeho něco" to pool))
        val kinds = List(min(2, lists.size)) { null } + List(min(3, g.size)) { g } + listOf(any).filter { it.isNotEmpty() }
        if (kinds.isEmpty()) return null
        val k = kinds.random(rng) ?: return lists.random(rng)
        val (name, l) = k.random(rng)
        return mix("random:$name", name, pick(l, MIX_LEN, rng, loose = variety(l) < MIN_MIX))
    }

    fun shelves(all: List<Track>, saved: List<Tile>, daily: List<Mix>, offline: Set<String>, lay: List<Sec>, seed: Long, now: Long,
                /** Pro řady podle poslechu: tam rozhoduje, co hrálo, ne odkud. */ heard: List<Track> = all, best: List<Tile> = emptyList()): List<Shelf> {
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
                    val mixes = daily.mapIndexedNotNull { i, m ->
                        val l = m.ids.mapNotNull { by[it] }
                        if (l.isEmpty()) null else mix("daily$i", "Daily Mix ${i + 1}", l, m.name)
                    }
                    // Proud stojí před Daily Mixy
                    if (mixes.isEmpty()) mixes else listOf(Tile("flow", "flow", "Proud", "Hudba podle vás, která nekončí", emptyList())) + mixes
                }
                "recent" -> albums(told).filter { a -> a.tracks.any { it.last > 0 } }.sortedByDescending { a -> a.tracks.maxOf { it.last } }.take(20)
                "added" -> als.sortedWith(compareByDescending<Tile> { a -> a.tracks.maxOf { it.added } / DAY }
                    .thenByDescending { a -> a.tracks.maxOf { it.mtime } }).take(20)
                "random" -> als.filter { it.tracks.size >= 4 }.ifEmpty { als }.sortedBy { it.key }.shuffled(rng).take(20)
                "best" -> best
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
