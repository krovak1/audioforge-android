package cz.marek.audioforge

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/** Přehrávání na pozadí, oznámení, zamykací obrazovka, sluchátka a Bluetooth. */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.ic_oznameni) })
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).putExtra("player", true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaSession.Builder(this, Engine.player).setSessionActivity(open).setCallback(object : MediaSession.Callback {
            override fun onAddMediaItems(s: MediaSession, c: MediaSession.ControllerInfo, items: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> =
                Futures.immediateFuture(items.map { it.buildUpon().setUri(Uri.parse(it.mediaId)).build() }.toMutableList())
        }).build()
    }

    override fun onGetSession(info: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!Engine.player.playWhenReady || Engine.player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        Engine.player.pause()       // přehrávač zůstane pro další otevření, zavře se jen relace
        session?.release()
        session = null
        super.onDestroy()
    }
}
