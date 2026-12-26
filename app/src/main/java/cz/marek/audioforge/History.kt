package cz.marek.audioforge

import android.net.ConnectivityManager
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.time.YearMonth
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/**
 * Historie poslechu po měsících. Každé zařízení píše jen svůj soubor historie-<zařízení>-<rok>.json a čte všechny,
 * takže se v cloudu nic nepřepíše. Stejné soubory používá AudioForge pro počítač.
 */
object History {
    /** Složka v cloudu; na OneDrivu má aplikace svou, Aplikace/AudioForge. */
    const val DIR = "Databáze/audioforge"
    /** Do verze 1.6.0. */
    const val OLD_DIR = "AudioForge"
    private val NAME = Regex("historie-([A-Za-z0-9]+)-(\\d{4})\\.json")
    private val prefs get() = App.prefs
    private val dir by lazy { File(App.ctx.filesDir, "historie").apply { mkdirs() } }
    private val mine = HashMap<String, HashMap<String, Best.Song>>()        // měsíc → skladba
    private var loaded = false
    private var synced = 0L
    private val lock = Mutex()

    /** Roste s každou změnou, podle toho se překreslí Domů. */
    var version by mutableStateOf(0); private set
    var account by mutableStateOf(App.prefs.str("hist_acc")); private set
    var status by mutableStateOf(""); private set

    val device: String get() = prefs.str("hist_id").ifEmpty { UUID.randomUUID().toString().take(8).also { prefs.put("hist_id", it) } }
    private fun name(year: String) = "historie-$device-$year.json"
    fun month(): String = YearMonth.now().toString()

    private fun parse(s: String): Map<String, List<Best.Song>> {
        val out = HashMap<String, List<Best.Song>>()
        val o = JSONObject(s).optJSONObject("months") ?: return out
        for (m in o.keys()) {
            val a = o.optJSONArray(m) ?: continue
            out[m] = (0 until a.length()).mapNotNull { a.optJSONArray(it) }.map { Best.Song(it.optString(0), it.optString(1), it.optString(2), it.optInt(3), it.optLong(4)) }
                .filter { it.title.isNotEmpty() && it.n > 0 }
        }
        return out
    }

    @Synchronized
    private fun load() {
        if (loaded) return
        loaded = true
        dir.listFiles().orEmpty().filter { NAME.matchEntire(it.name)?.groupValues?.get(1) == device }.forEach { f ->
            runCatching { parse(f.readText()) }.getOrNull()?.forEach { (m, l) -> mine[m] = l.associateByTo(HashMap()) { Best.key(it.artist, it.title) } }
        }
    }

    @Synchronized
    private fun write(year: String) {
        val o = JSONObject()
        mine.filterKeys { it.startsWith(year) }.toSortedMap().forEach { (m, l) ->
            o.put(m, JSONArray(l.values.map { JSONArray().put(it.artist).put(it.title).put(it.album).put(it.n).put(it.sec) }))
        }
        val s = JSONObject().put("v", 1).put("device", "${Build.MANUFACTURER} ${Build.MODEL}").put("months", o).toString()
        val tmp = File(dir, name(year) + ".tmp")
        tmp.writeText(s)
        tmp.renameTo(File(dir, name(year)))
        prefs.put("hist_dirty", (prefs.str("hist_dirty").split(',').toSet() + year).filter { it.isNotEmpty() }.joinToString(","))
    }

    @Synchronized
    private fun add(t: Track, n: Int, sec: Long) {
        load()
        val m = month()
        val l = mine.getOrPut(m) { HashMap() }
        val k = Best.key(t.artist, t.title)
        val s = l[k] ?: if (n == 0) return else Best.Song(t.artist, t.title, t.album, 0, 0)
        l[k] = s.copy(n = s.n + n, sec = s.sec + sec)
        write(m.take(4))
    }

    /** Skladba se započítala; [ms] = kolik z ní zatím opravdu hrálo. */
    fun played(t: Track, ms: Long) = later(t) { add(t, 1, ms / 1000); App.ui { version++ }; sync() }

    /** Zbytek poslechu po započítání. */
    fun more(t: Track, ms: Long) = later(t) { add(t, 0, ms / 1000) }

    private fun later(t: Track, f: () -> Unit) {
        if (!t.live && t.artist.isNotEmpty() && t.title.isNotEmpty()) App.scope.launch(Dispatchers.IO) { runCatching(f) }
    }

    /** Měsíce ze všech zařízení. */
    @Synchronized
    fun data(): Map<String, List<Best.Song>> {
        load()
        val out = HashMap<String, ArrayList<Best.Song>>()
        mine.forEach { (m, l) -> out.getOrPut(m) { ArrayList() } += l.values }
        dir.listFiles().orEmpty().filter { f -> NAME.matchEntire(f.name)?.let { it.groupValues[1] != device } == true }.forEach { f ->
            runCatching { parse(f.readText()) }.getOrNull()?.forEach { (m, l) -> out.getOrPut(m) { ArrayList() } += l }
        }
        return out
    }

    /** Nic se tu ještě neposlouchalo. */
    @Synchronized
    fun untouched(): Boolean { load(); return mine.values.all { it.isEmpty() } }

    /** Kam se historie ukládá: vybraný účet, jinak ten připojený; pCloud má přednost před OneDrivem a WebDAVem, stejně jako na počítači. */
    fun target(l: List<Account> = Clouds.all()): Account? {
        if (account == OFF) return null
        l.firstOrNull { it.id == account }?.let { return it }
        return l.filter { it.type != "onedrive" || it.write }.minByOrNull { if (it.type == "pcloud" || "pcloud.com" in it.url) 0 else if (it.type == "onedrive") 1 else 2 }
    }

    const val OFF = "off"

    fun pick(id: String) {
        account = id
        prefs.put("hist_acc", id)
        status = ""
        sync(true)
    }

    /** Jiný cloud než minule: nahraje se do něj všechno znovu a cizí soubory z toho starého se zahodí. */
    private fun moved(id: String): Boolean {
        if (prefs.str("hist_used") == id) return false
        prefs.put("hist_used", id)
        Share.forget()
        dir.listFiles().orEmpty().forEach { f -> NAME.matchEntire(f.name)?.let { if (it.groupValues[1] != device) f.delete() } }
        prefs.put("hist_dirty", dir.listFiles().orEmpty().mapNotNull { NAME.matchEntire(it.name)?.groupValues?.get(2) }.distinct().joinToString(","))
        return true
    }

    /** Nahraje vlastní změny a stáhne soubory ostatních zařízení. Bez [now] nejvýš jednou za [wait]. */
    fun sync(now: Boolean = false, wait: Long = 900_000) {
        if (!now && System.currentTimeMillis() - synced < wait) return
        if (!now && App.ctx.getSystemService(ConnectivityManager::class.java)?.activeNetwork == null) return
        synced = System.currentTimeMillis()
        App.scope.launch(Dispatchers.IO) {
            lock.withLock {
                val a = target()
                val other = moved(a?.id.orEmpty())
                if (a == null) return@withLock App.ui { if (other) version++; status = "" }
                if (now) App.ui { status = "Synchronizuji…" }
                val r = runCatching { exchange(a, Clouds.historyList(a)) }
                App.ui {
                    if (other || r.getOrDefault(false)) version++
                    status = r.exceptionOrNull()?.let { "Nepovedlo se: ${it.message ?: it}" } ?: "${a.name}: synchronizováno, zařízení: ${1 + others()}"
                }
            }
        }
    }

    private fun others() = dir.listFiles().orEmpty().mapNotNull { NAME.matchEntire(it.name)?.groupValues?.get(1) }.filter { it != device }.distinct().size

    private suspend fun exchange(a: Account, there: List<Entry>): Boolean {
        load()
        val dirty = prefs.str("hist_dirty").split(',').filter { it.isNotEmpty() }
        for (y in dirty) {
            val f = File(dir, name(y))
            if (!f.exists()) continue
            val b = synchronized(this) { prefs.put("hist_dirty", prefs.str("hist_dirty").split(',').filter { it.isNotEmpty() && it != y }.joinToString(",")); f.readBytes() }
            try { Clouds.historyPut(a, name(y), b) } catch (e: Exception) {
                synchronized(this) { prefs.put("hist_dirty", (prefs.str("hist_dirty").split(',').toSet() + y).filter { it.isNotEmpty() }.joinToString(",")) }
                throw e
            }
        }
        var changed = false
        val year = month().take(4).toInt()
        for (e in there) {
            val (dev, y) = NAME.matchEntire(e.name)?.destructured ?: continue
            if (dev == device || e.size > 20_000_000) continue
            val f = File(dir, e.name)
            if (f.exists() && f.length() == e.size && y.toInt() < year - 1) continue
            val b = Clouds.historyGet(a, e.name)
            if (f.exists() && f.readBytes().contentEquals(b)) continue
            if (runCatching { parse(String(b)) }.isFailure) continue        // poškozený soubor jiného zařízení ostatní nezdrží
            f.writeBytes(b)
            changed = true
        }
        return Share.exchange(a, there) || changed
    }
}
