package cz.marek.audioforge

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.metadata.icy.IcyInfo
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Přehrávač a fronta. Všechno se volá z hlavního vlákna. */
object Engine {
    private val main = MainScope()
    private val known = HashMap<String, Track>()
    private val prefs get() = App.prefs

    var current by mutableStateOf<Track?>(null); private set
    var queue by mutableStateOf<List<Track>>(emptyList()); private set
    var index by mutableStateOf(-1); private set
    var playing by mutableStateOf(false); private set
    var wants by mutableStateOf(false); private set
    var buffering by mutableStateOf(false); private set
    var position by mutableStateOf(0L); private set
    var duration by mutableStateOf(0L); private set
    var shuffle by mutableStateOf(false); private set
    var repeat by mutableStateOf(Player.REPEAT_MODE_OFF); private set
    /** Skladba, kterou právě hlásí rádio (interpret, název). */
    var onAir by mutableStateOf<Pair<String, String>?>(null); private set
    var message by mutableStateOf<String?>(null)
    var sleepAt by mutableStateOf(0L); private set
    /** Hraje Proud: fronta se sama prodlužuje a přeskakování ovlivňuje další výběr. */
    var flow by mutableStateOf(false); private set
    private var filling: Job? = null
    private var counted: String? = null
    private var errors = 0
    private var renewed = ""
    private var renewedAt = 0L
    private var sleep: Job? = null

    private var made: ExoPlayer? = null
    val alive get() = made != null
    val player: ExoPlayer get() = made ?: create(App.ctx).also { made = it }

    private fun create(ctx: Context): ExoPlayer {
        val net = OkHttpDataSource.Factory(Clouds.http).setUserAgent(Clouds.UA)
        // dav://účet/cesta → stažený soubor, nebo skutečná adresa s přihlášením
        val src = ResolvingDataSource.Factory(DefaultDataSource.Factory(ctx, net)) { spec ->
            if (spec.uri.scheme != "dav") return@Factory spec
            val id = spec.uri.toString()
            val f = Library.offlineFile(id)
            if (f != null && File(f).exists()) spec.withUri(Uri.fromFile(File(f)))
            else Clouds.locate(id).let { (u, h) -> spec.buildUpon().setUri(u).setHttpRequestHeaders(spec.httpRequestHeaders + h).build() }
        }
        val renderers = object : DefaultRenderersFactory(ctx) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
                DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf<AudioProcessor>(TeeAudioProcessor(Spectrum))).build()
        }
        val p = ExoPlayer.Builder(ctx, renderers).setMediaSourceFactory(DefaultMediaSourceFactory(ctx).setDataSourceFactory(src))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true).setWakeMode(C.WAKE_MODE_NETWORK).build()
        val sid = (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager).generateAudioSessionId()
        if (sid > 0) { p.audioSessionId = sid; Eq.attach(sid) }
        p.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = sync()
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) readQueue()
            }

            override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                counted = null
                onAir = null
                art()
                save()
                fill()
            }

            override fun onPositionDiscontinuity(a: Player.PositionInfo, b: Player.PositionInfo, reason: Int) {
                if (!flow || reason != Player.DISCONTINUITY_REASON_SEEK || b.mediaItemIndex != a.mediaItemIndex + 1) return
                val t = a.mediaItem?.let { track(it) } ?: return
                if (t.duration > 0 && a.positionMs < t.duration * .4) Quick.skipped(t, 1.0)
            }

            override fun onMetadata(m: Metadata) {
                for (i in 0 until m.length()) (m[i] as? IcyInfo)?.title?.let { air(it) }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) errors = 0
                save()
            }

            override fun onPlayerError(e: PlaybackException) = failed(e)
        })
        main.launch { while (true) { tick(); delay(250) } }
        return p
    }

    private fun sync() {
        val p = player
        playing = p.isPlaying
        wants = p.playWhenReady && p.playbackState != Player.STATE_IDLE && p.playbackState != Player.STATE_ENDED
        buffering = p.playbackState == Player.STATE_BUFFERING
        shuffle = p.shuffleModeEnabled
        repeat = p.repeatMode
        index = p.currentMediaItemIndex
        current = p.currentMediaItem?.let { track(it) }
        tick()
        Widgets.playing()
    }

    private fun track(m: MediaItem) = known[m.mediaId] ?: Library.by[m.mediaId]

    private fun readQueue() {
        val p = player
        queue = (0 until p.mediaItemCount).mapNotNull { track(p.getMediaItemAt(it)) }
    }

    private fun tick() {
        val p = player
        val t = current
        position = p.currentPosition
        duration = p.duration.takeIf { it != C.TIME_UNSET } ?: t?.duration ?: 0
        // započítá se jako na Last.fm: polovina skladby nebo čtyři minuty
        if (p.isPlaying && t != null && !t.live && counted != t.id && duration > 30_000 && position > minOf(duration / 2, 240_000)) {
            counted = t.id
            if (flow) Quick.skipped(t, -.5)
            App.scope.launch(Dispatchers.IO) { App.db.played(t.id); Library.load() }
        }
        if (p.isPlaying && position / 1000 % 15 == 0L) save()
    }

    private fun failed(e: PlaybackException) {
        val t = current
        // přímá adresa z cloudu vypršela nebo se změnila síť: jednou se vezme nová a hraje se od stejného místa
        if (t != null && e.errorCode in 2000..2999 && (renewed != t.id || System.currentTimeMillis() - renewedAt > 60_000) && Clouds.forget(t.id)) {
            renewed = t.id
            renewedAt = System.currentTimeMillis()
            return player.prepare()
        }
        val why = generateSequence<Throwable>(e) { it.cause }.firstOrNull { it is CloudError }?.message ?: when (e.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "Bez připojení nebo server neodpovídá"
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "Soubor nebo stanice není dostupná"
            else -> "Nejde přehrát (${e.errorCodeName})"
        }
        message = "${t?.title.orEmpty()}: $why"
        // jeden vadný soubor frontu nezastaví, bez sítě ale nemá cenu proběhnout celou
        if (t != null && !t.live && why != Clouds.AUTH_FAIL && ++errors < 4 && player.hasNextMediaItem()) {
            player.seekToNextMediaItem()
            player.prepare()
        } else player.pause()
    }

    private fun item(t: Track): MediaItem {
        known[t.id] = t
        return MediaItem.Builder().setMediaId(t.id).setUri(t.id).setMediaMetadata(meta(t)).build()
    }

    private fun meta(t: Track, art: Uri? = null): MediaMetadata = MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist.ifEmpty { null })
        .setAlbumTitle(t.album.ifEmpty { null }).setIsPlayable(true).setIsBrowsable(false).setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
        .setArtworkUri(art ?: t.logo.takeIf { it.startsWith("http") }?.let(Uri::parse)).build()

    private fun swap(m: MediaMetadata) {
        val p = player
        val i = p.currentMediaItemIndex
        val it = p.currentMediaItem ?: return
        if (it.mediaMetadata != m) p.replaceMediaItem(i, it.buildUpon().setMediaMetadata(m).build())
    }

    /** Obal do oznámení a na zamykací obrazovku. */
    private fun art() {
        val t = player.currentMediaItem?.let { track(it) } ?: return
        if (t.live) return
        main.launch {
            val f = withContext(Dispatchers.IO) { Covers.file(t) } ?: return@launch
            if (player.currentMediaItem?.mediaId == t.id) swap(meta(t, Uri.fromFile(f)))
        }
    }

    private fun air(s: String) {
        val t = current ?: return
        if (!t.live) return
        val x = s.trim()
        val i = x.indexOf(" - ")
        onAir = when {
            x.isEmpty() || x == "-" -> null
            i > 0 -> x.substring(0, i).trim() to x.substring(i + 3).trim()
            else -> "" to x
        }
        Widgets.playing()
        val a = onAir
        swap(if (a == null) meta(t) else meta(t.copy(title = a.second, artist = a.first, album = t.title)))
    }

    private fun flowing(x: Boolean) { flow = x; prefs.put("proud", x) }

    /** Když ve frontě Proudu dochází skladby, přidají se další a dávno zahrané se zahodí. */
    private fun fill() {
        val p = player
        if (!flow || filling?.isActive == true || p.mediaItemCount - p.currentMediaItemIndex > 6) return
        filling = main.launch {
            val more = Quick.stream(queue, 15)
            if (!flow || more.isEmpty()) return@launch
            p.addMediaItems(more.map(::item))
            if (p.currentMediaItemIndex > 60) p.removeMediaItems(0, p.currentMediaItemIndex - 40)
        }
    }

    fun playFlow(l: List<Track>) {
        play(l)
        if (l.isEmpty()) return
        player.shuffleModeEnabled = false
        player.repeatMode = Player.REPEAT_MODE_OFF
        flowing(true)
    }

    // --- ovládání ---
    fun play(l: List<Track>, start: Int = 0, mix: Boolean = false) {
        if (l.isEmpty()) return
        flowing(false)
        val q = (if (mix) l.shuffled() else l).take(3000)
        val p = player
        if (mix) p.shuffleModeEnabled = false
        errors = 0
        p.setMediaItems(q.map(::item), if (mix) 0 else start.coerceIn(0, q.size - 1), 0)
        p.prepare()
        p.play()
    }

    fun add(l: List<Track>, next: Boolean = false) {
        val p = player
        if (p.mediaItemCount == 0) return play(l)
        p.addMediaItems(if (next) p.currentMediaItemIndex + 1 else p.mediaItemCount, l.take(3000).map(::item))
        message = if (next) "Zahraje se jako další" else "Přidáno do fronty: ${plural(l.size)}"
    }

    fun toggle() {
        val p = player
        if (p.mediaItemCount == 0) return
        if (p.isPlaying || wants) return p.pause()
        start()
    }

    fun start() {
        val p = player
        errors = 0
        if (p.playbackState == Player.STATE_IDLE) p.prepare()
        if (p.playbackState == Player.STATE_ENDED) p.seekTo(0, 0)
        p.play()
    }

    fun next() { player.seekToNextMediaItem() }
    fun prev() { player.seekToPrevious() }
    fun seek(ms: Long) { player.seekTo(ms); tick() }
    fun jump(i: Int) { player.seekTo(i, 0); if (player.playbackState == Player.STATE_IDLE) player.prepare(); player.play() }
    fun remove(i: Int) = player.removeMediaItem(i)
    fun move(a: Int, b: Int) { if (b in 0 until player.mediaItemCount) player.moveMediaItem(a, b) }
    fun clear() { flowing(false); player.stop(); player.clearMediaItems(); save() }
    fun toggleShuffle() { player.shuffleModeEnabled = !player.shuffleModeEnabled; save() }
    fun cycleRepeat() {
        player.repeatMode = when (player.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        save()
    }

    fun sleep(min: Int) {
        sleep?.cancel()
        sleepAt = if (min > 0) System.currentTimeMillis() + min * 60_000L else 0
        if (min > 0) sleep = main.launch {
            delay(min * 60_000L)
            for (i in 20 downTo 1) { player.volume = i / 20f; delay(250) }      // zvolna ztlumit
            player.pause()
            player.volume = 1f
            sleepAt = 0
        }
    }

    // --- fronta přežije zavření aplikace ---
    private var last = 0L
    private var savedIds: List<Track>? = null
    private fun save() {
        val p = made ?: return
        val now = System.currentTimeMillis()
        prefs.p.edit().putInt("q_index", p.currentMediaItemIndex).putLong("q_pos", if (current?.live == true) 0 else p.currentPosition)
            .putBoolean("shuffle", p.shuffleModeEnabled).putInt("repeat", p.repeatMode).apply()
        if (savedIds !== queue && now - last > 300) {
            last = now
            savedIds = queue
            val l = queue
            App.scope.launch(Dispatchers.IO) {
                prefs.put("queue", JSONArray(l.map { JSONObject().put("id", it.id).put("s", it.src).put("t", it.title).put("a", it.artist)
                    .put("al", it.album).put("d", it.duration).put("l", it.logo) }).toString())
            }
        }
    }

    class Saved(val items: List<MediaItem>, val index: Int, val pos: Long)

    /** Fronta z minula. */
    fun saved(): Saved? {
        val l = prefs.objects("queue").map { o ->
            Library.by[o.optString("id")] ?: Track(o.optString("id"), o.optString("s"), o.optString("t"), o.optString("a"), o.optString("al"),
                duration = o.optLong("d"), logo = o.optString("l"))
        }
        if (l.isEmpty()) return null
        return Saved(l.map(::item), prefs.int("q_index", 0).coerceIn(0, l.size - 1), prefs.p.getLong("q_pos", 0))
    }

    fun one(t: Track) = Saved(listOf(item(t)), 0, 0)

    fun restore() {
        val p = player
        if (p.mediaItemCount > 0) return
        val s = saved()         // dřív než nastavení míchání, to stav znovu uloží
        p.shuffleModeEnabled = prefs.bool("shuffle", false)
        p.repeatMode = prefs.int("repeat", Player.REPEAT_MODE_OFF)
        if (s != null) { flow = prefs.bool("proud", false); p.setMediaItems(s.items, s.index, s.pos) }
    }
}

/** Ekvalizér telefonu (počet pásem určuje výrobce) a zesílení basů. */
object Eq {
    private var eq: Equalizer? = null
    private var bass: BassBoost? = null
    var on by mutableStateOf(false); private set
    var levels by mutableStateOf<List<Int>>(emptyList()); private set        // v milibelech
    var bassLevel by mutableStateOf(0); private set
    var freqs: List<Int> = emptyList(); private set
    var range = -1500..1500; private set
    val available get() = eq != null

    val PRESETS = listOf(
        "Rovně" to listOf(0, 0, 0, 0, 0), "Rock" to listOf(50, 30, -10, 25, 45), "Pop" to listOf(-10, 20, 40, 20, -10),
        "Dance" to listOf(60, 40, 0, 20, 30), "Techno" to listOf(55, 30, -20, 25, 50), "Klasika" to listOf(30, 15, -10, 20, 30),
        "Jazz" to listOf(30, 10, -10, 15, 30), "Hlas" to listOf(-30, 10, 50, 35, 0), "Víc basů" to listOf(70, 45, 0, 0, 0), "Víc výšek" to listOf(0, 0, 0, 40, 65),
    )

    fun attach(session: Int) {
        runCatching {
            val e = Equalizer(0, session)
            freqs = (0 until e.numberOfBands).map { e.getCenterFreq(it.toShort()) / 1000 }
            range = e.bandLevelRange[0].toInt()..e.bandLevelRange[1].toInt()
            eq = e
            val s = App.prefs.str("eq").split(',').mapNotNull { it.toIntOrNull() }
            levels = if (s.size == freqs.size) s else freqs.map { 0 }
        }
        runCatching { bass = BassBoost(0, session) }
        bassLevel = App.prefs.int("bass", 0)
        enable(App.prefs.bool("eq_on", false))
    }

    fun enable(x: Boolean) {
        on = x
        App.prefs.put("eq_on", x)
        apply()
    }

    fun set(i: Int, mb: Int) {
        levels = levels.toMutableList().also { it[i] = mb }
        if (!on) enable(true) else apply()
        App.prefs.put("eq", levels.joinToString(","))
    }

    fun bass(v: Int) {
        bassLevel = v
        App.prefs.put("bass", v)
        if (!on) enable(true) else apply()
    }

    /** Předvolba je napsaná pro pět pásem, na jiný počet se přepočítá. */
    fun preset(p: List<Int>) {
        val n = freqs.size
        levels = freqs.indices.map { i ->
            val x = if (n < 2) 0f else i * (p.size - 1f) / (n - 1)
            val k = x.toInt().coerceAtMost(p.size - 2)
            ((p[k] + (p[k + 1] - p[k]) * (x - k)) / 100f * range.last).toInt()
        }
        App.prefs.put("eq", levels.joinToString(","))
        enable(true)
    }

    private fun apply() {
        runCatching { eq?.let { e -> levels.forEachIndexed { i, v -> e.setBandLevel(i.toShort(), v.coerceIn(range).toShort()) }; e.enabled = on } }
        runCatching { bass?.let { if (it.strengthSupported) it.setStrength(bassLevel.toShort()); it.enabled = on && bassLevel > 0 } }
    }
}
