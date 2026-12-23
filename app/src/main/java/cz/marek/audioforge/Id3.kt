package cz.marek.audioforge

import java.nio.charset.Charset

/** Soubor čtený po kouskách, místní i vzdálený. */
interface Bytes {
    val size: Long
    /** Nejvýš [len] bajtů od [pos]; na konci souboru méně. */
    fun read(pos: Long, len: Int): ByteArray
}

/** Značky MP3 (ID3v2.2–2.4, ID3v1) a délka z hlaviček: z velkého souboru stačí stáhnout pár kB. */
class Id3(private val b: Bytes) {
    val text = HashMap<String, String>()
    var lyrics = ""
    var synced: List<Line> = emptyList()
    private var pic: Triple<Long, Int, Int>? = null         // poloha, délka, verze
    private var audio = 0L
    private var unsync = false

    val title get() = text["TIT2"].orEmpty()
    val artist get() = text["TPE1"].orEmpty()
    val album get() = text["TALB"].orEmpty()
    val albumArtist get() = text["TPE2"].orEmpty()
    val genre get() = genreName(text["TCON"].orEmpty())
    val year get() = Regex("\\d{4}").find(text["TDRC"] ?: text["TYER"] ?: "")?.value.orEmpty()
    val trackNo get() = num("TRCK")
    val discNo get() = num("TPOS")
    private fun num(k: String) = text[k]?.trim()?.takeWhile { it.isDigit() }?.take(4)?.toIntOrNull() ?: 0

    init {
        val h = b.read(0, 10)
        if (h.size == 10 && h[0] == 'I'.code.toByte() && h[1] == 'D'.code.toByte() && h[2] == '3'.code.toByte()) v2(h)
        if (title.isEmpty() && b.size > 128) v1()
    }

    private fun v2(h: ByteArray) {
        val ver = h[3].toInt()
        unsync = h[5].toInt() and 0x80 != 0
        val end = 10L + safe(h, 6)
        audio = end + if (h[5].toInt() and 0x10 != 0) 10 else 0
        var p = 10L
        if (h[5].toInt() and 0x40 != 0 && ver >= 3) {
            val e = b.read(p, 4)
            if (e.size == 4) p += maxOf(0, if (ver == 4) safe(e, 0) else be(e, 0, 4) + 4)
        }
        val hl = if (ver == 2) 6 else 10
        var guard = 0
        while (p + hl < end && guard++ < 300) {
            val f = b.read(p, hl)
            if (f.size < hl || f[0].toInt() == 0) break
            val id = String(f, 0, if (ver == 2) 3 else 4, Charsets.ISO_8859_1)
            val n = when (ver) {
                2 -> be(f, 3, 3)
                4 -> safe(f, 4)
                else -> be(f, 4, 4)
            }
            if (n <= 0 || p + hl + n > end) break
            val at = p + hl
            val name = OLD[id] ?: id
            when {
                name == "APIC" -> if (pic == null) pic = Triple(at, n, ver)
                name[0] == 'T' && n < 20_000 -> {
                    var d = b.read(at, n)
                    if (unsync) d = undo(d)
                    val s = str(d, 1, d.size, d[0].toInt()).trim('\u0000', ' ')
                    if (s.isNotEmpty() && name !in text) text[name] = s.replace('\u0000', '/')
                }
                name == "USLT" && n < 400_000 && lyrics.isEmpty() -> {
                    val d = b.read(at, n)
                    if (d.size > 5) lyrics = str(d, after(d, 4, d[0].toInt()), d.size, d[0].toInt()).trim('\u0000', ' ', '\n')
                }
                name == "SYLT" && n < 400_000 && synced.isEmpty() -> sylt(b.read(at, n))
            }
            p = at + n
        }
    }

    private fun sylt(d: ByteArray) {
        if (d.size < 8 || d[4].toInt() != 2 || d[5].toInt() !in 0..2) return      // jen milisekundy a texty
        val enc = d[0].toInt()
        var p = after(d, 6, enc)
        val out = ArrayList<Line>()
        while (p < d.size) {
            val q = after(d, p, enc)
            if (q + 4 > d.size) break
            out += Line(be(d, q, 4).toLong(), str(d, p, q, enc).trim('\u0000', '\n', '\r', ' '))
            p = q + 4
        }
        synced = out.sortedBy { it.at }
    }

    private fun v1() {
        val d = b.read(b.size - 128, 128)
        if (d.size < 128 || String(d, 0, 3, Charsets.ISO_8859_1) != "TAG") return
        fun s(a: Int, n: Int) = String(d, a, n, CP1250).substringBefore('\u0000').trim()
        listOf("TIT2" to s(3, 30), "TPE1" to s(33, 30), "TALB" to s(63, 30), "TDRC" to s(93, 4)).forEach { (k, v) ->
            if (v.isNotEmpty()) text.putIfAbsent(k, v)
        }
        if (d[125].toInt() == 0 && d[126].toInt() != 0) text.putIfAbsent("TRCK", "${d[126].toInt() and 255}")
        text.putIfAbsent("TCON", "${d[127].toInt() and 255}")
    }

    fun picture(): ByteArray? {
        val (at, n, ver) = pic ?: return null
        if (n > 12_000_000) return null
        var d = b.read(at, n)
        if (unsync) d = undo(d)
        if (d.size < 12) return null
        val enc = d[0].toInt()
        var p = if (ver == 2) 4 else d.indexOf(1, 0) + 1
        p = after(d, p + 1, enc)
        // některé programy zapíšou popis špatně: skutečný začátek obrázku se pozná podle hlavičky
        for (i in p until minOf(d.size - 4, p + 300)) if (image(d, i)) return d.copyOfRange(i, d.size)
        for (i in 0 until minOf(d.size - 4, 600)) if (image(d, i)) return d.copyOfRange(i, d.size)
        return null
    }

    private fun image(d: ByteArray, i: Int) = d[i] == 0xFF.toByte() && d[i + 1] == 0xD8.toByte() && d[i + 2] == 0xFF.toByte() ||
        d[i] == 0x89.toByte() && d[i + 1] == 'P'.code.toByte() && d[i + 2] == 'N'.code.toByte()

    /** Délka v ms z prvního rámce (Xing/Info), u stálého toku z velikosti souboru. */
    fun duration(): Long {
        val d = b.read(audio, 6000)
        for (i in 0 until d.size - 200) {
            if (d[i] != 0xFF.toByte() || d[i + 1].toInt() and 0xE0 != 0xE0) continue
            val v = d[i + 1].toInt() shr 3 and 3
            val layer = d[i + 1].toInt() shr 1 and 3
            val bi = d[i + 2].toInt() shr 4 and 15
            val si = d[i + 2].toInt() shr 2 and 3
            if (v == 1 || layer != 1 || bi == 0 || bi == 15 || si == 3) continue
            val mono = d[i + 3].toInt() shr 6 and 3 == 3
            val rate = RATES[si] / (if (v == 3) 1 else if (v == 2) 2 else 4)
            val spf = if (v == 3) 1152 else 576
            val x = i + 4 + if (v == 3) (if (mono) 17 else 32) else (if (mono) 9 else 17)
            val tag = if (x + 12 <= d.size) String(d, x, 4, Charsets.ISO_8859_1) else ""
            if ((tag == "Xing" || tag == "Info") && d[x + 7].toInt() and 1 != 0) return be(d, x + 8, 4).toLong() * spf * 1000 / rate
            val kbps = (if (v == 3) BR1 else BR2)[bi]
            return (b.size - audio - i) * 8 / kbps
        }
        return 0
    }

    companion object {
        private val CP1250: Charset = runCatching { Charset.forName("windows-1250") }.getOrDefault(Charsets.ISO_8859_1)
        private val RATES = intArrayOf(44100, 48000, 32000)
        private val BR1 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
        private val BR2 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)
        private val OLD = mapOf("TT2" to "TIT2", "TP1" to "TPE1", "TP2" to "TPE2", "TAL" to "TALB", "TYE" to "TYER", "TCO" to "TCON",
            "TRK" to "TRCK", "TPA" to "TPOS", "PIC" to "APIC", "ULT" to "USLT", "SLT" to "SYLT")
        private val GENRES = ("Blues,Classic Rock,Country,Dance,Disco,Funk,Grunge,Hip-Hop,Jazz,Metal,New Age,Oldies,Other,Pop,R&B,Rap,Reggae," +
            "Rock,Techno,Industrial,Alternative,Ska,Death Metal,Pranks,Soundtrack,Euro-Techno,Ambient,Trip-Hop,Vocal,Jazz+Funk,Fusion,Trance," +
            "Classical,Instrumental,Acid,House,Game,Sound Clip,Gospel,Noise,Alternative Rock,Bass,Soul,Punk,Space,Meditative,Instrumental Pop," +
            "Instrumental Rock,Ethnic,Gothic,Darkwave,Techno-Industrial,Electronic,Pop-Folk,Eurodance,Dream,Southern Rock,Comedy,Cult," +
            "Gangsta Rap,Top 40,Christian Rap,Pop/Funk,Jungle,Native American,Cabaret,New Wave,Psychedelic,Rave,Showtunes,Trailer,Lo-Fi," +
            "Tribal,Acid Punk,Acid Jazz,Polka,Retro,Musical,Rock & Roll,Hard Rock,Folk").split(',')

        /** „(17)“, „17“ i „(17)Rock“ → Rock. */
        fun genreName(s: String): String {
            val m = Regex("^\\((\\d+)\\)(.*)$").find(s)
            if (m != null && m.groupValues[2].isNotBlank()) return m.groupValues[2].trim()
            val n = m?.groupValues?.get(1) ?: s.trim()
            return n.toIntOrNull()?.let { GENRES.getOrElse(it) { "" } } ?: s
        }

        private fun be(b: ByteArray, o: Int, n: Int): Int {
            var r = 0
            for (i in 0 until n) r = r shl 8 or (b[o + i].toInt() and 255)
            return r
        }

        private fun safe(b: ByteArray, o: Int) = (0..3).fold(0) { r, i -> r shl 7 or (b[o + i].toInt() and 127) }

        private fun undo(b: ByteArray): ByteArray {
            val o = ByteArray(b.size)
            var n = 0
            var i = 0
            while (i < b.size) {
                o[n++] = b[i]
                if (b[i] == 0xFF.toByte() && i + 1 < b.size && b[i + 1].toInt() == 0) i++
                i++
            }
            return o.copyOf(n)
        }

        private fun ByteArray.indexOf(from: Int, v: Int): Int {
            for (i in from until size) if (this[i].toInt() == v) return i
            return size
        }

        /** Poloha za textem ukončeným nulou (u UTF-16 dvěma). */
        private fun after(d: ByteArray, from: Int, enc: Int): Int {
            var i = from
            if (enc == 1 || enc == 2) {
                while (i + 1 < d.size) { if (d[i].toInt() == 0 && d[i + 1].toInt() == 0) return i + 2; i += 2 }
            } else while (i < d.size) { if (d[i].toInt() == 0) return i + 1; i++ }
            return d.size
        }

        private fun str(d: ByteArray, a: Int, z: Int, enc: Int): String {
            if (a >= z) return ""
            return when (enc) {
                1 -> {
                    val le = a + 1 < z && d[a] == 0xFF.toByte() && d[a + 1] == 0xFE.toByte()
                    val be = a + 1 < z && d[a] == 0xFE.toByte() && d[a + 1] == 0xFF.toByte()
                    val s = if (le || be) a + 2 else a
                    String(d, s, z - s, if (be) Charsets.UTF_16BE else Charsets.UTF_16LE).replace("\uFEFF", "")
                }
                2 -> String(d, a, z - a, Charsets.UTF_16BE)
                3 -> String(d, a, z - a, Charsets.UTF_8)
                else -> String(d, a, z - a, Charsets.ISO_8859_1)
            }
        }
    }
}
