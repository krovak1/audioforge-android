package cz.marek.audioforge

import android.net.Uri
import java.io.File
import kotlin.math.abs
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/** Texty skladeb: značky v souboru, .lrc vedle skladby v cloudu, databáze LRCLIB (zdarma, bez klíče). */
object LyricsNet {
    private const val API = "https://lrclib.net/api/"
    private const val MISS = 7 * 86_400_000L

    private fun file(artist: String, title: String) = File(File(App.ctx.filesDir, "texty").apply { mkdirs() }, Covers.sha(fold(artist) + "\n" + fold(title)) + ".json")
    private fun cached(a: String, t: String) = runCatching { JSONObject(file(a, t).readText()) }.getOrDefault(JSONObject())
    private fun keep(a: String, t: String, o: JSONObject) = runCatching { file(a, t).writeText(o.toString()) }

    private fun made(o: JSONObject): Lyrics? {
        val l = Lrc.parse(o.optString("synced").ifEmpty { o.optString("plain") })
        return if (l.isEmpty() && !o.optBoolean("instrumental")) null else Lyrics(l, o.optBoolean("instrumental"), o.optLong("shift"))
    }

    fun find(t: Track, artist: String, title: String): Lyrics? {
        val c = cached(artist, title)
        if (c.optBoolean("picked")) made(c)?.let { return it }
        if (!t.live) inFile(t)?.let { return Lyrics(it, shift = c.optLong("shift")) }
        made(c)?.let { return it }
        if (title.isEmpty() || artist.isEmpty() || !App.prefs.bool("lyrics_net", true) || System.currentTimeMillis() - c.optLong("miss") < MISS) return null
        val d = online(artist, title, if (t.live) "" else t.album, if (t.live) 0 else t.duration)
        keep(artist, title, d ?: JSONObject().put("miss", System.currentTimeMillis()))
        return d?.let(::made)
    }

    private fun inFile(t: Track): List<Line>? = runCatching {
        if (t.cloud) {
            val (a, p) = Clouds.split(t.id)
            val name = p.substringAfterLast('/').substringBeforeLast('.') + ".lrc"
            if (Library.offlineFile(t.id) == null) Clouds.list(a, t.dir).firstOrNull { it.name.equals(name, true) && it.size < 500_000 }?.let { e ->
                Clouds.open(Clouds.trackId(a.id, e.path)).use { r -> Lrc.parse(text(r.body!!.bytes())) }.takeIf { it.isNotEmpty() }?.let { return it }
            }
            if (t.id.endsWith(".mp3", true) && t.size > 0) Id3(CloudBytes(t.id, t.size)).let { i -> return i.synced.ifEmpty { Lrc.parse(i.lyrics) }.takeIf { it.isNotEmpty() } }
            null
        } else App.ctx.contentResolver.openFileDescriptor(Uri.parse(t.id), "r")?.use { fd ->
            java.io.FileInputStream(fd.fileDescriptor).channel.use { ch ->
                val b = object : Bytes {
                    override val size = ch.size()
                    override fun read(pos: Long, len: Int): ByteArray {
                        val bb = java.nio.ByteBuffer.allocate(minOf(len.toLong(), maxOf(0, size - pos)).toInt())
                        while (bb.hasRemaining()) if (ch.read(bb, pos + bb.position()) < 0) break
                        return bb.array().copyOf(bb.position())
                    }
                }
                Id3(b).let { i -> i.synced.ifEmpty { Lrc.parse(i.lyrics) } }.takeIf { it.isNotEmpty() }
            }
        }
    }.getOrNull()

    private fun text(b: ByteArray): String = runCatching {
        Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(b)).toString()
    }.getOrElse { String(b, charset("windows-1250")) }

    private fun get(path: String, vararg q: Pair<String, String>): String? {
        val u = Uri.parse(API + path).buildUpon()
        q.forEach { (k, v) -> if (v.isNotEmpty()) u.appendQueryParameter(k, v) }
        for (n in 0..1) Clouds.http.newCall(Request.Builder().url(u.build().toString()).build()).execute().use { r ->
            if (r.isSuccessful) return r.body!!.string()
            if (r.code == 404) return null
            if (r.code !in setOf(429, 503) || n > 0) throw CloudError("Databáze textů odpověděla chybou ${r.code}")
            Thread.sleep(minOf(10L, r.header("Retry-After")?.toLongOrNull() ?: 1L) * 1000)
        }
        return null
    }

    private fun str(o: JSONObject, k: String) = if (o.isNull(k)) "" else o.optString(k)
    private fun row(o: JSONObject): JSONObject? = JSONObject().put("synced", str(o, "syncedLyrics")).put("plain", str(o, "plainLyrics"))
        .put("instrumental", o.optBoolean("instrumental")).takeIf { str(o, "syncedLyrics") + str(o, "plainLyrics") != "" || o.optBoolean("instrumental") }

    class Hit(val name: String, val title: String, val artist: String, val duration: Long, val data: JSONObject) {
        val synced get() = data.optString("synced").isNotEmpty()
    }

    fun search(artist: String, title: String): List<Hit> {
        val a = JSONArray(get("search", "track_name" to Lrc.NOISE.replace(title, "").trim().ifEmpty { title }, "artist_name" to artist) ?: "[]")
        return (0 until a.length()).map { a.getJSONObject(it) }.mapNotNull { o ->
            row(o)?.let { Hit("${o.optString("artistName")} – ${o.optString("trackName")}", o.optString("trackName"), o.optString("artistName"),
                (o.optDouble("duration", 0.0) * 1000).toLong(), it) }
        }
    }

    private fun online(artist: String, title: String, album: String, ms: Long): JSONObject? {
        get("get", "track_name" to title, "artist_name" to artist, "album_name" to album, "duration" to if (ms > 1000) "${(ms + 500) / 1000}" else "")
            ?.let { row(JSONObject(it)) }?.let { return it }
        val clean = Lrc.NOISE.replace(title, "")
        return search(artist, title).filter { Lrc.like(it.artist, artist) > .6 && Lrc.like(Lrc.NOISE.replace(it.title, ""), clean) > .6 }.minByOrNull { h ->
            val gap = if (ms > 0 && h.duration > 0) abs(h.duration - ms) else 0
            (if (h.synced && gap <= 5000) 0 else 1_000_000) + gap
        }?.let { h ->
            // jiná verze skladby: časy by neseděly, text ano
            if (ms > 0 && abs(h.duration - ms) > 5000 && h.synced) JSONObject().put("synced", "").put("plain", h.data.optString("plain")
                .ifEmpty { Lrc.parse(h.data.optString("synced")).joinToString("\n") { it.text } }) else h.data
        }
    }

    fun pick(artist: String, title: String, h: Hit) = keep(artist, title, JSONObject(h.data.toString()).put("picked", true))
    fun shift(artist: String, title: String, ms: Long) = keep(artist, title, cached(artist, title).put("shift", ms))
}
