package cz.marek.audioforge

import android.app.Activity
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** Vizualizace jako v AudioForge pro počítač. */
val VIZ = listOf("bars" to "Sloupce se špičkami", "mirror" to "Zrcadlo", "wave" to "Osciloskop", "circle" to "Kruh", "fall" to "Vodopád", "tunnel" to "Tunel")

/** Volá [step] zhruba třicetkrát za sekundu a vrací hodnotu, jejíž přečtení překreslí plátno. */
@Composable
fun vizFrame(step: (Float) -> Unit): State<Long> {
    val frame = remember { mutableStateOf(0L) }
    val run by rememberUpdatedState(step)
    LaunchedEffect(Unit) {
        var last = 0L
        while (true) withFrameMillis { n -> if (n - last >= 32) { run((n - last).coerceAtMost(200) / 1000f); last = n; frame.value = n } }
    }
    return frame
}

fun DrawScope.drawBars(p: Pal, st: Spectrum.Bars, seg: Float, gap: Float = .26f) {
    val w = size.width / st.n
    val rows = max(1, (size.height / seg).toInt())
    val h = size.height / rows
    for (i in 0 until st.n) {
        for (r in 0 until (st.level[i] * rows).toInt()) drawRect(shade(p.viz, r / rows.toFloat()), Offset(i * w, size.height - (r + 1) * h + 1), Size(w * (1 - gap), h * .76f))
        val ph = max(2.6f, size.height / 90)
        drawRect(p.peak, Offset(i * w, (size.height - st.peak[i] * size.height - ph).coerceIn(0f, size.height - ph)), Size(w * (1 - gap), ph))
    }
}

private fun shade(c: List<Color>, v: Float) = if (v < .5f) lerp(c[0], c[1], v * 2) else lerp(c[1], c[2], (v * 2 - 1).coerceIn(0f, 1f))

fun DrawScope.drawWave(color: Color, pcm: FloatArray?, width: Float, glow: Color? = null) {
    val mid = size.height / 2
    if (pcm == null) return drawLine(color, Offset(0f, mid), Offset(size.width, mid), width)
    // začátek na průchodu nulou, aby křivka neposkakovala
    val n = pcm.size / 2
    val z = (0 until n - 1).firstOrNull { pcm[it] <= 0 && pcm[it + 1] > 0 } ?: 0
    var top = .1f
    for (i in 0 until n) top = max(top, abs(pcm[z + i]))
    val gain = min(3f, .95f / top)
    val k = min(n, max(32, (size.width / 2).toInt()))
    val path = Path()
    for (i in 0 until k) {
        val x = size.width * i / (k - 1)
        val y = mid - (pcm[z + i * (n - 1) / (k - 1)] * gain).coerceIn(-1f, 1f) * size.height * .46f
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    if (glow != null) for ((w, a) in listOf(7f to .1f, 3.5f to .23f)) drawPath(path, glow.copy(alpha = a), style = Stroke(width * w, join = StrokeJoin.Round))
    drawPath(path, color, style = Stroke(width, join = StrokeJoin.Round))
}

/** Pohyb velké vizualizace mezi snímky. */
private class VizState {
    val st = Spectrum.Bars(72)
    var t = 0f
    var way = 0f
    val fw = 128
    val fh = 200
    private val line = FloatArray(fw)
    private val px = IntArray(fw * fh) { 0xFF000000.toInt() }
    val bmp: Bitmap = Bitmap.createBitmap(fw, fh, Bitmap.Config.ARGB_8888)

    fun step(dt: Float, mode: String, p: Pal) {
        st.step(dt, Engine.playing)
        t += dt
        way += dt * (1.2f + st.bass * 1.5f)
        if (mode == "fall") {
            Spectrum.bars(line, Engine.playing)
            System.arraycopy(px, 0, px, fw, fw * (fh - 1))
            val dark = lerp(p.viz[0], Color.Black, .9f)
            for (i in 0 until fw) {
                val v = line[i] * 255
                px[i] = when {
                    v < 80 -> lerp(dark, p.viz[0], v / 80)
                    v < 150 -> lerp(p.viz[0], p.viz[1], (v - 80) / 70)
                    v < 215 -> lerp(p.viz[1], p.viz[2], (v - 150) / 65)
                    else -> lerp(p.viz[2], Color.White, (v - 215) / 40)
                }.toArgb()
            }
            bmp.setPixels(px, 0, fw, 0, 0, fw, fh)
        }
    }
}

@Composable
private fun VizCanvas(mode: String, modifier: Modifier) {
    val p = Pal0
    val s = remember { VizState() }
    val frame = vizFrame { s.step(it, mode, p) }
    Canvas(modifier) {
        frame.value
        val back = if (p.lcd.luminance() < .5f) p.lcd else lerp(p.viz[0], Color.Black, .82f)
        drawRect(Brush.verticalGradient(listOf(back, lerp(back, p.viz[0], .14f))))
        val pad = size.minDimension * .07f
        when (mode) {
            "mirror" -> inset(pad) { mirror(p, s.st) }
            "wave" -> inset(pad) { drawWave(if (p.lcd.luminance() < .5f) p.lcdFg else p.viz[2], Spectrum.wave(2400, Engine.playing), 2.4.dp.toPx(), p.viz[1]) }
            "circle" -> circle(p, s)
            "fall" -> drawImage(s.bmp.asImageBitmap(), dstSize = IntSize(size.width.toInt(), size.height.toInt()), filterQuality = FilterQuality.Low)
            "tunnel" -> clipRect { tunnel(p, s) }
            else -> inset(pad, pad, pad, max(pad, 50.dp.toPx())) { drawBars(p, s.st, max(5.dp.toPx(), size.height / 46), .28f) }
        }
    }
}

private fun DrawScope.mirror(p: Pal, st: Spectrum.Bars) {
    val n = st.n / 2
    val w = size.width / (2 * n)
    val c = size.width / 2
    val mid = size.height / 2
    val g = Brush.verticalGradient(listOf(p.viz[2], p.viz[1], p.viz[0], p.viz[1], p.viz[2]))
    for (i in 0 until n) {
        val h = max(1f, max(st.level[2 * i], st.level[2 * i + 1]) * mid)
        for (s in intArrayOf(1, -1)) drawRoundRect(g, Offset(c + s * (i + .5f) * w - w * .36f, mid - h), Size(w * .72f, 2 * h), CornerRadius(w * .3f))
    }
}

private fun DrawScope.circle(p: Pal, s: VizState) {
    val r = size.minDimension
    val st = s.st
    val r0 = r * (.17f + st.bass * .05f)
    for (i in 0 until 2 * st.n) {
        val v = st.level[if (i < st.n) i else 2 * st.n - 1 - i]
        val a = (PI * (i + .5) / st.n + PI / 2 + s.t * .08).toFloat()
        val d = Offset(cos(a), sin(a))
        drawLine(shade(p.viz, v), center + d * r0, center + d * (r0 + 2 + v * r * .29f), r * .0105f, StrokeCap.Round)
    }
    val pcm = Spectrum.wave(1024, Engine.playing)
    val path = Path()
    for (i in 0 until 128) {
        val v = (pcm?.get(i * 8) ?: 0f) * (.5f - .5f * cos(2 * PI * i / 127).toFloat())
        val a = (2 * PI * i / 128).toFloat()
        val k = r0 * (.8f + v * .35f)
        if (i == 0) path.moveTo(center.x + cos(a) * k, center.y + sin(a) * k) else path.lineTo(center.x + cos(a) * k, center.y + sin(a) * k)
    }
    path.close()
    drawPath(path, p.viz[1].copy(alpha = .16f))
    drawPath(path, p.viz[2], style = Stroke(1.5.dp.toPx()))
}

private fun DrawScope.tunnel(p: Pal, s: VizState) {
    val r = hypot(size.width, size.height) / 2
    for (i in 22 downTo 0) {
        val z = ((i + s.way) % 23) / 23
        val k = z.pow(2.2f)
        val v = s.st.level[((1 - z) * (s.st.n - 1)).toInt().coerceIn(0, s.st.n - 1)]
        val path = Path()
        for (j in 0..6) {
            val a = (j * PI / 3).toFloat() + s.t * .25f + (1 - z) * 1.6f
            val d = r * k * (1 + v * .22f)
            if (j == 0) path.moveTo(center.x + cos(a) * d, center.y + sin(a) * d) else path.lineTo(center.x + cos(a) * d, center.y + sin(a) * d)
        }
        drawPath(path, lerp(p.viz[0], p.viz[2], z).copy(alpha = min(1f, .12f + z * .5f + v * .4f)), style = Stroke((1 + k * 9 * (.4f + v)).dp.toPx() * .6f))
    }
}

/** Velká vizualizace: klepnutí přepne druh, tlačítka celou obrazovku a návrat k obalu. */
@Composable
fun Visual(vm: AppVM, modifier: Modifier) {
    var label by remember { mutableStateOf(true) }
    LaunchedEffect(vm.viz) { label = true; delay(1800); label = false }
    val full = vm.vizFull
    Box(modifier.clip(RoundedCornerShape(if (full) 0.dp else 20.dp)).clickable { vm.nextViz() }) {
        VizCanvas(vm.viz, Modifier.fillMaxSize())
        Row(Modifier.fillMaxWidth().align(Alignment.BottomCenter).padding(start = 14.dp, end = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            val name = VIZ.first { it.first == vm.viz }.second
            Text(if (label) name else if (full) nowText().let { (t, a, _) -> if (a.isEmpty()) t else "$a – $t" } else "", color = Color.White.copy(alpha = .8f), fontWeight = FontWeight.Medium, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            val tint = Color.White.copy(alpha = .65f)
            if (!full) IconButton(onClick = { vm.pickVizOpen(false) }) { Icon(Icons.Default.Image, "Zobrazit obal", tint = tint) }
            IconButton(onClick = { vm.vizFull = !full }) { Icon(if (full) Icons.Default.FullscreenExit else Icons.Default.Fullscreen, if (full) "Zmenšit" else "Na celou obrazovku", tint = tint) }
        }
    }
}

/** Přes celou obrazovku bez lišt; displej při ní nezhasne. */
@Composable
fun VisualFull(vm: AppVM) {
    val view = LocalView.current
    BackHandler { vm.vizFull = false }
    DisposableEffect(Unit) {
        val win = (view.context as? Activity)?.window
        val c = win?.let { WindowCompat.getInsetsController(it, view) }
        c?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        c?.hide(WindowInsetsCompat.Type.systemBars())
        view.keepScreenOn = true
        onDispose { c?.show(WindowInsetsCompat.Type.systemBars()); view.keepScreenOn = false }
    }
    Visual(vm, Modifier.fillMaxSize())
}
