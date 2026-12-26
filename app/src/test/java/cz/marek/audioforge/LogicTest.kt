package cz.marek.audioforge

import java.io.ByteArrayOutputStream
import kotlin.random.Random
import org.junit.Test

class LogicTest {
    private fun eq(a: Any?, b: Any?) { if (a != b) throw AssertionError("čekáno <$b>, vyšlo <$a>") }
    private fun yes(b: Boolean, m: String = "") { if (!b) throw AssertionError(m) }

    private fun lib(): List<Track> {
        val g = listOf("House", "Rock/Pop", "Trance", "Folk", "Jazz", "Metal", "Techno", "")
        return (0 until 160).flatMap { a -> (1..8).map { n ->
            Track("content://$a/$n", title = "Skladba $a-$n", artist = "Interpret ${a / 2}", album = "Album $a", dir = "/h/$a", duration = 200_000,
                trackNo = 9 - n, year = "${1975 + a % 50}", genre = g[a % 8], mtime = a * 86_400_000L, last = if (a == 7) 9 else 0)
        } } + Track("content://set", title = "Set", artist = "DJ", duration = 4_000_000, genre = "House")
    }

    @Test fun nazvy() {
        eq(guess("02 - Olympic - Jasná zpráva.mp3"), Triple("Olympic", "Jasná zpráva", 2))
        eq(guess("-1 - Rock This Party.mp3"), Triple("", "Rock This Party", 1))
        eq(guess("99 Luftballons.mp3"), Triple("", "Luftballons", 99))
        eq(guess("Skladba.flac"), Triple("", "Skladba", 0))
        eq(fold("Žlutý KŮŇ"), "zluty kun")
        eq(fmt(3_725_000), "1:02:05"); eq(fmt(65_900), "1:05")
        eq(listOf(1, 3, 5).map { plural(it) }, listOf("1 skladba", "3 skladby", "5 skladeb"))
        yes(isAudio("a.MP3") && !isAudio("a.jpg"))
    }

    @Test fun dailyMix() {
        val all = lib()
        // žánr, ve kterém je jediné album se spoustou hostů, není na mix
        val teens = (0 until 60).map { Track("t$it", title = "T$it", artist = if (it % 2 == 0) "A*Teens" else "A*Teens feat. Host $it",
            album = "Teen Spirit", genre = "Europop", plays = 20, duration = 200_000, year = "2001") }
        val by = (all + teens).associateBy { it.id }
        for (d in 0 until 60) {
            val m = Home.makeDaily(all + teens, "2026-01-$d", 1_000_000_000_000)
            eq(m.size, 6)
            val ids = m.flatMap { it.ids }
            eq(ids.size, ids.toSet().size)
            yes("content://set" !in ids)
            for (x in m) {
                val l = x.ids.map { by.getValue(it) }
                yes(l.size in 25..50, "délka ${l.size}")
                yes(l.groupBy { Home.lead(it) }.values.maxOf { it.size } <= 3, "interpret")
                yes(l.groupBy { it.album }.values.maxOf { it.size } <= 4, "album")
                yes(l.zipWithNext().count { (a, b) -> Home.lead(a) == Home.lead(b) } <= 3, "za sebou")
            }
        }
        // každý mix drží jeden styl
        val st = Home.styles(all)
        for (d in 0 until 40) Home.makeDaily(all, "s$d", 5).forEach { m ->
            val k = m.ids.map { st.getValue(it) }.toSet()
            yes(k.size == 1 || m.name == "Oldies" && setOf("Rock", "Pop", "").containsAll(k), "$k v ${m.name}"); yes(m.name.isNotEmpty()) }
        yes(Home.makeDaily(all, "x", 5).map { it.name }.toSet().size >= 4, "různé styly")
        // jediný styl v knihovně: pořád šest mixů, i když se skladby začnou opakovat
        val metal = (0 until 260).map { Track("m$it", title = "M$it", artist = "M${it / 10}", album = "M${it / 10}", genre = "Metal", duration = 200_000) }
        Home.makeDaily(metal, "x", 5).let { m -> eq(m.map { it.name }, List(6) { "Metal" }); eq(m.map { it.ids.toSet() }.toSet().size, 6) }
        eq(listOf("Eurodance", "Heavy Metal", "Pop Rock", "Dance-Pop", "Hip-Hop/Rap", "Other", "Vocal Trance", "Synthpop", "Therapy", "Alternative Rock", "(17)", "R&B").map { Home.style(it) },
            listOf("Taneční", "Metal", "Rock", "Taneční", "Hip-hop a R&B", "", "Taneční", "Pop", "Therapy", "Rock", "(17)", "Hip-hop a R&B"))
        eq(Home.styles(listOf(Track("1", artist = "A", genre = "House"), Track("2", artist = "A"), Track("3", artist = "B")))["2"], "Taneční")
        // rok rozdělí velký styl na období
        val rock = (0 until 200).map { Track("r$it", title = "R$it", artist = "B${it / 2}", album = "X$it", genre = "Rock", year = if (it < 100) "1994" else "2005", duration = 200_000) }
        eq(Home.themes(rock).map { it.name }, listOf("Rock · 1990–1999", "Rock · 2000–2009"))
        eq(Home.themes(rock.map { it.copy(year = "1968") }).map { it.name }, listOf("Oldies"))
        yes(Home.themes(rock.map { it.copy(genre = if (it.year == "1994") "Eurodance" else "House", year = "") }).map { it.name }.containsAll(listOf("Taneční", "Eurodance", "House")), "užší žánry")
        // hudba bez žánrů i roků nezůstane bez mixů
        yes(Home.makeDaily(rock.map { it.copy(genre = "", year = "") }, "x", 5).size >= 3)
        eq(Home.makeDaily(all, "x", 5).map { it.ids }, Home.makeDaily(all, "x", 5).map { it.ids })
        yes(Home.makeDaily(all, "x", 5).map { it.ids } != Home.makeDaily(all, "y", 5).map { it.ids })
        yes(Home.makeDaily(teens, "x", 5).isNotEmpty(), "malá knihovna")
        yes(Home.makeDaily(emptyList(), "x", 5).isEmpty())
        eq(Home.lead(Track("a", artist = "A*Teens feat. Host")), "a*teens")
    }

    @Test fun domu() {
        val all = lib()
        val al = Home.albums(all)
        eq(al.size, 160)
        eq(al.first { it.title == "Album 3" }.tracks.map { it.trackNo }, (1..8).toList())
        eq(Home.artists(all).size, 81)
        val va = Home.albums(listOf(Track("1", artist = "A", album = "V", dir = "/v"), Track("2", artist = "B", album = "V", dir = "/v"),
            Track("3", artist = "C", album = "V", dir = "/jine")))
        eq(va.map { it.tracks.size }.sorted(), listOf(1, 2)); eq(va.maxBy { it.tracks.size }.sub, "Různí interpreti")
        yes("rock" in Home.genres(all) && "pop" in Home.genres(all))
        val saved = listOf(Tile("saved", "1", "Můj", "", all.take(5)))
        var old: String? = null
        repeat(200) {
            val p = Home.randomPlaylist(all, saved, old)!!
            yes(p.key != old, "Jiné nabídlo totéž"); old = p.key
            val a = Home.randomAlbum(al, al[0].key)!!
            yes(a.key != al[0].key)
        }
        val lay = Home.complete(listOf(Home.Sec("genre:folk", true), Home.Sec("daily", false), Home.Sec("neznámá", true)))
        eq(lay.take(2).map { it.id }, listOf("genre:folk", "daily"))
        val s = Home.shelves(all, saved, Home.makeDaily(all, "x", 5), setOf(all[0].id), Home.defaults(), 1, 100)
        eq(s.map { it.id }, listOf("daily", "recent", "added", "random", "saved", "offline"))
        eq(s[1].tiles.map { it.title }, listOf("Album 7")); eq(s[2].tiles[0].title, "Album 159")
        eq(s.flatMap { x -> x.tiles.map { x.id + it.uid } }.let { it.size - it.toSet().size }, 0)
        yes(Home.shelves(all, saved, emptyList(), emptySet(), Home.SECTIONS.map { Home.Sec(it.first, true) }, 1, 100).size > 6)
        eq(Home.shelves(emptyList(), emptyList(), emptyList(), emptySet(), Home.defaults(), 1, 1).size, 0)
        yes(Home.randomPlaylist(emptyList(), emptyList(), null) == null)
    }

    @Test fun proud() {
        val now = 100 * 86_400_000L
        val l = (0 until 60).flatMap { a -> (0 until 12).map { i -> Track("p$a/$i", title = "S$a-$i", artist = "A$a", album = "D$a-${i / 6}", duration = 200_000, genre = if (a < 30) "Rock" else "Pop",
            plays = if (a < 6 && i < 8) 6 else 0, last = if (a < 6 && i < 8) now - 20 * 86_400_000L else 0) } }
        val q = Home.stream(l, emptyList(), emptyMap(), 40, Random(3), now)
        eq(q.size, 40); eq(q.toSet().size, 40)
        yes(q.windowed(4).all { w -> w.map { it.artist }.toSet().size == 4 }, "interpret se vrací až po čase")
        val sq = q.map { it.genre }
        yes(sq.zipWithNext().count { (a, b) -> a != b } <= 12, "styl drží ${sq.zipWithNext().count { (a, b) -> a != b }}")
        val fav = (1..20).sumOf { r -> Home.stream(l, emptyList(), emptyMap(), 40, Random(r), now).count { it.artist.drop(1).toInt() < 6 } } / 20.0
        yes(fav >= 6, "oblíbení $fav, náhodou by byli 4"); yes(q.count { it.plays == 0 } >= 10, "i neznámé")
        yes(q.count { it.plays == 0 } >= 10, "i neznámé")
        val more = Home.stream(l, q, emptyMap(), 40, Random(4), now)
        yes((q + more).toSet().size == 80 && more[0].artist != q.last().artist, "pokračování se neopakuje")
        val less = (1..10).sumOf { r -> Home.stream(l, emptyList(), mapOf("a0" to 6.0), 40, Random(r), now).count { it.artist == "A0" } }
        val norm = (1..10).sumOf { r -> Home.stream(l, emptyList(), emptyMap(), 40, Random(r), now).count { it.artist == "A0" } }
        yes(less * 2 < norm, "přeskakovaný ubývá $less < $norm")
        // po celém albu jednoho stylu se styl drží, i když skladba z fronty ve výběru není
        val al = l.filter { it.artist == "A40" }
        for (r in 1..20) for (end in listOf(al, al.map { it.copy(id = "x" + it.id) }))
            yes(Home.stream(l, end, emptyMap(), 15, Random(r), now, true).let { x -> x.size == 15 && x.count { it.genre == "Pop" } >= 13 }, "pokračování drží styl")
        // co hrálo nedávno (i na počítači nebo přeskočené), se nevrací; remaster je pořád stejná skladba
        eq(listOf("Hey (Remastered 2011)", "Hey - Radio Edit", "Hey (feat. Někdo) [Live]", "Hey (Part 2)", "(Live)", "Alive", "Hey feat. X").map(Home::core),
            listOf("hey", "hey", "hey", "hey (part 2)", "(live)", "alive", "hey"))
        val heard = HashMap<String, Long>()
        val seq = (0 until 12).flatMap { h -> Home.stream(l, emptyList(), emptyMap(), 15, Random(h), now + h * 3_600_000L, false, heard).map { Home.song(it) }.onEach { heard[it] = (now + h * 3_600_000L) / 1000 } }
        eq(seq.toSet().size, 180)
        eq(Home.stream(l.take(3), emptyList(), emptyMap(), 20, Random(1), now).size, 3)
        yes(Home.stream(emptyList(), emptyList(), emptyMap(), 20, Random(1), now).isEmpty())
    }

    @Test fun nastaveni() {
        fun h(vararg l: String) = l.map { Home.Sec(it.trim('-'), it[0] != '-') }
        eq(Shared.keep(h("daily", "offline", "genre:rock", "best"), h("best", "daily")), h("best", "daily", "offline"))
        eq(Shared.keep(h("offline", "daily"), h("-daily")), h("offline", "-daily"))
        val d = mapOf("view" to "grid", "go_on" to "true")
        val r = "radio:http://a"
        fun o(ts: Long, v: String?) = Shared.Opt(ts, v)
        fun m(cur: Map<String, String?>, st: Map<String, Shared.Opt>, now: Long, vararg x: Map<String, Shared.Opt>) = Shared.merge(d + cur, st, x.toList(), now, d).let { it.state to it.take }
        eq(m(emptyMap(), emptyMap(), 10), emptyMap<String, Shared.Opt>() to emptyMap<String, String?>())                 // výchozí hodnoty se neposílají
        eq(m(mapOf("view" to "big"), emptyMap(), 10, mapOf("view" to o(5, "small"))), mapOf("view" to o(5, "small")) to mapOf("view" to "small"))    // poprvé platí cloud
        val st = mapOf("view" to o(5, "small"))
        eq(m(mapOf("view" to "list"), st, 10, st), mapOf("view" to o(10, "list")) to emptyMap<String, String?>())        // vlastní změna je novější
        eq(m(mapOf("view" to "small"), st, 30, mapOf("view" to o(20, "grid")), mapOf("view" to o(15, "big"))).second, mapOf("view" to "grid"))
        eq(m(mapOf("view" to "big"), mapOf("view" to o(99, "list")), 10).first, mapOf("view" to o(100, "big")))          // hodiny pozadu
        val a = m(mapOf(r to "A"), emptyMap(), 10).first
        eq(m(emptyMap(), a, 20).first[r], o(20, null))
        eq(m(mapOf(r to "B"), a, 20).first, a)
        eq(m(mapOf(r to "A"), a, 30, mapOf(r to o(20, null))).second, mapOf(r to null))
    }

    @Test fun sdilene() {
        val (ma, mb, mc) = listOf("a", "b", "c").map { k -> List(12) { "$k$it" } }
        val ms = listOf(ma, mb, mc)
        eq(listOf(ma, ma.reversed(), ma + mb, mb + mc, ma.take(1), ma + listOf("x", "y"), listOf("x"), ma + mb + mc, emptyList()).map { Home.nextMix(it, ms) },
            listOf(1, 1, 2, 0, null, null, null, null, null))
        val one = Ref("Já", "A", "", 100, "", "H/K/D/a.mp3")
        val raw = Ref("", "a", "", 100, "", "K/D/a.mp3")
        fun favs(vararg m: Shared.Favs) = Shared.Favs(Shared.joinFavs(m.map { it.songs }))
        val pc = favs().toggled(one, 10)
        check(pc.on(one) && pc.on(raw) && pc.list() == listOf(one) && !pc.on(Ref("Jiný", "B", "", 100, "", "H/K/D/a.mp3")) && !pc.on(Ref("", "a", "", 300, "", "Jiný/E/a.mp3")))
        val tel = favs(pc).toggled(raw, 20)
        check(!tel.on(one) && !favs(pc, tel).on(one) && favs(tel, pc).list().isEmpty() && favs(tel).toggled(one, 5).on(one))
        val two = favs(favs().toggled(raw, 10), favs().toggled(one, 30))
        check(two.songs.size == 2 && two.toggled(raw, 40).list().isEmpty())
        val fs = Shared.Files<Int>()
        fs.add("A/Album 1/CD1/01.mp3", 100, "x", 1)
        fs.add("A/Album 2/CD1/01.mp3", 150, "y", 2)
        val g = { p: String, s: Long -> fs.find(Ref("", "?", "", s, "", p)) }
        check(g("pCloud/Á/Album 2/CD1/01.mp3", 0) == 2 && g("B/Jiné/CD1/01.mp3", 300) == null && g("B/Jiné/CD2/01.mp3", 0) == null)
        check(Shared.tail("C:\\Users\\M\\Hudba\\A\\B\\c.mp3") == "Hudba/A/B/c.mp3")
        val (a, b, c, d) = listOf("A", "B", "C", "D").map { Ref("Já", it, "", 100, "") }
        val has = { r: Ref -> r.title != "B" }
        check(Shared.weave(listOf(c, a), listOf(a, b, c), listOf(a.key, c.key)) == listOf(c, a, b))
        check(Shared.weave(listOf(a, c, d), listOf(b, a, c), listOf(a.key, c.key)) == listOf(b, a, c, d))
        val x = Shared.step(mapOf("Můj" to listOf(a, b)), emptyMap(), emptyMap(), emptyList(), has, 10, "PC")
        check(x.state["muj"] == Shared.PL("Můj", 10, false, listOf(a, b)) && x.writes.isEmpty() && x.renames.isEmpty())
        check(Shared.step(mapOf("Můj" to listOf(a, b)), x.state, x.seen, emptyList(), has, 20, "PC").state == x.state)
        // telefon ho dostane, „B“ nemá, přidá „D“ a „B“ se neztratí
        val y = Shared.step(emptyMap(), emptyMap(), emptyMap(), listOf(x.state), has, 30, "mobil")
        check(y.writes == mapOf("Můj" to listOf(a)))
        val z = Shared.step(mapOf("Můj" to listOf(a, d)), y.state, y.seen, listOf(x.state), has, 40, "mobil")
        check(z.state["muj"]!!.let { it.songs == listOf(a, b, d) && it.ts == 40L } && z.writes.isEmpty())
        val q = Shared.step(mapOf("Můj" to listOf(a, b)), x.state, x.seen, listOf(z.state), { true }, 50, "PC")
        check(q.writes == mapOf("Můj" to listOf(a, b, d)) && q.state["muj"]!!.ts == 40L)
        // smazání se přenese, stejný název s jiným obsahem se nepřepíše
        val del = Shared.step(emptyMap(), z.state, z.seen, emptyList(), has, 60, "mobil")
        check(del.state["muj"]!!.gone)
        val e = Shared.step(mapOf("Můj" to listOf(a, b, d)), q.state, q.seen, listOf(del.state), has, 70, "PC")
        check(e.gone == listOf("Můj") && "muj" !in e.seen)
        val f = Shared.step(mapOf("X" to listOf(a)), emptyMap(), emptyMap(), listOf(mapOf("x" to Shared.PL("X", 5, false, listOf(c, d)))), has, 80, "mobil")
        check(f.renames == mapOf("X" to "X (mobil)") && f.writes == mapOf("X" to listOf(c, d)) && f.state["x (mobil)"]!!.songs == listOf(a))
    }

    @Test fun prehledy() {
        val l = lib()
        fun s(t: Track, n: Int) = Best.Song(t.artist, t.title, t.album, n, n * 200L)
        val a = l.filter { it.bare.not() && it.artist.isNotEmpty() }.take(30)
        val data = mapOf("2026-12" to a.take(10).mapIndexed { i, t -> s(t, 20 - i) } + s(a[3], 50).copy(title = a[3].title.uppercase()),
            "2026-11" to a.drop(10).take(10).map { s(it, 2) }, "2027-01" to a.drop(20).take(6).map { s(it, 1) }, "2026-10" to a.take(3).map { s(it, 9) })
        eq(Best.periods(data.keys, "2027-01"), listOf("2027-01", "2026", "2026-12", "2026-11", "2026-10"))
        val r = Best.recaps(data, l, "2027-01")
        eq(r.map { it.title }, listOf("Leden 2027 zatím", "Best of 2026", "Best of prosinec 2026", "Best of listopad 2026"))      // říjen má málo skladeb
        eq(r[2].songs[0].first.id, a[3].id); eq(r[2].songs[0].second, 67); eq(r[2].songs.size, 10)       // dvě zařízení se sečtou
        eq(r[1].plays, r[2].plays + r[3].plays + 27); eq(r[1].sec, r[1].plays * 200L)
        yes(r.all { x -> x.songs.map { it.second }.zipWithNext().all { (p, q) -> p >= q } }, "pořadí")
        eq(Best.time(43_500), "12 h 5 min"); eq(Best.recaps(emptyMap(), l, "2027-01").size, 0)
        eq(Best.key("ABBA feat. Host", "Název Č"), Best.key("Abba", "nazev c"))
    }

    @Test fun zdroj() {
        val phone = lib()
        val cloud = lib().map { it.copy(id = "dav://a/" + it.id, src = "a") }.filter { it.album.isNotEmpty() }
        val mix = Home.source(phone + cloud, "prefer", "x")
        eq(mix.count { it.cloud }, cloud.size)
        yes(mix.count { !it.cloud } in 1..cloud.size / 4, "z telefonu ${mix.count { !it.cloud }}")
        yes(Home.source(phone + cloud, "prefer", "y").toSet() != mix.toSet(), "další den jiná alba")
        eq(Home.source(phone, "prefer", "x").size, phone.size)          // bez cloudu se bere telefon
        yes(Home.source(phone + cloud, "cloud", "x").all { it.cloud }); yes(Home.source(phone + cloud, "local", "x").none { it.cloud })
        eq(Home.source(phone + cloud, "all", "x").size, phone.size + cloud.size)
        // bez ID3 a dosud nepřečtené do výběrů nepatří
        val odd = cloud.mapIndexed { i, t -> when (i % 4) { 0 -> t.copy(bare = true); 1 -> t.copy(tagged = false); else -> t } }
        val s = Home.source(odd, "prefer", "x")
        eq(s.size, odd.size / 2); yes(s.none { it.bare || !it.tagged })
        val sh = Home.shelves(s, emptyList(), Home.makeDaily(s, "x", 5), emptySet(), Home.SECTIONS.map { Home.Sec(it.first, true) }, 1, 100, odd.map { it.copy(plays = 3, last = 5) })
        yes(sh.flatMap { it.tiles }.flatMap { it.tracks }.none { it.bare || !it.tagged }, "v řadách na Domů")
    }

    @Test fun slozky() {
        val n = mapOf("local" to "Telefon", "a" to "pCloud")
        fun c(d: String, f: String, bare: Boolean = false, tagged: Boolean = true) = Track("dav://a$d/$f", "a", f, dir = d, bare = bare, tagged = tagged)
        val l = listOf(c("/Hudba/Rock", "10 x.mp3"), c("/Hudba/Rock", "2 y.mp3", bare = true), c("/Hudba/Rock/Živě", "1.mp3"), c("/Hudba/Pop", "a.mp3", tagged = false),
            Track("content://1", title = "T", dir = "Music/Já"))
        eq(Home.folder(l, "", n).first.map { it.title }, listOf("pCloud", "Telefon"))
        eq(Home.folder(l, "a|", n).first.map { it.title }, listOf("Hudba"))
        val (f, t) = Home.folder(l, "a|Hudba/Rock", n)
        eq(f.map { it.title }, listOf("Živě")); eq(t.map { it.title }, listOf("2 y.mp3", "10 x.mp3"))
        eq(Home.folder(l, "a|Hudba", n).first.map { it.title to it.tracks.size }, listOf("Pop" to 1, "Rock" to 3))
        eq(Home.folderStart(l.filter { it.cloud }, "", n)!!.key, "a|Hudba")
        eq(Home.folderStart(l, "", n), null); eq(Home.folderStart(emptyList(), "", n), null)
        eq(listOf(0, 1, 2).map { Home.tagFilter(l, it).size }, listOf(5, 3, 1))
    }

    // --- ID3 ---
    private class Mem(val d: ByteArray, var got: Long = 0) : Bytes {
        override val size get() = d.size.toLong()
        override fun read(pos: Long, len: Int): ByteArray {
            if (pos >= d.size) return ByteArray(0)
            return d.copyOfRange(pos.toInt(), minOf(d.size, pos.toInt() + len)).also { got += it.size }
        }
    }

    private fun n4(n: Int, bits: Int) = ByteArray(4) { (n shr (bits * (3 - it)) and ((1 shl bits) - 1)).toByte() }
    private fun frame(id: String, body: ByteArray, ver: Int) = id.toByteArray() + n4(body.size, if (ver == 4) 7 else 8) + ByteArray(2) + body
    private fun tag(ver: Int, vararg f: ByteArray): ByteArray {
        val b = f.fold(ByteArray(0)) { a, x -> a + x } + ByteArray(50)
        return "ID3".toByteArray() + byteArrayOf(ver.toByte(), 0, 0) + n4(b.size, 7) + b
    }

    private fun mpeg(frames: Int, xing: Int): ByteArray {
        val o = ByteArrayOutputStream()
        repeat(frames) { i ->
            val f = ByteArray(417)
            f[0] = 0xFF.toByte(); f[1] = 0xFB.toByte(); f[2] = 0x90.toByte(); f[3] = 0x44
            if (i == 0 && xing > 0) { "Xing".toByteArray().copyInto(f, 36); f[43] = 1; n4(xing, 8).copyInto(f, 44) }
            o.write(f)
        }
        return o.toByteArray()
    }

    @Test fun id3() {
        val jpg = byteArrayOf(-1, 0xD8.toByte(), -1, 0xE0.toByte()) + ByteArray(300_000) { 7 }
        val pic = byteArrayOf(0) + "image/jpeg\u0000".toByteArray() + byteArrayOf(3) + "Obal\u0000".toByteArray() + jpg
        for (ver in listOf(3, 4)) {
            val m = Mem(tag(ver, frame("TIT2", byteArrayOf(1) + byteArrayOf(-1, -2) + "Žluťoučký".toByteArray(Charsets.UTF_16LE), ver),
                frame("APIC", pic, ver), frame("TPE1", byteArrayOf(3) + "Kůň".toByteArray(), ver), frame("TCON", byteArrayOf(0) + "(17)".toByteArray(), ver),
                frame("TRCK", byteArrayOf(0) + "3/12".toByteArray(), ver), frame(if (ver == 4) "TDRC" else "TYER", byteArrayOf(0) + "1999".toByteArray(), ver),
                frame("USLT", byteArrayOf(3) + "ces\u0000slova\nzpívám".toByteArray(), ver),
                frame("SYLT", byteArrayOf(3) + "ces".toByteArray() + byteArrayOf(2, 1) + "\u0000raz\u0000".toByteArray() + n4(500, 8) + "dva\u0000".toByteArray() + n4(1500, 8), ver),
            ) + mpeg(40, 1000))
            val t = Id3(m)
            eq(listOf(t.title, t.artist, t.genre, t.trackNo, t.year, t.lyrics), listOf("Žluťoučký", "Kůň", "Rock", 3, "1999", "slova\nzpívám"))
            eq(t.synced, listOf(Line(500, "raz"), Line(1500, "dva")))
            yes(m.got < 5000, "kvůli značkám se nesmí stahovat obal: ${m.got}")
            eq(t.duration(), 1000L * 1152 * 1000 / 44100)
            eq(t.picture()!!.size, jpg.size)
        }
        val plain = Id3(Mem(mpeg(100, 0)))
        eq(plain.title, ""); yes(plain.duration() in 2500..2700, "${plain.duration()}")
        val v1 = ByteArray(128); "TAG".toByteArray().copyInto(v1); "Název".toByteArray(charset("windows-1250")).copyInto(v1, 3); v1[126] = 5; v1[127] = 3
        Id3(Mem(mpeg(5, 0) + v1)).let { eq(listOf(it.title, it.trackNo, it.genre), listOf("Název", 5, "Dance")) }
        // poškozené soubory nesmí shodit čtení
        val rnd = Random(1)
        val good = tag(3, frame("TIT2", byteArrayOf(0) + "abc".toByteArray(), 3), frame("APIC", pic.copyOf(900), 3), frame("USLT", byteArrayOf(1) + ByteArray(9) { 5 }, 3))
        repeat(3000) {
            val d = good.copyOf(rnd.nextInt(5, good.size)); repeat(6) { d[rnd.nextInt(if (it < 3) d.size else minOf(60, d.size))] = rnd.nextInt().toByte() }
            Id3(Mem(d)).let { t -> t.duration(); t.picture(); t.trackNo; t.genre }
        }
        eq(Id3.genreName("(17)Prog"), "Prog"); eq(Id3.genreName("Hip-Hop"), "Hip-Hop")
    }

    @Test fun texty() {
        eq(Lrc.parse("[ar:x]\n[offset:500]\n[00:03.50][00:01.5]opakuje <00:01.60>se\n[00:02:25]druhý\n[01:00]\n"),
            listOf(Line(1000, "opakuje se"), Line(1750, "druhý"), Line(3000, "opakuje se"), Line(59500, "")))
        eq(Lrc.parse("\n\nprvní\n\n[Refrén]\ndruhý\n").map { it.text }, listOf("první", "", "[Refrén]", "druhý"))
        val l = Lyrics(Lrc.parse("[00:01.00]a\n[00:02.00]b"))
        eq(listOf(0L, 1000L, 2500L).map { l.at(it) }, listOf(-1, 0, 1))
        yes(Lrc.like("Jasná zpráva", "jasna zprava!") > .99 && Lrc.like("Jasná zpráva", "Okno mé lásky") < .4)
        eq(Lrc.NOISE.replace("Song (Official Video)", ""), "Song"); eq(Lrc.NOISE.replace("Song - 2011 Remaster", ""), "Song")
    }

    @Test fun webdav() {
        val x = """<?xml version="1.0"?><D:multistatus xmlns:D="DAV:"><D:response><D:href>/dav/Hudba/</D:href><D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat></D:response>
<D:response><D:href>/dav/Hudba/b%20%23%2B%C5%BE.mp3</D:href><D:propstat><D:prop><D:getcontentlength>12</D:getcontentlength><D:getlastmodified>Wed, 23 Dec 2026 10:00:00 GMT</D:getlastmodified><D:resourcetype/></D:prop></D:propstat></D:response>
<D:response><D:href>https://srv.cz/dav/Hudba/Alba/</D:href><D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat></D:response></D:multistatus>"""
        val l = DavXml.parse(x.toByteArray(), "/dav/", "/Hudba")
        eq(l, listOf(Entry("Alba", "/Hudba/Alba", true), Entry("b #+ž.mp3", "/Hudba/b #+ž.mp3", false, 12, 1798020000000)))
    }
}
