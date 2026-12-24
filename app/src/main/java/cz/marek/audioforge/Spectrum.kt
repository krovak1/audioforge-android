package cz.marek.audioforge

import androidx.media3.common.C
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Spektrum přímo z přehrávaného zvuku. Nepotřebuje povolení k mikrofonu. */
object Spectrum {
    private const val N = 2048
    private val ring = FloatArray(1 shl 16)
    @Volatile private var w = 0L
    @Volatile private var rate = 44100
    private var ch = 2
    private var enc = C.ENCODING_PCM_16BIT
    private val win = FloatArray(N) { (.5 - .5 * cos(2 * PI * it / (N - 1))).toFloat() }
    private val re = FloatArray(N)
    private val im = FloatArray(N)

    /** Odposlech jednoho přehrávače. Při prolínání hrají dva, spektrum ukazuje ten, který je právě hlavní. */
    class Tap : TeeAudioProcessor.AudioBufferSink {
        private var r = 44100
        private var c = 2
        private var e = C.ENCODING_PCM_16BIT

        override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) { r = sampleRateHz; c = max(1, channelCount); e = encoding }

        override fun handleBuffer(b: ByteBuffer) {
            if (active !== this) return
            rate = r
            ch = c
            enc = e
            take(b)
        }
    }

    @Volatile var active: Tap? = null

    private fun take(b: ByteBuffer) {
        if (enc != C.ENCODING_PCM_16BIT) return
        var i = w
        val s = b.asShortBuffer()
        while (s.remaining() >= ch) {
            var x = 0
            repeat(ch) { x += s.get() }
            ring[(i++ and 0xFFFF).toInt()] = x / (32768f * ch)
        }
        w = i
    }

    /** Místo ve zvuku, které je právě slyšet; vyrovnávací paměť má asi čtvrt sekundy náskok. */
    private fun heard(n: Int) = w - rate / 4 - n

    /** Kus zvukové vlny pro osciloskop, null je ticho. */
    fun wave(n: Int, playing: Boolean): FloatArray? {
        val at = heard(n)
        return if (!playing || at <= 0) null else FloatArray(n) { ring[((at + it) and 0xFFFF).toInt()] }
    }

    /** Výška sloupců 0–1 od basů po výšky. */
    fun bars(out: FloatArray, playing: Boolean) {
        val at = heard(N)
        if (!playing || at <= 0) { out.fill(0f); return }
        for (i in 0 until N) { re[i] = ring[((at + i) and 0xFFFF).toInt()] * win[i]; im[i] = 0f }
        fft()
        val n = out.size
        for (b in 0 until n) {
            // hloubky mají jen pár vzorků spektra, mezi nimi se hodnota dopočítá
            val f0 = 45 * (16000.0 / 45).pow(b / n.toDouble()) * N / rate
            val f1 = 45 * (16000.0 / 45).pow((b + 1) / n.toDouble()) * N / rate
            var m = 0f
            if (f1 - f0 < 1) {
                val k = f0.toInt().coerceIn(1, N / 2 - 2)
                val t = (f0 - k).toFloat().coerceIn(0f, 1f)
                m = mag(k) * (1 - t) + mag(k + 1) * t
            } else for (k in f0.toInt().coerceIn(1, N / 2 - 1) until f1.toInt().coerceIn(2, N / 2)) m = max(m, mag(k))
            val db = 20 * log10(m / (N / 4) + 1e-6f) + b * 21.6f / n
            out[b] = ((db + 62) / 58).coerceIn(0f, 1f)
        }
    }

    private fun mag(k: Int) = sqrt(re[k] * re[k] + im[k] * im[k])

    /** Sloupce s padajícími špičkami: rychlý náběh, plynulý pokles, špička padá s gravitací. */
    class Bars(val n: Int) {
        val level = FloatArray(n)
        val peak = FloatArray(n)
        private val fall = FloatArray(n)
        private val now = FloatArray(n)

        fun step(dt: Float, playing: Boolean) {
            bars(now, playing)
            for (b in 0 until n) {
                level[b] = max(now[b], level[b] - dt * 2.4f)
                fall[b] += dt * 1.5f
                peak[b] = max(0f, peak[b] - fall[b] * dt)
                if (level[b] >= peak[b]) { peak[b] = level[b]; fall[b] = -.35f }
            }
        }

        val bass get() = level.take(n / 9).average().toFloat()
    }

    private fun fft() {
        var j = 0
        for (i in 1 until N) {
            var bit = N shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val a = re[i]; re[i] = re[j]; re[j] = a
                val c = im[i]; im[i] = im[j]; im[j] = c
            }
        }
        var len = 2
        while (len <= N) {
            val a = -2 * PI / len
            val wr = cos(a).toFloat()
            val wi = sin(a).toFloat()
            var i = 0
            while (i < N) {
                var cr = 1f
                var ci = 0f
                for (k in 0 until len / 2) {
                    val u = i + k
                    val v = u + len / 2
                    val xr = re[v] * cr - im[v] * ci
                    val xi = re[v] * ci + im[v] * cr
                    re[v] = re[u] - xr; im[v] = im[u] - xi
                    re[u] += xr; im[u] += xi
                    val t = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = t
                }
                i += len
            }
            len = len shl 1
        }
    }
}
