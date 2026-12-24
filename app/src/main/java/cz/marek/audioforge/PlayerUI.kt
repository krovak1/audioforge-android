package cz.marek.audioforge

import androidx.activity.compose.*
import androidx.activity.result.contract.*
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Název, interpret a doplněk toho, co hraje; u rádia hlášená skladba. */
@Composable
fun nowText(): Triple<String, String, String> {
    val t = Engine.current ?: return Triple("AudioForge", "", "")
    val a = Engine.onAir
    return if (t.live && a != null) Triple(a.second, a.first, t.title) else Triple(t.title, t.artist, if (t.live) "Živé vysílání" else listOf(t.album, t.year).filter { it.isNotEmpty() }.joinToString(" · "))
}

@Composable
fun MiniPlayer(vm: AppVM) {
    val t = Engine.current ?: return
    val (title, artist, more) = nowText()
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface)
        .border(1.dp, Border, RoundedCornerShape(16.dp)).clickable { vm.playerOpen = true }) {
        Row(Modifier.padding(start = 8.dp, top = 7.dp, bottom = 7.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            if (t.live) StationLogo(t.logo, t.title, Modifier.size(46.dp)) else Cover(t, t.title, Modifier.size(46.dp), 10.dp)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(artist.ifEmpty { more }, fontSize = 12.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = { Engine.toggle() }) {
                if (Engine.buffering && Engine.wants) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                else Icon(if (Engine.wants) Icons.Default.Pause else Icons.Default.PlayArrow, if (Engine.wants) "Pauza" else "Přehrát", tint = Accent, modifier = Modifier.size(30.dp))
            }
            IconButton(onClick = { Engine.next() }, enabled = Engine.index < Engine.queue.size - 1 || Engine.shuffle) { Icon(Icons.Default.SkipNext, "Další") }
        }
        if (!t.live && Engine.duration > 0) Box(Modifier.fillMaxWidth().height(2.5.dp).background(Surface2)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth((Engine.position.toFloat() / Engine.duration).coerceIn(0f, 1f)).background(accentBrush()))
        }
    }
}

@Composable
fun PlayerScreen(vm: AppVM) {
    val t = Engine.current
    if (t == null) { LaunchedEffect(Unit) { vm.playerOpen = false }; return }
    var queue by remember { mutableStateOf(false) }
    var sleep by remember { mutableStateOf(false) }
    LaunchedEffect(vm.lyricsOpen, t.id, Engine.onAir) { if (vm.lyricsOpen) vm.loadLyrics() }
    Surface(Modifier.fillMaxSize().pointerInputX { vm.playerOpen = false }, color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize().background(bgBrush())) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { vm.playerOpen = false }) { Icon(Icons.Default.KeyboardArrowDown, "Zavřít přehrávač", Modifier.size(30.dp)) }
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = { sleep = true }) { Icon(Icons.Default.Bedtime, "Časovač vypnutí", tint = if (Engine.sleepAt > 0) Accent else Dim) }
                    IconButton(onClick = { vm.showLyrics(!vm.lyricsOpen) }) { Icon(Icons.Default.Lyrics, "Text skladby", tint = if (vm.lyricsOpen) Accent else Dim) }
                    IconButton(onClick = { queue = true }) { Icon(Icons.AutoMirrored.Filled.QueueMusic, "Fronta", tint = Dim) }
                    IconButton(onClick = { vm.menuTitle = t.title; vm.menuTracks = listOf(t) }, enabled = !t.live) { Icon(Icons.Default.MoreVert, "Nabídka", tint = Dim) }
                }
                if (isWide() || LocalConfiguration.current.screenHeightDp < 520) Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                    Box(Modifier.weight(1f).fillMaxHeight().padding(bottom = 14.dp)) { Stage(vm, t) }
                    Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.Center) { Controls(vm, t) }
                } else {
                    Box(Modifier.weight(1f).fillMaxWidth()) { Stage(vm, t) }
                    Controls(vm, t)
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
    if (vm.vizFull) VisualFull(vm)
    if (queue) QueueSheet(vm) { queue = false }
    if (sleep) AlertDialog(onDismissRequest = { sleep = false }, title = { Text("Časovač vypnutí") }, text = {
        Column {
            if (Engine.sleepAt > 0) MenuRow("Zrušit, zbývá ${((Engine.sleepAt - System.currentTimeMillis()) / 60_000 + 1)} min", Icons.Default.Close) { Engine.sleep(0); sleep = false }
            listOf(15, 30, 45, 60, 90).forEach { m -> MenuRow("Za $m minut", Icons.Default.Bedtime) { Engine.sleep(m); sleep = false } }
        }
    }, confirmButton = { TextButton(onClick = { sleep = false }) { Text("Zavřít") } })
}

/** Obal, nebo text skladby. */
@Composable
private fun Stage(vm: AppVM, t: Track) {
    if (vm.lyricsOpen) return LyricsPane(vm)
    if (vm.vizOpen) return Visual(vm, Modifier.fillMaxSize().padding(vertical = 10.dp))
    BoxWithConstraints(Modifier.fillMaxSize().padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
        val m = Modifier.size(minOf(maxWidth, maxHeight, 420.dp))
        Box(m.clickable(remember { MutableInteractionSource() }, null) { vm.pickVizOpen(true) }) {
            if (t.live) StationLogo(t.logo, t.title, Modifier.fillMaxSize()) else Cover(t, t.title, Modifier.fillMaxSize(), 20.dp)
            Box(Modifier.align(Alignment.BottomEnd).padding(10.dp).size(38.dp).clip(CircleShape).background(Color.Black.copy(alpha = .45f)), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.GraphicEq, "Vizualizace", tint = Color.White, modifier = Modifier.size(22.dp))
            }
        }
    }
}

@Composable
private fun Controls(vm: AppVM, t: Track) {
    Lcd(vm)
    var drag by remember(t.id) { mutableStateOf<Float?>(null) }
    val d = Engine.duration
    if (!t.live) {
        Slider(drag ?: if (d > 0) (Engine.position.toFloat() / d).coerceIn(0f, 1f) else 0f, { drag = it }, enabled = d > 0,
            onValueChangeFinished = { drag?.let { Engine.seek((it * d).toLong()) }; drag = null }, modifier = Modifier.padding(top = 4.dp))
        Row(Modifier.offset(y = (-6).dp), verticalAlignment = Alignment.CenterVertically) {
            Text(fmt(((drag ?: -1f).takeIf { it >= 0 }?.let { (it * d).toLong() }) ?: Engine.position), fontSize = 12.sp, color = Dim)
            Spacer(Modifier.weight(1f))
            val fav = remember(t.id, Share.favs) { Share.isFav(t) }
            IconButton(onClick = { Share.love(listOf(t)) }, Modifier.size(42.dp)) {
                Icon(if (fav) Icons.Default.Favorite else Icons.Default.FavoriteBorder, if (fav) "Odebrat z oblíbených" else "Přidat k oblíbeným", tint = if (fav) Color(0xFFF472B6) else Dim)
            }
            Spacer(Modifier.width(18.dp))
            IconButton(onClick = { vm.addTo = listOf(t) }, Modifier.size(42.dp)) { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, "Přidat do playlistu", tint = Dim) }
            Spacer(Modifier.weight(1f))
            Text(fmt(d), fontSize = 12.sp, color = Dim)
        }
    } else Spacer(Modifier.height(18.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { Engine.toggleShuffle() }) { Icon(Icons.Default.Shuffle, "Náhodně", tint = if (Engine.shuffle) Accent else Dim) }
        IconButton(onClick = { Engine.prev() }, Modifier.size(54.dp)) { Icon(Icons.Default.SkipPrevious, "Předchozí", Modifier.size(36.dp)) }
        Box(Modifier.size(70.dp).clip(CircleShape).background(accentBrush()).clickable { Engine.toggle() }, contentAlignment = Alignment.Center) {
            if (Engine.buffering && Engine.wants) CircularProgressIndicator(Modifier.size(34.dp), color = Color.White, strokeWidth = 3.dp)
            else Icon(if (Engine.wants) Icons.Default.Pause else Icons.Default.PlayArrow, if (Engine.wants) "Pauza" else "Přehrát", tint = Color.White, modifier = Modifier.size(42.dp))
        }
        IconButton(onClick = { Engine.next() }, Modifier.size(54.dp)) { Icon(Icons.Default.SkipNext, "Další", Modifier.size(36.dp)) }
        IconButton(onClick = { Engine.cycleRepeat() }) {
            Icon(if (Engine.repeat == 1) Icons.Default.RepeatOne else Icons.Default.Repeat, "Opakovat", tint = if (Engine.repeat == 0) Dim else Accent)
        }
    }
}

/** Displej jako v AudioForge pro počítač: název, sedmisegmentový čas a spektrum s padajícími špičkami. */
@Composable
private fun Lcd(vm: AppVM) {
    val p = Pal0
    val (title, artist, more) = nowText()
    val st = remember { Spectrum.Bars(24) }
    val frame = vizFrame { if (vm.lcdViz == "bars") st.step(it, Engine.playing) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.lcd).border(1.dp, Border, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 11.dp)) {
        Text(title, color = p.lcdFg, fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1, modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE))
        Text(listOf(artist, more).filter { it.isNotEmpty() }.joinToString(" · "), color = p.lcdFg.copy(alpha = .72f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(Modifier.padding(top = 9.dp), verticalAlignment = Alignment.Bottom) {
            val s = Engine.position / 1000
            Canvas(Modifier.size(92.dp, 34.dp)) { clock(if (s >= 3600) "%d%02d".format((s / 3600) % 100, s / 60 % 60).padStart(4, '0') else "%02d%02d".format(s / 60, s % 60), p) }
            // klepnutí přepíná spektrum, osciloskop a vypnuto jako na počítači
            Canvas(Modifier.weight(1f).height(38.dp).padding(start = 16.dp).clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Spektrum nebo osciloskop") { vm.nextLcd() }) {
                frame.value
                when (vm.lcdViz) {
                    "bars" -> drawBars(p, st, size.height / 9)
                    "wave" -> drawWave(p.lcdFg, Spectrum.wave(1400, Engine.playing), 1.6.dp.toPx())
                    else -> {}
                }
            }
        }
    }
}

private val SEG = listOf(0x77, 0x24, 0x5D, 0x6D, 0x2E, 0x6B, 0x7B, 0x25, 0x7F, 0x6F)      // bity: nahoře, vlevo nahoře, vpravo nahoře, střed, vlevo dole, vpravo dole, dole

private fun androidx.compose.ui.graphics.drawscope.DrawScope.clock(s: String, p: Pal) {
    val w = size.width / 4.75f
    val h = size.height
    val t = w * .2f
    fun bar(x: Float, y: Float, bw: Float, bh: Float, on: Boolean) = drawRoundRect(if (on) p.lcdFg else p.lcdDim, Offset(x, y), Size(bw, bh), androidx.compose.ui.geometry.CornerRadius(t * .4f))
    s.takeLast(4).forEachIndexed { i, c ->
        val x = i * w * 1.1f + if (i > 1) w * .42f else 0f
        val dw = w * .9f
        val m = SEG[c - '0']
        val g = t * .18f
        bar(x + t * .5f, 0f, dw - t, t, m and 1 != 0)
        bar(x, t * .5f + g, t, h / 2 - t * .5f - 2 * g, m and 2 != 0)
        bar(x + dw - t, t * .5f + g, t, h / 2 - t * .5f - 2 * g, m and 4 != 0)
        bar(x + t * .5f, h / 2 - t / 2, dw - t, t, m and 8 != 0)
        bar(x, h / 2 + g, t, h / 2 - t * .5f - 2 * g, m and 16 != 0)
        bar(x + dw - t, h / 2 + g, t, h / 2 - t * .5f - 2 * g, m and 32 != 0)
        bar(x + t * .5f, h - t, dw - t, t, m and 64 != 0)
    }
    val cx = 2 * w * 1.1f + w * .1f
    bar(cx, h * .28f, t, t, true)
    bar(cx, h * .62f, t, t, true)
}

/** Text běží s hudbou; klepnutí na řádek přetočí skladbu, dlouhý stisk nabídne posun a jinou verzi. */
@Composable
private fun LyricsPane(vm: AppVM) {
    val l = vm.lyrics
    var pick by remember { mutableStateOf(false) }
    Column {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (l == null || l.lines.isEmpty()) Center(vm.lyricsMsg.ifEmpty { "Skladba beze slov" }) else {
                val st = rememberLazyListState()
                val now = l.at(Engine.position)
                // bez časování se poloha odhadne podle toho, kolik skladby už zaznělo
                val goal = if (l.synced) now else if (Engine.duration > 0) (((Engine.position.toFloat() / Engine.duration - .06f) / .88f).coerceIn(0f, 1f) * l.lines.size).toInt() else -1
                var hold by remember { mutableStateOf(0L) }
                val dragged by st.interactionSource.collectIsDraggedAsState()
                LaunchedEffect(dragged) { if (dragged) hold = System.currentTimeMillis() + 5000 }
                LaunchedEffect(goal, l) {
                    if (goal >= 0 && System.currentTimeMillis() > hold && !dragged) st.animateScrollToItem(goal.coerceAtMost(l.lines.size - 1), -(st.layoutInfo.viewportSize.height * .36f).toInt())
                }
                LazyColumn(Modifier.fillMaxSize(), st, contentPadding = PaddingValues(vertical = 14.dp)) {
                    itemsIndexed(l.lines) { i, x ->
                        Text(x.text.ifEmpty { "♪" }, textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 27.sp,
                            color = when { i == now && l.synced -> Accent; l.synced -> Dim.copy(alpha = if (x.text.isEmpty()) .3f else .85f); else -> MaterialTheme.colorScheme.onSurface.copy(alpha = if (x.text.isEmpty()) 0f else 1f) },
                            modifier = Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, null, enabled = l.synced) { Engine.seek(maxOf(0, x.at - l.shift)) }.padding(vertical = 6.dp))
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            if (l?.synced == true) {
                TextButton(onClick = { vm.shiftLyrics(-500) }) { Text("−0,5 s") }
                TextButton(onClick = { vm.shiftLyrics(500) }) { Text("+0,5 s") }
            }
            if (vm.song()?.third?.isNotEmpty() == true) TextButton(onClick = { pick = true }) { Text("Jiný text") }
        }
    }
    if (pick) LyricsPick(vm) { pick = false }
}

@Composable
private fun LyricsPick(vm: AppVM, close: () -> Unit) {
    val (_, a, t) = vm.song() ?: return close()
    val r by produceState<Result<List<LyricsNet.Hit>>?>(null) { value = withContext(Dispatchers.IO) { runCatching { LyricsNet.search(a, t) } } }
    AlertDialog(onDismissRequest = close, title = { Text("Jiný text") }, text = {
        val x = r
        when {
            x == null -> CircularProgressIndicator()
            x.isFailure -> Text("Databáze textů teď neodpovídá.")
            x.getOrThrow().isEmpty() -> Text("Databáze k téhle skladbě nic nemá.")
            else -> LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(x.getOrThrow()) { h ->
                    MenuRow("${h.name}  ${fmt(h.duration)}", if (h.synced) Icons.Default.Timer else Icons.Default.Description) { LyricsNet.pick(a, t, h); vm.loadLyrics(true); close() }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = close) { Text("Zavřít") } })
}

@Composable
private fun QueueSheet(vm: AppVM, close: () -> Unit) {
    val q = Engine.queue
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        val st = rememberLazyListState((Engine.index - 2).coerceAtLeast(0))
        Row(Modifier.padding(start = 18.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Fronta · ${plural(q.size)}", fontWeight = FontWeight.Bold, fontSize = 17.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { vm.addTo = q.filter { !it.live }; close() }) { Text("Uložit") }
            TextButton(onClick = { Engine.clear(); close() }) { Text("Vyčistit") }
        }
        LazyColumn(Modifier.fillMaxHeight(.85f), st, contentPadding = PaddingValues(8.dp, 0.dp, 8.dp, 30.dp)) {
            itemsIndexed(q) { i, t ->
                TrackRow(vm, t, "${i + 1}", cover = false, trailing = {
                    IconButton(onClick = { Engine.move(i, i - 1) }, Modifier.size(32.dp), enabled = i > 0) { Icon(Icons.Default.KeyboardArrowUp, "Nahoru", tint = Dim) }
                    IconButton(onClick = { Engine.remove(i) }, Modifier.size(32.dp)) { Icon(Icons.Default.Close, "Odebrat", tint = Dim, modifier = Modifier.size(18.dp)) }
                }) { Engine.jump(i) }
            }
        }
    }
}

/** Stažení prstem dolů zavře přehrávač. */
private fun Modifier.pointerInputX(close: () -> Unit) = this.pointerInput(Unit) {
    var sum = 0f
    detectVerticalDragGestures(onDragStart = { sum = 0f }, onDragEnd = { if (sum > 180.dp.toPx()) close() }) { _, d -> sum += d }
}
