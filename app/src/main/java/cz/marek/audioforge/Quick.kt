package cz.marek.audioforge

import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/** Hudba na jedno klepnutí: widgety a automatické spuštění v autě. Funguje i bez otevřené aplikace. */
object Quick {
    private const val GROWN = 1.5
    private val prefs get() = App.prefs

    /** Daily Mixy na dnešek: přes den stejné, o půlnoci nové. Stejné pro Domů i widgety. */
    @Synchronized
    fun daily(all: List<Track>, today: String): List<Home.Mix> {
        val o = runCatching { JSONObject(prefs.str("daily", "{}")) }.getOrDefault(JSONObject())
        // stejné mixy jako na zařízení, které je dnes složilo první
        Share.mixes(all, today, if (o.optString("day") == today) o.optLong("ts") else Long.MAX_VALUE)?.let { return it }
        // když hudby mezitím hodně přibylo (připojený cloud, čtou se značky), vznikne výběr znovu z celku
        if (o.optString("day") == today && o.optInt("v") == 2 && all.size <= o.optInt("of") * GROWN) {
            val a = o.optJSONArray("mixes") ?: JSONArray()
            val m = (0 until a.length()).map { a.getJSONObject(it) }.map { x -> x.getJSONArray("ids").let { i -> Home.Mix(x.optString("name"), (0 until i.length()).map(i::getString)) } }
            val have = all.mapTo(HashSet()) { it.id }
            if (m.isNotEmpty() && m.all { x -> x.ids.count { it in have } >= x.ids.size * .7 }) return m
        }
        val m = Home.makeDaily(all, today, System.currentTimeMillis())
        prefs.put("daily", JSONObject().put("day", today).put("v", 2).put("ts", System.currentTimeMillis()).put("of", all.size).put("mixes", JSONArray(m.map { JSONObject().put("name", it.name).put("ids", JSONArray(it.ids)) })).toString())
        return m
    }

    /** Aplikace mohla být zavřená, knihovna se tedy nejdřív načte. */
    suspend fun ready() {
        if (Library.ready) return
        withContext(Dispatchers.IO) { Library.load() }
        while (!Library.ready) delay(20)
    }

    // --- Proud ---
    private var skips: MutableMap<String, Double>? = null
    private fun skips() = skips ?: HashMap<String, Double>().also { m ->
        runCatching { JSONObject(prefs.str("proud_skip", "{}")).let { o -> o.keys().forEach { k -> m[k] = o.getDouble(k) } } }
        skips = m
    }

    /** Přeskočený interpret bude v Proudu řidší, doposlouchaný se zase vrací. */
    fun skipped(t: Track, by: Double) {
        val k = Home.lead(t)
        val m = skips()
        val v = ((m[k] ?: 0.0) + by).coerceIn(0.0, 6.0)
        if (v == (m[k] ?: 0.0)) return
        if (v == 0.0) m.remove(k) else m[k] = v
        prefs.put("proud_skip", JSONObject(m as Map<*, *>).toString())
    }

    suspend fun stream(last: List<Track>, n: Int, keep: Boolean = false): List<Track> {
        ready()
        val all = Library.all
        val s = HashMap(skips())
        return withContext(Dispatchers.Default) {
            val use = Home.source(all, prefs.str("home_from", "prefer"), LocalDate.now().toString())
            Home.stream(use, last, s, n, kotlin.random.Random.Default, System.currentTimeMillis(), keep, Share.heard())
        }
    }

    /** Co hrát, když fronta dojde: po Daily Mixu další Daily Mix, jinak hudba ve stylu toho, co hrálo naposledy. (název mixu, skladby) */
    suspend fun follow(last: List<Track>): Pair<String, List<Track>> {
        ready()
        val all = Library.all
        val by = Library.by
        val mix = withContext(Dispatchers.Default) {
            val today = LocalDate.now().toString()
            val ms = daily(Home.source(all, prefs.str("home_from", "prefer"), today), today)
            val had = last.mapTo(HashSet()) { it.id }
            Home.nextMix(last.map { it.id }, ms.map { it.ids })?.let { i -> "Daily Mix ${i + 1}" to ms[i].ids.filter { it !in had }.mapNotNull { by[it] } }
        }
        return mix?.takeIf { it.second.isNotEmpty() } ?: ("" to stream(last, 15, true))
    }

    /** Pustí Proud od začátku. */
    suspend fun flow(): Boolean {
        val l = stream(emptyList(), 25)
        Engine.playFlow(l)
        return l.isNotEmpty()
    }

    /** Co widget nabízí: Proud, Daily Mix, náhodné album a rádio. */
    suspend fun tiles(): List<Tile> {
        ready()
        val all = Library.all
        val by = Library.by
        return withContext(Dispatchers.Default) {
            val today = LocalDate.now().toString()
            val use = Home.source(all, prefs.str("home_from", "prefer"), today)
            val als = Home.albums(use)
            val out = arrayListOf(Tile("flow", "flow", "Proud", "", emptyList()))
            daily(use, today).firstOrNull()?.let { m -> m.ids.mapNotNull { by[it] }.takeIf { it.isNotEmpty() } }?.let { out += Tile("mix", "mix", "Daily Mix", "", it, Home.mosaic(it)) }
            // jednou vybrané album na widgetu zůstane, dokud ho nepustíte nebo neskončí den
            val keep = prefs.str("w_album").split('\n')
            val a = als.firstOrNull { keep.size == 2 && keep[0] == today && it.key == keep[1] } ?: Home.randomAlbum(als, null)
            if (a != null) {
                if (keep.getOrNull(1) != a.key || keep[0] != today) prefs.put("w_album", "$today\n${a.key}")
                out += Tile("album", a.key, "Náhodné album", a.sub, a.tracks)
            }
            val s = radio()
            out += Tile("radio", "radio", "Rádio", s.title, listOf(s))
            out
        }
    }

    private fun radio() = (Radio.favorites().firstOrNull() ?: Radio.builtin.first()).track()

    /** Spustí výběr; volá se z hlavního vlákna. Vrací, jestli bylo co hrát. */
    suspend fun play(what: String): Boolean {
        ready()
        val kind = what.substringBefore(':')
        val key = what.substringAfter(':', "")
        when (kind) {
            "resume", "next", "prev" -> {
                withTimeoutOrNull(4000) { Share.pullQueue(true) }       // třeba se mezitím hrálo na počítači
                Engine.restore()
                if (Engine.player.mediaItemCount == 0) return play("flow")
                if (kind == "next") Engine.next()
                if (kind == "prev") Engine.prev()
                if (!Engine.player.playWhenReady || !Engine.wants) Engine.start()
                return true
            }
            "flow" -> return flow() || play("album")
            "radio" -> { Engine.play(listOf(radio())); return true }
        }
        val l = withContext(Dispatchers.Default) {
            val today = LocalDate.now().toString()
            if (kind == "album") Home.albums(Library.all).firstOrNull { it.key == key }?.tracks.orEmpty()
            else {
                val use = Home.source(Library.all, prefs.str("home_from", "prefer"), today)
                val by = Library.by
                daily(use, today).firstOrNull()?.ids?.mapNotNull { by[it] }.orEmpty().ifEmpty { Home.randomAlbum(Home.albums(use), null)?.tracks.orEmpty() }
            }
        }
        if (kind == "album" && prefs.str("w_album").endsWith("\n$key")) prefs.put("w_album", "")
        if (l.isEmpty()) return false
        Engine.play(l)
        return true
    }
}
