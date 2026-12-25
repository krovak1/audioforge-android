package cz.marek.audioforge

/** Skladba ve společném tvaru; ref je „pcloud:/cesta“, „onedrive:/cesta“, „dav:server/cesta“ nebo „radio:adresa“, file konec cesty k souboru. */
data class Ref(val artist: String, val title: String, val album: String, val sec: Long, val ref: String, val file: String = "") {
    val key get() = if (ref.startsWith("radio:")) ref else if (artist.isEmpty()) "|" + fold(title) else Best.key(artist, title)
}

/** Slučování playlistů mezi zařízeními. Čistá logika, stejná je v AudioForge pro počítač (share.py). */
object Shared {
    data class PL(val name: String, val ts: Long, val gone: Boolean, val songs: List<Ref>)
    /** Co je na tomhle zařízení vidět: cur = přečtený playlist, pk = co se do něj zapsalo. */
    data class Seen(val cur: List<String>, val pk: List<String>)
    class Step(val state: Map<String, PL>, val seen: Map<String, Seen>, val writes: Map<String, List<Ref>>, val gone: List<String>, val renames: Map<String, String>)

    /** Poslední čtyři části cesty; podle nich se pozná stejný soubor v počítači a v cloudu. */
    fun tail(path: String) = path.replace('\\', '/').split('/').filter { it.isNotEmpty() }.takeLast(4).joinToString("/")

    /**
     * Hledá soubor podle konce cesty: stejná složka s hudbou v počítači i v cloudu má jiný začátek, ale stejný konec.
     * [least]: kolik částí cesty se musí shodovat, když nesedí značky; [strict]: známé a různé značky se nespojí nikdy.
     */
    class Files<T>(private val least: Int = 1, private val strict: Boolean = false) {
        private class E<T>(val p: List<String>, val sec: Long, val key: String, val x: T)
        private val by = HashMap<String, MutableList<E<T>>>()

        fun add(file: String, sec: Long, key: String, x: T) {
            val p = fold(file).split('/')
            by.getOrPut(p.last()) { ArrayList(1) } += E(p, sec, key, x)
        }

        /** Všechny záznamy téhož souboru od nejpodobnějšího. */
        fun all(r: Ref): List<T> {
            val p = fold(r.file).split('/')
            val c = (if (p.last().isEmpty()) null else by[p.last()]) ?: return emptyList()
            val k = r.key
            return c.mapNotNull { e ->
                var n = 0
                while (n < minOf(p.size, e.p.size) && p[p.size - 1 - n] == e.p[e.p.size - 1 - n]) n++
                val near = r.sec > 0 && e.sec > 0 && kotlin.math.abs(r.sec - e.sec) <= 3
                if (e.key != k && (n < least || !e.key.startsWith("|") && !k.startsWith("|") && (strict || n < 3))) null
                else if (n >= 3 || e.key == k || n == 2 && (near || r.sec == 0L || e.sec == 0L) || c.size == 1 && near) Triple(n, e.key == k, e.x) else null
            }.sortedWith(compareByDescending<Triple<Int, Boolean, T>> { it.first }.thenByDescending { it.second }).map { it.third }
        }

        fun find(r: Ref): T? = all(r).firstOrNull()
    }

    /** Srdíčko; vypnuté se pamatuje, aby se z jiného zařízení nevrátilo. */
    data class Fav(val ts: Long, val on: Boolean, val ref: Ref)

    /** Klíč oblíbené skladby. Bez interpreta by se „Track 01“ pletlo, proto rozhoduje složka a soubor. */
    fun favId(r: Ref) = if (r.artist.isNotEmpty() || r.file.isEmpty()) r.key else "f:" + fold(r.file.split('/').takeLast(2).joinToString("/"))

    class Favs(val songs: Map<String, Fav>) {
        private val files = Files<String>(2, true).also { f -> songs.forEach { (i, x) -> if (x.ref.file.isNotEmpty()) f.add(x.ref.file, x.ref.sec, x.ref.key, i) } }

        /** Klíče téže skladby; víc jich je, když ji jedno zařízení znalo jen podle souboru. */
        private fun match(r: Ref) = (listOf(favId(r)) + files.all(r)).distinct().filter { it in songs }

        fun on(r: Ref) = match(r).map { songs.getValue(it) }.maxWithOrNull(compareBy({ it.ts }, { it.on }))?.on == true

        fun toggled(r: Ref, now: Long): Favs {
            val m = match(r)
            val ts = maxOf(now, m.maxOfOrNull { songs.getValue(it).ts + 1 } ?: 0)
            val x = !on(r)
            return Favs(songs + m.ifEmpty { listOf(favId(r)) }.associateWith { Fav(ts, x, songs[it]?.ref ?: r) })
        }

        /** Oblíbené od nejnovější. */
        fun list() = songs.values.sortedByDescending { it.ts }.filter { it.on && on(it.ref) }.map { it.ref }
    }

    fun joinFavs(maps: List<Map<String, Fav>>): Map<String, Fav> {
        val out = LinkedHashMap<String, Fav>()
        for (m in maps) for ((i, x) in m) { val o = out[i]; if (o == null || x.ts > o.ts || x.ts == o.ts && x.on && !o.on) out[i] = x }
        return out
    }

    fun keys(l: List<Ref>) = l.map { it.key }

    /** Místní podoba playlistu doplněná o skladby, které toto zařízení nemá; zůstanou za stejným předchůdcem. */
    fun weave(cur: List<Ref>, old: List<Ref>, pk: List<String>): List<Ref> {
        val out = cur.toMutableList()
        val ks = keys(cur).toMutableList()
        val ok = keys(old)
        val shown = pk.toSet()
        old.forEachIndexed { i, r ->
            if (ok[i] in shown || ok[i] in ks) return@forEachIndexed
            val at = (i - 1 downTo 0).firstOrNull { ok[it] in ks }?.let { ks.indexOf(ok[it]) + 1 } ?: 0
            out.add(at, r)
            ks.add(at, ok[i])
        }
        return out
    }

    fun step(local: Map<String, List<Ref>>, state: Map<String, PL>, seen: Map<String, Seen>, remotes: List<Map<String, PL>>, can: (Ref) -> Boolean, now: Long, tag: String): Step {
        val st = LinkedHashMap(state)
        val sh = LinkedHashMap(seen)
        val new = LinkedHashMap<String, PL>()
        for (m in remotes) for ((k, p) in m) if (p.ts > (new[k]?.ts ?: Long.MIN_VALUE)) new[k] = p
        val writes = LinkedHashMap<String, List<Ref>>()
        val gone = ArrayList<String>()
        val ren = LinkedHashMap<String, String>()
        val here = HashSet<String>()
        for ((name, l) in local) {
            var k = fold(name)
            val cur = keys(l)
            val s = st[k]
            val r = new[k]
            if (s == null && r != null && !r.gone) {
                if (keys(r.songs).filter { it in cur } == cur || keys(r.songs.filter(can)) == cur) { st[k] = r; sh[k] = Seen(cur, cur) }     // stejný playlist už tam je
                else {                                                       // stejný název, jiný obsah: nechat oba
                    val n = "$name ($tag)"
                    ren[name] = n
                    k = fold(n)
                    st[k] = PL(n, now, false, l)
                    sh[k] = Seen(cur, cur)
                }
            } else if (s == null || s.gone) {
                if (s == null || k !in sh) { st[k] = PL(name, now, false, l); sh[k] = Seen(cur, cur) }
            } else if (cur != sh[k]?.cur) {
                st[k] = PL(name, now, false, weave(l, s.songs, sh[k]?.pk ?: cur))
                sh[k] = Seen(cur, cur)
            }
            here += k
        }
        for (k in sh.keys.filter { it !in here }) {                          // playlist tu byl a uživatel ho smazal
            st[k]?.let { st[k] = PL(it.name, now, true, emptyList()) }
            sh.remove(k)
        }
        val nm = local.keys.associate { n -> (ren[n] ?: n).let { fold(it) to it } }
        for ((k, r) in new) if (r.ts > (st[k]?.ts ?: Long.MIN_VALUE)) {
            st[k] = r
            if (r.gone && k in sh) { gone += nm[k] ?: r.name; sh.remove(k) }
        }
        for ((k, s) in st) {
            if (s.gone) continue
            val old = sh[k]?.pk?.toSet().orEmpty()
            val l = s.songs.filter { it.key in old || can(it) }
            val pk = keys(l)
            if (sh[k]?.let { pk != it.pk } ?: pk.isNotEmpty()) { writes[nm[k] ?: s.name] = l; sh[k] = Seen(pk, pk) }
        }
        return Step(st, sh, writes, gone, ren)
    }

    // --- společné nastavení ---
    /** Hodnota nastavení v textové podobě a čas změny; null = odebráno (jen rádia). */
    data class Opt(val ts: Long, val v: String?)
    class Merged(val state: Map<String, Opt>, val take: Map<String, String?>)
    const val RADIO = "radio:"

    /** Řady karty Domů, které druhá strana nezná, zůstanou za stejným předchůdcem. Odebrané žánry se nevracejí. */
    fun keep(old: List<Home.Sec>, new: List<Home.Sec>): List<Home.Sec> {
        val out = new.toMutableList()
        old.forEachIndexed { i, x ->
            if (x.id.startsWith("genre:") || out.any { it.id == x.id }) return@forEachIndexed
            val at = (i - 1 downTo 0).firstNotNullOfOrNull { j -> out.indexOfFirst { it.id == old[j].id }.takeIf { it >= 0 } }?.plus(1) ?: 0
            out.add(at, x)
        }
        return out
    }

    private fun same(k: String, a: String?, b: String?) = if (k.startsWith(RADIO)) (a == null) == (b == null) else a == b

    /**
     * [cur] hodnoty v telefonu, [state] poslední společná podoba, [remotes] ostatní zařízení. Vyhrává novější změna. Poprvé má přednost to,
     * co už v cloudu je; výchozí hodnoty se neposílají, aby nic nepřepsaly. Stejně to dělá verze pro počítač (shared_settings.merge).
     */
    fun merge(cur: Map<String, String?>, state: Map<String, Opt>, remotes: List<Map<String, Opt>>, now: Long, defaults: Map<String, String>): Merged {
        val st = LinkedHashMap(state)
        for (k in cur.keys + state.keys.filter { it.startsWith(RADIO) }) {
            val v = cur[k]
            val s = st[k]
            if (s != null) { if (!same(k, v, s.v)) st[k] = Opt(maxOf(now, s.ts + 1), v) }
            else if (remotes.none { k in it } && !same(k, v, defaults[k])) st[k] = Opt(now, v)
        }
        val take = LinkedHashMap<String, String?>()
        val new = LinkedHashMap<String, Opt>()
        for (r in remotes) for ((k, x) in r) if (x.ts > (new[k]?.ts ?: Long.MIN_VALUE)) new[k] = x
        for ((k, x) in new) if (x.ts > (st[k]?.ts ?: Long.MIN_VALUE)) {
            st[k] = x
            if (!same(k, if (k in cur) cur[k] else defaults[k], x.v)) take[k] = x.v
        }
        return Merged(st, take)
    }
}
