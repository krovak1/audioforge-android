package cz.marek.audioforge

import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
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
        // když hudby mezitím hodně přibylo (připojený cloud, čtou se značky), vznikne výběr znovu z celku
        if (o.optString("day") == today && all.size <= o.optInt("of") * GROWN) {
            val a = o.optJSONArray("mixes") ?: JSONArray()
            val m = (0 until a.length()).map { a.getJSONObject(it) }.map { x -> x.getJSONArray("ids").let { i -> Home.Mix(x.optString("name"), (0 until i.length()).map(i::getString)) } }
            val have = all.mapTo(HashSet()) { it.id }
            if (m.isNotEmpty() && m.all { x -> x.ids.count { it in have } >= x.ids.size * .7 }) return m
        }
        val m = Home.makeDaily(all, today, System.currentTimeMillis())
        prefs.put("daily", JSONObject().put("day", today).put("of", all.size).put("mixes", JSONArray(m.map { JSONObject().put("name", it.name).put("ids", JSONArray(it.ids)) })).toString())
        return m
    }

    /** Aplikace mohla být zavřená, knihovna se tedy nejdřív načte. */
    suspend fun ready() {
        if (Library.ready) return
        withContext(Dispatchers.IO) { Library.load() }
        while (!Library.ready) delay(20)
    }

    /** Co widget nabízí: Daily Mix, náhodné album, naposledy hrané a rádio. */
    suspend fun tiles(): List<Tile> {
        ready()
        val all = Library.all
        val by = Library.by
        val now = Engine.current
        return withContext(Dispatchers.Default) {
            val today = LocalDate.now().toString()
            val use = Home.source(all, prefs.str("home_from", "prefer"), today)
            val als = Home.albums(use)
            val out = ArrayList<Tile>()
            daily(use, today).firstOrNull()?.let { m -> m.ids.mapNotNull { by[it] }.takeIf { it.isNotEmpty() } }?.let { out += Tile("mix", "mix", "Daily Mix", "", it, Home.mosaic(it)) }
            // jednou vybrané album na widgetu zůstane, dokud ho nepustíte nebo neskončí den
            val keep = prefs.str("w_album").split('\n')
            val a = als.firstOrNull { keep.size == 2 && keep[0] == today && it.key == keep[1] } ?: Home.randomAlbum(als, null)
            if (a != null) {
                if (keep.getOrNull(1) != a.key || keep[0] != today) prefs.put("w_album", "$today\n${a.key}")
                out += Tile("album", a.key, "Náhodné album", a.sub, a.tracks)
            }
            val heard = Home.albums(Home.tagFilter(all, 1)).map { it to it.tracks.maxOf { t -> t.last } }.filter { (x, l) -> l > 0 && x.tracks.none { it.id == now?.id } }.maxByOrNull { it.second }?.first
            heard?.let { out += Tile("album", it.key, "Naposledy", it.sub, it.tracks) }
            if (heard == null) Home.randomAlbum(als, a?.key)?.let { out += Tile("album", it.key, it.title, it.sub, it.tracks) }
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
                Engine.restore()
                if (Engine.player.mediaItemCount == 0) return play("mix")
                if (kind == "next") Engine.next()
                if (kind == "prev") Engine.prev()
                if (!Engine.player.playWhenReady || !Engine.wants) Engine.start()
                return true
            }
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
