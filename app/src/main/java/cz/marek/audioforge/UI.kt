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

val VIEWS = listOf("big" to "Velké dlaždice", "grid" to "Střední dlaždice", "small" to "Malé dlaždice", "list" to "Seznam", "compact" to "Kompaktní seznam")

val TAG_FILTERS = listOf("Všechny skladby", "Jen s ID3 tagy", "Jen bez ID3 tagů")

fun viewIcon(k: String) = when (k) {
    "big" -> Icons.Default.CropSquare
    "small" -> Icons.Default.Apps
    "list" -> Icons.AutoMirrored.Filled.ViewList
    "compact" -> Icons.Default.ViewHeadline
    else -> Icons.Default.GridView
}

/** Klíč pro překreslení: rozměry obrazovky v dp. */
@Composable
fun isWide(): Boolean = LocalConfiguration.current.let { it.screenWidthDp >= 720 && it.screenWidthDp > it.screenHeightDp * .9f }

// ============================================================ obaly
private fun hue(s: String) = ((s.hashCode() % 360) + 360) % 360f

@Composable
fun Cover(t: Track?, title: String, modifier: Modifier, corner: Dp = 12.dp) {
    val bmp by produceState(t?.let { Covers.peek(it) }, t?.coverKey) { value = t?.let { Covers.get(it) } }
    Box(modifier.clip(RoundedCornerShape(corner)).background(Brush.linearGradient(listOf(Color.hsv(hue(title), .58f, .72f), Color.hsv((hue(title) + 45) % 360, .74f, .42f)))),
        contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(remember(b) { b.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val ini = title.split(' ', '-').filter { it.firstOrNull()?.isLetterOrDigit() == true }.take(2).joinToString("") { it.take(1) }.uppercase()
            if (ini.isEmpty()) Icon(Icons.Default.MusicNote, null, tint = Color.White.copy(.85f))
            else Text(ini, color = Color.White.copy(.88f), fontWeight = FontWeight.Bold, fontSize = with(LocalDensity.current) { (maxWidth * .34f).toSp() })
        }
    }
}

/** Obal alba, čtyři obaly mixu nebo iniciály. */
@Composable
fun TileCover(t: Tile, modifier: Modifier, corner: Dp = 12.dp, strip: Boolean = true) {
    if (t.kind == "flow") return Image(FlowArt.bitmap.asImageBitmap(), "Proud", modifier.clip(RoundedCornerShape(corner)), contentScale = ContentScale.Crop)
    Box(modifier.clip(RoundedCornerShape(corner))) {
        if (t.covers.size == 4) Column(Modifier.fillMaxSize()) {
            for (r in 0..1) Row(Modifier.weight(1f)) { for (c in 0..1) Cover(t.covers[r * 2 + c], t.covers[r * 2 + c].album.ifEmpty { t.title }, Modifier.weight(1f).fillMaxHeight(), 0.dp) }
        } else if (t.kind == "artist") Cover(t.tracks.firstOrNull { it.album.isNotEmpty() } ?: t.tracks.firstOrNull(), t.title, Modifier.fillMaxSize(), 0.dp)
        else Cover(t.covers.firstOrNull(), t.title, Modifier.fillMaxSize(), 0.dp)
        if (strip && (t.kind == "mix" || t.kind == "best")) Text(t.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color.hsv(hue(t.title), .78f, .45f, .86f)).padding(horizontal = 8.dp, vertical = 5.dp))
    }
}

@Composable
fun PlayBadge(size: Dp, onClick: () -> Unit, modifier: Modifier = Modifier, on: Boolean = false) {
    Box(modifier.size(size).clip(CircleShape).background(accentBrush()).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(if (on) Icons.Default.Pause else Icons.Default.PlayArrow, if (on) "Pozastavit" else "Přehrát", tint = Color.White, modifier = Modifier.size(size * .66f))
    }
}

// ============================================================ dlaždice a řádky
fun playTile(vm: AppVM, t: Tile) { if (t.kind == "flow") vm.toggleFlow() else if (t.tracks.isNotEmpty()) Engine.play(t.tracks) }

fun openTile(vm: AppVM, t: Tile) { if (t.kind == "song" || t.kind == "flow") playTile(vm, t) else vm.stack.add(t) }

fun menuTile(vm: AppVM, t: Tile) { if (t.tracks.isEmpty()) return; vm.menuTitle = t.title; vm.menuTracks = t.tracks }

@Composable
fun TileCard(vm: AppVM, t: Tile, modifier: Modifier, mode: String) {
    val small = mode == "small"
    Column(modifier.combinedClickable(remember { MutableInteractionSource() }, null, onLongClick = { menuTile(vm, t) }) { openTile(vm, t) }) {
        Box {
            TileCover(t, Modifier.fillMaxWidth().aspectRatio(1f))
            if (!small && t.kind != "song") PlayBadge(if (mode == "big") 42.dp else 34.dp, { playTile(vm, t) }, Modifier.align(Alignment.BottomEnd).padding(6.dp), t.kind == "flow" && Engine.flow && Engine.wants)
        }
        Text(t.title, fontWeight = FontWeight.SemiBold, fontSize = if (small) 12.sp else 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 5.dp))
        if (t.sub.isNotEmpty()) Text(t.sub, fontSize = 11.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun TileRow(vm: AppVM, t: Tile, compact: Boolean) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).combinedClickable(onLongClick = { menuTile(vm, t) }) { openTile(vm, t) }
        .padding(horizontal = 8.dp, vertical = if (compact) 4.dp else 6.dp), verticalAlignment = Alignment.CenterVertically) {
        TileCover(t, Modifier.size(if (compact) 28.dp else 54.dp), if (compact) 6.dp else 10.dp, strip = false)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(t.title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!compact) Text(listOf(t.sub, if (t.tracks.isNotEmpty() && t.kind != "song" && t.kind != "artist") plural(t.tracks.size) else "").filter { it.isNotEmpty() }.joinToString(" · "),
                fontSize = 12.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (compact) Text(t.sub, fontSize = 12.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 150.dp).padding(start = 8.dp))
        else if (t.kind != "song") IconButton(onClick = { playTile(vm, t) }) { Icon(Icons.Default.PlayArrow, "Přehrát", tint = Accent) }
    }
}

fun tileWidth(mode: String): Dp = when (mode) { "big" -> 184.dp; "small" -> 96.dp; else -> 136.dp }

@Composable
fun Shelf(vm: AppVM, s: Home.Shelf, onLong: () -> Unit) {
    Column(Modifier.padding(top = 14.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(s.title, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).combinedClickable(onLongClick = onLong) {}.padding(vertical = 6.dp))
            if (s.id == "random") IconButton(onClick = { vm.reroll() }, Modifier.size(36.dp)) { Icon(Icons.Default.Shuffle, "Jiný výběr", tint = Accent, modifier = Modifier.size(20.dp)) }
        }
        if (vm.view == "list" || vm.view == "compact") {
            var whole by remember(s.id) { mutableStateOf(false) }
            val n = if (vm.view == "list") 6 else 8
            Column(Modifier.padding(horizontal = 6.dp)) {
                (if (whole) s.tiles else s.tiles.take(n)).forEach { TileRow(vm, it, vm.view == "compact") }
                if (s.tiles.size > n) TextButton(onClick = { whole = !whole }) { Text(if (whole) "Méně" else "Zobrazit vše (${s.tiles.size})") }
            }
        } else LazyRow(contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(if (vm.view == "small") 9.dp else 12.dp)) {
            items(s.tiles, key = { it.uid }) { TileCard(vm, it, Modifier.width(tileWidth(vm.view)), vm.view) }
        }
    }
}

/** Mřížka nebo seznam dlaždic podle zvoleného zobrazení. */
@Composable
fun TileGrid(vm: AppVM, tiles: List<Tile>, empty: String, header: (@Composable () -> Unit)? = null) {
    if (tiles.isEmpty() && header == null) return Center(empty)
    if (vm.view == "list" || vm.view == "compact") LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(6.dp, 4.dp, 6.dp, 24.dp)) {
        if (header != null) item { header() }
        items(tiles, key = { it.uid }) { TileRow(vm, it, vm.view == "compact") }
        if (tiles.isEmpty()) item { Text(empty, color = Dim, modifier = Modifier.padding(16.dp)) }
    } else LazyVerticalGrid(GridCells.Adaptive(tileWidth(vm.view)), Modifier.fillMaxSize(), contentPadding = PaddingValues(14.dp, 8.dp, 14.dp, 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (header != null) item(span = { GridItemSpan(maxLineSpan) }) { header() }
        gridItems(tiles, key = { it.uid }) { TileCard(vm, it, Modifier.fillMaxWidth(), vm.view) }
        if (tiles.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Text(empty, color = Dim, modifier = Modifier.padding(16.dp)) }
    }
}

@Composable
fun Center(text: String) = Box(Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) { Text(text, color = Dim, textAlign = TextAlign.Center) }

/** Řádek skladby. */
@Composable
fun TrackRow(vm: AppVM, t: Track, no: String = "", cover: Boolean = true, onMenu: (() -> Unit)? = null, trailing: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    val now = Engine.current?.id == t.id
    val off = Library.offline[t.id]?.state
    val menu = onMenu ?: { vm.menuTitle = t.title; vm.menuTracks = listOf(t) }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (now) Sel.copy(alpha = .75f) else Color.Transparent)
        .combinedClickable(onLongClick = menu, onClick = onClick).padding(start = 8.dp, end = 0.dp, top = 5.dp, bottom = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        if (no.isNotEmpty()) Text(no, color = if (now) Accent else Dim, fontSize = 13.sp, textAlign = TextAlign.End, modifier = Modifier.width(26.dp))
        if (cover) Cover(t, t.title, Modifier.size(44.dp), 8.dp)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(t.title, fontWeight = FontWeight.Medium, fontSize = 14.sp, color = if (now) Accent else MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (off == 1) Icon(Icons.Default.DownloadDone, "Stažené", tint = Ok, modifier = Modifier.size(13.dp).padding(end = 2.dp))
                if (off == 0) Icon(Icons.Default.Downloading, "Stahuje se", tint = Accent, modifier = Modifier.size(13.dp).padding(end = 2.dp))
                Text(t.artist.ifEmpty { "Neznámý interpret" }, fontSize = 12.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (t.duration > 0) Text(fmt(t.duration), fontSize = 12.sp, color = Dim, modifier = Modifier.padding(start = 8.dp))
        if (trailing != null) trailing() else IconButton(onClick = menu, Modifier.size(38.dp)) { Icon(Icons.Default.MoreVert, "Nabídka", tint = Dim, modifier = Modifier.size(20.dp)) }
    }
}

// ============================================================ okno
@Composable
fun Root(vm: AppVM) {
    // klávesnice z hledání nemá zůstat přes přehrávač, album ani nastavení
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(vm.playerOpen, vm.settingsOpen, vm.stack.size) { if (vm.playerOpen || vm.settingsOpen || vm.stack.isNotEmpty()) focus.clearFocus(true) }
    BackHandler(enabled = vm.settingsOpen || vm.playerOpen || vm.stack.isNotEmpty() || vm.query.isNotEmpty() || vm.tab != 0) { vm.back() }
    Surface(Modifier.fillMaxSize().background(bgBrush()), color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground) {
        val crash = vm.crash
        if (crash != null) { CrashScreen(vm, crash); return@Surface }
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Box(Modifier.weight(1f)) {
                    MainPane(vm)
                    vm.stack.lastOrNull()?.let { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { key(it.uid) { Detail(vm, it) } } }
                }
                MiniPlayer(vm)
            }
            AnimatedVisibility(vm.playerOpen, enter = slideInVertically { it }, exit = slideOutVertically { it }) { PlayerScreen(vm) }
            AnimatedVisibility(vm.settingsOpen, enter = slideInHorizontally { it }, exit = slideOutHorizontally { it }) { SettingsScreen(vm) }
            val msg = Engine.message
            if (msg != null) {
                LaunchedEffect(msg) { delay(3500); if (Engine.message == msg) Engine.message = null }
                Snackbar(Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(start = 14.dp, end = 14.dp, bottom = 86.dp)) { Text(msg) }
            }
        }
    }
    vm.menuTracks?.let { TrackMenu(vm, it) }
    vm.addTo?.let { AddToDialog(vm, it) }
}

val TABS = listOf("Domů", "Knihovna", "Playlisty", "Cloud", "Rádia")

@Composable
fun MainPane(vm: AppVM) {
    Column(Modifier.fillMaxSize()) {
        var search by remember { mutableStateOf(false) }
        var viewMenu by remember { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (search || vm.query.isNotEmpty()) {
                val fr = remember { FocusRequester() }
                LaunchedEffect(Unit) { if (search) runCatching { fr.requestFocus() } }
                SearchField(vm.query, if (vm.tab == 4) "Hledat stanici…" else "Hledat hudbu…", { vm.query = it; if (vm.tab == 4) vm.loadRadio(it) },
                    Modifier.weight(1f).focusRequester(fr))
                IconButton(onClick = { search = false; if (vm.query.isNotEmpty()) { vm.query = ""; if (vm.tab == 4) vm.loadRadio("") } }) { Icon(Icons.Default.Close, "Zavřít hledání", tint = Dim) }
            } else {
                Image(painterResource(R.drawable.ic_fg), null, Modifier.size(34.dp).clip(RoundedCornerShape(9.dp)).background(accentBrush()).scale(1.35f))
                val wide = LocalConfiguration.current.screenWidthDp
                val small = Modifier.size(if (wide < 400) 42.dp else 46.dp)
                // na úzkém displeji mají ikony přednost před názvem
                if (wide < 350) Spacer(Modifier.weight(1f)) else Text("AudioForge", fontWeight = FontWeight.Bold, fontSize = if (wide < 400) 15.sp else 19.sp, letterSpacing = 0.sp, softWrap = false, maxLines = 1, overflow = TextOverflow.Clip, modifier = Modifier.weight(1f).padding(start = if (wide < 400) 7.dp else 10.dp))
                IconButton(onClick = { search = true }, small) { Icon(Icons.Default.Search, "Hledat", tint = Dim) }
                Box {
                    IconButton(onClick = { viewMenu = true }, small) { Icon(viewIcon(vm.view), "Velikost", tint = Dim) }
                    DropdownMenu(viewMenu, { viewMenu = false }) {
                        VIEWS.forEach { (k, n) ->
                            DropdownMenuItem({ Text(n, fontWeight = if (vm.view == k) FontWeight.Bold else FontWeight.Normal) }, { vm.pickView(k); viewMenu = false },
                                leadingIcon = { Icon(viewIcon(k), null, tint = if (vm.view == k) Accent else Dim) })
                        }
                        HorizontalDivider()
                        TAG_FILTERS.forEachIndexed { i, n ->
                            DropdownMenuItem({ Text(n, fontWeight = if (vm.tagFilter == i) FontWeight.Bold else FontWeight.Normal) }, { vm.pickTags(i); viewMenu = false; if (vm.tab != 1) vm.tab = 1 },
                                leadingIcon = { Icon(if (vm.tagFilter == i) Icons.Default.RadioButtonChecked else Icons.Default.RadioButtonUnchecked, null, tint = if (vm.tagFilter == i) Accent else Dim) })
                        }
                    }
                }
                IconButton(onClick = { if (Library.scanning) Library.cancel() else Library.scan(vm.allowed) }, small) {
                    if (Library.scanning) Icon(Icons.Default.Stop, "Zastavit", tint = Accent) else Icon(Icons.Default.Refresh, "Aktualizovat knihovnu", tint = Dim)
                }
                ResumeButton(small)
                IconButton(onClick = { vm.settingsOpen = true }, small) { Icon(Icons.Default.Settings, "Nastavení", tint = Dim) }
            }
        }
        // vlastní obsah záložky místo text = …: ten má široké okraje a pět záložek by se na telefon nevešlo
        TabRow(vm.tab, containerColor = Color.Transparent) {
            TABS.forEachIndexed { i, t ->
                Tab(vm.tab == i, { vm.query = ""; search = false; if (vm.tab == i) vm.stack.clear(); vm.tab = i }, unselectedContentColor = Dim) {
                    Text(t, maxLines = 1, softWrap = false, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(vertical = 13.dp))
                }
            }
        }
        if (Library.scanning) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (Library.status.isNotEmpty()) Text(Library.status, fontSize = 11.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp))
        Library.error?.let { e ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(e, fontSize = 12.sp, color = Bad, modifier = Modifier.weight(1f))
                TextButton(onClick = { Library.error = null }) { Text("Zavřít") }
            }
        }
        Box(Modifier.weight(1f)) {
            when {
                vm.tab == 4 -> RadioTab(vm)
                vm.query.isNotBlank() -> SearchResults(vm)
                vm.tab == 0 -> HomeTab(vm)
                vm.tab == 1 -> LibraryTab(vm)
                vm.tab == 2 -> PlaylistsTab(vm)
                else -> CloudTab(vm)
            }
        }
    }
}

@Composable
fun SearchField(value: String, hint: String, onChange: (String) -> Unit, modifier: Modifier) {
    BasicTextField(value, onChange, modifier.height(42.dp), singleLine = true, cursorBrush = SolidColor(Accent),
        textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp)) { inner ->
        Row(Modifier.fillMaxSize().clip(RoundedCornerShape(21.dp)).background(Surface2).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Search, null, tint = Dim, modifier = Modifier.size(18.dp))
            Box(Modifier.padding(start = 8.dp)) { if (value.isEmpty()) Text(hint, color = Dim, fontSize = 15.sp, maxLines = 1); inner() }
        }
    }
}

// ============================================================ Domů
@Composable
fun HomeTab(vm: AppVM) {
    val shelves = vm.shelves
    if (!Library.ready || shelves == null) return Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    var edit by remember { mutableStateOf(false) }
    if (Library.all.isEmpty() && Library.saved.isEmpty()) return Welcome(vm)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "nahodne") {
            val a = vm.album
            val p = vm.playlist
            if (isWide()) Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (a != null) Hero(vm, "Náhodné album", a, Modifier.weight(1f)) { vm.otherAlbum() }
                if (p != null) Hero(vm, "Náhodný playlist", p, Modifier.weight(1f)) { vm.otherPlaylist() }
            } else Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (a != null) SmallHero(vm, "Náhodné album", a, Modifier.weight(1f)) { vm.otherAlbum() }
                if (p != null) SmallHero(vm, "Náhodný playlist", p, Modifier.weight(1f)) { vm.otherPlaylist() }
            }
        }
        items(shelves, key = { it.id }) { Shelf(vm, it) { edit = true } }
        if (shelves.isEmpty()) item { Text(if (Library.all.any { !it.tagged }) "Domů vybírá jen skladby s vyplněným ID3 tagem. Značky z cloudu se právě čtou, výběry se tu brzy objeví."
            else "Domů vybírá jen skladby s vyplněným ID3 tagem a pro zvolený zdroj tu žádné nejsou. Zdroj změníte v Nastavení.", color = Dim, modifier = Modifier.padding(16.dp)) }
        item(key = "upravit") {
            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { OutlinedButton(onClick = { edit = true }) { Text("Upravit Domů") } }
        }
    }
    if (edit) HomeEdit(vm) { edit = false }
}

/** Ikonka v horní liště: pustí hudbu tam, kde skončila v počítači. */
@Composable
fun ResumeButton(modifier: Modifier) {
    IconButton(onClick = { Share.resume() }, modifier, enabled = !Share.busy) {
        if (Share.busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        else Icon(Icons.Default.PlayArrow, if (Share.offer?.pc != false) "Pokračovat z počítače" else "Pokračovat z jiného zařízení", tint = Dim)
    }
}

/** Totéž na telefon: dvě malé karty se vejdou vedle sebe. */
@Composable
fun SmallHero(vm: AppVM, label: String, t: Tile, modifier: Modifier, other: () -> Unit) {
    Column(modifier.clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surface).border(1.dp, Border, RoundedCornerShape(14.dp))
        .combinedClickable(onLongClick = { menuTile(vm, t) }) { openTile(vm, t) }.padding(9.dp)) {
        Text(label, color = Accent, fontWeight = FontWeight.Bold, fontSize = 11.sp, letterSpacing = 0.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(Modifier.padding(top = 6.dp)) {
            TileCover(t, Modifier.size(62.dp), strip = false)
            Column(Modifier.weight(1f).height(62.dp).padding(start = 8.dp), verticalArrangement = Arrangement.SpaceBetween) {
                Text(t.title, fontWeight = FontWeight.Bold, fontSize = 13.sp, lineHeight = 15.sp, letterSpacing = 0.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilledIconButton(onClick = { playTile(vm, t) }, Modifier.size(30.dp)) { Icon(Icons.Default.PlayArrow, "Přehrát", Modifier.size(19.dp)) }
                    FilledTonalIconButton(onClick = other, Modifier.size(30.dp)) { Icon(Icons.Default.Casino, "Jiné", Modifier.size(17.dp)) }
                }
            }
        }
    }
}

@Composable
fun Hero(vm: AppVM, label: String, t: Tile, modifier: Modifier, other: () -> Unit) {
    Row(modifier.clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface).border(1.dp, Border, RoundedCornerShape(16.dp)).padding(12.dp)) {
        TileCover(t, Modifier.size(104.dp).combinedClickable(onLongClick = { menuTile(vm, t) }) { openTile(vm, t) }, strip = false)
        Column(Modifier.weight(1f).padding(start = 13.dp)) {
            Text(label, color = Accent, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            Text(t.title, fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOf(t.sub, plural(t.tracks.size)).filter { it.isNotEmpty() }.joinToString(" · "), fontSize = 12.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { playTile(vm, t) }, contentPadding = PaddingValues(horizontal = 14.dp), modifier = Modifier.height(36.dp)) {
                    Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp)); Text(" Přehrát", fontSize = 13.sp)
                }
                FilledTonalIconButton(onClick = other, Modifier.size(36.dp)) { Icon(Icons.Default.Casino, "Jiné", Modifier.size(19.dp)) }
            }
        }
    }
}

@Composable
fun Welcome(vm: AppVM) {
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.permission() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.Center) {
        Text("Vítejte v AudioForge", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text("Tady se objeví náhodná alba, Daily Mix a další výběry z vaší hudby. Odkud ji má AudioForge brát?", color = Dim, modifier = Modifier.padding(top = 10.dp, bottom = 18.dp))
        Button(onClick = { vm.tab = 3 }) { Text("pCloud, OneDrive nebo jiný cloud") }
        if (!vm.allowed) OutlinedButton(onClick = { ask.launch(permissions()) }, Modifier.padding(top = 8.dp)) { Text("Hudba v telefonu") }
        else Text("V telefonu jsem zatím žádnou hudbu nenašel.", color = Dim, modifier = Modifier.padding(top = 8.dp))
        OutlinedButton(onClick = { vm.tab = 4 }, Modifier.padding(top = 8.dp)) { Text("Jen pustit rádio") }
    }
}

fun permissions(): Array<String> = if (android.os.Build.VERSION.SDK_INT >= 33) arrayOf(PERMISSION, android.Manifest.permission.POST_NOTIFICATIONS) else arrayOf(PERMISSION)

@Composable
fun HomeEdit(vm: AppVM, close: () -> Unit) {
    var lay by remember { mutableStateOf(vm.layout) }
    val genres = remember { Home.genres(Home.songs(Library.all)).filter { Home.variety(it.value.second) >= Home.MIN_MIX }.toList() }
    var menu by remember { mutableStateOf(false) }
    fun move(i: Int, d: Int) { val j = i + d; if (j in lay.indices) lay = lay.toMutableList().also { val x = it[i]; it[i] = it[j]; it[j] = x } }
    AlertDialog(onDismissRequest = close, title = { Text("Upravit Domů") }, text = {
        Column {
            LazyColumn(Modifier.heightIn(max = 400.dp)) {
                itemsIndexed(lay, key = { _, s -> s.id }) { i, s ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(s.on, { c -> lay = lay.map { if (it.id == s.id) Home.Sec(it.id, c) else it } })
                        Text(Home.name(s.id), Modifier.weight(1f), fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        IconButton(onClick = { move(i, -1) }, Modifier.size(34.dp), enabled = i > 0) { Icon(Icons.Default.KeyboardArrowUp, "Nahoru") }
                        IconButton(onClick = { move(i, 1) }, Modifier.size(34.dp), enabled = i < lay.size - 1) { Icon(Icons.Default.KeyboardArrowDown, "Dolů") }
                        if (s.id.startsWith("genre:")) IconButton(onClick = { lay = lay.filter { it.id != s.id } }, Modifier.size(34.dp)) { Icon(Icons.Default.Close, "Odebrat") }
                    }
                }
            }
            Row {
                Box {
                    TextButton(onClick = { menu = true }, enabled = genres.isNotEmpty()) { Text("Přidat žánr") }
                    DropdownMenu(menu, { menu = false }) {
                        genres.filter { g -> lay.none { it.id == "genre:" + g.first } }.forEach { (k, g) ->
                            DropdownMenuItem({ Text(g.first) }, { lay = listOf(Home.Sec("genre:$k", true)) + lay; menu = false })
                        }
                    }
                }
                TextButton(onClick = { lay = Home.defaults() }) { Text("Výchozí") }
            }
        }
    }, confirmButton = { Button(onClick = { vm.saveLayout(lay); close() }) { Text("Uložit") } }, dismissButton = { TextButton(onClick = close) { Text("Zrušit") } })
}

// ============================================================ Knihovna
@Composable
fun LibraryTab(vm: AppVM) {
    var part by remember { mutableStateOf(App.prefs.int("lib_part", 0)) }
    val whole = Library.all
    val all = remember(whole, vm.tagFilter) { Home.tagFilter(whole, vm.tagFilter) }
    val bare = remember(whole) { Home.tagFilter(whole, 2) }
    val by by produceState<Triple<List<Tile>, List<Tile>, List<Tile>>?>(null, all) {
        value = withContext(Dispatchers.Default) {
            Triple(Home.albums(all).sortedBy { fold(it.title) }, Home.artists(all),
                Home.genres(all).map { (k, v) -> Tile("genre", k, v.first, plural(v.second.size), v.second, Home.mosaic(v.second)) })
        }
    }
    Column {
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(listOf("Alba", "Interpreti", "Skladby", "Žánry", "Složky", "Bez ID3 tagů")) { i, n ->
                FilterChip(part == i, { part = i; App.prefs.put("lib_part", i) }, { Text(n) })
            }
        }
        if (!vm.allowed) PermissionRow(vm)
        if (vm.tagFilter > 0 && part != 5) Row(Modifier.fillMaxWidth().padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(TAG_FILTERS[vm.tagFilter] + " · " + plural(all.size), fontSize = 12.sp, color = Accent, modifier = Modifier.weight(1f))
            TextButton(onClick = { vm.pickTags(0) }) { Text("Zrušit filtr") }
        }
        val b = by ?: return@Column
        when (part) {
            0 -> TileGrid(vm, b.first, "Zatím tu nejsou žádná alba.")
            1 -> TileGrid(vm, b.second, "Zatím tu nejsou žádní interpreti.")
            3 -> TileGrid(vm, b.third, "Skladby nemají vyplněný žánr.")
            4 -> {
                val names = vm.sources()
                val start = remember(all, names) { Home.folderStart(all, "", names) }
                val f = remember(all, names) { Home.folder(all, start?.key ?: "", names) }
                if (f.second.isEmpty()) TileGrid(vm, f.first, "Zatím tu nejsou žádné složky.") else Detail(vm, start!!, false)
            }
            5 -> if (bare.isEmpty()) Center("Všechny skladby mají v ID3 tagu interpreta i název." + if (whole.any { !it.tagged }) " Část cloudu se ještě čte." else "") else Songs(vm, bare)
            else -> Songs(vm, all)
        }
    }
}

@Composable
fun PermissionRow(vm: AppVM) {
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.permission() }
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Hudbu v telefonu uvidíte, až k ní AudioForge povolíte přístup.", fontSize = 12.sp, color = Dim, modifier = Modifier.weight(1f))
        TextButton(onClick = { ask.launch(permissions()) }) { Text("Povolit") }
    }
}

@Composable
fun Songs(vm: AppVM, all: List<Track>) {
    var sort by remember { mutableStateOf(App.prefs.int("song_sort", 0)) }
    val l by produceState(emptyList<Track>(), all, sort) {
        value = withContext(Dispatchers.Default) {
            when (sort) {
                1 -> all.sortedBy { fold(it.artist) + "|" + fold(it.title) }
                2 -> all.sortedByDescending { it.added }
                3 -> all.sortedByDescending { it.plays }
                else -> all.sortedBy { fold(it.title) }
            }
        }
    }
    var menu by remember { mutableStateOf(false) }
    val names = listOf("Podle názvu", "Podle interpreta", "Naposledy přidané", "Nejhranější")
    LazyColumn(contentPadding = PaddingValues(6.dp, 0.dp, 6.dp, 24.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { Engine.play(l, mix = true) }) { Icon(Icons.Default.Shuffle, null, Modifier.size(18.dp)); Text(" Zamíchat vše") }
                Spacer(Modifier.weight(1f))
                Box {
                    TextButton(onClick = { menu = true }) { Text(names[sort.coerceIn(0, 3)]) }
                    DropdownMenu(menu, { menu = false }) { names.forEachIndexed { i, n -> DropdownMenuItem({ Text(n) }, { sort = i; App.prefs.put("song_sort", i); menu = false }) } }
                }
            }
        }
        itemsIndexed(l, key = { _, t -> t.id }) { i, t -> TrackRow(vm, t) { playFrom(l, i) } }
        if (l.isEmpty()) item { Text("Zatím tu nejsou žádné skladby.", color = Dim, modifier = Modifier.padding(16.dp)) }
    }
}

/** Dlouhý seznam se do fronty vejde jen zčásti, začíná se od vybrané skladby. */
fun playFrom(l: List<Track>, i: Int) = if (l.size <= 1000) Engine.play(l, i) else Engine.play(l.subList(i, minOf(l.size, i + 1000)))

@Composable
fun SearchResults(vm: AppVM) {
    val all = Library.all
    val q = vm.query
    val r by produceState<Triple<List<Tile>, List<Tile>, List<Track>>?>(null, all, q) {
        value = withContext(Dispatchers.Default) {
            val w = fold(q).split(' ').filter { it.isNotEmpty() }
            fun ok(s: String) = w.all { it in s }
            val hit = all.filter { ok(it.search) }
            Triple(Home.artists(all).filter { ok(fold(it.title)) }.take(20), Home.albums(all).filter { ok(fold(it.title + " " + it.sub)) }.take(20),
                hit.sortedByDescending { ok(fold(it.title)) }.take(300))
        }
    }
    val x = r ?: return
    if (x.first.isEmpty() && x.second.isEmpty() && x.third.isEmpty()) return Center("Nic nenalezeno.")
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        if (x.first.isNotEmpty()) item(key = "ar") { Shelf(vm, Home.Shelf("s_ar", "Interpreti", x.first)) {} }
        if (x.second.isNotEmpty()) item(key = "al") { Shelf(vm, Home.Shelf("s_al", "Alba", x.second)) {} }
        if (x.third.isNotEmpty()) item(key = "h") { Text("Skladby", fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 14.dp, top = 16.dp, bottom = 4.dp)) }
        itemsIndexed(x.third, key = { _, t -> t.id }) { i, t -> Box(Modifier.padding(horizontal = 6.dp)) { TrackRow(vm, t) { Engine.play(x.third, i) } } }
    }
}

// ============================================================ album, mix, interpret, playlist
@Composable
fun Detail(vm: AppVM, start: Tile, top: Boolean = true) {
    val saved = if (start.kind == "saved") Library.saved.firstOrNull { "${it.id}" == start.key } else null
    if (start.kind == "saved" && saved == null && Library.ready) { LaunchedEffect(Unit) { vm.stack.remove(start) }; return }
    val tracks = saved?.tracks ?: start.tracks.map { Library.by[it.id] ?: it }
    val title = saved?.name ?: start.title
    // složka: nahoře podsložky, pod nimi jen její vlastní skladby; tlačítka platí pro všechno uvnitř
    val sub = if (start.kind == "folder") remember(start.key, tracks) { Home.folder(tracks, start.key, emptyMap()) } else null
    val rows = sub?.second ?: tracks
    var rename by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    val albums = remember(start, tracks.size) { if (start.kind == "artist") Home.albums(start.tracks).sortedByDescending { it.sub.takeLast(4) } else emptyList() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(6.dp, 0.dp, 6.dp, 24.dp)) {
        item(key = "hlava") {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (top) IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zpět") }
                    Spacer(Modifier.weight(1f))
                    Box {
                        IconButton(onClick = { more = true }) { Icon(Icons.Default.MoreVert, "Další") }
                        DropdownMenu(more, { more = false }) {
                            DropdownMenuItem({ Text("Přidat do fronty") }, { Engine.add(tracks); more = false })
                            DropdownMenuItem({ Text("Přidat do playlistu…") }, { vm.addTo = tracks; more = false })
                            if (start.kind == "mix" || start.kind == "best") DropdownMenuItem({ Text("Uložit jako playlist") }, { vm.newList(title, tracks); Engine.message = "Playlist „$title“ je uložený"; more = false })
                            if (tracks.any { Library.offline[it.id] != null }) DropdownMenuItem({ Text("Smazat stažené") }, { Offline.remove(tracks); more = false })
                            if (saved != null) {
                                DropdownMenuItem({ Text("Přejmenovat…") }, { rename = true; more = false })
                                DropdownMenuItem({ Text("Smazat playlist") }, { vm.deleteList(saved.id); more = false })
                            }
                        }
                    }
                }
                Row(Modifier.padding(horizontal = 8.dp)) {
                    TileCover(Tile(start.kind, start.key, title, "", tracks, if (saved != null) Home.mosaic(tracks) else start.covers), Modifier.size(128.dp), 14.dp, strip = false)
                    Column(Modifier.weight(1f).padding(start = 14.dp)) {
                        Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        if (saved == null && start.kind != "artist" && start.kind != "folder" && start.sub.isNotEmpty()) Text(start.sub, fontSize = 13.sp, color = Dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("${plural(tracks.size)} · ${fmt(tracks.sumOf { it.duration })}", fontSize = 12.sp, color = Dim, modifier = Modifier.padding(top = 2.dp))
                    }
                }
                Row(Modifier.padding(start = 8.dp, top = 12.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { Engine.play(tracks) }, enabled = tracks.isNotEmpty()) { Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp)); Text(" Přehrát") }
                    OutlinedButton(onClick = { Engine.play(tracks, mix = true) }, enabled = tracks.isNotEmpty()) { Icon(Icons.Default.Shuffle, "Zamíchat", Modifier.size(18.dp)) }
                    if (tracks.any { it.cloud }) {
                        val done = tracks.filter { it.cloud }.all { Library.offline[it.id]?.state == 1 }
                        OutlinedButton(onClick = { if (!done) Offline.add(tracks) }) {
                            Icon(if (done) Icons.Default.DownloadDone else Icons.Default.Download, if (done) "Stažené" else "Stáhnout do telefonu", Modifier.size(18.dp), tint = if (done) Ok else LocalContentColor.current)
                        }
                    }
                }
            }
        }
        val recap = if (start.kind == "best") vm.recaps.firstOrNull { it.key == start.key } else null
        if (recap != null) item(key = "prehled") {
            Column(Modifier.fillMaxWidth().padding(8.dp, 0.dp, 8.dp, 10.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surface).padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("Přehled poslechu", color = Accent, fontWeight = FontWeight.Bold)
                Text(recap.info, fontSize = 13.sp)
                if (recap.style.isNotEmpty()) Text("Nejčastější styl: ${recap.style}", fontSize = 13.sp, color = Dim)
                recap.artists.forEachIndexed { i, (a, n) ->
                    Row { Text("${i + 1}.  $a", Modifier.weight(1f), fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis); Text("$n×", fontSize = 13.sp, color = Dim) }
                }
            }
        }
        if (albums.isNotEmpty()) item(key = "alba") { Shelf(vm, Home.Shelf("alba", "Alba", albums)) {} }
        if (sub != null) items(sub.first, key = { it.uid }) { f ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).combinedClickable(onLongClick = { menuTile(vm, f) }) { openTile(vm, f) }.padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (vm.view == "compact") Icon(Icons.Default.Folder, null, tint = Color(0xFFFBBF24), modifier = Modifier.padding(vertical = 8.dp)) else TileCover(f, Modifier.padding(vertical = 5.dp).size(44.dp), 8.dp, strip = false)
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(f.title, fontWeight = FontWeight.Medium, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(f.sub, fontSize = 12.sp, color = Dim)
                }
                IconButton(onClick = { playTile(vm, f) }) { Icon(Icons.Default.PlayArrow, "Přehrát složku", tint = Accent) }
            }
        }
        itemsIndexed(rows, key = { i, t -> "$i|${t.id}" }) { i, t ->
            val al = start.kind == "album"
            TrackRow(vm, t, if (al) "${t.trackNo.takeIf { it > 0 } ?: (i + 1)}" else if (start.kind == "best") "${i + 1}" else "", !al, trailing = if (saved == null) null else ({
                var m by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { m = true }, Modifier.size(38.dp)) { Icon(Icons.Default.MoreVert, "Nabídka", tint = Dim, modifier = Modifier.size(20.dp)) }
                    fun swap(d: Int) { val j = i + d; if (j in tracks.indices) vm.setList(saved.id, tracks.toMutableList().also { val x = it[i]; it[i] = it[j]; it[j] = x }); m = false }
                    DropdownMenu(m, { m = false }) {
                        DropdownMenuItem({ Text("Zahrát jako další") }, { Engine.add(listOf(t), true); m = false })
                        DropdownMenuItem({ Text("Posunout nahoru") }, { swap(-1) }, enabled = i > 0)
                        DropdownMenuItem({ Text("Posunout dolů") }, { swap(1) }, enabled = i < tracks.size - 1)
                        DropdownMenuItem({ Text("Odebrat z playlistu") }, { vm.setList(saved.id, tracks.filterIndexed { k, _ -> k != i }); m = false })
                    }
                }
            })) { Engine.play(rows, i) }
        }
    }
    if (rename && saved != null) NameDialog("Přejmenovat playlist", saved.name, { rename = false }) { vm.renameList(saved.id, it); rename = false }
}

// ============================================================ playlisty
@Composable
fun PlaylistsTab(vm: AppVM) {
    var new by remember { mutableStateOf(false) }
    TileGrid(vm, vm.bestTiles + vm.savedTiles(), "Zatím tu není žádný playlist. Vytvořte ho tlačítkem nahoře, nebo dlouze podržte skladbu či album.") {
        OutlinedButton(onClick = { new = true }) { Icon(Icons.Default.Add, null, Modifier.size(18.dp)); Text(" Nový playlist") }
    }
    if (new) NameDialog("Nový playlist", "", { new = false }) { vm.newList(it, emptyList()); new = false }
}

@Composable
fun NameDialog(title: String, start: String, close: () -> Unit, ok: (String) -> Unit) {
    var s by remember { mutableStateOf(start) }
    AlertDialog(onDismissRequest = close, title = { Text(title) }, text = { OutlinedTextField(s, { s = it }, singleLine = true, label = { Text("Název") }) },
        confirmButton = { Button(onClick = { ok(s) }, enabled = s.isNotBlank()) { Text("Uložit") } }, dismissButton = { TextButton(onClick = close) { Text("Zrušit") } })
}

@Composable
fun AddToDialog(vm: AppVM, l: List<Track>) {
    var new by remember { mutableStateOf(false) }
    if (new) return NameDialog("Nový playlist", "", { vm.addTo = null }) { vm.newList(it, l); vm.addTo = null; Engine.message = "Playlist „$it“ je uložený" }
    AlertDialog(onDismissRequest = { vm.addTo = null }, title = { Text("Přidat do playlistu") }, text = {
        LazyColumn(Modifier.heightIn(max = 380.dp)) {
            item { MenuRow("Nový playlist…", Icons.Default.Add) { new = true } }
            items(Library.saved, key = { it.id }) { s -> MenuRow(s.name, Icons.AutoMirrored.Filled.QueueMusic) { vm.addToList(s.id, l); vm.addTo = null; Engine.message = "Přidáno do „${s.name}“" } }
        }
    }, confirmButton = { TextButton(onClick = { vm.addTo = null }) { Text("Zrušit") } })
}

@Composable
fun MenuRow(text: String, icon: ImageVector, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = Accent, modifier = Modifier.size(20.dp))
        Text(text, Modifier.padding(start = 14.dp))
    }
}

/** Nabídka po dlouhém stisku skladby, alba nebo mixu. */
@Composable
fun TrackMenu(vm: AppVM, l: List<Track>) {
    fun close() { vm.menuTracks = null }
    val one = l.singleOrNull()
    AlertDialog(onDismissRequest = ::close, title = { Text(vm.menuTitle, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 18.sp) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            MenuRow("Přehrát", Icons.Default.PlayArrow) { Engine.play(l); close() }
            MenuRow("Zahrát jako další", Icons.AutoMirrored.Filled.PlaylistPlay) { Engine.add(l, true); close() }
            MenuRow("Přidat do fronty", Icons.AutoMirrored.Filled.PlaylistAdd) { Engine.add(l); close() }
            MenuRow("Přidat do playlistu…", Icons.AutoMirrored.Filled.QueueMusic) { vm.addTo = l; close() }
            if (l.any { it.cloud && Library.offline[it.id]?.state != 1 }) MenuRow("Stáhnout do telefonu", Icons.Default.Download) { Offline.add(l); close() }
            if (l.any { Library.offline[it.id] != null }) MenuRow("Smazat stažené", Icons.Default.DeleteOutline) { Offline.remove(l); close() }
            if (one != null && one.album.isNotEmpty()) MenuRow("Zobrazit album", Icons.Default.Album) {
                Home.albums(Library.all.filter { fold(it.album) == fold(one.album) }).firstOrNull { a -> a.tracks.any { it.id == one.id } }?.let { vm.playerOpen = false; vm.stack.add(it) }
                close()
            }
            if (one != null && one.artist.isNotEmpty()) MenuRow("Zobrazit interpreta", Icons.Default.Person) {
                Home.artists(Library.all).firstOrNull { a -> a.tracks.any { it.id == one.id } }?.let { vm.playerOpen = false; vm.stack.add(it) }
                close()
            }
        }
    }, confirmButton = { TextButton(onClick = ::close) { Text("Zavřít") } })
}

@Composable
fun CrashScreen(vm: AppVM, text: String) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
        Text("AudioForge minule spadl", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text("Pošlete prosím text chyby autorovi.", color = Dim, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp))
        Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Surface2).padding(10.dp).verticalScroll(rememberScrollState())) {
            Text(text, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
        }
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                val i = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, text)
                runCatching { ctx.startActivity(android.content.Intent.createChooser(i, "Sdílet chybu")) }
            }) { Text("Sdílet") }
            Button(onClick = { App.crashFile().delete(); vm.crash = null }) { Text("Pokračovat") }
        }
    }
}
