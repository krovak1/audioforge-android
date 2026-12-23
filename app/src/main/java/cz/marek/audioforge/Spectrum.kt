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
object Spectrum : TeeAudioProcessor.AudioBufferSink {
    const val BARS = 24
    private const val N = 2048
    private val ring = FloatArray(1 shl 16)
    @Volatile private var w = 0L
    @Volatile private var rate = 44100
    private var ch = 2
    private var enc = C.ENCODING_PCM_16BIT
    private val win = FloatArray(N) { (.5 - .5 * cos(2 * PI * it / (N - 1))).toFloat() }
    private val re = FloatArray(N)
    private val im = FloatArray(N)
    val level = FloatArray(BARS)
    val peak = FloatArray(BARS)
    private val fall = FloatArray(BARS)

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        rate = sampleRateHz
        ch = max(1, channelCount)
        enc = encoding
    }

    override fun handleBuffer(b: ByteBuffer) {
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

    /** Volá obrazovka; zvuk ve vyrovnávací paměti má asi čtvrt sekundy náskok. */
    fun step(dt: Float, playing: Boolean) {
        val at = w - rate / 4 - N
        val on = playing && at > 0
        if (on) {
            for (i in 0 until N) { re[i] = ring[((at + i) and 0xFFFF).toInt()] * win[i]; im[i] = 0f }
            fft()
        }
        for (b in 0 until BARS) {
            var v = 0f
            if (on) {
                val lo = (45 * (16000.0 / 45).pow(b / BARS.toDouble()) * N / rate).toInt().coerceIn(1, N / 2 - 1)
                val hi = (45 * (16000.0 / 45).pow((b + 1) / BARS.toDouble()) * N / rate).toInt().coerceIn(lo + 1, N / 2)
                var m = 0f
                for (k in lo until hi) m = max(m, re[k] * re[k] + im[k] * im[k])
                val db = 20 * log10(sqrt(m) / (N / 4) + 1e-6f) + b * .9f
                v = ((db + 62) / 58).coerceIn(0f, 1f)
            }
            level[b] = max(v, level[b] - dt * 2.4f)
            fall[b] += dt * 1.5f
            peak[b] = max(0f, peak[b] - fall[b] * dt)
            if (level[b] >= peak[b]) { peak[b] = level[b]; fall[b] = -.35f }
        }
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
