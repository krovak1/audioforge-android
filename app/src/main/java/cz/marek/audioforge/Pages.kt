package cz.marek.audioforge

import java.util.Locale
import java.util.Date
import java.text.SimpleDateFormat
import android.Manifest
import android.annotation.SuppressLint
import android.appwidget.AppWidgetManager
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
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
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// ============================================================ cloud
@Composable
fun CloudTab(vm: AppVM) {
    val a = vm.account
    if (a != null) return CloudFolder(vm, a)
    val uri = LocalUriHandler.current
    var dav by remember { mutableStateOf(false) }
    LazyColumn(contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items(vm.accounts, key = { it.id }) { x -> AccountCard(vm, x) }
        item {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface).border(1.dp, Border, RoundedCornerShape(16.dp)).padding(16.dp)) {
                Text("Připojit cloud", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text("Hudbu AudioForge jen čte. Do složky AudioForge si ukládá historii poslechu pro měsíční přehledy, vypnout ji jde v Nastavení.", fontSize = 12.sp, color = Dim, modifier = Modifier.padding(top = 2.dp, bottom = 10.dp))
                if (vm.connecting && !dav) Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text("Dokončete přihlášení v prohlížeči…", Modifier.weight(1f).padding(start = 12.dp), fontSize = 13.sp)
                    TextButton(onClick = { vm.cancelOne() }) { Text("Zrušit") }
                } else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    fun web(pcloud: Boolean) = vm.addWeb(pcloud) { u -> runCatching { uri.openUri(u) }.onFailure { vm.cancelOne(); vm.cloudError = "V telefonu není prohlížeč" } }
                    Button(onClick = { web(true) }) { Text("pCloud") }
                    Button(onClick = { web(false) }) { Text("OneDrive") }
                    OutlinedButton(onClick = { dav = true; vm.cloudError = null }) { Text("WebDAV") }
                }
                if (!dav) vm.cloudError?.let { Text(it, color = Bad, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp)) }
            }
        }
    }
    if (dav) DavDialog(vm) { dav = false }
}

@Composable
private fun AccountCard(vm: AppVM, a: Account) {
    var del by remember { mutableStateOf(false) }
    val n = Library.all.count { it.src == a.id }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface).border(1.dp, Border, RoundedCornerShape(16.dp)).clickable { vm.openCloud(a) }.padding(14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.Cloud, null, tint = Accent, modifier = Modifier.size(30.dp))
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(a.name, fontWeight = FontWeight.SemiBold)
            Text(a.user, fontSize = 12.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (a.roots.isEmpty()) "Otevřete složku s hudbou a přidejte ji do knihovny" else "V knihovně ${plural(n)}", fontSize = 12.sp, color = if (a.roots.isEmpty()) Accent else Dim)
        }
        IconButton(onClick = { del = true }) { Icon(Icons.Default.DeleteOutline, "Odpojit", tint = Dim) }
    }
    if (del) AlertDialog(onDismissRequest = { del = false }, title = { Text("Odpojit ${a.name}?") }, text = { Text("Skladby zmizí z knihovny. V cloudu se nic nesmaže.") },
        confirmButton = { Button(onClick = { del = false; vm.removeAccount(a) }) { Text("Odpojit") } }, dismissButton = { TextButton(onClick = { del = false }) { Text("Zrušit") } })
}

@Composable
private fun DavDialog(vm: AppVM, close: () -> Unit) {
    var kind by remember { mutableStateOf(0) }
    var url by remember { mutableStateOf(Clouds.PRESETS[0].second) }
    var user by remember { mutableStateOf("") }
    var pw by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = { if (!vm.connecting) close() }, title = { Text("Připojit přes WebDAV") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { Clouds.PRESETS.forEachIndexed { i, (n, u) -> FilterChip(kind == i, { kind = i; url = u }, { Text(n, fontSize = 12.sp) }) } }
            if (kind < 2) OutlinedTextField(url, { url = it }, label = { Text("Adresa") }, singleLine = true)
            OutlinedTextField(user, { user = it }, label = { Text(if (kind > 1) "E-mail" else "Jméno") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
            OutlinedTextField(pw, { pw = it }, label = { Text("Heslo") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            Text(if (kind > 1) "Jednodušší je tlačítko pCloud, funguje i s dvoufázovým ověřením. Tohle je náhradní cesta pro účty bez něj." else "Heslo se uloží zašifrované jen v tomto telefonu.", fontSize = 12.sp, color = Dim)
            vm.cloudError?.let { Text(it, color = Bad, fontSize = 13.sp) }
        }
    }, confirmButton = {
        Button(enabled = !vm.connecting && user.isNotBlank() && pw.isNotEmpty(), onClick = {
            vm.addDav(if (kind > 1) "pCloud" else if (kind == 0) "Nextcloud" else "WebDAV", if (kind > 1) Clouds.PRESETS[kind].second else url, user, pw, close)
        }) { Text(if (vm.connecting) "Připojuji…" else "Připojit") }
    }, dismissButton = { TextButton(onClick = close, enabled = !vm.connecting) { Text("Zrušit") } })
}

@Composable
private fun CloudFolder(vm: AppVM, a: Account) {
    val l = vm.entries
    val tracks = remember(l, Library.by) { l.orEmpty().filter { !it.dir }.map { Library.by[Clouds.trackId(a.id, it.path)] ?: Library.remote(a, vm.path, it) } }
    val inside = a.roots.any { vm.path == it || vm.path.startsWith("$it/") || it == "/" }
    LazyColumn(contentPadding = PaddingValues(6.dp, 12.dp, 6.dp, 24.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zpět") }
                Column(Modifier.weight(1f)) {
                    Text(if (vm.path == "/") a.name else vm.path.substringAfterLast('/'), fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(vm.path, fontSize = 11.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = { vm.openCloud(a, vm.path) }) { Icon(Icons.Default.Refresh, "Obnovit", tint = Dim) }
            }
            FlowRow(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.whole(a, vm.path) { Engine.play(it) } }) { Text("Přehrát složku") }
                if (!inside || vm.path in a.roots) OutlinedButton(onClick = { vm.toggleRoot(a, vm.path) }) { Text(if (vm.path in a.roots) "Odebrat z knihovny" else "Přidat do knihovny") }
                OutlinedButton(onClick = { vm.whole(a, vm.path) { Offline.add(it) } }) { Icon(Icons.Default.Download, "Stáhnout složku", Modifier.size(18.dp)) }
            }
        }
        if (l == null) item { Box(Modifier.fillMaxWidth().padding(30.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
        vm.cloudError?.let { e -> item { Text(e, color = Bad, modifier = Modifier.padding(14.dp)) } }
        if (l != null && l.isEmpty() && vm.cloudError == null) item { Text("Složka je prázdná.", color = Dim, modifier = Modifier.padding(14.dp)) }
        items(l.orEmpty().filter { it.dir }, key = { "d" + it.path }) { e ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { vm.openCloud(a, e.path) }.padding(horizontal = 10.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Folder, null, tint = Color(0xFFFBBF24))
                Text(e.name, Modifier.weight(1f).padding(start = 14.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (e.path in a.roots) Icon(Icons.Default.LibraryMusic, "V knihovně", tint = Accent, modifier = Modifier.size(18.dp))
            }
        }
        itemsIndexed(tracks, key = { _, t -> t.id }) { i, t -> TrackRow(vm, t, cover = false) { Engine.play(tracks, i) } }
    }
}

// ============================================================ rádia
@Composable
fun RadioTab(vm: AppVM) {
    LaunchedEffect(Unit) { if (vm.stations.isEmpty() || vm.radioFor != vm.query) vm.loadRadio() }
    val l = if (vm.radioFav) vm.favs.filter { fold(vm.query) in fold(it.name) } else vm.stations
    LazyColumn(contentPadding = PaddingValues(6.dp, 4.dp, 6.dp, 24.dp)) {
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(vm.radioFav, { vm.radioFav = !vm.radioFav }, { Text("Oblíbené") }, leadingIcon = { Icon(Icons.Default.Star, null, Modifier.size(16.dp)) })
                Pick(Radio.COUNTRIES, vm.radioCc, !vm.radioFav) { vm.radioCc = it; vm.loadRadio() }
                Pick(Radio.GENRES, vm.radioTag, !vm.radioFav) { vm.radioTag = it; vm.loadRadio() }
                Pick(Radio.ORDERS, vm.radioOrder, !vm.radioFav) { vm.radioOrder = it; vm.loadRadio() }
            }
            if (vm.radioBusy && !vm.radioFav) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (vm.radioMsg.isNotEmpty() && !vm.radioFav) Text(vm.radioMsg, fontSize = 12.sp, color = Dim, modifier = Modifier.padding(8.dp))
            if (vm.radioFav && l.isEmpty()) Text("Oblíbenou stanici přidáte hvězdičkou.", color = Dim, modifier = Modifier.padding(14.dp))
        }
        items(l, key = { it.url }) { s ->
            val now = Engine.current?.id == s.url
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (now) Sel.copy(alpha = .75f) else Color.Transparent).clickable { vm.playStation(s) }.padding(start = 8.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                StationLogo(s.logo, s.name, Modifier.size(48.dp))
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(s.name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = if (now) Accent else MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(s.sub, fontSize = 12.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val fav = vm.favs.any { it.url == s.url }
                IconButton(onClick = { vm.star(s) }) { Icon(if (fav) Icons.Default.Star else Icons.Default.StarBorder, "Oblíbené", tint = if (fav) Color(0xFFFBBF24) else Dim) }
            }
        }
        if (vm.radioMore && !vm.radioFav) item { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { TextButton(onClick = { vm.loadRadio(more = true) }) { Text("Další stanice") } } }
    }
}

@Composable
private fun Pick(l: List<Pair<String, String>>, now: String, on: Boolean, pick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(now.isNotEmpty(), { open = true }, { Text(l.firstOrNull { it.first == now }?.second ?: now) }, enabled = on, trailingIcon = { Icon(Icons.Default.ArrowDropDown, null, Modifier.size(18.dp)) })
        DropdownMenu(open, { open = false }) { l.forEach { (k, n) -> DropdownMenuItem({ Text(n, fontWeight = if (k == now) FontWeight.Bold else FontWeight.Normal) }, { pick(k); open = false }) } }
    }
}

@Composable
fun StationLogo(logo: String, name: String, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(10.dp))) {
        Cover(null, name, Modifier.fillMaxSize(), 0.dp)
        if (logo.startsWith("http")) coil.compose.SubcomposeAsyncImage(logo, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit,
            success = { Box(Modifier.fillMaxSize().background(Color.White)) { Image(it.painter, null, Modifier.fillMaxSize().padding(3.dp), contentScale = ContentScale.Fit) } })
    }
}

// ============================================================ nastavení a ekvalizér
@Composable
fun SettingsScreen(vm: AppVM) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(bottom = 30.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { vm.settingsOpen = false }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zpět") }
                Text("Nastavení", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            Column(Modifier.padding(horizontal = 18.dp)) {
                Sect("Vzhled")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(vm.theme == "system", { vm.pickTheme("system") }, { Text("Podle systému") })
                    PALETTES.forEach { p ->
                        FilterChip(vm.theme == p.key, { vm.pickTheme(p.key) }, { Text(p.label) },
                            leadingIcon = { Box(Modifier.size(16.dp).clip(CircleShape).background(Brush.linearGradient(listOf(p.accent, p.accent2)))) })
                    }
                }
                Sect("Domů vybírá hudbu")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Home.SOURCES.forEach { (k, n) -> FilterChip(vm.homeFrom == k, { vm.pickHomeFrom(k) }, { Text(n) }) }
                }
                Text(when (vm.homeFrom) {
                    "cloud" -> "Jen ze složek, které jste z pCloudu, WebDAVu nebo OneDrivu přidali do knihovny."
                    "local" -> "Jen z hudby uložené v telefonu."
                    "all" -> "Cloud i telefon mají stejnou šanci."
                    else -> "Z pCloudu, WebDAVu a OneDrivu, k tomu trochu hudby z telefonu."
                }, fontSize = 12.sp, color = Dim)
                Sect("Prolínání skladeb")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Slider(Engine.fadeSec.toFloat(), { Engine.setFade(it.roundToInt()) }, Modifier.weight(1f), valueRange = 0f..12f, steps = 11)
                    Text(if (Engine.fadeSec == 0) "Vypnuto" else "${Engine.fadeSec} s", fontSize = 13.sp, textAlign = TextAlign.End, modifier = Modifier.width(64.dp))
                }
                Text("Konec skladby se překryje se začátkem další.", fontSize = 12.sp, color = Dim)
                if (Engine.fadeSec > 0) Toggle("Prolínat i skladby z jednoho alba", Engine.fadeAlbums) { Engine.pickFadeAlbums(it) }
                Sect("Konec playlistu")
                Toggle("Po konci playlistu hrát dál", Engine.goOn) { Engine.pickGoOn(it) }
                Text("Po Daily Mixu naváže další Daily Mix, po ostatních playlistech a albech podobná hudba.", fontSize = 12.sp, color = Dim)
                Sect("Ekvalizér")
                EqPanel()
                CarPanel()
                HistoryPanel(vm)
                WidgetPanel()
                Sect("Stahování a texty")
                var wifi by remember(Synced.version) { mutableStateOf(App.prefs.bool("wifi_only", true)) }
                Toggle("Stahovat jen přes Wi-Fi", wifi) { wifi = it; App.prefs.put("wifi_only", it); if (Library.offline.values.any { o -> o.state == 0 }) Offline.start() }
                var net by remember(Synced.version) { mutableStateOf(App.prefs.bool("lyrics_net", true)) }
                Toggle("Hledat texty na internetu (LRCLIB)", net) { net = it; App.prefs.put("lyrics_net", it) }
                Text("Do databáze textů se posílá jen interpret, název, album a délka.", fontSize = 12.sp, color = Dim)
                val done = Library.offline.values.filter { it.state == 1 }
                val wait = Library.offline.values.count { it.state == 0 }
                Text("Stažené skladby: ${done.size}, ${done.sumOf { it.size } / 1_000_000} MB" + if (wait > 0) ", čeká $wait" else "", fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
                if (done.isNotEmpty() || wait > 0) TextButton(onClick = { Offline.remove(Library.offline.keys.map { Track(it) }) }) { Text("Smazat všechny stažené") }
                Sect("O aplikaci")
                Text("AudioForge ${BuildConfig.VERSION_NAME} pro Android", fontWeight = FontWeight.SemiBold)
                Text("Marek Chromý, GPL-3.0. Stanice: radio-browser.info. Texty: LRCLIB.", fontSize = 12.sp, color = Dim)
            }
        }
    }
}

@Composable
private fun Sect(s: String) = Text(s, color = Accent, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 22.dp, bottom = 8.dp))

@Composable
private fun Toggle(s: String, on: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { set(!on) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(s, Modifier.weight(1f))
        Switch(on, set)
    }
}

/** Výběr autorádia ze spárovaných zařízení. Nic není zapnuté, dokud uživatel auto neoznačí. */
@Composable
private fun CarPanel() {
    val c = LocalContext.current
    fun allowed() = Build.VERSION.SDK_INT < 31 || c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    var ok by remember { mutableStateOf(allowed()) }
    var cars by remember { mutableStateOf(Car.chosen()) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok = allowed() }
    Sect("Auto")
    Text("Po připojení autorádia přes Bluetooth hudba sama naváže tam, kde skončila. Označte jen auto, na hodinky ani sluchátka se pak nic nespustí.", fontSize = 12.sp, color = Dim)
    if (!ok) return OutlinedButton(onClick = { ask.launch(Manifest.permission.BLUETOOTH_CONNECT) }, Modifier.padding(top = 8.dp)) { Text("Vybrat autorádio") }
    val l = remember(ok) {
        @SuppressLint("MissingPermission")
        fun read() = runCatching {
            c.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty().map { d ->
                val k = d.bluetoothClass?.deviceClass
                Triple(d.address, d.name ?: d.address, k == BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO || k == BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE)
            }.sortedWith(compareBy({ !it.third }, { it.second.lowercase() }))
        }.getOrDefault(emptyList())
        read()
    }
    if (l.isEmpty()) Text("Žádné spárované zařízení. Zapněte Bluetooth, spárujte telefon s autem a otevřete Nastavení znovu.", fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
    l.forEach { (address, name, car) ->
        Toggle(if (car) "$name (auto)" else name, address in cars) { Car.choose(address, it); cars = Car.chosen() }
    }
}

/** Co mají mobil a počítač společné; samo se ukládá do připojeného cloudu. */
@Composable
private fun HistoryPanel(vm: AppVM) {
    val uri = LocalUriHandler.current
    val at = History.target(vm.accounts)
    var ask by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { Synced.look() } }
    Sect("Synchronizace s počítačem")
    Text("Ve složce ${History.DIR} ve vašem cloudu (na OneDrivu Aplikace/AudioForge) jsou společné playlisty, oblíbené, Daily Mixy, historie poslechu pro Best of a místo, kde jste skončili. Společné je i nastavení: řady a velikost obrázků na Domů, filtr ID3 tagů, hraní po konci playlistu, hledání textů a oblíbená rádia. Ostatní nastavení se tam zálohuje zvlášť pro mobil a zvlášť pro počítač. Hesla ani přihlášení se nikam neukládají.", fontSize = 12.sp, color = Dim)
    if (vm.accounts.isEmpty()) return Text("Zatím jen v telefonu. Cloud připojíte na kartě Cloud.", fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        vm.accounts.forEach { a ->
            FilterChip(at?.id == a.id, { vm.pickHistory(a) { u -> runCatching { uri.openUri(u) }.onFailure { vm.cancelOne() } } }, { Text(if (vm.accounts.count { it.name == a.name } > 1) "${a.name} (${a.user})" else a.name) })
        }
        FilterChip(at == null, { vm.pickHistory(null) {} }, { Text("Jen v telefonu") })
    }
    if (at != null) Row(verticalAlignment = Alignment.CenterVertically) {
        Text(History.status, Modifier.weight(1f), fontSize = 12.sp, color = if (History.status.startsWith("Nepovedlo")) Bad else Dim)
        TextButton(onClick = { History.sync(true) }) { Text("Sladit teď") }
    }
    if (at != null) {
        val time = remember { SimpleDateFormat("d. M. yyyy H:mm", Locale("cs", "CZ")) }
        Synced.devices.take(8).forEach { d ->
            Text("${d.name} · ${if (d.pc) "počítač" else "mobil"}" + if (d.ts > 0) " · ${time.format(Date(d.ts))}" else "", fontSize = 12.sp, color = Dim)
        }
        if (Synced.backup != null) OutlinedButton(onClick = { ask = true }, Modifier.padding(top = 6.dp)) { Text("Obnovit nastavení ze zálohy") }
    }
    if (ask) AlertDialog(onDismissRequest = { ask = false }, title = { Text("Obnovit nastavení") },
        text = { Text("Převzít vzhled, ekvalizér, složky z cloudu a další nastavení, které uložil telefon „${Synced.backup}“? Současné nastavení se přepíše.") },
        confirmButton = { Button(onClick = { ask = false; Synced.restoreNow() }) { Text("Obnovit") } }, dismissButton = { TextButton(onClick = { ask = false }) { Text("Zrušit") } })
}

@Composable
private fun WidgetPanel() {
    val c = LocalContext.current
    val m = remember { AppWidgetManager.getInstance(c) }
    if (m == null || !m.isRequestPinAppWidgetSupported) return
    Sect("Widget na plochu")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { m.requestPinAppWidget(ComponentName(c, SmallWidget::class.java), null, null) }) { Text("Přidat 4×1") }
        OutlinedButton(onClick = { m.requestPinAppWidget(ComponentName(c, LargeWidget::class.java), null, null) }) { Text("Přidat 4×2") }
    }
}

@Composable
fun EqPanel() {
    LaunchedEffect(Unit) { Engine.player }
    if (!Eq.available) return Text("Tento telefon ekvalizér pro aplikace nenabízí.", color = Dim, fontSize = 13.sp)
    Toggle("Zapnuto", Eq.on) { Eq.enable(it) }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { items(Eq.PRESETS) { (n, l) -> AssistChip({ Eq.preset(l) }, { Text(n) }) } }
    Eq.levels.forEachIndexed { i, v ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(Eq.freqs[i].let { if (it >= 1000) "${it / 1000} kHz" else "$it Hz" }, fontSize = 12.sp, color = Dim, modifier = Modifier.width(58.dp))
            Slider(v.toFloat(), { Eq.set(i, it.toInt()) }, Modifier.weight(1f), valueRange = Eq.range.first.toFloat()..Eq.range.last.toFloat())
            Text("%+d dB".format(v / 100), fontSize = 12.sp, textAlign = TextAlign.End, modifier = Modifier.width(52.dp))
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Basy", fontSize = 12.sp, color = Dim, modifier = Modifier.width(58.dp))
        Slider(Eq.bassLevel / 1000f, { Eq.bass((it * 1000).toInt()) }, Modifier.weight(1f))
        Text("${Eq.bassLevel / 10} %", fontSize = 12.sp, textAlign = TextAlign.End, modifier = Modifier.width(52.dp))
    }
}
