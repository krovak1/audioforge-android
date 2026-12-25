package cz.marek.audioforge

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.time.LocalDate
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

val PERMISSION: String = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

class AppVM(app: Application) : AndroidViewModel(app) {
    private val prefs = App.prefs

    var tab by mutableStateOf(0)
    var query by mutableStateOf("")
    val stack = mutableStateListOf<Tile>()
    var playerOpen by mutableStateOf(false)
    var settingsOpen by mutableStateOf(false)
    var menuTracks by mutableStateOf<List<Track>?>(null)
    var menuTitle by mutableStateOf("")
    var addTo by mutableStateOf<List<Track>?>(null)
    var allowed by mutableStateOf(hasPermission()); private set
    var crash by mutableStateOf(App.crashFile().takeIf { it.exists() && it.length() > 0 }?.readText())

    var theme by mutableStateOf(prefs.str("theme", "dark")); private set
    var view by mutableStateOf(prefs.str("view", "grid")); private set
    fun pickTheme(k: String) { theme = k; prefs.put("theme", k) }
    fun pickView(k: String) { view = k; prefs.put("view", k) }

    fun hasPermission() = ContextCompat.checkSelfPermission(App.ctx, PERMISSION) == PackageManager.PERMISSION_GRANTED

    var tagFilter by mutableStateOf(prefs.int("id3", 0)); private set
    fun pickTags(f: Int) { tagFilter = f; prefs.put("id3", f) }
    fun sources() = mapOf(Track.LOCAL to "Telefon") + accounts.associate { it.id to it.name + if (it.user.isEmpty()) "" else " (${it.user})" }

    // --- Domů ---
    var homeFrom by mutableStateOf(prefs.str("home_from", "prefer")); private set
    fun pickHomeFrom(k: String) {
        homeFrom = k
        prefs.put("home_from", k)
        prefs.put("daily", "{}")
        build()
    }

    private fun heard(l: List<Track>) = when (homeFrom) { "cloud" -> l.filter { it.cloud }; "local" -> l.filter { !it.cloud }; else -> l }

    var layout by mutableStateOf(readLayout()); private set
    var shelves by mutableStateOf<List<Home.Shelf>?>(null); private set
    private var seed = Random.nextLong()
    private var day = ""
    private var building: Job? = null

    private fun readLayout() = Home.complete(prefs.objects("home").map { Home.Sec(it.optString("id"), it.optBoolean("on")) }).ifEmpty { Home.defaults() }

    fun saveLayout(l: List<Home.Sec>) {
        layout = l
        Synced.saveHome(l)
        build()
    }

    /** Nastavení převzaté z počítače, jiného telefonu nebo ze zálohy se ukáže hned. */
    private fun reread() {
        theme = prefs.str("theme", "dark")
        view = prefs.str("view", "grid")
        tagFilter = prefs.int("id3", 0)
        homeFrom = prefs.str("home_from", "prefer")
        layout = readLayout()
        favs = Radio.favorites()
        radioCc = prefs.str("radio_cc", "CZ")
        lyricsOpen = prefs.bool("lyrics_open", false)
        vizOpen = prefs.bool("viz_open", false)
        viz = prefs.str("viz", "bars").takeIf { k -> VIZ.any { it.first == k } } ?: "bars"
        lcdViz = prefs.str("lcd_viz", "bars")
        accounts = Clouds.all()
        account = account?.let { a -> accounts.firstOrNull { it.id == a.id } }
        Engine.reread()
        build()
        if (Synced.rescan) {
            Synced.rescan = false
            Library.cancel()                // rozběhnuté procházení o nových složkách neví
            viewModelScope.launch {
                snapshotFlow { Library.scanning }.first { !it }
                Library.scan(allowed)
                snapshotFlow { Library.scanning }.first { !it }
                History.sync(true)          // playlisty se složí, až když je hudba v knihovně
            }
        }
    }

    private fun favTile() = Library.favs.takeIf { it.isNotEmpty() }?.let { Tile("fav", "fav", "Oblíbené", listOf(plural(it.size), Home.names(it, 2)).filter { x -> x.isNotEmpty() }.joinToString(" · "), it) }

    fun savedTiles() = listOfNotNull(favTile()) + Library.saved.map { Tile("saved", "${it.id}", it.name, listOf(plural(it.tracks.size), Home.names(it.tracks, 2)).filter { x -> x.isNotEmpty() }
        .joinToString(" · "), it.tracks, Home.mosaic(it.tracks)) }

    private fun build() {
        val all = Library.all
        val saved = savedTiles()
        val off = Library.offline.filter { it.value.state == 1 }.keys
        val today = LocalDate.now().toString()
        if (day.isNotEmpty() && day != today) seed = Random.nextLong()
        day = today
        val from = homeFrom
        building?.cancel()
        building = viewModelScope.launch {
            val r = withContext(Dispatchers.Default) {
                val use = Home.source(all, from, today)
                val best = Best.recaps(History.data(), all, History.month())
                val tiles = best.map { r -> r.songs.map { it.first }.let { l -> Tile("best", r.key, r.title, r.info, l, Home.mosaic(l)) } }
                val s = Home.shelves(use, saved, Quick.daily(use, today), off, layout, seed, System.currentTimeMillis(), heard(all), tiles)
                s to best
            }
            recaps = r.second
            shelves = r.first
            // nový měsíc nebo rok: jednou upozornit, že přehled vznikl
            val fresh = recaps.firstOrNull { it.key != History.month() && it.key > prefs.str("best_seen") }
            if (fresh != null) { prefs.put("best_seen", fresh.key.padEnd(7, '~')); Engine.message = "Je tu ${fresh.title}. Najdete ho na Domů a v Playlistech." }
        }
    }

    fun toggleFlow() {
        if (Engine.flow && Engine.current != null) return Engine.toggle()
        viewModelScope.launch { if (!Quick.flow()) Engine.message = "Proud potřebuje hudbu s vyplněným ID3 tagem" }
    }

    fun reroll() { seed = Random.nextLong(); build() }

    // --- texty ---
    var lyrics by mutableStateOf<Lyrics?>(null); private set
    var lyricsMsg by mutableStateOf(""); private set
    var lyricsOpen by mutableStateOf(prefs.bool("lyrics_open", false)); private set
    private var lyricsKey: Triple<String, String, String>? = null
    private var lyricsJob: Job? = null

    /** Vizualizace místo obalu, její druh, a co ukazuje malý displej. */
    var vizOpen by mutableStateOf(prefs.bool("viz_open", false)); private set
    var viz by mutableStateOf(prefs.str("viz", "bars").takeIf { k -> VIZ.any { it.first == k } } ?: "bars"); private set
    var vizFull by mutableStateOf(false)
    var lcdViz by mutableStateOf(prefs.str("lcd_viz", "bars")); private set

    fun pickVizOpen(x: Boolean) { vizOpen = x; prefs.put("viz_open", x) }
    fun nextViz() { viz = VIZ[(VIZ.indexOfFirst { it.first == viz } + 1) % VIZ.size].first; prefs.put("viz", viz) }
    fun nextLcd() { lcdViz = when (lcdViz) { "bars" -> "wave"; "wave" -> "off"; else -> "bars" }; prefs.put("lcd_viz", lcdViz) }

    fun showLyrics(x: Boolean) { lyricsOpen = x; prefs.put("lyrics_open", x) }

    fun song(): Triple<Track, String, String>? {
        val t = Engine.current ?: return null
        val a = Engine.onAir
        return if (t.live) Triple(t, a?.first.orEmpty(), a?.second.orEmpty()) else Triple(t, t.artist, t.title)
    }

    fun loadLyrics(again: Boolean = false) {
        val (t, artist, title) = song() ?: return
        val k = Triple(t.id, artist, title)
        if (k == lyricsKey && !again) return
        lyricsKey = k
        lyrics = null
        lyricsJob?.cancel()
        if (title.isEmpty()) { lyricsMsg = "Stanice neposílá název skladby, text proto nejde najít."; return }
        lyricsMsg = "Hledám text…"
        lyricsJob = viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { LyricsNet.find(t, artist, title) } }
            val l = r.getOrNull()
            // u rádia není známo, kde skladba právě je
            lyrics = if (l != null && t.live && l.synced) Lyrics(l.lines.map { Line(-1, it.text) }) else l
            lyricsMsg = when {
                r.isFailure -> { lyricsKey = null; "Databáze textů teď neodpovídá." }
                l == null -> if (artist.isEmpty()) "Text se nenašel. Skladba nemá vyplněného interpreta." else "Text k téhle skladbě se nenašel."
                l.lines.isEmpty() -> "Skladba beze slov"
                else -> ""
            }
        }
    }

    fun shiftLyrics(ms: Long) {
        val l = lyrics ?: return
        val (_, a, t) = song() ?: return
        lyrics = Lyrics(l.lines, l.instrumental, l.shift + ms)
        viewModelScope.launch(Dispatchers.IO) { LyricsNet.shift(a, t, l.shift + ms) }
        Engine.message = "Posun textu: %+.1f s".format((l.shift + ms) / 1000f)
    }

    // --- cloud ---
    var accounts by mutableStateOf(Clouds.all()); private set
    var account by mutableStateOf<Account?>(null); private set
    var path by mutableStateOf("/"); private set
    var entries by mutableStateOf<List<Entry>?>(null); private set
    var cloudError by mutableStateOf<String?>(null)
    var connecting by mutableStateOf(false); private set
    private var cloudJob: Job? = null

    fun openCloud(a: Account?, p: String = "/") {
        account = a
        path = p
        entries = null
        cloudError = null
        cloudJob?.cancel()
        if (a != null) cloudJob = viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Clouds.list(a, p).filter { it.dir && !it.name.startsWith(".") || isAudio(it.name) } } }
            entries = r.getOrDefault(emptyList())
            cloudError = r.exceptionOrNull()?.let { it.message ?: "$it" }
        }
    }

    fun addDav(name: String, url: String, user: String, password: String, done: () -> Unit) {
        connecting = true
        cloudError = null
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Clouds.addDav(name, url, user, password) } }
            connecting = false
            r.onSuccess { accounts = Clouds.all(); done(); openCloud(it); History.sync(true) }.onFailure { cloudError = it.message ?: "$it" }
        }
    }

    private var oneJob = 0
    /** Přihlášení v prohlížeči: pCloud nebo OneDrive. */
    fun addWeb(pcloud: Boolean, open: (String) -> Unit) {
        val me = ++oneJob
        connecting = true
        cloudError = null
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching {
                val go = { u: String -> App.ui { open(u) } }
                if (pcloud) Clouds.connectPcloud(go) { me != oneJob } else Clouds.connectOne(null, go) { me != oneJob }
            } }
            if (me != oneJob) return@launch
            connecting = false
            r.onSuccess { accounts = Clouds.all(); openCloud(it); History.sync(true) }.onFailure { e -> e.message?.takeIf { it.isNotEmpty() }?.let { cloudError = it } }
        }
    }

    /** Společná historie poslechu. OneDrive potřebuje jednou povolit vlastní složku aplikace. */
    fun pickHistory(a: Account?, open: (String) -> Unit) {
        if (a == null || a.type != "onedrive" || a.write) return History.pick(a?.id ?: History.OFF)
        val me = ++oneJob
        connecting = true
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Clouds.connectOne(a, { u -> App.ui { open(u) } }) { me != oneJob } } }
            if (me != oneJob) return@launch
            connecting = false
            accounts = Clouds.all()
            r.onSuccess { History.pick(a.id) }.onFailure { e -> e.message?.takeIf { it.isNotEmpty() }?.let { Engine.message = it } }
        }
    }

    // --- měsíční a roční přehledy ---
    var recaps by mutableStateOf<List<Best.Recap>>(emptyList()); private set
    val bestTiles get() = recaps.map { r -> Tile("best", r.key, r.title, r.info, r.songs.map { it.first }, Home.mosaic(r.songs.map { it.first })) }

    fun cancelOne() { oneJob++; connecting = false }

    fun removeAccount(a: Account) = viewModelScope.launch {
        openCloud(null)
        withContext(Dispatchers.IO) {
            Library.cancel()
            Clouds.remove(a.id)
            App.db.removeSrc(a.id)
            Library.load()
        }
        accounts = Clouds.all()
        History.sync(true)
    }

    fun toggleRoot(a: Account, p: String) {
        val on = p in a.roots
        val n = a.copy(roots = if (on) a.roots - p else a.roots.filter { !it.startsWith("$p/") } + p)
        Clouds.save(n)
        accounts = Clouds.all()
        if (account?.id == a.id) account = n
        Engine.message = if (on) "Složka už v knihovně nebude" else "Složka se přidává do knihovny, může to chvíli trvat"
        Library.cancel()
        viewModelScope.launch {
            withContext(Dispatchers.IO) { if (n.roots.isEmpty()) { App.db.removeSrc(a.id); Library.load() } }
            snapshotFlow { Library.scanning }.first { !it }
            Library.scan(hasPermission())
        }
    }

    /** Všechny skladby ve složce i podsložkách. */
    fun whole(a: Account, p: String, use: (List<Track>) -> Unit) {
        Engine.message = "Načítám složku…"
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val out = ArrayList<Track>()
                    val todo = ArrayDeque(listOf(p))
                    while (todo.isNotEmpty() && out.size < 2000) {
                        val d = todo.removeFirst()
                        val l = Clouds.list(a, d)
                        l.filter { !it.dir && isAudio(it.name) }.forEach { e -> out += Library.by[Clouds.trackId(a.id, e.path)] ?: Library.remote(a, d, e) }
                        todo.addAll(0, l.filter { it.dir && !it.name.startsWith(".") }.map { it.path })
                    }
                    out
                }
            }
            r.onSuccess { Engine.message = null; if (it.isEmpty()) Engine.message = "Ve složce není žádná hudba" else use(it) }
                .onFailure { Engine.message = it.message }
        }
    }

    // --- rádia ---
    var stations by mutableStateOf<List<Station>>(emptyList()); private set
    var favs by mutableStateOf(Radio.favorites()); private set
    var radioCc by mutableStateOf(prefs.str("radio_cc", "CZ"))
    var radioTag by mutableStateOf("")
    var radioOrder by mutableStateOf("clickcount")
    var radioFav by mutableStateOf(false)
    var radioBusy by mutableStateOf(false); private set
    var radioMsg by mutableStateOf(""); private set
    var radioMore by mutableStateOf(false); private set
    private var radioJob: Job? = null

    var radioFor: String? = null; private set

    fun loadRadio(q: String = query, more: Boolean = false) {
        radioFor = q
        radioJob?.cancel()
        prefs.put("radio_cc", radioCc)
        radioJob = viewModelScope.launch {
            if (!more) delay(250)
            radioBusy = true
            val r = withContext(Dispatchers.IO) { runCatching { Radio.search(q, radioCc, radioTag, radioOrder, if (more) stations.size else 0) } }
            radioBusy = false
            r.onSuccess { l ->
                stations = if (more) (stations + l).distinctBy { it.url } else l
                radioMore = l.size >= 80
                radioMsg = if (stations.isEmpty()) "Nic nenalezeno" else ""
            }.onFailure {
                if (!more) stations = Radio.builtin.filter { s -> fold(q) in fold(s.name + s.tags) }
                radioMore = false
                radioMsg = "Databáze rádií neodpovídá, ukazuju vestavěný seznam."
            }
        }
    }

    fun playStation(s: Station) {
        Engine.play(listOf(s.track()))
        viewModelScope.launch(Dispatchers.IO) { Radio.click(s.id) }
    }

    fun star(s: Station) { Radio.toggle(s); favs = Radio.favorites() }

    // --- playlisty ---
    private fun db(f: (Db) -> Unit) { viewModelScope.launch(Dispatchers.IO) { f(App.db); Library.load(); Share.listsChanged() } }
    fun newList(name: String, l: List<Track>) = db { d -> d.setList(d.newList(name.trim().ifEmpty { "Playlist" }), l) }
    fun addToList(id: Long, l: List<Track>) = db { d -> Library.saved.firstOrNull { it.id == id }?.let { d.setList(id, it.tracks + l) } }
    fun setList(id: Long, l: List<Track>) = db { it.setList(id, l) }
    fun renameList(id: Long, n: String) = db { it.renameList(id, n.trim()) }
    fun deleteList(id: Long) = db { it.deleteList(id) }

    fun permission() {
        val ok = hasPermission()
        if (ok && !allowed) Library.scan(true)
        allowed = ok
    }

    fun back(): Boolean = when {
        settingsOpen -> { settingsOpen = false; true }
        playerOpen -> { playerOpen = false; true }
        stack.isNotEmpty() -> { stack.removeAt(stack.lastIndex); true }
        query.isNotEmpty() -> { query = ""; true }
        tab == 3 && account != null -> { if (path == "/") openCloud(null) else openCloud(account, "/" + path.trim('/').substringBeforeLast('/', "")); true }
        tab != 0 -> { tab = 0; true }
        else -> false
    }

    init {
        viewModelScope.launch {
            Library.load()
            snapshotFlow { Library.ready }.first { it }
            if (crash == null) {
                Engine.restore()
                Library.scan(allowed)
                if (Library.offline.values.any { it.state == 0 }) Offline.start()
            }
            launch { snapshotFlow { Synced.version }.collect { if (it > 0) reread() } }
            History.sync()
            launch { snapshotFlow { listOf(Library.all, Library.saved, Library.offline, History.version) }.collectLatest { delay(120); build() } }
            launch { while (true) { delay(30_000); if (day.isNotEmpty() && day != LocalDate.now().toString()) build() } }
        }
    }
}
