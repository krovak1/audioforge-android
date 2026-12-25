package cz.marek.audioforge

import android.content.ContentUris
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Build
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Hudební knihovna: soubory v telefonu a vybrané složky v cloudech. Seznam je celý v paměti. */
object Library {
    var all by mutableStateOf<List<Track>>(emptyList()); private set
    var by by mutableStateOf<Map<String, Track>>(emptyMap()); private set
    var saved by mutableStateOf<List<Db.Saved>>(emptyList()); private set
    var favs by mutableStateOf<List<Track>>(emptyList()); private set
    var offline by mutableStateOf<Map<String, Db.Off>>(emptyMap()); private set
    var ready by mutableStateOf(false); private set
    var status by mutableStateOf(""); private set
    var scanning by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null)
    private var job: Job? = null
    private val lock = Mutex()

    suspend fun load() = lock.withLock {
        val (l, f) = Share.markFavs(App.db.tracks())
        val m = l.associateBy { it.id }
        val s = App.db.lists(m)
        val o = App.db.offline().associateBy { it.id }
        App.ui { all = l; by = m; saved = s; favs = f; offline = o; ready = true; Widgets.changed() }
    }

    fun reload() { App.scope.launch(Dispatchers.IO) { load() } }

    fun offlineFile(id: String): String? = offline[id]?.takeIf { it.state == 1 }?.file

    fun cancel() { job?.cancel() }

    fun scan(permission: Boolean) {
        if (scanning) return
        scanning = true
        error = null
        job = App.scope.launch(Dispatchers.IO) {
            try {
                if (permission) { say("Hledám hudbu v telefonu…"); phone() }
                for (a in Clouds.all()) if (a.roots.isNotEmpty()) try {
                    cloud(a)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    App.ui { error = "${a.name}: ${e.message}" }
                }
                load()
                tags()
            } catch (_: CancellationException) {
            } catch (e: Exception) {
                App.ui { error = e.message ?: e.toString() }
            } finally {
                runCatching { load() }          // až s novou hudbou je hotovo; po zrušení se nenačítá
                App.ui { scanning = false; status = "" }
            }
        }
    }

    private fun say(s: String) = App.ui { status = s }

    private fun phone() {
        val r = Build.VERSION.SDK_INT >= 30
        val m = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val cols = listOf("_id", "title", "artist", "album", "duration", "track", "year", "_size", "date_modified", "date_added", "_display_name",
            if (Build.VERSION.SDK_INT >= 29) "relative_path" else "_data") + if (r) listOf("genre", "album_artist") else emptyList()
        val out = ArrayList<Track>()
        App.ctx.contentResolver.query(m, cols.toTypedArray(), "is_music!=0", null, null)?.use { c ->
            fun s(i: Int) = (if (c.isNull(i)) "" else c.getString(i)).let { if (it == "<unknown>") "" else it }
            while (c.moveToNext()) {
                val file = s(10)
                val (ga, gt, gn) = guess(file)
                val dir = s(11).let { if (r || Build.VERSION.SDK_INT >= 29) it.trimEnd('/') else it.substringBeforeLast('/') }
                val title = s(1)
                val bare = title.isEmpty() || title == file.substringBeforeLast('.')    // Android bez značek dá do názvu jméno souboru
                val n = c.getInt(5)
                out += Track(ContentUris.withAppendedId(m, c.getLong(0)).toString(), title = if (bare) gt else title,
                    artist = s(2).ifEmpty { ga }, album = s(3).let { if (bare && it == dir.substringAfterLast('/')) "" else it },
                    albumArtist = if (r) s(13) else "", duration = c.getLong(4), trackNo = (n % 1000).takeIf { it > 0 } ?: if (bare) gn else 0,
                    discNo = n / 1000, year = c.getInt(6).takeIf { it > 0 }?.toString().orEmpty(), genre = if (r) Id3.genreName(s(12)) else "",
                    dir = dir, size = c.getLong(7), mtime = c.getLong(8) * 1000, added = c.getLong(9) * 1000, bare = bare || s(2).isEmpty())
            }
        } ?: return
        merge(Track.LOCAL, out)
    }

    /** Zapíše nové a změněné, odebere smazané. */
    private fun merge(src: String, found: List<Track>) {
        val old = App.db.tracks().filter { it.src == src }.associateBy { it.id }
        App.db.put(found.filter { t -> old[t.id].let { it == null || it.size != t.size || it.mtime != t.mtime || t.tagged && (it.search != t.search || it.bare != t.bare) } })
        App.db.remove(old.keys - found.map { it.id }.toSet())
    }

    private suspend fun cloud(a: Account) = coroutineScope {
        val found = ArrayList<Track>()
        var todo = a.roots.toList()
        val n = AtomicInteger()
        while (todo.isNotEmpty()) {
            say("${a.name}: prohledávám složky, ${n.get()} skladeb")
            val next = ArrayList<String>()
            for (part in todo.chunked(4)) {
                val lists = part.map { d -> async(Dispatchers.IO) { d to Clouds.list(a, d) } }.awaitAll()
                for ((d, l) in lists) for (e in l) {
                    if (e.dir) { if (!e.name.startsWith(".")) next += e.path }
                    else if (isAudio(e.name)) { found += remote(a, d, e); n.incrementAndGet() }
                }
                say("${a.name}: prohledávám složky, ${n.get()} skladeb")
            }
            todo = next
        }
        merge(a.id, found.distinctBy { it.id })
    }

    /** Skladba z cloudu, než se přečtou značky: interpret a název ze souboru, album ze složky. */
    fun remote(a: Account, dir: String, e: Entry): Track {
        val (ar, t, no) = guess(e.name)
        return Track(Clouds.trackId(a.id, e.path), a.id, t, ar, if (dir.trim('/').isEmpty() || dir in a.roots) "" else dir.substringAfterLast('/'),
            trackNo = no, dir = dir, size = e.size, mtime = e.mtime, tagged = false)
    }

    /** Značky skladeb z cloudu na pozadí. Přerušené čtení příště pokračuje. */
    private suspend fun tags() = coroutineScope {
        val todo = App.db.tracks().filter { !it.tagged }
        var done = 0
        var bad = 0
        for (part in todo.chunked(24)) {
            if (!isActive) return@coroutineScope
            say("Čtu značky z cloudu ${done}/${todo.size}")
            val r = part.chunked(6).map { c -> async(Dispatchers.IO) { c.mapNotNull { t -> runCatching { read(t) }.onFailure { if (it is CancellationException) throw it }.getOrNull() } } }
                .awaitAll().flatten()
            App.db.put(r)
            done += part.size
            bad = if (r.isEmpty()) bad + 1 else 0
            if (bad >= 3) throw CloudError("Čtení značek z cloudu se nedaří, zkusím to příště.")
            if (done % 240 == 0) load()
        }
    }

    fun read(t: Track): Track {
        val b = CloudBytes(t.id, t.size)
        if (t.id.endsWith(".mp3", true)) {
            val i = Id3(b)
            return t.copy(title = i.title.ifEmpty { t.title }, artist = i.artist.ifEmpty { if (i.title.isEmpty()) t.artist else "" }.ifEmpty { t.artist },
                album = i.album.ifEmpty { t.album }, albumArtist = i.albumArtist, genre = i.genre, year = i.year,
                trackNo = i.trackNo.takeIf { it > 0 } ?: t.trackNo, discNo = i.discNo, duration = i.duration(), tagged = true, bare = i.title.isEmpty() || i.artist.isEmpty())
        }
        return retriever(b) { r ->
            fun g(k: Int) = r.extractMetadata(k)?.trim().orEmpty()
            fun n(k: Int) = g(k).takeWhile { it.isDigit() }.toIntOrNull() ?: 0
            t.copy(title = g(MediaMetadataRetriever.METADATA_KEY_TITLE).ifEmpty { t.title }, artist = g(MediaMetadataRetriever.METADATA_KEY_ARTIST).ifEmpty { t.artist },
                album = g(MediaMetadataRetriever.METADATA_KEY_ALBUM).ifEmpty { t.album }, albumArtist = g(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST),
                genre = Id3.genreName(g(MediaMetadataRetriever.METADATA_KEY_GENRE)), year = Regex("\\d{4}").find(g(MediaMetadataRetriever.METADATA_KEY_YEAR)
                    .ifEmpty { g(MediaMetadataRetriever.METADATA_KEY_DATE) })?.value.orEmpty(),
                trackNo = n(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER).takeIf { it > 0 } ?: t.trackNo,
                discNo = n(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER),
                duration = g(MediaMetadataRetriever.METADATA_KEY_DURATION).toLongOrNull() ?: 0, tagged = true,
                bare = g(MediaMetadataRetriever.METADATA_KEY_TITLE).isEmpty() || g(MediaMetadataRetriever.METADATA_KEY_ARTIST).isEmpty())
        }
    }

    fun <T> retriever(b: Bytes, f: (MediaMetadataRetriever) -> T): T {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(object : MediaDataSource() {
                override fun getSize() = b.size
                override fun close() {}
                override fun readAt(pos: Long, buf: ByteArray, off: Int, n: Int): Int {
                    if (pos >= b.size) return -1
                    val d = b.read(pos, n)
                    d.copyInto(buf, off)
                    return if (d.isEmpty()) -1 else d.size
                }
            })
            return f(r)
        } finally {
            runCatching { r.release() }
        }
    }
}
