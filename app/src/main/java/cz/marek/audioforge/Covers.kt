package cz.marek.audioforge

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Obaly alb: paměť, disk, soubor. Z cloudu se každý stahuje jen jednou. */
object Covers {
    private val mem = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(k: String, b: Bitmap) = b.byteCount
    }
    private val none = ConcurrentHashMap.newKeySet<String>()
    private val slots = Semaphore(4)
    private val locks = ConcurrentHashMap<String, Mutex>()

    fun sha(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun disk(t: Track) = File(App.ctx.cacheDir, "obaly/" + sha(t.coverKey) + ".jpg")

    fun peek(t: Track): Bitmap? = mem.get(t.coverKey)
    fun missing(t: Track) = t.coverKey in none

    /** Uložený obrázek pro oznámení a zamykací obrazovku. */
    suspend fun file(t: Track): File? = if (get(t) == null) null else disk(t).takeIf { it.length() > 0 }

    suspend fun get(t: Track): Bitmap? {
        val k = t.coverKey
        if (t.live) return null
        mem.get(k)?.let { return it }
        if (k in none) return null
        return locks.getOrPut(k) { Mutex() }.withLock {
            mem.get(k)?.let { return@withLock it }
            if (k in none) return@withLock null
            withContext(Dispatchers.IO) {
                slots.withPermit {
                    val f = disk(t)
                    if (f.exists()) {
                        val b = if (f.length() > 0) BitmapFactory.decodeFile(f.path) else null
                        if (b != null) mem.put(k, b) else none += k
                        return@withPermit b
                    }
                    try {
                        val b = load(t)
                        f.parentFile?.mkdirs()
                        if (b == null) { f.writeBytes(ByteArray(0)); none += k } else {
                            f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 88, it) }
                            mem.put(k, b)
                        }
                        b
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {        // bez sítě se to příště zkusí znovu
                        null
                    }
                }
            }
        }
    }

    private fun load(t: Track): Bitmap? {
        if (!t.cloud) {
            local(App.ctx, t.id)?.let { return it }
            if (Build.VERSION.SDK_INT >= 29) runCatching { return App.ctx.contentResolver.loadThumbnail(Uri.parse(t.id), Size(SIDE, SIDE), null) }
            return null
        }
        val off = Library.offlineFile(t.id)
        if (off != null) return retrieve { it.setDataSource(off) } ?: folder(t)
        val b = CloudBytes(t.id, t.size.takeIf { it > 0 } ?: return folder(t))
        val d = if (t.id.endsWith(".mp3", true)) Id3(b).picture() else Library.retriever(b) { it.embeddedPicture }
        return d?.let(::decode) ?: folder(t)
    }

    private fun local(c: Context, id: String) = retrieve { it.setDataSource(c, Uri.parse(id)) }

    private fun retrieve(f: (MediaMetadataRetriever) -> Unit): Bitmap? = runCatching {
        val r = MediaMetadataRetriever()
        try { f(r); r.embeddedPicture?.let(::decode) } finally { r.release() }
    }.getOrNull()

    /** cover.jpg nebo folder.jpg ve složce alba. */
    private fun folder(t: Track): Bitmap? {
        val (a, _) = Clouds.split(t.id)
        val l = Clouds.list(a, t.dir).filter { !it.dir && it.size in 1..15_000_000 }
        val e = listOf("cover", "folder", "front", "album").firstNotNullOfOrNull { n ->
            l.firstOrNull { it.name.substringBeforeLast('.').equals(n, true) && it.name.substringAfterLast('.').lowercase() in setOf("jpg", "jpeg", "png", "webp") }
        } ?: return null
        return Clouds.open(Clouds.trackId(a.id, e.path)).use { decode(it.body!!.bytes()) }
    }

    private const val SIDE = 600

    fun decode(b: ByteArray): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        var k = 1
        while (minOf(o.outWidth, o.outHeight) / (k * 2) >= SIDE) k *= 2
        val im = BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = k }) ?: return null
        val s = minOf(im.width, im.height)
        val sq = Bitmap.createBitmap(im, (im.width - s) / 2, (im.height - s) / 2, s, s)
        return if (s > SIDE) Bitmap.createScaledBitmap(sq, SIDE, SIDE, true) else sq
    }

}
