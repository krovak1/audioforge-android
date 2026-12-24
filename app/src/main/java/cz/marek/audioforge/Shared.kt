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

    /** Hledá soubor podle konce cesty: stejná složka s hudbou v počítači i v cloudu má jiný začátek, ale stejný konec. */
    class Files<T> {
        private class E<T>(val p: List<String>, val sec: Long, val key: String, val x: T)
        private val by = HashMap<String, MutableList<E<T>>>()

        fun add(file: String, sec: Long, key: String, x: T) {
            val p = fold(file).split('/')
            by.getOrPut(p.last()) { ArrayList(1) } += E(p, sec, key, x)
        }

        fun find(r: Ref): T? {
            val p = fold(r.file).split('/')
            val c = (if (p.last().isEmpty()) null else by[p.last()]) ?: return null
            fun same(q: List<String>): Int { var n = 0; while (n < minOf(p.size, q.size) && p[p.size - 1 - n] == q[q.size - 1 - n]) n++; return n }
            val e = c.maxWithOrNull(compareBy({ same(it.p) }, { it.key == r.key })) ?: return null
            val n = same(e.p)
            val near = r.sec > 0 && e.sec > 0 && kotlin.math.abs(r.sec - e.sec) <= 3
            return if (n >= 3 || e.key == r.key || n == 2 && (near || r.sec == 0L || e.sec == 0L) || c.size == 1 && near) e.x else null
        }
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
}
