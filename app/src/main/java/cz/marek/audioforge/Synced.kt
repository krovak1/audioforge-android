package cz.marek.audioforge

import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Společné nastavení mobilu a počítače a záloha ostatního nastavení telefonu. Každé zařízení píše do složky AudioForge jen svůj soubor
 * nastaveni-<zařízení>.json: shared = {klíč: [čas změny, hodnota]} platí všude a vyhrává novější, backup je pro obnovu po čisté instalaci
 * na stejném druhu zařízení. Hesla, tokeny ani účty v něm nikdy nejsou. Stejný formát má verze pro počítač (shared_settings.py).
 */
object Synced {
    private const val KIND = "nastaveni"
    private val prefs get() = App.prefs
    private val lock = Any()

    /** Společný název a klíč v telefonu. */
    private val KEYS = mapOf("home" to "home", "view" to "view", "tags" to "id3", "go_on" to "go_on", "lyrics_net" to "lyrics_net")
    private val DEFAULTS = mapOf("home" to "", "view" to "grid", "tags" to "0", "go_on" to "true", "lyrics_net" to "true")
    private val WATCH = KEYS.values + "radio_fav"

    /** Co se zálohuje jen pro telefon, a jaký to má typ. */
    private val BACKUP = mapOf<String, Any>("theme" to "", "home_from" to "", "fade" to 0, "fade_albums" to true, "eq" to "", "eq_on" to false, "bass" to 0,
        "wifi_only" to true, "viz" to "", "viz_open" to true, "lcd_viz" to "", "lyrics_open" to true, "song_sort" to 0, "lib_part" to 0, "radio_cc" to "")

    class Device(val name: String, val pc: Boolean, val ts: Long)
    var devices by mutableStateOf<List<Device>>(emptyList()); private set
    /** Je v cloudu záloha z telefonu? Název zařízení, ze kterého je. */
    var backup by mutableStateOf<String?>(null); private set
    /** Roste, když se nastavení převzalo odjinud; podle toho se obrazovka načte znovu. */
    var version by mutableStateOf(0); private set
    /** Přibyly složky z cloudu, knihovna se má projít. */
    var rescan = false

    // --- převod hodnot ---
    private fun text(l: List<Home.Sec>) = l.joinToString("\n") { (if (it.on) "+" else "-") + it.id }
    private fun secs(s: String?) = s.orEmpty().lines().filter { it.length > 1 }.map { Home.Sec(it.drop(1), it[0] == '+') }

    private fun json(k: String, v: String?): Any = when {
        v == null -> JSONObject.NULL
        k == "home" -> JSONArray(secs(v).map { JSONObject().put("id", it.id).put("on", it.on) })
        k == "tags" -> v.toInt()
        k == "go_on" || k == "lyrics_net" -> v == "true"
        k.startsWith(Shared.RADIO) -> JSONObject(v)
        else -> v
    }

    /** Hodnota z cizího souboru jako text; výjimka, když nedává smysl. */
    private fun clean(k: String, v: Any?): String? = when {
        k == "home" -> (v as JSONArray).let { a -> text((0 until minOf(a.length(), 200)).map { a.getJSONObject(it) }
            .map { Home.Sec(it.getString("id").also { x -> require(x.isNotEmpty() && '\n' !in x) }, it.optBoolean("on")) }.distinctBy { it.id }) }
        k == "view" -> (v as String).also { x -> require(VIEWS.any { it.first == x }) }
        k == "tags" -> (v as Int).also { require(it in 0..2) }.toString()
        k == "go_on" || k == "lyrics_net" -> (v as Boolean).toString()
        k.startsWith(Shared.RADIO + "http") -> if (v == null || v == JSONObject.NULL) null else (v as JSONObject).also { require(it.getString("name").isNotEmpty()) }.toString()
        else -> throw IllegalArgumentException(k)
    }

    private fun parse(o: JSONObject?): Map<String, Shared.Opt> {
        val s = o?.optJSONObject("shared") ?: return emptyMap()
        return s.keys().asSequence().mapNotNull { k -> runCatching { s.getJSONArray(k).let { k to Shared.Opt(it.getLong(0), clean(k, it.opt(1))) } }.getOrNull() }.toMap()
    }

    // rádio má na počítači jiné názvy položek
    private fun station(s: Station) = JSONObject().put("id", s.id).put("name", s.name).put("url", s.url).put("tags", s.tags).put("logo", s.logo)
        .put("country", s.country).put("cc", s.cc).put("codec", s.codec).put("bitrate", s.bitrate)
    private fun station(url: String, o: JSONObject) = Station(o.optString("id"), o.optString("name").take(120), url, o.optString("tags"), o.optString("logo"),
        o.optString("cc"), o.optString("country"), o.optString("codec"), o.optInt("bitrate"))

    private fun home() = prefs.objects("home").map { Home.Sec(it.optString("id"), it.optBoolean("on")) }.filter { it.id.isNotEmpty() }

    private fun current(): Map<String, String?> = mapOf("home" to text(home()), "view" to prefs.str("view", "grid"), "tags" to "${prefs.int("id3", 0)}",
        "go_on" to "${prefs.bool("go_on", true)}", "lyrics_net" to "${prefs.bool("lyrics_net", true)}") + Radio.favorites().associate { Shared.RADIO + it.url to station(it).toString() }

    /** Uloží pořadí Domů; řady, které zná jen počítač, v něm zůstanou. */
    fun saveHome(l: List<Home.Sec>) = prefs.put("home", Shared.keep(home(), l).map { JSONObject().put("id", it.id).put("on", it.on) })

    // --- vlastní soubor ---
    private fun own() = File(Share.dir, Share.own(KIND))
    private fun mine() = own().takeIf { it.exists() }?.let(Share::read)

    /** Cloud bez jména a hesla: podle něj se po nové instalaci pozná, ke kterému účtu složky patří. */
    private fun cloud(a: Account): String {
        val u = Uri.parse(a.url)
        return if (a.type == "onedrive") "onedrive" else if (a.type == "pcloud" || u.host.orEmpty().endsWith("pcloud.com")) "pcloud" else "dav:${u.host}${u.path.orEmpty().trimEnd('/')}"
    }

    private fun waiting(): List<Pair<String, String>> = runCatching { pairs(JSONArray(prefs.str("roots_back", "[]"))) }.getOrDefault(emptyList())
    private fun pairs(a: JSONArray) = (0 until a.length()).mapNotNull { a.optJSONArray(it) }.filter { it.length() == 2 }.map { it.getString(0) to it.getString(1) }
    private fun json(l: List<Pair<String, String>>) = JSONArray(l.map { JSONArray().put(it.first).put(it.second) })

    private fun write(state: Map<String, Shared.Opt>) {
        val b = JSONObject()
        val all = prefs.p.all
        for ((k, d) in BACKUP) all[k]?.takeIf { it::class == d::class }?.let { b.put(k, it) }
        b.put("roots", json(Clouds.all().flatMap { a -> a.roots.map { cloud(a) to it } } + waiting()))
        val s = JSONObject()
        state.toSortedMap().forEach { (k, x) -> s.put(k, JSONArray().put(x.ts).put(json(k, x.v))) }
        val old = mine()
        if (old != null && old.optJSONObject("shared")?.toString() == s.toString() && old.optJSONObject("backup")?.toString() == b.toString()) return
        Share.write(Share.own(KIND), Share.head().put("ts", System.currentTimeMillis()).put("shared", s).put("backup", b))
    }

    // --- změny v telefonu ---
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, k -> if (k in WATCH) note() }
    fun watch() = prefs.p.registerOnSharedPreferenceChangeListener(listener)

    /** Čas změny se zapíše hned, aby ji nepřebila starší změna odjinud, a za chvíli se pošle. */
    private fun note() {
        App.scope.launch(Dispatchers.IO) {
            if (!prefs.bool("set_synced", false)) return@launch
            val changed = synchronized(lock) {
                val was = parse(mine())
                val m = Shared.merge(current(), was, emptyList(), System.currentTimeMillis(), DEFAULTS)
                write(m.state)
                m.state != was
            }
            if (changed) Share.listsChanged()
        }
    }

    // --- sloučení ---
    /** Sloučí stažené soubory a připraví vlastní; volat mimo hlavní vlákno. */
    fun exchange() = synchronized(lock) {
        var took = false
        if (!prefs.bool("set_synced", false)) {
            if (Clouds.all().all { it.roots.isEmpty() } && History.untouched()) took = restore()
            prefs.put("set_synced", true)
        }
        took = roots() || took
        val now = System.currentTimeMillis()
        val m = Shared.merge(current(), parse(mine()), Share.others(KIND).map(::parse), now, DEFAULTS)
        val st = LinkedHashMap(m.state)
        val take = LinkedHashMap(m.take)
        take["home"]?.let { h ->
            val full = text(Shared.keep(home(), secs(h)))       // řady, které počítač nezná, se mu vrátí
            if (full != h) st["home"] = Shared.Opt(maxOf(now, st.getValue("home").ts + 1), full)
            take["home"] = full
        }
        if (take.isNotEmpty()) apply(take)
        write(st)
        look()
        if (took || take.isNotEmpty()) App.ui { version++ }
    }

    private fun apply(take: Map<String, String?>) {
        for ((k, v) in take) when (k) {
            "home" -> prefs.put("home", secs(v).map { JSONObject().put("id", it.id).put("on", it.on) })
            "view" -> prefs.put("view", v!!)
            "tags" -> prefs.put("id3", v!!.toInt())
            "go_on", "lyrics_net" -> prefs.put(k, v == "true")
        }
        val rad = take.filterKeys { it.startsWith(Shared.RADIO) }.mapKeys { it.key.removePrefix(Shared.RADIO) }
        if (rad.isEmpty()) return
        val l = Radio.favorites().filter { it.url !in rad || rad[it.url] != null }
        prefs.put("radio_fav", (l + rad.filter { (u, v) -> v != null && l.none { it.url == u } }.map { (u, v) -> station(u, JSONObject(v!!)) }).map { it.json() })
    }

    // --- záloha a přehled zařízení ---
    private fun saved() = Share.others(KIND).filter { it.optString("type") == "android" && it.optJSONObject("backup") != null }.maxByOrNull { it.optLong("ts") }

    /** Převezme nejnovější zálohu z telefonu. Složky z cloudu se vrátí, jakmile je připojený jejich účet. */
    private fun restore(): Boolean {
        val b = saved()?.getJSONObject("backup") ?: return false
        val e = prefs.p.edit()
        for ((k, d) in BACKUP) when (val v = b.opt(k)) {
            is Boolean -> if (d is Boolean) e.putBoolean(k, v)
            is Int -> if (d is Int) e.putInt(k, v)
            is String -> if (d is String) e.putString(k, v)
        }
        e.putString("daily", "{}").apply()
        b.optJSONArray("roots")?.let { prefs.put("roots_back", json(pairs(it)).toString()) }
        return true
    }

    private fun roots(): Boolean {
        val l = waiting()
        if (l.isEmpty()) return false
        val (ok, wait) = l.partition { (c, _) -> Clouds.all().any { cloud(it) == c } }
        for ((c, p) in ok) {
            val a = Clouds.all().first { cloud(it) == c }
            if (p !in a.roots) { Clouds.save(a.copy(roots = a.roots + p)); rescan = true }
        }
        prefs.put("roots_back", json(wait).toString())
        return ok.isNotEmpty()
    }

    /** Obnovení na přání z Nastavení. */
    fun restoreNow() {
        App.scope.launch(Dispatchers.IO) {
            val ok = synchronized(lock) { restore().also { roots() } }
            App.ui {
                if (ok) version++
                Engine.message = if (ok) "Nastavení je obnovené ze zálohy" else "Záloha nastavení v cloudu není"
            }
        }
    }

    /** Ostatní zařízení od naposledy změněného. Po nové instalaci má stejný přístroj víc souborů, ukáže se jednou. */
    fun look() {
        val me = "${Build.MANUFACTURER} ${Build.MODEL}"
        val l = Share.allOthers().filter { it.optString("device").isNotEmpty() && !(it.optString("device") == me && it.optString("type") == "android") }
            .groupBy { it.optString("device") to (it.optString("type") == "pc") }.map { (k, v) -> Device(k.first, k.second, v.maxOf { it.optLong("ts") }) }.sortedByDescending { it.ts }
        val b = saved()?.optString("device")
        App.ui { devices = l; backup = b }
    }
}
