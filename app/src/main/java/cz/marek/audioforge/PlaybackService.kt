package cz.marek.audioforge

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.MediaItem
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Přehrávání na pozadí, oznámení, zamykací obrazovka, sluchátka a Bluetooth. */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private val main = MainScope()

    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.ic_oznameni) })
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).putExtra("player", true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaSession.Builder(this, Engine.player).setSessionActivity(open).setCallback(object : MediaSession.Callback {
            override fun onAddMediaItems(s: MediaSession, c: MediaSession.ControllerInfo, items: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> =
                Futures.immediateFuture(items.map { it.buildUpon().setUri(Uri.parse(it.mediaId)).build() }.toMutableList())

            /** Tlačítko přehrávání na sluchátkách nebo v autě, když aplikace neběží: naváže se na minulou frontu. */
            override fun onPlaybackResumption(s: MediaSession, c: MediaSession.ControllerInfo): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                val f = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
                main.launch {
                    try {
                        Quick.ready()
                        val q = Engine.saved() ?: Engine.one(Radio.builtin.first().track())
                        f.set(MediaSession.MediaItemsWithStartPosition(q.items, q.index, q.pos))
                    } catch (e: Exception) { f.setException(e) }
                }
                return f
            }
        }).build().also { addSession(it) }
        Engine.onSwap = { session?.player = it }
    }

    /** Spuštění z widgetu nebo po připojení auta. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != QUICK) return super.onStartCommand(intent, flags, startId)
        front()
        main.launch {
            delay(intent.getLongExtra("pockat", 0))         // autorádio chvíli přepíná zvuk
            val ok = runCatching { Quick.play(intent.getStringExtra("co") ?: "resume") }.getOrDefault(false)
            Log.i("AudioForge", "Rychlé spuštění ${intent.getStringExtra("co")}: $ok, stav ${Engine.player.playbackState}")
            if (ok) delay(20_000)
            if (!Engine.wants) {
                ServiceCompat.stopForeground(this@PlaybackService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                if (!ok) stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    /** Systém chce oznámení hned; jakmile se rozehraje, nahradí ho oznámení přehrávače se stejným číslem. */
    private fun front() {
        val nm = getSystemService(NotificationManager::class.java)
        val ch = DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID
        if (nm.getNotificationChannel(ch) == null) nm.createNotificationChannel(NotificationChannel(ch, "Přehrávání", NotificationManager.IMPORTANCE_LOW))
        // hraje-li už něco, zůstane oznámení přehrávače; jeho výměnu by systém bral jako zavření a hudbu zastavil
        val now = nm.activeNotifications.firstOrNull { it.id == DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID }?.notification
        val n = now ?: NotificationCompat.Builder(this, ch).setSmallIcon(R.drawable.ic_oznameni).setContentTitle("AudioForge").setContentText("Spouští se hudba…").setSilent(true).build()
        ServiceCompat.startForeground(this, DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
    }

    override fun onGetSession(info: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!Engine.player.playWhenReady || Engine.player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        Engine.onSwap = null
        main.cancel()
        Engine.player.pause()       // přehrávač zůstane pro další otevření, zavře se jen relace
        session?.release()
        session = null
        super.onDestroy()
    }

    companion object {
        private const val QUICK = "cz.marek.audioforge.HRAJ"
        fun quick(c: Context, what: String): Intent = Intent(c, PlaybackService::class.java).setAction(QUICK).putExtra("co", what)
    }
}
