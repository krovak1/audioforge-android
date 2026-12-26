package cz.marek.audioforge

import android.net.ConnectivityManager
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.os.Build
import java.io.File
import java.security.MessageDigest
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Společné Daily Mixy, playlisty a místo přehrávání mezi mobilem a počítačem. Každé zařízení píše ve složce Databáze/audioforge
 * jen svoje soubory mixy-, playlisty-, fronta-, srdce-, nastaveni- a hrano-<zařízení>.json a cizí jen čte. Stejné soubory používá verze pro počítač (share.py).
 */
object Share {
    private val FILE = Regex("(mixy|playlisty|fronta|srdce|nastaveni|hrano)-([A-Za-z0-9]+)\\.json")
    private val CLOUD = Regex("^(pcloud|onedrive|dav):")
    private const val QUEUE = 300
    private val prefs get() = App.prefs
    val dir by lazy { File(App.ctx.filesDir, "sdilene").apply { mkdirs() } }
    private val lock = Mutex()
    private val device get() = History.device

    fun own(kind: String) = "$kind-$device.json"
    fun head() = JSONObject().put("v", 1).put("device", "${Build.MANUFACTURER} ${Build.MODEL}").put("type", "android")
    fun read(f: File) = runCatching { JSONObject(f.readText()) }.getOrNull()
    fun write(name: String, o: JSONObject) { File(dir, "$name.tmp").apply { writeText(o.toString()) }.renameTo(File(dir, name)) }
    fun allOthers() = dir.listFiles().orEmpty().filter { f -> FILE.matchEntire(f.name)?.let { it.groupValues[2] != device } == true }.mapNotNull(::read)
    fun others(kind: String) = dir.listFiles().orEmpty().sortedBy { it.name }
        .filter { f -> FILE.matchEntire(f.name)?.groupValues?.let { it[1] == kind && it[2] != device } == true }.mapNotNull(::read)

    // --- skladby ---
    private fun kind(a: Account): String {
        val host = Uri.parse(a.url).host.orEmpty()
        return if (a.type == "onedrive") "onedrive:" else if (a.type == "pcloud" || host.endsWith("pcloud.com")) "pcloud:" else "dav:$host"
    }

    fun ref(t: Track): Ref {
        if (t.live) return Ref("", t.title.ifEmpty { t.id }, t.logo, 0, "radio:" + t.id)
        val c = if (t.cloud) runCatching { Clouds.split(t.id) }.getOrNull() else null
        return Ref(t.artist, t.title, t.album, t.duration / 1000, c?.let { (a, p) -> kind(a) + p }.orEmpty(), c?.let { Shared.tail(it.second) }.orEmpty())
    }

    private fun json(r: Ref) = JSONArray().put(r.artist).put(r.title).put(r.album).put(r.sec).put(r.ref).put(r.file)
    private fun refs(a: JSONArray?): List<Ref> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONArray(it) }.filter { it.length() >= 5 && it.optString(1).isNotEmpty() }
        .map { Ref(it.optString(0), it.optString(1), it.optString(2), it.optLong(3), it.optString(4), it.optString(5).ifEmpty { it.optString(4).let { x -> if (CLOUD.containsMatchIn(x)) Shared.tail(x.substringAfter(':')) else "" } }) }

    /** Hledá společnou skladbu tady: nejdřív v knihovně, pak v připojeném cloudu. */
    class Index(l: List<Track>) {
        private val by = HashMap<String, Track>(l.size * 2)
        private val files = Shared.Files<Track>()
        private val lib = l.associateBy { it.id }
        private val acc = HashMap<String, Account>()

        init {
            for (t in l) {
                val k = Ref(t.artist, t.title, "", 0, "").key
                if (t.title.isNotEmpty()) by.putIfAbsent(k, t)
                if (t.cloud) runCatching { files.add(Shared.tail(Clouds.split(t.id).second), t.duration / 1000, k, t) }
            }
            Clouds.all().forEach { acc.putIfAbsent(kind(it), it) }
        }

        fun own(r: Ref) = files.find(r) ?: by[r.key]

        fun find(r: Ref): Track? {
            own(r)?.let { return it }
            val k = r.ref.substringBefore(':')
            var p = r.ref.substringAfter(':', "")
            if (k == "radio") return Track(p, Track.RADIO, r.title, logo = r.album)
            var a = acc["$k:"]
            if (k == "dav") { a = acc["dav:" + p.substringBefore('/')]; p = "/" + p.substringAfter('/', "") }
            if (a == null || p.length < 2) return null
            val id = Clouds.trackId(a.id, p)
            return lib[id] ?: Track(id, a.id, r.title, r.artist, r.album, duration = r.sec * 1000)
        }
    }

    // --- soubory ---
    /** Jiný cloud než minule: cizí soubory pryč a vlastní nahrát znovu. */
    fun forget() {
        dir.listFiles().orEmpty().forEach { f -> FILE.matchEntire(f.name)?.let { if (it.groupValues[2] != device) f.delete() } }
        for (k in listOf("mixy", "playlisty", "fronta", "srdce", "nastaveni", "hrano")) prefs.put("share_$k", "")
    }

    private fun upload(a: Account, kind: String) {
        val b = File(dir, own(kind)).takeIf { it.exists() }?.readBytes() ?: return
        val h = MessageDigest.getInstance("SHA-1").digest(b).joinToString("") { "%02x".format(it) }
        if (prefs.str("share_$kind") == h) return
        Clouds.historyPut(a, own(kind), b)
        prefs.put("share_$kind", h)
    }

    private fun fetch(a: Account, there: List<Entry>, vararg kinds: String): Boolean {
        var changed = false
        for (e in there) {
            val (k, dev) = FILE.matchEntire(e.name)?.destructured ?: continue
            if (dev == device || k !in kinds || e.size > 20_000_000) continue
            val b = Clouds.historyGet(a, e.name)
            val f = File(dir, e.name)
            if (runCatching { JSONObject(String(b)) }.isFailure || f.exists() && f.readBytes().contentEquals(b)) continue
            f.writeBytes(b)
            changed = true
        }
        return changed
    }

    /** Daily Mixy a playlisty; vrací, jestli se změnilo něco na Domů. */
    suspend fun exchange(a: Account, there: List<Entry>): Boolean = lock.withLock {
        Quick.ready()
        val all = Library.all
        fetch(a, there, "nastaveni")
        Synced.exchange()
        upload(a, "nastaveni")
        fetch(a, there, "hrano")
        upload(a, "hrano")
        val x = fetch(a, there, "mixy", "playlisty", "srdce")
        val f = mergeFavs()
        upload(a, "srdce")
        Quick.daily(Home.source(all, prefs.str("home_from", "prefer"), LocalDate.now().toString()), LocalDate.now().toString())
        publishMixes()
        val y = lists(all)
        upload(a, "mixy")
        upload(a, "playlisty")
        if (y || f) Library.load()
        x || y || f
    }

    // --- Daily Mixy ---
    private fun publishMixes() {
        val o = runCatching { JSONObject(prefs.str("daily", "{}")) }.getOrNull() ?: return
        val a = o.optJSONArray("mixes") ?: return
        if (o.optLong("ts") == 0L) return
        val by = Library.by
        write(own("mixy"), head().put("day", o.optString("day")).put("ts", o.optLong("ts")).put("mixes", JSONArray((0 until a.length()).map { a.getJSONObject(it) }.map { m ->
            val ids = m.getJSONArray("ids")
            JSONObject().put("name", m.optString("name")).put("songs", JSONArray((0 until ids.length()).mapNotNull { by[ids.getString(it)] }.map { json(ref(it)) }))
        })))
    }

    /** Dnešní mixy ze zařízení, které je složilo první, pokud je tu z nich dost skladeb. */
    fun mixes(all: List<Track>, today: String, ts: Long): List<Home.Mix>? {
        val c = others("mixy").filter { it.optString("day") == today && it.optLong("ts") in 1 until ts }.minByOrNull { it.optLong("ts") }?.optJSONArray("mixes") ?: return null
        val ix = Index(all)
        val out = (0 until c.length()).mapNotNull { c.optJSONObject(it) }.map { m ->
            val l = refs(m.optJSONArray("songs"))
            val ids = l.mapNotNull { ix.own(it)?.id }.distinct()
            if (ids.size < minOf(15, l.size)) return null         // knihovny se moc liší, zůstanou vlastní mixy
            Home.Mix(m.optString("name"), ids)
        }
        return out.ifEmpty { null }
    }

    // --- playlisty ---
    private fun parse(o: JSONObject?): Map<String, Shared.PL> {
        val l = o?.optJSONObject("lists") ?: return emptyMap()
        return l.keys().asSequence().mapNotNull { l.optJSONObject(it) }.filter { it.optString("name").isNotEmpty() }
            .associate { fold(it.optString("name")) to Shared.PL(it.optString("name"), it.optLong("ts"), it.optBoolean("del"), refs(it.optJSONArray("songs"))) }
    }

    private fun strings(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }

    private fun lists(all: List<Track>): Boolean {
        val f = File(dir, own("playlisty"))
        val state = parse(if (f.exists()) read(f) else null)
        val seen = LinkedHashMap<String, Shared.Seen>()
        read(File(dir, "videne.json"))?.let { o -> o.keys().forEach { k -> o.optJSONObject(k)?.let { seen[k] = Shared.Seen(strings(it.optJSONArray("cur")), strings(it.optJSONArray("pk"))) } } }
        val by = all.associateBy { it.id }
        val ix = Index(all)
        // dva místní playlisty stejného jména by se praly o jedno místo, druhý dostane číslo
        val local = LinkedHashMap<String, Db.Saved>()
        for (s in App.db.lists(by)) {
            var n = s.name
            var i = 2
            while (local.keys.any { fold(it) == fold(n) }) n = "${s.name} ${i++}"
            if (n != s.name) App.db.renameList(s.id, n)
            local[n] = s
        }
        val r = Shared.step(local.mapValues { (_, s) -> s.tracks.map(::ref) }, state, seen, others("playlisty").map(::parse), { ix.find(it) != null }, System.currentTimeMillis(), "mobil")
        val ids = local.mapValues { it.value.id }.toMutableMap()
        val was = local.mapValues { it.value.tracks }.toMutableMap()
        for ((a, b) in r.renames) { App.db.renameList(ids.getValue(a), b); ids[b] = ids.remove(a)!!; was[b] = was.remove(a)!! }
        r.gone.forEach { n -> ids[n]?.let { App.db.deleteList(it) } }
        for ((n, l) in r.writes) {
            val have = was[n].orEmpty().associateBy { ref(it).key }
            App.db.setList(ids[n] ?: App.db.newList(n), l.mapNotNull { have[it.key] ?: ix.find(it) })
        }
        val sh = LinkedHashMap(r.seen)
        if (r.writes.isNotEmpty()) for (s in App.db.lists(by)) if (s.name in r.writes) sh[fold(s.name)]?.let { sh[fold(s.name)] = it.copy(cur = Shared.keys(s.tracks.map(::ref))) }
        if (r.state != state) {
            val o = JSONObject()
            r.state.toSortedMap().forEach { (k, p) -> o.put(k, JSONObject().put("name", p.name).put("ts", p.ts).put("del", p.gone).put("songs", JSONArray(p.songs.map(::json)))) }
            write(own("playlisty"), head().put("lists", o))
        }
        write("videne.json", JSONObject().also { o -> sh.forEach { (k, v) -> o.put(k, JSONObject().put("cur", JSONArray(v.cur)).put("pk", JSONArray(v.pk))) } })
        return r.writes.isNotEmpty() || r.gone.isNotEmpty() || r.renames.isNotEmpty()
    }

    private var later: Job? = null

    /** Uživatel změnil playlist: za chvíli ho poslat ostatním. */
    fun listsChanged() {
        later?.cancel()
        later = App.scope.launch { delay(5000); History.sync(true) }
    }

    // --- co kdy hrálo, aby se Proud neopakoval ani mezi zařízeními ---
    private fun times(o: JSONObject?): Map<String, Long> {
        val s = o?.optJSONObject("songs") ?: return emptyMap()
        return s.keys().asSequence().associateWith { s.optLong(it) }.filterValues { it > 0 }
    }

    /** Skladba začala hrát (i když ji pak posluchač přeskočí). Pamatuje se měsíc; čas je v sekundách jako na počítači. */
    fun noteHeard(t: Track) {
        if (t.live || t.artist.isEmpty() || t.title.isEmpty()) return
        App.scope.launch(Dispatchers.IO) {
            synchronized(heardLock) {
                val now = System.currentTimeMillis() / 1000
                val l = times(read(File(dir, own("hrano")))).filterValues { it > now - 30 * 86_400 } + (Home.song(t) to now)
                write(own("hrano"), head().put("songs", JSONObject().also { o -> l.entries.sortedByDescending { it.value }.take(4000).forEach { (k, v) -> o.put(k, v) } }))
            }
        }
    }
    private val heardLock = Any()

    /** Klíč skladby → kdy naposledy hrála (s), ze všech zařízení. */
    fun heard(): Map<String, Long> {
        val out = HashMap<String, Long>()
        for (o in others("hrano") + listOfNotNull(read(File(dir, own("hrano"))))) times(o).forEach { (k, v) -> out.merge(k, v, ::maxOf) }
        return out
    }

    // --- srdíčka: oblíbené skladby, jen pro AudioForge ---
    private val fl = Any()
    var favs by mutableStateOf(Shared.Favs(emptyMap())); private set
    private var favsRead = false

    private fun favMap(o: JSONObject?): Map<String, Shared.Fav> {
        val s = o?.optJSONObject("songs") ?: return emptyMap()
        return s.keys().asSequence().mapNotNull { k ->
            val a = s.optJSONArray(k) ?: return@mapNotNull null
            val r = refs(JSONArray().put(JSONArray((2 until a.length()).map { a.get(it) }))).firstOrNull() ?: return@mapNotNull null
            k to Shared.Fav(a.optLong(0), a.optBoolean(1), r)
        }.toMap()
    }

    /** Načte srdíčka z minula; volat mimo hlavní vlákno. */
    fun readFavs(): Shared.Favs = synchronized(fl) {
        if (!favsRead) { favs = Shared.Favs(favMap(File(dir, own("srdce")).takeIf { it.exists() }?.let(::read))); favsRead = true }
        favs
    }

    private fun keepFavs(f: Shared.Favs) {
        favs = f
        val o = JSONObject()
        f.songs.toSortedMap().forEach { (k, x) -> o.put(k, JSONArray().put(x.ts).put(x.on).also { a -> json(x.ref).let { r -> for (i in 0 until r.length()) a.put(r.get(i)) } }) }
        write(own("srdce"), head().put("songs", o))
    }

    /** Přidá srdíčka z ostatních zařízení; vlastní soubor pak obsahuje všechno. */
    private fun mergeFavs(): Boolean = synchronized(fl) {
        val old = readFavs().songs
        val new = Shared.joinFavs(listOf(old) + others("srdce").map(::favMap))
        if (new == old) return false
        keepFavs(Shared.Favs(new))
        true
    }

    fun isFav(t: Track) = !t.live && favs.on(ref(t))

    /** Srdíčko skladbám: zapne všem, nebo vypne, když ho mají všechny. */
    fun love(l: List<Track>) {
        val ts = l.filter { !it.live }
        if (ts.isEmpty()) return
        App.scope.launch(Dispatchers.IO) {
            val on = synchronized(fl) {
                var f = readFavs()
                val on = !ts.all { f.on(ref(it)) }
                for (t in ts) ref(t).let { if (f.on(it) != on) f = f.toggled(it, System.currentTimeMillis()) }
                keepFavs(f)
                on
            }
            App.ui { Engine.message = if (on) "Přidáno k oblíbeným" else "Odebráno z oblíbených" }
            Library.load()
            listsChanged()
        }
    }

    /** Oblíbené, které jdou na tomto telefonu přehrát, a celá knihovna s vyznačenými srdíčky. */
    fun markFavs(l: List<Track>): Pair<List<Track>, List<Track>> {
        val f = readFavs()
        if (f.songs.isEmpty()) return l to emptyList()
        val all = l.map { t -> if (f.on(ref(t))) t.copy(fav = true) else t }
        val ix = Index(all)
        return all to f.list().mapNotNull(ix::find).distinctBy { it.id }
    }

    // --- pokračování tam, kde se skončilo ---
    private var pushed = 0L
    private var pushing: Job? = null
    private fun online() = App.ctx.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null

    /** Uloží frontu a místo do cloudu, aby šlo pokračovat na počítači. Volat z hlavního vlákna, jen když tu opravdu hraje nebo hrálo. */
    fun pushQueue(soon: Boolean = false) {
        val q = Engine.queue
        val i = Engine.index
        if (i !in q.indices) return
        val now = System.currentTimeMillis()
        pushed = now
        val from = maxOf(0, i - 40)
        val pos = if (Engine.current?.live == true) 0 else Engine.position
        val playing = Engine.wants
        val flow = Engine.flow
        prefs.p.edit().putLong("q_ts", now).apply()
        pushing?.cancel()
        pushing = App.scope.launch(Dispatchers.IO) {
            if (!soon) delay(1500)          // rychlé přeskakování se pošle jen jednou
            // výpadek sítě: zkusit to ještě několikrát, novější odeslání tohle zruší
            for (n in 1..5) if (runCatching {
                lock.withLock {
                    write(own("fronta"), head().put("ts", now).put("playing", playing).put("flow", flow).put("index", i - from).put("pos", pos)
                        .put("songs", JSONArray(q.subList(from, minOf(q.size, from + QUEUE)).map { json(ref(it)) })))
                    History.target()?.let { upload(it, "fronta") }
                }
            }.onFailure { if (it is CancellationException) throw it }.isSuccess) break else delay(15_000L * n)
        }
    }

    /** Průběžně jednou za minutu, kdyby se telefon vypnul. */
    fun tick() { if (System.currentTimeMillis() - pushed > 60_000) pushQueue(true) }

    private var pulled = 0L

    /** Co naposledy hrálo jinde, pro popisek tlačítka. */
    class Offer(val pc: Boolean)
    var offer by mutableStateOf<Offer?>(null); private set
    var busy by mutableStateOf(false); private set

    private class Got(val tracks: List<Track>, val index: Int, val pos: Long, val flow: Boolean, val device: String, val ts: Long)
    private class Why(s: String) : Exception(s)
    private fun name(artist: String, title: String) = if (artist.isEmpty()) title else "$artist – $title"

    private fun latest(): JSONObject? {
        val d = others("fronta").maxByOrNull { it.optLong("ts") }
        App.ui { offer = d?.let { Offer(it.optString("type") == "pc") } }
        return d
    }

    /** Fronta z jiného zařízení. Bez [force] jen když je novější a jinde se už nehraje; s ním poslední známá vždy, nebo [Why] s vysvětlením. */
    private suspend fun remote(a: Account, force: Boolean): Got? {
        latest()
        lock.withLock { fetch(a, Clouds.historyList(a), "fronta") }
        val d = latest() ?: if (force) throw Why("V cloudu „${a.name}“ zatím není nic z počítače. AudioForge v počítači musí mít připojený stejný cloud a aspoň chvíli hrát.") else return null
        val ts = d.optLong("ts")
        val age = System.currentTimeMillis() - ts
        // tady se hrálo později, nebo to tam ještě hraje
        if (!force && (ts <= prefs.p.getLong("q_ts", 0) || d.optBoolean("playing") && age < 180_000)) return null
        val ix = Index(Library.all)
        val i = d.optInt("index")
        val l = refs(d.optJSONArray("songs"))
        val got = l.mapIndexedNotNull { n, x -> ix.find(x)?.let { n to it } }
        if (got.isEmpty()) return if (force) throw Why("Skladby z počítače tu v knihovně nejsou. V záložce Cloud přidejte stejnou složku s hudbou.") else null
        val at = got.indexOfFirst { it.first >= i }.let { if (it < 0) got.size - 1 else it }
        var pos = if (got[at].first == i) d.optLong("pos") else 0
        // v počítači mezitím hrálo dál
        if (got[at].first == i && d.optBoolean("playing") && age in 1..120_000 && l[i].sec > 10) pos = minOf(pos + age, (l[i].sec - 5) * 1000)
        return Got(got.map { it.second }, at, pos, d.optBoolean("flow"), d.optString("device"), ts)
    }

    private fun adopt(r: Got) {
        prefs.p.edit().putLong("q_ts", r.ts).apply()
        Engine.adopt(r.tracks, r.index, r.pos, r.flow)
        Engine.message = "Pokračování z jiného zařízení (${r.device}): ${r.tracks[r.index].let { name(it.artist, it.title) }}"
    }

    /** Převezme novější frontu z jiného zařízení, pokud tu zrovna nic nehraje. */
    suspend fun pullQueue(now: Boolean = false) {
        if (!now && System.currentTimeMillis() - pulled < 20_000 || !online()) return
        val a = History.target() ?: return
        pulled = System.currentTimeMillis()
        Quick.ready()
        // mimo volající úlohu: pomalý server nesmí zdržet spuštění hudby, když volající čeká jen omezenou dobu
        val r = App.scope.async(Dispatchers.IO) { runCatching { remote(a, false) }.getOrNull() }.await() ?: return
        withContext(Dispatchers.Main) { if (!Engine.wants) adopt(r) }
    }

    /** Tlačítko Pokračovat z počítače: vezme poslední místo z jiného zařízení a hned hraje. Volat z hlavního vlákna. */
    fun resume() {
        if (busy) return
        busy = true
        Widgets.main.launch {
            try {
                val a = History.target() ?: throw Why("Nejdřív v záložce Cloud připojte stejný cloud jako v počítači.")
                if (!online()) throw Why("Telefon není připojený k internetu.")
                Quick.ready()
                val r = withContext(Dispatchers.IO) { remote(a, true) } ?: return@launch
                adopt(r)
                pushing?.cancel()           // zastavení předchozí hudby se nesmí uložit jako novější místo
                Engine.start()
                busy = false
                delay(2000)
                if (Engine.wants) pushQueue(true)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Engine.message = if (e is Why) e.message else "Nepovedlo se: ${e.message ?: e}"
            } finally { busy = false }
        }
    }
}
