package cz.marek.audioforge

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import androidx.core.content.IntentCompat

/** Autorádio se připojilo: hudba naváže, kde skončila. Jen u zařízení, která uživatel označil jako auto. */
class CarReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        // jen ladicí sestavení: emulátor Bluetooth nemá, adresu pošle zkouška
        val test = if (BuildConfig.DEBUG && i.action == "cz.marek.audioforge.ZKOUSKA") i.getStringExtra("adresa") else null
        val address = test ?: run {
            // A2DP = připojený výstup zvuku; hodinky ho telefonu nenabízejí
            if (i.action != BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED) return
            if (i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) != BluetoothProfile.STATE_CONNECTED) return
            IntentCompat.getParcelableExtra(i, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)?.address ?: return
        }
        if (address !in Car.chosen()) return
        // hraje-li už něco (navigace, jiný přehrávač), nepřerušovat
        if (Engine.wants || c.getSystemService(AudioManager::class.java)?.isMusicActive == true) return
        runCatching { c.startForegroundService(PlaybackService.quick(c, "resume").putExtra("pockat", 2500L)) }
    }
}

object Car {
    fun chosen(): Set<String> = App.prefs.p.getStringSet("auta", emptySet()).orEmpty()

    fun choose(address: String, on: Boolean) {
        App.prefs.p.edit().putStringSet("auta", if (on) chosen() + address else chosen() - address).apply()
    }
}
