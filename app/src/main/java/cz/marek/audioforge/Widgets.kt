package cz.marek.audioforge

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Widget 4×1: přehrávač a Proud. */
open class SmallWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) = later { Widgets.draw(ids) }
    override fun onAppWidgetOptionsChanged(c: Context, m: AppWidgetManager, id: Int, o: Bundle?) = later { Widgets.draw(intArrayOf(id)) }

    override fun onReceive(c: Context, i: Intent) {
        when (i.action) {
            Widgets.PAUSE -> { if (Engine.alive) Engine.player.pause(); Widgets.changed() }
            Widgets.NEXT -> if (Engine.alive) Engine.next()
            Widgets.PREV -> if (Engine.alive) Engine.prev()
            else -> super.onReceive(c, i)
        }
    }

    private fun later(f: suspend () -> Unit) {
        val r: BroadcastReceiver.PendingResult? = goAsync()
        Widgets.main.launch { try { f() } finally { r?.finish() } }
    }
}

/** Widget 4×2: přehrávač a čtyři obaly na jedno klepnutí. */
class LargeWidget : SmallWidget()

object Widgets {
    const val PAUSE = "cz.marek.audioforge.PAUZA"
    const val NEXT = "cz.marek.audioforge.DALSI"
    const val PREV = "cz.marek.audioforge.PREDCHOZI"
    val main = MainScope()
    private var job: Job? = null
    private var shown = ""

    private fun ids(m: AppWidgetManager) = listOf(SmallWidget::class.java, LargeWidget::class.java).flatMap { m.getAppWidgetIds(ComponentName(App.ctx, it)).toList() }.toIntArray()

    /** Hraje něco jiného, nebo se změnila knihovna. */
    fun changed() {
        job?.cancel()
        job = main.launch {
            delay(300)
            draw(ids(AppWidgetManager.getInstance(App.ctx) ?: return@launch))
        }
    }

    /** Volá se často, widget se ale překreslí, jen když je proč. */
    fun playing() {
        val s = "${Engine.current?.id}|${Engine.wants}|${Engine.onAir}"
        if (s == shown) return
        shown = s
        changed()
    }

    suspend fun draw(ids: IntArray) {
        if (ids.isEmpty()) return
        val m = AppWidgetManager.getInstance(App.ctx) ?: return
        val tiles = Quick.tiles()
        for (id in ids) {
            val o = m.getAppWidgetOptions(id)
            val h = o?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT) ?: 0
            // rozhoduje skutečná výška: roztažený malý widget ukáže všechny obaly, zmáčknutý velký jen jeden
            val big = if (h > 0) h >= 125 else m.getAppWidgetInfo(id)?.provider?.className == LargeWidget::class.java.name
            runCatching { m.updateAppWidget(id, views(big, tiles)) }
        }
    }

    suspend fun views(big: Boolean, tiles: List<Tile>): RemoteViews {
        val c = App.ctx
        val v = RemoteViews(c.packageName, if (big) R.layout.widget_velky else R.layout.widget_maly)
        // když aplikace neběží, ukáže se skladba, na které skončila
        val t = Engine.current ?: App.prefs.objects("queue").getOrNull(App.prefs.int("q_index", 0))?.let { o -> Library.by[o.optString("id")]
            ?: Track(o.optString("id"), o.optString("s"), o.optString("t"), o.optString("a"), o.optString("al"), logo = o.optString("l")) }
        val air = Engine.onAir.takeIf { t?.live == true }
        val on = Engine.alive && Engine.wants
        v.setTextViewText(R.id.w_title, air?.second ?: t?.title ?: "AudioForge")
        v.setTextViewText(R.id.w_artist, if (t == null) "Klepněte na obal a hraje" else if (air != null) listOf(air.first, t.title).filter { it.isNotEmpty() }.joinToString(" · ")
            else if (t.live) "Živé vysílání" else t.artist.ifEmpty { t.album })
        val art = t?.let { picture(it) }
        v.setImageViewBitmap(R.id.w_cover, withContext(Dispatchers.Default) { round(art ?: letters(t?.title ?: "AudioForge", t?.coverKey ?: ""), 168, false) })
        v.setInt(R.id.w_back, "setColorFilter", tint(art))
        val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java).putExtra("player", t != null), FLAGS)
        v.setOnClickPendingIntent(R.id.w_cover, open)
        v.setOnClickPendingIntent(R.id.w_text, open)
        v.setImageViewResource(R.id.w_play, if (on) R.drawable.ic_w_pause else R.drawable.ic_w_play)
        v.setContentDescription(R.id.w_play, if (on) "Pauza" else "Přehrát")
        v.setOnClickPendingIntent(R.id.w_play, if (on) tell(PAUSE) else start("resume"))
        v.setOnClickPendingIntent(R.id.w_next, if (on) tell(NEXT) else start("next"))
        if (big) v.setOnClickPendingIntent(R.id.w_prev, if (on) tell(PREV) else start("prev"))
        val box = listOf(R.id.w_t0, R.id.w_t1, R.id.w_t2, R.id.w_t3)
        val img = listOf(R.id.w_i0, R.id.w_i1, R.id.w_i2, R.id.w_i3)
        val name = listOf(R.id.w_n0, R.id.w_n1, R.id.w_n2, R.id.w_n3)
        for (i in 0 until if (big) 4 else 1) {
            val x = tiles.getOrNull(i)
            v.setViewVisibility(box[i], if (x == null) View.INVISIBLE else View.VISIBLE)
            if (x == null) continue
            v.setTextViewText(name[i], x.title)
            v.setImageViewBitmap(img[i], cover(x))
            v.setContentDescription(box[i], "Pustit: ${x.title}")
            v.setOnClickPendingIntent(box[i], start(if (x.kind == "album") "album:${x.key}" else x.kind))
        }
        return v
    }

    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

    private fun tell(a: String) = PendingIntent.getBroadcast(App.ctx, 0, Intent(App.ctx, SmallWidget::class.java).setAction(a), FLAGS)

    /** Rovnou služba přehrávání, aplikace se neotevře. */
    private fun start(what: String): PendingIntent =
        PendingIntent.getForegroundService(App.ctx, 0, PlaybackService.quick(App.ctx, what).setData(Uri.fromParts("hraj", what, null)), FLAGS)

    // --- obrázky ---
    private suspend fun picture(t: Track): Bitmap? {
        if (!t.live) return Covers.get(t)
        if (!t.logo.startsWith("http")) return null
        val d: Drawable? = runCatching { App.ctx.imageLoader.execute(ImageRequest.Builder(App.ctx).data(t.logo).allowHardware(false).size(168).build()).drawable }.getOrNull()
        return runCatching { d?.toBitmap() }.getOrNull()
    }

    private suspend fun cover(x: Tile): Bitmap {
        if (x.kind == "flow") return withContext(Dispatchers.Default) { round(FlowArt.bitmap, 176, true) }
        val l = x.covers.map { picture(it) ?: letters(it.album.ifEmpty { it.title }, it.coverKey) }
        return withContext(Dispatchers.Default) {
            if (l.size < 4) round(l.first(), 176, true) else {
                val b = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
                val c = Canvas(b)
                l.take(4).forEachIndexed { i, s -> c.drawBitmap(square(s, 160), (i % 2) * 160f, (i / 2) * 160f, null) }
                round(b, 176, true)
            }
        }
    }

    private fun square(b: Bitmap, side: Int): Bitmap {
        val s = minOf(b.width, b.height)
        val soft = if (b.config == Bitmap.Config.HARDWARE) b.copy(Bitmap.Config.ARGB_8888, false) else b
        return Bitmap.createScaledBitmap(Bitmap.createBitmap(soft, (b.width - s) / 2, (b.height - s) / 2, s, s), side, side, true)
    }

    /** Zaoblený obal; u rychlé volby navíc značka přehrání v rohu. */
    private fun round(b: Bitmap, side: Int, badge: Boolean): Bitmap {
        val pad = if (badge) side / 12 else 0
        val out = Bitmap.createBitmap(side + 2 * pad, side + 2 * pad, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = BitmapShader(square(b, side), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(Matrix().apply { setTranslate(pad.toFloat(), pad.toFloat()) }) }
        c.drawRoundRect(pad.toFloat(), pad.toFloat(), (side + pad).toFloat(), (side + pad).toFloat(), side * .19f, side * .19f, p)
        if (badge) {
            val r = side * .16f
            val x = side + 2 * pad - r - 1
            p.shader = null
            p.color = 0xFF14B8A6.toInt()
            c.drawCircle(x, x, r, p)
            p.color = Color.WHITE
            c.drawPath(Path().apply { moveTo(x - r * .3f, x - r * .5f); lineTo(x + r * .55f, x); lineTo(x - r * .3f, x + r * .5f); close() }, p)
        }
        return out
    }

    /** Skladba bez obalu: barva a písmena podle názvu. */
    private fun letters(name: String, key: String): Bitmap {
        val b = Bitmap.createBitmap(176, 176, Bitmap.Config.ARGB_8888)
        val h = ((key.hashCode() % 360) + 360) % 360f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 176f, 176f, Color.HSVToColor(floatArrayOf(h, .5f, .7f)), Color.HSVToColor(floatArrayOf((h + 40) % 360, .75f, .38f)), Shader.TileMode.CLAMP)
        val c = Canvas(b)
        c.drawPaint(p)
        p.shader = null
        p.color = Color.WHITE
        p.textSize = 72f
        p.isFakeBoldText = true
        p.textAlign = Paint.Align.CENTER
        c.drawText(name.split(' ').filter { it.isNotEmpty() && it[0].isLetterOrDigit() }.take(2).joinToString("") { it.take(1).uppercase() }.ifEmpty { "♪" }, 88f, 114f, p)
        return b
    }

    /** Barva podkladu z obalu, vždy dost tmavá na bílé písmo. */
    private fun tint(b: Bitmap?): Int {
        if (b == null) return 0xFF115E59.toInt()
        val s = square(b, 24)
        val hsv = FloatArray(3)
        val sum = FloatArray(3)
        var all = 0f
        for (y in 0 until 24) for (x in 0 until 24) {
            val c = s.getPixel(x, y)
            Color.colorToHSV(c, hsv)
            val w = .05f + hsv[1] * hsv[2]           // výrazné barvy rozhodují víc než šedá
            sum[0] += Color.red(c) * w; sum[1] += Color.green(c) * w; sum[2] += Color.blue(c) * w
            all += w
        }
        Color.RGBToHSV((sum[0] / all).toInt(), (sum[1] / all).toInt(), (sum[2] / all).toInt(), hsv)
        hsv[1] = hsv[1].coerceAtMost(.8f)
        hsv[2] = hsv[2].coerceIn(.24f, .46f)
        return Color.HSVToColor(hsv)
    }
}
